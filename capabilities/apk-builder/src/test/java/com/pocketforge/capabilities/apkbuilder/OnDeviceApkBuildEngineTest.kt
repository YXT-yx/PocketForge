package com.pocketforge.capabilities.apkbuilder

import com.android.apksig.ApkVerifier
import com.pocketforge.core.common.WorkspaceManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipFile

class OnDeviceApkBuildEngineTest {

    @Test
    fun `pure container-free pipeline compiles Java sources into 16KB-aligned V2 V3 verified APK`() = runBlocking {
        val tempRoot = Files.createTempDirectory("pocketforge_apk_test").toFile()
        try {
            val workspace = WorkspaceManager(tempRoot)
            val engine = OnDeviceApkBuildEngine(workspace)

            val projectDir = engine.scaffoldSampleProject(
                projectName = "UnitTestDemoApp",
                packageName = "com.pocketforge.unittest.demo",
                appTitle = "PocketForge Verified App",
                customBodyFeature = "Automated JUnit End-to-End Verification"
            )

            val result = engine.compileAndSignProject(projectDir, injectCrashProbe = true)
            assertTrue("APK compilation must succeed: ${result.summaryReport}", result.success)
            assertNotNull(result.signedApkPath)

            val signedApk = File(result.signedApkPath!!)
            assertTrue("Signed APK must exist and be non-empty", signedApk.exists() && signedApk.length() > 2048)

            // 1. Cryptographically verify V1 + V2 + V3 signatures across API 24..36 using Google ApkVerifier!
            val verifierResult = ApkVerifier.Builder(signedApk)
                .setMinCheckedPlatformVersion(24)
                .build()
                .verify()
            assertTrue("Google ApkVerifier must pass: ${verifierResult.errors}", verifierResult.isVerified)
            assertTrue("APK V2 signature scheme must be verified", verifierResult.isVerifiedUsingV2Scheme)
            assertTrue("APK V3 signature scheme must be verified", verifierResult.isVerifiedUsingV3Scheme)

            // 2. Inspect binary AndroidManifest.xml magic header (0x00080003) and classes.dex magic ("dex\n")
            ZipFile(signedApk).use { zip ->
                val manifestEntry = zip.getEntry("AndroidManifest.xml")
                assertNotNull("AndroidManifest.xml must be packaged", manifestEntry)
                val manifestBytes = zip.getInputStream(manifestEntry).readBytes()
                val headerInt = ByteBuffer.wrap(manifestBytes, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
                assertEquals("Binary AXML header must equal 0x00080003", 0x00080003, headerInt)

                val dexEntry = zip.getEntry("classes.dex")
                assertNotNull("classes.dex must be packaged", dexEntry)
                val dexBytes = zip.getInputStream(dexEntry).readBytes()
                assertEquals("dex\n", String(dexBytes, 0, 4, Charsets.US_ASCII))
                assertTrue(
                    "classes.dex must include off-screen PocketForgeVirtualPreview shim",
                    String(dexBytes, Charsets.ISO_8859_1).contains("PocketForgeVirtualPreview")
                )
            }

            // 3. Verify the actual ZIP local-header data offset (not just the entry's presence).
            val manifestDataOffset = localHeaderDataOffset(signedApk, "AndroidManifest.xml")
            assertEquals("AndroidManifest.xml must be 4-byte aligned", 0L, manifestDataOffset % 4)
            val dexDataOffset = localHeaderDataOffset(signedApk, "classes.dex")
            assertEquals("classes.dex must start on a 16KB page boundary", 0L, dexDataOffset % 16_384L)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun localHeaderDataOffset(apk: File, entryName: String): Long {
        RandomAccessFile(apk, "r").use { raf ->
            val tailLen = minOf(raf.length(), 65_557L).toInt()
            val tail = ByteArray(tailLen)
            raf.seek(raf.length() - tailLen)
            raf.readFully(tail)
            val bb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)

            var eocd = -1
            for (i in tail.size - 22 downTo 0) {
                if (bb.getInt(i) == 0x06054b50) {
                    eocd = i
                    break
                }
            }
            require(eocd >= 0) { "ZIP EOCD not found" }
            val centralOffset = bb.getInt(eocd + 16).toLong() and 0xFFFFFFFFL
            val totalEntries = bb.getShort(eocd + 10).toInt() and 0xFFFF

            raf.seek(centralOffset)
            repeat(totalEntries) {
                require(raf.readLittleEndianInt() == 0x02014b50) { "Bad central directory header" }
                val fixed = ByteArray(42)
                raf.readFully(fixed)
                val cd = ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN)
                val nameLen = cd.getShort(24).toInt() and 0xFFFF
                val extraLen = cd.getShort(26).toInt() and 0xFFFF
                val commentLen = cd.getShort(28).toInt() and 0xFFFF
                val localOffset = cd.getInt(38).toLong() and 0xFFFFFFFFL
                val nameBytes = ByteArray(nameLen)
                raf.readFully(nameBytes)
                val name = String(nameBytes, Charsets.UTF_8)
                raf.seek(raf.filePointer + extraLen + commentLen)

                if (name == entryName) {
                    raf.seek(localOffset)
                    val localFixed = ByteArray(30)
                    raf.readFully(localFixed)
                    val local = ByteBuffer.wrap(localFixed).order(ByteOrder.LITTLE_ENDIAN)
                    val localNameLen = local.getShort(26).toInt() and 0xFFFF
                    val localExtraLen = local.getShort(28).toInt() and 0xFFFF
                    return localOffset + 30L + localNameLen + localExtraLen
                }
            }
        }
        error("ZIP entry not found: $entryName")
    }

    private fun RandomAccessFile.readLittleEndianInt(): Int {
        val bytes = ByteArray(4)
        readFully(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).int
    }
}
