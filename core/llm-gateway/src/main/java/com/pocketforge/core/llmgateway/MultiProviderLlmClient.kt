package com.pocketforge.core.llmgateway

import com.pocketforge.core.common.AppResult
import com.pocketforge.core.common.ModelProfile
import com.pocketforge.core.common.ModelProviderType
import com.pocketforge.core.common.SecureVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Production Multi-Provider LLM & VLM Streaming Gateway.
 * Supports OpenAI/DeepSeek SSE, Anthropic Claude Messages SSE, and Google Gemini SSE
 * with unified Multimodal Vision + Native Tool Calling + Exponential Retry.
 */
class MultiProviderLlmClient(
    private val vault: SecureVault,
    val usageMeter: UsageMeter = UsageMeter(),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    suspend fun streamChatCompletion(
        profile: ModelProfile,
        messages: List<ChatMessagePayload>,
        tools: List<ToolSchemaSpec>,
        sessionId: String = "ses_pocketforge_default",
        temperature: Double = 0.2,
        onEvent: (LlmStreamEvent) -> Unit
    ): AppResult<LlmTurnResponse> = withContext(Dispatchers.IO) {
        val apiKey = vault.getSecret(profile.apiKeyAlias)?.trim()
        if (apiKey.isNullOrEmpty()) {
            return@withContext buildUnconfiguredGuidanceResponse(profile, messages, onEvent)
        }

        val effectiveBaseUrl = if (profile.provider == ModelProviderType.OPENAI_COMPATIBLE && !profile.isOpenCodeGo) {
            vault.getSecret(SecureVault.KEY_OPENAI_BASE_URL)?.takeIf { it.isNotBlank() } ?: profile.baseUrl
        } else {
            profile.baseUrl
        }.trimEnd('/')

        val effectiveModel = if (profile.provider == ModelProviderType.OPENAI_COMPATIBLE && !profile.isOpenCodeGo) {
            vault.getSecret(SecureVault.KEY_OPENAI_MODEL)?.takeIf { it.isNotBlank() } ?: profile.modelId
        } else {
            profile.modelId
        }

        val normalizedSessionId = if (sessionId.startsWith("ses_")) {
            sessionId
        } else {
            "ses_${sessionId.replace(Regex("[^a-zA-Z0-9_]"), "")}"
        }

        var lastError: Throwable? = null
        for (attempt in 0..2) {
            if (attempt > 0) {
                onEvent(LlmStreamEvent.StreamReset)
                delay(900L * attempt)
            }
            val result = try {
                val res = when (profile.provider) {
                    ModelProviderType.OPENAI_COMPATIBLE -> executeOpenAiStream(
                        baseUrl = effectiveBaseUrl,
                        apiKey = apiKey,
                        modelId = effectiveModel,
                        profile = profile,
                        sessionId = normalizedSessionId,
                        messages = messages,
                        tools = tools,
                        temperature = temperature,
                        onEvent = onEvent
                    )
                    ModelProviderType.ANTHROPIC_CLAUDE -> executeAnthropicStream(
                        baseUrl = effectiveBaseUrl,
                        apiKey = apiKey,
                        modelId = effectiveModel,
                        profile = profile,
                        sessionId = normalizedSessionId,
                        messages = messages,
                        tools = tools,
                        temperature = temperature,
                        onEvent = onEvent
                    )
                    ModelProviderType.GOOGLE_GEMINI -> executeGeminiStream(
                        baseUrl = effectiveBaseUrl,
                        apiKey = apiKey,
                        modelId = effectiveModel,
                        profile = profile,
                        messages = messages,
                        tools = tools,
                        temperature = temperature,
                        onEvent = onEvent
                    )
                }
                Result.success(res)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                // Never swallow coroutine cancellation: stopping a task must abort immediately!
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
            if (result.isSuccess) {
                return@withContext AppResult.Success(result.getOrThrow())
            }
            val err = result.exceptionOrNull()
            lastError = err
            if (err != null && !isRetryableError(err)) {
                break
            }
        }

        AppResult.Error(
            message = formatUserFacingLlmError(profile.name, lastError),
            cause = lastError
        )
    }

    companion object {
        internal fun isRetryableError(error: Throwable): Boolean {
            val msg = error.message.orEmpty().lowercase()
            // Never waste time retrying permanent auth, permission, or malformed/overflow errors
            if (msg.contains("http 400") || msg.contains("http 401") || msg.contains("http 403") || msg.contains("http 404")) {
                return false
            }
            if (msg.contains("invalid_api_key") || msg.contains("context_length_exceeded") || msg.contains("maximum context length")) {
                return false
            }
            // Retry rate limits (429), 5xx server errors, and transient network/socket timeouts
            return msg.contains("http 429") ||
                msg.contains("http 500") ||
                msg.contains("http 502") ||
                msg.contains("http 503") ||
                msg.contains("http 504") ||
                error is java.io.IOException ||
                msg.contains("timeout") ||
                msg.contains("reset") ||
                msg.contains("eof")
        }

        internal fun formatUserFacingLlmError(profileName: String, error: Throwable?): String {
            val raw = error?.message.orEmpty()
            val lower = raw.lowercase()
            val hint = when {
                lower.contains("http 401") || lower.contains("invalid_api_key") -> "API Key 无效或已过期，请在设置中检查密钥"
                lower.contains("http 403") -> "账号权限不足或额度已耗尽"
                lower.contains("http 429") -> "触发服务商限流，稍后重试或切换其他模型"
                lower.contains("context_length_exceeded") || lower.contains("maximum context length") -> "上下文长度超限"
                else -> raw.ifBlank { "未知网络错误" }
            }
            return "大模型网关请求失败 ($profileName): $hint"
        }
    }

    private suspend fun executeOpenAiStream(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        profile: ModelProfile,
        sessionId: String,
        messages: List<ChatMessagePayload>,
        tools: List<ToolSchemaSpec>,
        temperature: Double,
        onEvent: (LlmStreamEvent) -> Unit
    ): LlmTurnResponse {
        val bodyJson = buildJsonObject {
            put("model", modelId)
            put("stream", true)
            put("stream_options", buildJsonObject {
                put("include_usage", true)
            })
            put("temperature", temperature)
            put("messages", buildJsonArray {
                for (msg in messages) {
                    add(buildJsonObject {
                        put("role", when (msg.role) {
                            ChatRole.SYSTEM -> "system"
                            ChatRole.USER -> "user"
                            ChatRole.ASSISTANT -> "assistant"
                            ChatRole.TOOL -> "tool"
                        })
                        if (msg.images.isNotEmpty() && msg.role == ChatRole.USER && profile.supportsVision) {
                            put("content", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", msg.content)
                                })
                                for (img in msg.images) {
                                    add(buildJsonObject {
                                        put("type", "image_url")
                                        put("image_url", buildJsonObject {
                                            put("url", "data:${img.mimeType};base64,${img.base64Data}")
                                        })
                                    })
                                }
                            })
                        } else {
                            put("content", msg.content)
                        }
                        if (msg.toolCalls.isNotEmpty()) {
                            put("tool_calls", buildJsonArray {
                                for (tc in msg.toolCalls) {
                                    add(buildJsonObject {
                                        put("id", tc.id)
                                        put("type", "function")
                                        put("function", buildJsonObject {
                                            put("name", tc.name)
                                            put("arguments", tc.argumentsJson)
                                        })
                                    })
                                }
                            })
                        }
                        msg.toolCallId?.let { put("tool_call_id", it) }
                    })
                }
            })
            if (tools.isNotEmpty() && profile.supportsTools) {
                val sortedTools = tools.sortedBy { it.name }
                put("tools", buildJsonArray {
                    for (tool in sortedTools) {
                        add(buildJsonObject {
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", tool.parametersSchema)
                            })
                        })
                    }
                })
            }
        }

        val requestBuilder = Request.Builder()
            .url("$baseUrl/chat/completions")
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "text/event-stream")
        if (profile.isOpenCodeGo || baseUrl.contains("opencode.ai")) {
            requestBuilder.addHeader("x-opencode-session", sessionId)
        }
        val request = requestBuilder
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val textBuilder = StringBuilder()
        val thinkingBuilder = StringBuilder()
        data class PartialTool(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())
        val toolMap = linkedMapOf<Int, PartialTool>()
        var inputTokens = estimateTokens(messages)
        var outputTokens = 0
        var cachedInputTokens = 0
        var cacheWriteTokens = 0
        val reqStartMs = System.currentTimeMillis()
        var ttftMs = 0L

        executeCancellable(request) { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string()?.take(500) ?: ""
                throw IllegalStateException("HTTP ${response.code}: $errBody")
            }
            val reader = BufferedReader(InputStreamReader(response.body!!.byteStream(), Charsets.UTF_8))
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val trimmed = line!!.trim()
                if (!trimmed.startsWith("data:")) continue
                val payload = trimmed.removePrefix("data:").trim()
                if (payload == "[DONE]" || payload.isEmpty()) continue

                val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: continue
                root["usage"]?.safeObject()?.let { usage ->
                    usage["prompt_tokens"]?.safePrimitive()?.intOrNull?.let { inputTokens = it }
                    usage["completion_tokens"]?.safePrimitive()?.intOrNull?.let { outputTokens = it }
                    val detailsCached = usage["prompt_tokens_details"]?.safeObject()
                        ?.get("cached_tokens")?.safePrimitive()?.intOrNull
                    val deepseekCached = usage["prompt_cache_hit_tokens"]?.safePrimitive()?.intOrNull
                    val directCached = usage["cached_tokens"]?.safePrimitive()?.intOrNull
                    val anthropicRead = usage["cache_read_input_tokens"]?.safePrimitive()?.intOrNull
                    val resolvedCached = detailsCached ?: deepseekCached ?: directCached ?: anthropicRead
                    if (resolvedCached != null && resolvedCached >= 0) cachedInputTokens = resolvedCached
                    val writeTok = usage["cache_creation_input_tokens"]?.safePrimitive()?.intOrNull
                        ?: usage["prompt_tokens_details"]?.safeObject()
                            ?.get("cache_creation_tokens")?.safePrimitive()?.intOrNull
                    if (writeTok != null && writeTok >= 0) cacheWriteTokens = writeTok
                }

                val choices = root["choices"]?.safeArray() ?: continue
                val delta = choices.firstOrNull()?.safeObject()?.get("delta")?.safeObject() ?: continue

                delta["reasoning_content"]?.safePrimitive()?.contentOrNull?.let { rDelta ->
                    if (rDelta.isNotEmpty()) {
                        if (ttftMs == 0L) ttftMs = (System.currentTimeMillis() - reqStartMs).coerceAtLeast(1L)
                        thinkingBuilder.append(rDelta)
                        onEvent(LlmStreamEvent.ThinkingDelta(rDelta))
                    }
                }
                delta["content"]?.safePrimitive()?.contentOrNull?.let { cDelta ->
                    if (cDelta.isNotEmpty()) {
                        if (ttftMs == 0L) ttftMs = (System.currentTimeMillis() - reqStartMs).coerceAtLeast(1L)
                        textBuilder.append(cDelta)
                        onEvent(LlmStreamEvent.TextDelta(cDelta))
                    }
                }
                delta["tool_calls"]?.safeArray()?.forEach { tcElem ->
                    val tcObj = tcElem.safeObject() ?: return@forEach
                    if (ttftMs == 0L) ttftMs = (System.currentTimeMillis() - reqStartMs).coerceAtLeast(1L)
                    val idx = tcObj["index"]?.safePrimitive()?.intOrNull ?: 0
                    val partial = toolMap.getOrPut(idx) { PartialTool() }
                    tcObj["id"]?.safePrimitive()?.contentOrNull?.let { if (it.isNotBlank()) partial.id = it }
                    tcObj["function"]?.safeObject()?.let { fn ->
                        fn["name"]?.safePrimitive()?.contentOrNull?.let { if (it.isNotBlank()) partial.name += it }
                        fn["arguments"]?.safePrimitive()?.contentOrNull?.let { partial.args.append(it) }
                    }
                }
            }
        }

        val resolvedCalls = toolMap.values
            .filter { it.name.isNotBlank() }
            .map {
                ToolCallSpec(
                    id = it.id.ifBlank { "call_${UUID.randomUUID().toString().take(8)}" },
                    name = it.name,
                    argumentsJson = it.args.toString().ifBlank { "{}" }
                )
            }
        if (resolvedCalls.isNotEmpty()) onEvent(LlmStreamEvent.ToolCallsReady(resolvedCalls))

        if (outputTokens == 0) outputTokens = maxOf(1, (textBuilder.length + thinkingBuilder.length) / 4)
        val cost = computeCost(profile, inputTokens, outputTokens)
        usageMeter.record(inputTokens, outputTokens, cost, cachedInputTokens, cacheWriteTokens, ttftMs)
        onEvent(LlmStreamEvent.UsageReported(inputTokens, outputTokens, cost, cachedInputTokens, cacheWriteTokens, ttftMs))

        return LlmTurnResponse(
            assistantText = textBuilder.toString(),
            thinkingText = thinkingBuilder.toString(),
            toolCalls = resolvedCalls,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            estimatedCostUsd = cost,
            cachedInputTokens = cachedInputTokens,
            cacheWriteTokens = cacheWriteTokens,
            ttftMs = ttftMs
        )
    }

    private suspend fun executeAnthropicStream(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        profile: ModelProfile,
        sessionId: String,
        messages: List<ChatMessagePayload>,
        tools: List<ToolSchemaSpec>,
        temperature: Double,
        onEvent: (LlmStreamEvent) -> Unit
    ): LlmTurnResponse {
        val systemText = messages.filter { it.role == ChatRole.SYSTEM }.joinToString("\n\n") { it.content }
        val nonSystem = messages.filter { it.role != ChatRole.SYSTEM }

        val enableAnthropicCache = baseUrl.contains("anthropic.com", ignoreCase = true)
        val bodyJson = buildJsonObject {
            put("model", modelId)
            put("max_tokens", 8192)
            put("temperature", temperature)
            put("stream", true)
            if (systemText.isNotBlank()) {
                if (enableAnthropicCache) {
                    put("system", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", systemText)
                            put("cache_control", buildJsonObject { put("type", "ephemeral") })
                        })
                    })
                } else {
                    put("system", systemText)
                }
            }
            put("messages", buildJsonArray {
                for (msg in nonSystem) {
                    when (msg.role) {
                        ChatRole.USER -> add(buildJsonObject {
                            put("role", "user")
                            put("content", buildJsonArray {
                                for (img in msg.images) {
                                    add(buildJsonObject {
                                        put("type", "image")
                                        put("source", buildJsonObject {
                                            put("type", "base64")
                                            put("media_type", img.mimeType)
                                            put("data", img.base64Data)
                                        })
                                    })
                                }
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", msg.content.ifBlank { " " })
                                })
                            })
                        })
                        ChatRole.ASSISTANT -> add(buildJsonObject {
                            put("role", "assistant")
                            put("content", buildJsonArray {
                                if (msg.content.isNotBlank()) {
                                    add(buildJsonObject {
                                        put("type", "text")
                                        put("text", msg.content)
                                    })
                                }
                                for (tc in msg.toolCalls) {
                                    val parsedInput = runCatching { json.parseToJsonElement(tc.argumentsJson) }
                                        .getOrElse { buildJsonObject {} }
                                    add(buildJsonObject {
                                        put("type", "tool_use")
                                        put("id", tc.id)
                                        put("name", tc.name)
                                        put("input", parsedInput)
                                    })
                                }
                            })
                        })
                        ChatRole.TOOL -> add(buildJsonObject {
                            put("role", "user")
                            put("content", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "tool_result")
                                    put("tool_use_id", msg.toolCallId ?: "unknown")
                                    put("content", msg.content)
                                })
                            })
                        })
                        ChatRole.SYSTEM -> Unit
                    }
                }
            })
            if (tools.isNotEmpty() && profile.supportsTools) {
                val sortedTools = tools.sortedBy { it.name }
                put("tools", buildJsonArray {
                    sortedTools.forEachIndexed { idx, tool ->
                        add(buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("input_schema", tool.parametersSchema)
                            if (enableAnthropicCache && idx == sortedTools.lastIndex) {
                                put("cache_control", buildJsonObject { put("type", "ephemeral") })
                            }
                        })
                    }
                })
            }
        }

        val requestBuilder = Request.Builder()
            .url("$baseUrl/messages")
            .addHeader("x-api-key", apiKey)
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "text/event-stream")
        if (profile.isOpenCodeGo || baseUrl.contains("opencode.ai")) {
            requestBuilder.addHeader("Authorization", "Bearer $apiKey")
            requestBuilder.addHeader("x-opencode-session", sessionId)
        }
        val request = requestBuilder
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val textBuilder = StringBuilder()
        val thinkingBuilder = StringBuilder()
        data class ClaudeBlock(val id: String, val name: String, val jsonArgs: StringBuilder = StringBuilder())
        val toolBlocks = linkedMapOf<Int, ClaudeBlock>()
        var inputTokens = estimateTokens(messages)
        var outputTokens = 0
        var cachedInputTokens = 0
        var cacheWriteTokens = 0
        val reqStartMs = System.currentTimeMillis()
        var ttftMs = 0L

        executeCancellable(request) { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string()?.take(500) ?: ""
                throw IllegalStateException("Claude HTTP ${response.code}: $errBody")
            }
            val reader = BufferedReader(InputStreamReader(response.body!!.byteStream(), Charsets.UTF_8))
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val trimmed = line!!.trim()
                if (!trimmed.startsWith("data:")) continue
                val payload = trimmed.removePrefix("data:").trim()
                if (payload.isEmpty()) continue
                val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: continue
                when (root["type"]?.safePrimitive()?.contentOrNull) {
                    "message_start" -> {
                        root["message"]?.safeObject()?.get("usage")?.safeObject()?.let { u ->
                            val rawIn = u["input_tokens"]?.safePrimitive()?.intOrNull ?: 0
                            val cacheRead = u["cache_read_input_tokens"]?.safePrimitive()?.intOrNull ?: 0
                            val cacheCreate = u["cache_creation_input_tokens"]?.safePrimitive()?.intOrNull ?: 0
                            cachedInputTokens = cacheRead.coerceAtLeast(0)
                            cacheWriteTokens = cacheCreate.coerceAtLeast(0)
                            val totalIn = rawIn + cachedInputTokens + cacheWriteTokens
                            if (totalIn > 0) inputTokens = totalIn
                        }
                    }
                    "content_block_start" -> {
                        val idx = root["index"]?.safePrimitive()?.intOrNull ?: 0
                        val cb = root["content_block"]?.safeObject() ?: continue
                        if (cb["type"]?.safePrimitive()?.contentOrNull == "tool_use") {
                            if (ttftMs == 0L) ttftMs = (System.currentTimeMillis() - reqStartMs).coerceAtLeast(1L)
                            toolBlocks[idx] = ClaudeBlock(
                                id = cb["id"]?.safePrimitive()?.contentOrNull ?: "toolu_${UUID.randomUUID().toString().take(8)}",
                                name = cb["name"]?.safePrimitive()?.contentOrNull ?: ""
                            )
                        }
                    }
                    "content_block_delta" -> {
                        val idx = root["index"]?.safePrimitive()?.intOrNull ?: 0
                        val delta = root["delta"]?.safeObject() ?: continue
                        when (delta["type"]?.safePrimitive()?.contentOrNull) {
                            "text_delta" -> {
                                val t = delta["text"]?.safePrimitive()?.contentOrNull.orEmpty()
                                if (t.isNotEmpty()) {
                                    if (ttftMs == 0L) ttftMs = (System.currentTimeMillis() - reqStartMs).coerceAtLeast(1L)
                                    textBuilder.append(t)
                                    onEvent(LlmStreamEvent.TextDelta(t))
                                }
                            }
                            "thinking_delta" -> {
                                val th = delta["thinking"]?.safePrimitive()?.contentOrNull.orEmpty()
                                if (th.isNotEmpty()) {
                                    if (ttftMs == 0L) ttftMs = (System.currentTimeMillis() - reqStartMs).coerceAtLeast(1L)
                                    thinkingBuilder.append(th)
                                    onEvent(LlmStreamEvent.ThinkingDelta(th))
                                }
                            }
                            "input_json_delta" -> {
                                val part = delta["partial_json"]?.safePrimitive()?.contentOrNull.orEmpty()
                                toolBlocks[idx]?.jsonArgs?.append(part)
                            }
                        }
                    }
                    "message_delta" -> {
                        root["usage"]?.safeObject()?.get("output_tokens")?.safePrimitive()?.intOrNull?.let {
                            outputTokens = it
                        }
                    }
                }
            }
        }

        val resolvedCalls = toolBlocks.values.filter { it.name.isNotBlank() }.map {
            ToolCallSpec(
                id = it.id,
                name = it.name,
                argumentsJson = it.jsonArgs.toString().ifBlank { "{}" }
            )
        }
        if (resolvedCalls.isNotEmpty()) onEvent(LlmStreamEvent.ToolCallsReady(resolvedCalls))
        if (outputTokens == 0) outputTokens = maxOf(1, textBuilder.length / 4)
        val cost = computeCost(profile, inputTokens, outputTokens)
        usageMeter.record(inputTokens, outputTokens, cost, cachedInputTokens, cacheWriteTokens, ttftMs)
        onEvent(LlmStreamEvent.UsageReported(inputTokens, outputTokens, cost, cachedInputTokens, cacheWriteTokens, ttftMs))

        return LlmTurnResponse(
            assistantText = textBuilder.toString(),
            thinkingText = thinkingBuilder.toString(),
            toolCalls = resolvedCalls,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            estimatedCostUsd = cost,
            cachedInputTokens = cachedInputTokens,
            cacheWriteTokens = cacheWriteTokens,
            ttftMs = ttftMs
        )
    }

    private suspend fun executeGeminiStream(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        profile: ModelProfile,
        messages: List<ChatMessagePayload>,
        tools: List<ToolSchemaSpec>,
        temperature: Double,
        onEvent: (LlmStreamEvent) -> Unit
    ): LlmTurnResponse {
        val systemText = messages.filter { it.role == ChatRole.SYSTEM }.joinToString("\n\n") { it.content }
        val nonSystem = messages.filter { it.role != ChatRole.SYSTEM }

        val bodyJson = buildJsonObject {
            if (systemText.isNotBlank()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", systemText) })
                    })
                })
            }
            put("generationConfig", buildJsonObject {
                put("temperature", temperature)
            })
            put("contents", buildJsonArray {
                for (msg in nonSystem) {
                    when (msg.role) {
                        ChatRole.USER -> add(buildJsonObject {
                            put("role", "user")
                            put("parts", buildJsonArray {
                                if (msg.content.isNotBlank()) {
                                    add(buildJsonObject { put("text", msg.content) })
                                }
                                for (img in msg.images) {
                                    add(buildJsonObject {
                                        put("inlineData", buildJsonObject {
                                            put("mimeType", img.mimeType)
                                            put("data", img.base64Data)
                                        })
                                    })
                                }
                            })
                        })
                        ChatRole.ASSISTANT -> add(buildJsonObject {
                            put("role", "model")
                            put("parts", buildJsonArray {
                                if (msg.content.isNotBlank()) {
                                    add(buildJsonObject { put("text", msg.content) })
                                }
                                for (tc in msg.toolCalls) {
                                    val argsObj = runCatching { json.parseToJsonElement(tc.argumentsJson) }
                                        .getOrElse { buildJsonObject {} }
                                    add(buildJsonObject {
                                        put("functionCall", buildJsonObject {
                                            put("name", tc.name)
                                            put("args", argsObj)
                                        })
                                    })
                                }
                            })
                        })
                        ChatRole.TOOL -> add(buildJsonObject {
                            put("role", "user")
                            put("parts", buildJsonArray {
                                add(buildJsonObject {
                                    put("functionResponse", buildJsonObject {
                                        put("name", msg.toolName ?: "tool_output")
                                        put("response", buildJsonObject {
                                            put("result", msg.content)
                                        })
                                    })
                                })
                            })
                        })
                        ChatRole.SYSTEM -> Unit
                    }
                }
            })
            if (tools.isNotEmpty() && profile.supportsTools) {
                val sortedTools = tools.sortedBy { it.name }
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            for (tool in sortedTools) {
                                add(buildJsonObject {
                                    put("name", tool.name)
                                    put("description", tool.description)
                                    put("parameters", sanitizeGeminiSchema(tool.parametersSchema))
                                })
                            }
                        })
                    })
                })
            }
        }

        val url = "$baseUrl/models/$modelId:streamGenerateContent?alt=sse&key=$apiKey"
        val request = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val textBuilder = StringBuilder()
        val thinkingBuilder = StringBuilder()
        val resolvedCalls = mutableListOf<ToolCallSpec>()
        var inputTokens = estimateTokens(messages)
        var outputTokens = 0
        var cachedInputTokens = 0
        val reqStartMs = System.currentTimeMillis()
        var ttftMs = 0L

        executeCancellable(request) { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string()?.take(500) ?: ""
                throw IllegalStateException("Gemini HTTP ${response.code}: $errBody")
            }
            val reader = BufferedReader(InputStreamReader(response.body!!.byteStream(), Charsets.UTF_8))
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val trimmed = line!!.trim()
                if (!trimmed.startsWith("data:")) continue
                val payload = trimmed.removePrefix("data:").trim()
                if (payload.isEmpty()) continue
                val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: continue

                root["usageMetadata"]?.safeObject()?.let { usage ->
                    usage["promptTokenCount"]?.safePrimitive()?.intOrNull?.let { inputTokens = it }
                    usage["candidatesTokenCount"]?.safePrimitive()?.intOrNull?.let { outputTokens = it }
                    usage["cachedContentTokenCount"]?.safePrimitive()?.intOrNull?.let { cachedInputTokens = it.coerceAtLeast(0) }
                }

                val parts = root["candidates"]?.safeArray()
                    ?.firstOrNull()?.safeObject()
                    ?.get("content")?.safeObject()
                    ?.get("parts")?.safeArray() ?: continue

                for (partElem in parts) {
                    val part = partElem.safeObject() ?: continue
                    val isThought = part["thought"]?.safePrimitive()?.contentOrNull == "true"
                    part["text"]?.safePrimitive()?.contentOrNull?.let { txt ->
                        if (isThought) {
                            if (txt.isNotEmpty() && ttftMs == 0L) ttftMs = (System.currentTimeMillis() - reqStartMs).coerceAtLeast(1L)
                            thinkingBuilder.append(txt)
                            onEvent(LlmStreamEvent.ThinkingDelta(txt))
                        } else if (txt.isNotEmpty()) {
                            if (ttftMs == 0L) ttftMs = (System.currentTimeMillis() - reqStartMs).coerceAtLeast(1L)
                            textBuilder.append(txt)
                            onEvent(LlmStreamEvent.TextDelta(txt))
                        }
                    }
                    part["functionCall"]?.safeObject()?.let { fc ->
                        val fnName = fc["name"]?.safePrimitive()?.contentOrNull.orEmpty()
                        val fnArgs = fc["args"]?.toString() ?: "{}"
                        if (fnName.isNotBlank()) {
                            if (ttftMs == 0L) ttftMs = (System.currentTimeMillis() - reqStartMs).coerceAtLeast(1L)
                            resolvedCalls += ToolCallSpec(
                                id = "gem_${UUID.randomUUID().toString().take(8)}",
                                name = fnName,
                                argumentsJson = fnArgs
                            )
                        }
                    }
                }
            }
        }

        if (resolvedCalls.isNotEmpty()) onEvent(LlmStreamEvent.ToolCallsReady(resolvedCalls))
        if (outputTokens == 0) outputTokens = maxOf(1, textBuilder.length / 4)
        val cost = computeCost(profile, inputTokens, outputTokens)
        usageMeter.record(inputTokens, outputTokens, cost, cachedInputTokens, 0, ttftMs)
        onEvent(LlmStreamEvent.UsageReported(inputTokens, outputTokens, cost, cachedInputTokens, 0, ttftMs))

        return LlmTurnResponse(
            assistantText = textBuilder.toString(),
            thinkingText = thinkingBuilder.toString(),
            toolCalls = resolvedCalls,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            estimatedCostUsd = cost,
            cachedInputTokens = cachedInputTokens,
            cacheWriteTokens = 0,
            ttftMs = ttftMs
        )
    }

    private fun sanitizeGeminiSchema(schema: JsonObject): JsonObject {
        val filtered = schema.filterKeys { it != "additionalProperties" && it != "\$schema" }
        val rebuilt = mutableMapOf<String, JsonElement>()
        for ((k, v) in filtered) {
            rebuilt[k] = when (v) {
                is JsonObject -> sanitizeGeminiSchema(v)
                is JsonArray -> JsonArray(v.map { if (it is JsonObject) sanitizeGeminiSchema(it) else it })
                else -> v
            }
        }
        return JsonObject(rebuilt)
    }

    private fun buildUnconfiguredGuidanceResponse(
        profile: ModelProfile,
        messages: List<ChatMessagePayload>,
        onEvent: (LlmStreamEvent) -> Unit
    ): AppResult<LlmTurnResponse> {
        val lastUser = messages.lastOrNull { it.role == ChatRole.USER }?.content.orEmpty()
        val guidance = buildString {
            appendLine("还没有配置 **${profile.name}** 的模型密钥。")
            appendLine()
            appendLine("只需一步即可开启对话：点击左上角菜单 **「☰ -> 底部设置 -> 模型与服务商」**，填入你的 API Key（本机硬件加密保存）。")
            appendLine()
            appendLine("> 即使暂不填密钥，你也可以点输入框左侧 **「＋」** 打开「作品库」或「工程台」，离线体验本地 APK 编译签名、OCR 提取与视频裁剪。")
        }
        onEvent(LlmStreamEvent.TextDelta(guidance))
        return AppResult.Success(
            LlmTurnResponse(
                assistantText = guidance,
                thinkingText = "检测到当前活跃模型档位未配置 API Key，已引导用户前往硬件加密保险箱配置或直接使用本地离线工作台。",
                toolCalls = emptyList(),
                inputTokens = 0,
                outputTokens = 0,
                estimatedCostUsd = 0.0
            )
        )
    }

    private suspend inline fun <T> executeCancellable(
        request: Request,
        block: (okhttp3.Response) -> T
    ): T {
        val call = httpClient.newCall(request)
        val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        val handle = job?.invokeOnCompletion { cause ->
            if (cause != null) runCatching { call.cancel() }
        }
        return try {
            call.execute().use(block)
        } finally {
            handle?.dispose()
        }
    }

    private fun estimateTokens(messages: List<ChatMessagePayload>): Int =
        maxOf(1, messages.sumOf { it.content.length } / 4)

    private fun computeCost(profile: ModelProfile, inputTokens: Int, outputTokens: Int): Double {
        val inCost = (inputTokens / 1_000_000.0) * profile.inputPricePerMillionUsd
        val outCost = (outputTokens / 1_000_000.0) * profile.outputPricePerMillionUsd
        return inCost + outCost
    }
}

/** Null-safe JSON accessors for streaming chunks; providers may emit `null` fields. */
private fun JsonElement?.safeObject(): JsonObject? = this as? JsonObject
private fun JsonElement?.safeArray(): JsonArray? = this as? JsonArray
private fun JsonElement?.safePrimitive(): JsonPrimitive? = this as? JsonPrimitive
