package com.pocketforge.capabilities.apkbuilder

import com.pocketforge.core.common.WorkspaceManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ManifestEnumEncodingTest {

    @Test
    fun `enum and flag manifest attributes are encoded as integers`() {
        assertEquals(0x10.toByte() to 1, BinaryAndroidXmlEncoder.resolveEnumOrFlags("screenOrientation", "portrait"))
        assertEquals(0x10.toByte() to 2, BinaryAndroidXmlEncoder.resolveEnumOrFlags("launchMode", "singleTask"))
        assertEquals(
            0x11.toByte() to (0x80 or 0x400 or 0x20),
            BinaryAndroidXmlEncoder.resolveEnumOrFlags("configChanges", "orientation|screenSize|keyboardHidden")
        )
        assertEquals(0x11.toByte() to 0x10, BinaryAndroidXmlEncoder.resolveEnumOrFlags("windowSoftInputMode", "adjustResize"))
        assertNull(BinaryAndroidXmlEncoder.resolveEnumOrFlags("screenOrientation", "@integer/unknown"))
    }

    @Test
    fun `project with portrait activity compiles to installable apk`(): Unit = runBlocking {
        val tempRoot = Files.createTempDirectory("pocketforge_enum_test").toFile()
        try {
            val engine = OnDeviceApkBuildEngine(WorkspaceManager(tempRoot))
            val projectDir = engine.scaffoldSampleProject(
                projectName = "FocusTomatoRegression",
                packageName = "com.pocketforge.focustomato",
                appTitle = "极简番茄钟",
                customBodyFeature = "Manifest enum regression"
            )
            val manifest = File(projectDir, "src/main/AndroidManifest.xml")
            manifest.writeText(
                manifest.readText().replace(
                    "android:exported=\"true\"",
                    "android:exported=\"true\" android:screenOrientation=\"portrait\" " +
                        "android:configChanges=\"orientation|screenSize\" android:windowSoftInputMode=\"adjustResize\""
                )
            )
            val result = engine.compileAndSignProject(projectDir, injectCrashProbe = true)
            assertTrue(result.summaryReport, result.success)

            // Keep a copy for on-device `pm install` verification
            val keep = File("build/regression/FocusTomatoRegression.apk")
            keep.parentFile?.mkdirs()
            File(result.signedApkPath!!).copyTo(keep, overwrite = true)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
