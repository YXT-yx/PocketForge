package com.pocketforge.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SessionSandboxIsolationTest {

    @Test
    fun `files generated in a chat session never pollute spaces when switching active session`() {
        val tempRoot = Files.createTempDirectory("pf_sandbox_isolation").toFile()
        try {
            val workspace = WorkspaceManager(tempRoot)
            val gc = SessionSandboxGcManager(workspace, SecureVault(null))

            val chatSid = "sess_chat_001"
            val spaceASid = "sess_sp_alpha"
            val spaceBSid = "sess_sp_beta"
            val knownIds = setOf(chatSid, spaceASid, spaceBSid)

            // 1. Seed showcase file placed in global documentsDir (like PocketForgeApplication startup)
            val seedPdf = File(workspace.documentsDir, "Seed_Showcase.pdf").apply {
                writeText("seed-pdf-content")
            }

            // 2. Normal chat session produces an APK in apkOutputDir + registers its session copy
            val chatApk = File(workspace.apkOutputDir, "ChatApp-signed.apk").apply {
                writeText("apk-binary")
            }
            gc.registerSessionDeliverableCopy(chatSid, chatApk)

            // 3. Space A produces its own report
            val spaceADoc = File(workspace.documentsDir, "SpaceA_Report.pdf").apply {
                writeText("space-a-report")
            }
            gc.registerSessionDeliverableCopy(spaceASid, spaceADoc)

            // 4. Raw source code inside projects/ must NOT be copied into deliverables
            val srcJava = File(workspace.projectsDir, "ChatApp/src/MainActivity.java").apply {
                parentFile?.mkdirs()
                writeText("class MainActivity {}")
            }
            gc.registerSessionDeliverableCopy(spaceBSid, srcJava)

            // Simulate user opening Space B (activeCurrentSessionId = spaceBSid)
            val snapshotInSpaceB = gc.scanAllStorage(knownIds, activeCurrentSessionId = spaceBSid)

            val spaceBDeliverables = snapshotInSpaceB.files.filter {
                it.sessionId == spaceBSid && it.kind == SandboxFileKind.DELIVERABLE
            }
            assertTrue("Empty Space B must have ZERO leaked files, got: $spaceBDeliverables", spaceBDeliverables.isEmpty())

            // Simulate user opening Space A (activeCurrentSessionId = spaceASid)
            val snapshotInSpaceA = gc.scanAllStorage(knownIds, activeCurrentSessionId = spaceASid)
            val spaceADeliverables = snapshotInSpaceA.files.filter {
                it.sessionId == spaceASid && it.kind == SandboxFileKind.DELIVERABLE
            }
            assertEquals("Space A must ONLY see its own SpaceA_Report.pdf", listOf("SpaceA_Report.pdf"), spaceADeliverables.map { it.name })

            // Verify Chat Session 001 ONLY sees ChatApp-signed.apk (no seed files, no Space A files)
            val chatDeliverables = snapshotInSpaceA.files.filter {
                it.sessionId == chatSid && it.kind == SandboxFileKind.DELIVERABLE
            }
            assertEquals(listOf("ChatApp-signed.apk"), chatDeliverables.map { it.name })

            // Verify global gallery sees all 3 unique deliverables without duplicates
            val allGalleryDeliverables = snapshotInSpaceA.files.filter { it.kind == SandboxFileKind.DELIVERABLE }
            assertEquals(
                setOf(seedPdf.name, chatApk.name, spaceADoc.name),
                allGalleryDeliverables.map { it.name }.toSet()
            )
            assertEquals("Global gallery must not contain duplicate entries", 3, allGalleryDeliverables.size)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
