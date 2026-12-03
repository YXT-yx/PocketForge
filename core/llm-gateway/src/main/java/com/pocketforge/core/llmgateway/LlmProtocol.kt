package com.pocketforge.core.llmgateway

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class ChatRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL
}

@Serializable
data class ToolCallSpec(
    val id: String,
    val name: String,
    val argumentsJson: String
)

@Serializable
data class ImageInlinePayload(
    val mimeType: String = "image/jpeg",
    val base64Data: String
)

@Serializable
data class ChatMessagePayload(
    val role: ChatRole,
    val content: String,
    val images: List<ImageInlinePayload> = emptyList(),
    val toolCalls: List<ToolCallSpec> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null
)

@Serializable
data class ToolSchemaSpec(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject
)

sealed class LlmStreamEvent {
    /** Emitted before retrying a failed stream attempt so UI clears partial text instead of duplicating it. */
    data object StreamReset : LlmStreamEvent()
    data class TextDelta(val delta: String) : LlmStreamEvent()
    data class ThinkingDelta(val delta: String) : LlmStreamEvent()
    data class ToolCallsReady(val calls: List<ToolCallSpec>) : LlmStreamEvent()
    data class UsageReported(
        val inputTokens: Int,
        val outputTokens: Int,
        val estimatedUsd: Double,
        val cachedInputTokens: Int = 0,
        val cacheWriteTokens: Int = 0,
        val ttftMs: Long = 0L
    ) : LlmStreamEvent()
}

data class LlmTurnResponse(
    val assistantText: String,
    val thinkingText: String,
    val toolCalls: List<ToolCallSpec>,
    val inputTokens: Int,
    val outputTokens: Int,
    val estimatedCostUsd: Double,
    val cachedInputTokens: Int = 0,
    val cacheWriteTokens: Int = 0,
    val ttftMs: Long = 0L
)

@Serializable
data class UsageSnapshot(
    val totalRequests: Int = 0,
    val totalInputTokens: Long = 0L,
    val totalOutputTokens: Long = 0L,
    val totalCostUsd: Double = 0.0,
    val totalCachedInputTokens: Long = 0L,
    val totalCacheWriteTokens: Long = 0L,
    val lastInputTokens: Int = 0,
    val lastCachedInputTokens: Int = 0,
    val lastTtftMs: Long = 0L
) {
    val overallCacheHitPercent: Int
        get() = if (totalInputTokens > 0L) {
            ((totalCachedInputTokens * 100.0) / totalInputTokens).toInt().coerceIn(0, 100)
        } else 0

    val lastCacheHitPercent: Int
        get() = if (lastInputTokens > 0) {
            ((lastCachedInputTokens * 100.0) / lastInputTokens).toInt().coerceIn(0, 100)
        } else 0
}

class UsageMeter {
    private val _snapshot = MutableStateFlow(UsageSnapshot())
    val snapshot: StateFlow<UsageSnapshot> = _snapshot.asStateFlow()

    @Synchronized
    fun record(
        inputTokens: Int,
        outputTokens: Int,
        costUsd: Double,
        cachedInputTokens: Int = 0,
        cacheWriteTokens: Int = 0,
        ttftMs: Long = 0L
    ) {
        val cur = _snapshot.value
        val safeCached = cachedInputTokens.coerceIn(0, inputTokens.coerceAtLeast(0))
        val safeWrite = cacheWriteTokens.coerceAtLeast(0)
        _snapshot.value = cur.copy(
            totalRequests = cur.totalRequests + 1,
            totalInputTokens = cur.totalInputTokens + inputTokens,
            totalOutputTokens = cur.totalOutputTokens + outputTokens,
            totalCostUsd = cur.totalCostUsd + costUsd,
            totalCachedInputTokens = cur.totalCachedInputTokens + safeCached,
            totalCacheWriteTokens = cur.totalCacheWriteTokens + safeWrite,
            lastInputTokens = inputTokens,
            lastCachedInputTokens = safeCached,
            lastTtftMs = if (ttftMs > 0L) ttftMs else cur.lastTtftMs
        )
    }
}
