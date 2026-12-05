package com.pocketforge.core.runtime

import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.llmgateway.ChatMessagePayload
import com.pocketforge.core.llmgateway.ChatRole
import com.pocketforge.core.llmgateway.ImageInlinePayload
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnginePerformanceOptimizationsTest {

    private fun fakeTool(toolName: String, risk: RiskLevel = RiskLevel.SAFE): AgentTool = object : AgentTool {
        override val name = toolName
        override val category = "Test"
        override val description = "desc_$toolName"
        override val riskLevel = risk
        override val parametersSchema: JsonObject = buildJsonObject {}
        override suspend fun execute(args: JsonObject, context: ToolExecutionContext) = ToolOutput(true, "ok")
    }

    @Test
    fun deferredToolSchemasFilterByActivatedGroupsAndAutoWarm() {
        val reg = ToolRegistry()
        reg.registerAll(
            listOf(
                fakeTool("workspace_read_file"),
                fakeTool("web_multi_search"),
                fakeTool("remote_desktop_click", RiskLevel.MODERATE),
                fakeTool("apk_build_project", RiskLevel.MODERATE),
                fakeTool("github_search_repos", RiskLevel.SAFE)
            )
        )

        // Default: only core tools loaded
        val coreOnly = reg.schemasForRoleWithGroups(SubAgentRole.LEAD_ORCHESTRATOR, emptySet())
        assertEquals(listOf("web_multi_search", "workspace_read_file"), coreOnly.map { it.name })

        // Auto-warm from prompt mentioning remote PC & GitHub
        val inferred = ToolGroupRouter.inferGroupsFromPrompt("帮我查一下 GitHub 仓库并连家里电脑看看")
        assertTrue(ToolGroupRouter.GROUP_REMOTE in inferred)
        assertTrue(ToolGroupRouter.GROUP_GITHUB in inferred)
        assertFalse(ToolGroupRouter.GROUP_APK in inferred)

        val warmed = reg.schemasForRoleWithGroups(SubAgentRole.LEAD_ORCHESTRATOR, inferred)
        assertEquals(
            listOf("github_search_repos", "remote_desktop_click", "web_multi_search", "workspace_read_file"),
            warmed.map { it.name }
        )

        // Read-only concurrency safety
        assertTrue(ToolGroupRouter.isConcurrencySafe(reg.get("web_multi_search")!!))
        assertTrue(ToolGroupRouter.isConcurrencySafe(reg.get("github_search_repos")!!))
        assertFalse(ToolGroupRouter.isConcurrencySafe(reg.get("remote_desktop_click")!!))
    }

    @Test
    fun prunesOlderVisionFramesKeepingLatestTwoAndStripsDeferredCatalog() {
        val img = ImageInlinePayload("image/jpeg", "AAAA")
        val history = mutableListOf(
            ChatMessagePayload(ChatRole.USER, "step1\n<DEFERRED_TOOL_GROUPS>\nhint\n</DEFERRED_TOOL_GROUPS>", images = listOf(img)),
            ChatMessagePayload(ChatRole.ASSISTANT, "ok1"),
            ChatMessagePayload(ChatRole.USER, "step2", images = listOf(img)),
            ChatMessagePayload(ChatRole.USER, "step3", images = listOf(img)),
            ChatMessagePayload(ChatRole.USER, "step4", images = listOf(img))
        )

        val savedVision = ContextAutoCompactor.pruneOldVisionFrames(history, keepLatestImageMessages = 2)
        assertTrue(savedVision > 0)
        assertTrue(history[0].images.isEmpty())
        assertTrue(history[2].images.isEmpty())
        assertEquals(1, history[3].images.size)
        assertEquals(1, history[4].images.size)
        assertTrue(history[0].content.contains("已归档前序 1 张视觉截图"))

        ContextAutoCompactor.stripStaleInjectedContext(history, keepLatestUserTurns = 0)
        assertFalse(history[0].content.contains("<DEFERRED_TOOL_GROUPS>"))
    }

    @Test
    fun fileEditCheckpointStoreRestoresPreviousContentAndDeletesNewFiles() {
        val dir = java.nio.file.Files.createTempDirectory("pf_ckpt_test").toFile()
        try {
            val existing = java.io.File(dir, "demo.txt")
            existing.writeText("hello v1", Charsets.UTF_8)
            val snap1 = FileEditCheckpointStore.captureBeforeWrite(existing, "demo.txt", "第 1 行 (+0 行)")
            existing.writeText("hello v2", Charsets.UTF_8)

            val created = java.io.File(dir, "new_file.txt")
            val snap2 = FileEditCheckpointStore.captureBeforeWrite(created, "new_file.txt", "新建 (1 行)")
            created.writeText("brand new", Charsets.UTF_8)

            val (count, _) = FileEditCheckpointStore.rollbackAll(listOf(snap1.snapshotId, snap2.snapshotId))
            assertEquals(2, count)
            assertEquals("hello v1", existing.readText(Charsets.UTF_8))
            assertFalse(created.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun builtInCoreToolsIncludeCompleteFileArchiveHttpAndArtifactGrep() {
        val coreTools = BuiltInCoreTools.createAll().associateBy { it.name }
        val expected = listOf(
            "artifact_read_range",
            "artifact_grep",
            "workspace_list_files",
            "workspace_read_file",
            "workspace_write_file",
            "workspace_edit_file",
            "workspace_delete_file",
            "workspace_move_file",
            "workspace_copy_file",
            "workspace_mkdir",
            "workspace_zip_archive",
            "workspace_grep_search",
            "http_request_and_download"
        )
        expected.forEach { name ->
            assertTrue("Missing core tool: $name", coreTools.containsKey(name))
            assertEquals(ToolGroupRouter.GROUP_CORE, ToolGroupRouter.groupOf(coreTools[name]!!))
        }
        assertEquals(ToolGroupRouter.GROUP_DEVICE, ToolGroupRouter.groupOf(fakeTool("automation_manage", RiskLevel.MODERATE)))
        assertTrue(ToolGroupRouter.GROUP_DEVICE in ToolGroupRouter.inferGroupsFromPrompt("帮我建一个每天早上的定时任务"))
        assertTrue(ToolGroupRouter.isConcurrencySafe(coreTools["artifact_grep"]!!))

        val tmpDir = java.nio.file.Files.createTempDirectory("pf_art_grep").toFile()
        try {
            val store = com.pocketforge.core.common.ArtifactBlobStore(tmpDir, foldThresholdChars = 40)
            val big = (1..20).joinToString("\n") { i -> if (i == 13) "FATAL ERROR: boom_token_13" else "normal line $i padding text" }
            val folded = store.foldIfLarge("test_tool", big)
            assertTrue(folded.wasFolded)
            val grepRes = store.grepArtifact(folded.artifactId, "boom_token_13")
            assertTrue(grepRes.contains("L13:"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
