package com.pocketforge.core.memory

import com.pocketforge.core.common.SecureVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.sqrt

/**
 * Cloud / NIM Semantic Embedding Client.
 *
 * Supports NVIDIA NIM (`nvidia/nemotron-3.5-embed-1b` with asymmetric `passage`/`query`
 * `input_type`, `modality`, and `truncate`) as well as standard OpenAI-compatible
 * `/v1/embeddings` endpoints (OpenAI, SiliconFlow, Ollama, etc.).
 */
class CloudEmbeddingClient(
    private val vault: SecureVault
) {
    companion object {
        const val DEFAULT_NVIDIA_ENDPOINT = "https://integrate.api.nvidia.com/v1/embeddings"
        const val DEFAULT_NVIDIA_MODEL = "nvidia/nemotron-3.5-embed-1b"

        /**
         * Strips accidental Markdown bullets (`- `, `* `, `• `), `Bearer ` prefix,
         * surrounding quotes/backticks, and stray whitespace/newlines from pasted API keys.
         */
        fun sanitizeApiKey(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            var cleaned = raw.trim()
            cleaned = cleaned.replace(Regex("^[\\-•*]+\\s+"), "")
            cleaned = cleaned.replace(Regex("^Bearer\\s+", RegexOption.IGNORE_CASE), "")
            cleaned = cleaned.trim().trim('"', '\'', '`').trim()
            // Remove any internal line breaks accidentally copied across wrapped lines
            cleaned = cleaned.replace(Regex("[\\r\\n]+"), "")
            return cleaned
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun isConfigured(): Boolean = sanitizeApiKey(vault.getSecret(SecureVault.KEY_EMBEDDING_API_KEY)).isNotEmpty()

    fun currentEndpoint(): String =
        vault.getSecret(SecureVault.KEY_EMBEDDING_BASE_URL)?.trim()?.ifBlank { null } ?: DEFAULT_NVIDIA_ENDPOINT

    fun currentModel(): String =
        vault.getSecret(SecureVault.KEY_EMBEDDING_MODEL)?.trim()?.ifBlank { null } ?: DEFAULT_NVIDIA_MODEL

    suspend fun embedPassage(text: String, imageDataUrl: String? = null): FloatArray? =
        requestEmbedding(text = text, isQuery = false, imageDataUrl = imageDataUrl)

    suspend fun embedQuery(query: String): FloatArray? =
        requestEmbedding(text = query, isQuery = true, imageDataUrl = null)

    suspend fun testConnection(): Pair<Boolean, String> {
        if (!isConfigured()) return false to "未填写 Embedding API Key"
        return try {
            val vec = requestEmbedding("PocketForge 语义记忆向量连通性测试", isQuery = true, imageDataUrl = null)
            if (vec != null && vec.isNotEmpty()) {
                true to "连接成功！模型 `${currentModel()}` 返回 ${vec.size} 维真实语义向量"
            } else {
                false to "接口返回空向量，请检查模型名与 Endpoint URL"
            }
        } catch (e: Throwable) {
            val rawMsg = e.message?.take(160) ?: e::class.java.simpleName
            val hint = when {
                rawMsg.contains("HTTP 401") -> "（密钥格式或权限无效，请核对 Key 是否完整）"
                rawMsg.contains("HTTP 403") -> "（密钥已过期、被吊销或缺少 NIM 推理权限，请到 build.nvidia.com 重新生成）"
                rawMsg.contains("HTTP 404") || rawMsg.contains("HTTP 410") -> "（模型名不存在或已下线，请检查模型名称）"
                else -> ""
            }
            false to "连接失败：$rawMsg$hint"
        }
    }

    internal suspend fun requestEmbedding(
        text: String,
        isQuery: Boolean,
        imageDataUrl: String? = null
    ): FloatArray? = withContext(Dispatchers.IO) {
        val apiKey = sanitizeApiKey(vault.getSecret(SecureVault.KEY_EMBEDDING_API_KEY))
        if (apiKey.isEmpty()) return@withContext null
        val endpoint = currentEndpoint()
        val model = currentModel()
        val cleanText = text.trim().take(4000)
        if (cleanText.isEmpty() && imageDataUrl.isNullOrBlank()) return@withContext null

        val payloadStr = buildRequestPayload(
            endpoint = endpoint,
            model = model,
            text = cleanText,
            isQuery = isQuery,
            imageDataUrl = imageDataUrl
        )

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 20_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $apiKey")
        }

        try {
            conn.outputStream.use { it.write(payloadStr.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("Embedding HTTP $code: ${body.take(200)}")
            }
            parseEmbeddingResponse(body)
        } finally {
            conn.disconnect()
        }
    }

    internal fun buildRequestPayload(
        endpoint: String,
        model: String,
        text: String,
        isQuery: Boolean,
        imageDataUrl: String?
    ): String {
        val isNvidia = endpoint.contains("nvidia.com", ignoreCase = true) ||
            model.startsWith("nvidia/", ignoreCase = true)
        val inputContent = if (!imageDataUrl.isNullOrBlank()) {
            "$text $imageDataUrl".trim()
        } else {
            text
        }
        val obj = buildJsonObject {
            put("input", JsonArray(listOf(JsonPrimitive(inputContent))))
            put("model", model)
            put("encoding_format", "float")
            if (isNvidia) {
                put("modality", if (!imageDataUrl.isNullOrBlank()) "text_image" else "text")
                put("input_type", if (isQuery) "query" else "passage")
                put("truncate", "END")
            }
        }
        return json.encodeToString(obj)
    }

    internal fun parseEmbeddingResponse(rawJson: String): FloatArray? {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val dataArr = root["data"]?.jsonArray ?: return null
        val firstObj = dataArr.firstOrNull()?.jsonObject ?: return null
        val embArr = firstObj["embedding"]?.jsonArray ?: return null
        if (embArr.isEmpty()) return null

        val vec = FloatArray(embArr.size)
        var normSq = 0f
        for (i in embArr.indices) {
            val v = embArr[i].jsonPrimitive.floatOrNull ?: 0f
            vec[i] = v
            normSq += v * v
        }
        val norm = sqrt(normSq)
        if (norm > 1e-6f) {
            for (i in vec.indices) vec[i] /= norm
        }
        return vec
    }
}
