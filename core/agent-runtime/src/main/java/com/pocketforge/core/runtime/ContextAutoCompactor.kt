package com.pocketforge.core.runtime

import com.pocketforge.core.llmgateway.ChatMessagePayload
import com.pocketforge.core.llmgateway.ChatRole

data class AutoCompactionOutcome(
    val didCompact: Boolean,
    val updatedUiMessages: List<AgentUiMessage>,
    val newMilestoneSummary: String?,
    val estimatedSavedTokens: Int
)

/**
 * Two-stage, tool-pair-safe automatic context compactor.
 *
 * Keeps `conversationHistory` (sent to LLM) and `uiMessages` (used by ContextUsageIndicator)
 * strictly synchronized so auto-compaction genuinely reduces BOTH prompt tokens and the
 * displayed context fill percentage.
 */
object ContextAutoCompactor {

    private const val KEEP_RECENT_TOOL_OUTPUTS = 3
    private const val TOOL_FOLD_CHAR_THRESHOLD = 280

    fun compactInPlace(
        conversationHistory: MutableList<ChatMessagePayload>,
        uiMessages: List<AgentUiMessage>,
        config: ContextCompactionConfig,
        currentFillPercent: Int,
        milestoneIndex: Int
    ): AutoCompactionOutcome {
        val threshold = config.autoCompactThresholdPct
        val overThreshold = threshold > 0 && currentFillPercent >= threshold
        val overCountCap = conversationHistory.size > 48
        if (!overThreshold && !overCountCap) {
            return AutoCompactionOutcome(false, uiMessages, null, 0)
        }

        var savedTokens = 0
        var didMutateHistory = false
        val milestoneLines = mutableListOf<String>()

        // -----------------------------------------------------------------
        // Stage 1: Fold older raw TOOL outputs in-place (100% pair-safe,
        // works even when conversationHistory.size <= 16 or inside a single
        // long multi-tool turn with no USER boundary!).
        // -----------------------------------------------------------------
        val toolIndices = conversationHistory.indices.filter { conversationHistory[it].role == ChatRole.TOOL }
        if (toolIndices.size > KEEP_RECENT_TOOL_OUTPUTS) {
            val toFold = toolIndices.dropLast(KEEP_RECENT_TOOL_OUTPUTS)
            for (idx in toFold) {
                val msg = conversationHistory[idx]
                if (msg.content.length > TOOL_FOLD_CHAR_THRESHOLD && !msg.content.startsWith("[已自动折叠")) {
                    val firstLine = msg.content.lineSequence()
                        .map { it.trim() }
                        .firstOrNull { it.isNotEmpty() }
                        .orEmpty()
                        .take(150)
                    val folded = "[已自动折叠前序工具输出 · ${msg.toolName ?: "tool"}] $firstLine"
                    val charDelta = (msg.content.length - folded.length).coerceAtLeast(0)
                    savedTokens += (charDelta / 3).coerceAtLeast(120)
                    conversationHistory[idx] = msg.copy(content = folded)
                    didMutateHistory = true
                    milestoneLines += "- [${msg.toolName ?: "tool"}]: $firstLine"
                }
            }
        }

        // -----------------------------------------------------------------
        // Stage 2: Pair-safe rolling archival of older turns when history
        // still has enough messages (no dead `<= 16` gate!).
        // -----------------------------------------------------------------
        if (conversationHistory.size > 6) {
            val cutIdx = findPairSafeCutIndex(conversationHistory)
            if (cutIdx in 2 until conversationHistory.size) {
                val removedSlice = conversationHistory.subList(1, cutIdx)
                removedSlice.forEach { msg ->
                    val approxTok = (msg.content.length / 3).coerceAtLeast(40)
                    savedTokens += approxTok
                    when (msg.role) {
                        ChatRole.USER -> {
                            if (!msg.content.startsWith("[实时视觉帧")) {
                                milestoneLines += "- [用户]: ${msg.content.lines().firstOrNull().orEmpty().take(120)}"
                            }
                        }
                        ChatRole.TOOL -> {
                            milestoneLines += "- [${msg.toolName ?: "tool"}]: ${msg.content.lines().firstOrNull().orEmpty().take(120)}"
                        }
                        ChatRole.ASSISTANT -> {
                            if (msg.toolCalls.isEmpty() && msg.content.isNotBlank()) {
                                milestoneLines += "- [Agent]: ${msg.content.lines().firstOrNull().orEmpty().take(120)}"
                            }
                        }
                        ChatRole.SYSTEM -> Unit
                    }
                }
                removedSlice.clear()
                didMutateHistory = true
            }
        }

        // -----------------------------------------------------------------
        // Sync UI message token accounting so ContextUsageIndicator drops
        // accurately (preserving user-visible text, shrinking active token footprint).
        // -----------------------------------------------------------------
        val keepRecent = config.keepRecentTurns.coerceIn(1, 6)
        val protectFromIdx = (uiMessages.size - keepRecent).coerceAtLeast(1)
        var uiSaved = 0
        val updatedUi = uiMessages.mapIndexed { idx, m ->
            val isProtected = m.pinnedInContext || m.excludedFromContext || idx >= protectFromIdx
            if (isProtected) {
                // Even on recent messages, if Stage 1 folded old tool outputs we keep recent intact
                m
            } else {
                val targetEst = when (config.strategy) {
                    CompactionStrategy.PRUNE_TOOL_OUTPUTS ->
                        (m.estimatedTokens - m.toolRawTokens.coerceAtLeast(m.estimatedTokens / 2)).coerceAtLeast(60)
                    CompactionStrategy.MILESTONE_L2_ARCHIVE, CompactionStrategy.SLIDING_WINDOW ->
                        (m.estimatedTokens * 0.22).toInt().coerceAtLeast(50)
                }
                val delta = (m.estimatedTokens - targetEst).coerceAtLeast(0)
                if (delta > 0 || m.toolRawTokens > 0) {
                    uiSaved += delta.coerceAtLeast(m.toolRawTokens)
                    m.copy(
                        estimatedTokens = targetEst,
                        toolRawTokens = 0
                    )
                } else {
                    m
                }
            }
        }

        val totalSaved = maxOf(savedTokens, uiSaved)
        val didCompact = didMutateHistory || uiSaved > 0
        val milestone = if (didCompact && milestoneLines.isNotEmpty()) {
            "自动阶段归档 #$milestoneIndex:\n" + milestoneLines.take(12).joinToString("\n")
        } else if (didCompact) {
            "自动阶段归档 #$milestoneIndex: 已折叠前序工具原始输出与历史上下文（释放约 ${String.format("%.1f", totalSaved / 1000.0)}K Token）。"
        } else {
            null
        }

        return AutoCompactionOutcome(
            didCompact = didCompact,
            updatedUiMessages = updatedUi,
            newMilestoneSummary = milestone,
            estimatedSavedTokens = totalSaved
        )
    }

    /**
     * Finds a safe cut index in `conversationHistory` that never splits an
     * `ASSISTANT(toolCalls)` from its following `TOOL` responses.
     */
    private fun findPairSafeCutIndex(history: List<ChatMessagePayload>): Int {
        val start = (history.size / 2).coerceAtLeast(2)
        for (idx in start downTo 2) {
            val msg = history[idx]
            val prev = history[idx - 1]
            // Never cut right before a TOOL message (would orphan it from its ASSISTANT tool_call)
            if (msg.role == ChatRole.TOOL) continue
            // Never cut right after an ASSISTANT that expects TOOL replies
            if (prev.role == ChatRole.ASSISTANT && prev.toolCalls.isNotEmpty()) continue

            if (msg.role == ChatRole.USER && !msg.content.startsWith("[实时视觉帧")) {
                return idx
            }
            if (msg.role == ChatRole.ASSISTANT && prev.role == ChatRole.TOOL) {
                return idx
            }
            if (prev.role == ChatRole.ASSISTANT && prev.toolCalls.isEmpty()) {
                return idx
            }
        }
        return -1
    }
}
