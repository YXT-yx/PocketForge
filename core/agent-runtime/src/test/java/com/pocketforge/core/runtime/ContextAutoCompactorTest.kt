package com.pocketforge.core.runtime

import com.pocketforge.core.llmgateway.ChatMessagePayload
import com.pocketforge.core.llmgateway.ChatRole
import com.pocketforge.core.llmgateway.ToolCallSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextAutoCompactorTest {

    @Test
    fun compactsShortHighTokenConversationAndDropsUiTokens() {
        // Only 8 messages (previously blocked by the `<= 16` dead gate!)
        val history = mutableListOf<ChatMessagePayload>()
        val ui = mutableListOf<AgentUiMessage>()
        repeat(4) { i ->
            val bigUser = "User prompt #$i " + "x".repeat(4000)
            val bigBot = "Assistant reply #$i " + "y".repeat(4000)
            history += ChatMessagePayload(role = ChatRole.USER, content = bigUser)
            history += ChatMessagePayload(role = ChatRole.ASSISTANT, content = bigBot)
            ui += AgentUiMessage(
                isUser = true,
                content = bigUser,
                estimatedTokens = 14_000,
                pinnedInContext = (i == 0) // pin first user message
            )
            ui += AgentUiMessage(
                isUser = false,
                content = bigBot,
                estimatedTokens = 16_000,
                toolRawTokens = 8_000
            )
        }

        val cfg = ContextCompactionConfig(
            maxWindowTokens = 128_000,
            autoCompactThresholdPct = 80,
            keepRecentTurns = 2,
            strategy = CompactionStrategy.MILESTONE_L2_ARCHIVE
        )

        val beforeUiTokens = ui.sumOf { it.estimatedTokens }
        val outcome = ContextAutoCompactor.compactInPlace(
            conversationHistory = history,
            uiMessages = ui,
            config = cfg,
            currentFillPercent = 94,
            milestoneIndex = 1
        )

        assertTrue("Expected auto-compaction to trigger even with < 16 messages", outcome.didCompact)
        assertTrue("Expected history to shrink", history.size < 8)
        val afterUiTokens = outcome.updatedUiMessages.sumOf { it.estimatedTokens }
        assertTrue("Expected UI tokens to drop sharply ($beforeUiTokens -> $afterUiTokens)", afterUiTokens < beforeUiTokens * 0.65)
        // Pinned message must remain untouched
        assertEquals(14_000, outcome.updatedUiMessages.first().estimatedTokens)
        assertTrue(outcome.newMilestoneSummary?.isNotBlank() == true)
    }

    @Test
    fun foldsOldToolOutputsInsideLongToolChainWithoutOrphaningPairs() {
        val history = mutableListOf<ChatMessagePayload>()
        history += ChatMessagePayload(role = ChatRole.USER, content = "Run deep repo audit")
        repeat(7) { i ->
            val callId = "call_$i"
            history += ChatMessagePayload(
                role = ChatRole.ASSISTANT,
                content = "",
                toolCalls = listOf(ToolCallSpec(callId, "workspace_read_file", """{"path":"file_$i.kt"}"""))
            )
            history += ChatMessagePayload(
                role = ChatRole.TOOL,
                content = "Line 1 of file_$i.kt\n" + "code ".repeat(400),
                toolCallId = callId,
                toolName = "workspace_read_file"
            )
        }
        val ui = listOf(
            AgentUiMessage(isUser = true, content = "Run deep repo audit", estimatedTokens = 1_000),
            AgentUiMessage(isUser = false, content = "Step 1", estimatedTokens = 45_000, toolRawTokens = 42_000),
            AgentUiMessage(isUser = false, content = "Step 2", estimatedTokens = 45_000, toolRawTokens = 42_000),
            AgentUiMessage(isUser = false, content = "Step 3", estimatedTokens = 20_000, toolRawTokens = 18_000)
        )

        val cfg = ContextCompactionConfig(
            maxWindowTokens = 128_000,
            autoCompactThresholdPct = 75,
            keepRecentTurns = 1,
            strategy = CompactionStrategy.PRUNE_TOOL_OUTPUTS
        )

        val outcome = ContextAutoCompactor.compactInPlace(
            conversationHistory = history,
            uiMessages = ui,
            config = cfg,
            currentFillPercent = 90,
            milestoneIndex = 1
        )

        assertTrue(outcome.didCompact)
        // Verify pair-safety invariant: no TOOL message may appear without a preceding ASSISTANT(toolCalls) or TOOL
        for (idx in history.indices) {
            if (history[idx].role == ChatRole.TOOL) {
                assertTrue("Orphaned TOOL at index $idx", idx > 0)
                val prev = history[idx - 1]
                assertTrue(
                    "TOOL at $idx preceded by invalid role ${prev.role}",
                    (prev.role == ChatRole.ASSISTANT && prev.toolCalls.isNotEmpty()) || prev.role == ChatRole.TOOL
                )
            }
        }
        // Older UI messages had toolRawTokens zeroed
        assertEquals(0, outcome.updatedUiMessages[1].toolRawTokens)
        assertEquals(0, outcome.updatedUiMessages[2].toolRawTokens)
    }

    @Test
    fun stripsStaleInjectedMemoryBlocksFromOlderUserTurns() {
        val history = mutableListOf(
            ChatMessagePayload(
                role = ChatRole.USER,
                content = "第一轮问题\n\n<RUNTIME_ENV>\nADB ready\n</RUNTIME_ENV>\n<MEMORY_CONTEXT>\n旧记忆块A\n</MEMORY_CONTEXT>"
            ),
            ChatMessagePayload(role = ChatRole.ASSISTANT, content = "第一轮回复"),
            ChatMessagePayload(
                role = ChatRole.USER,
                content = "第二轮问题\n\n<RUNTIME_ENV>\nADB ready\n</RUNTIME_ENV>\n<MEMORY_CONTEXT>\n最新记忆块B\n</MEMORY_CONTEXT>"
            )
        )
        val saved = ContextAutoCompactor.stripStaleInjectedContext(history, keepLatestUserTurns = 1)
        assertTrue(saved > 0)
        assertEquals("第一轮问题", history[0].content)
        assertTrue(history[2].content.contains("最新记忆块B"))
    }

    @Test
    fun skipsCompactionWhenBelowThresholdAndCountCap() {
        val history = mutableListOf(
            ChatMessagePayload(role = ChatRole.USER, content = "Hello"),
            ChatMessagePayload(role = ChatRole.ASSISTANT, content = "Hi there!")
        )
        val ui = listOf(
            AgentUiMessage(isUser = true, content = "Hello", estimatedTokens = 100),
            AgentUiMessage(isUser = false, content = "Hi there!", estimatedTokens = 120)
        )
        val cfg = ContextCompactionConfig(autoCompactThresholdPct = 80)

        val outcome = ContextAutoCompactor.compactInPlace(
            conversationHistory = history,
            uiMessages = ui,
            config = cfg,
            currentFillPercent = 35,
            milestoneIndex = 1
        )
        assertFalse(outcome.didCompact)
        assertEquals(2, history.size)
    }
}
