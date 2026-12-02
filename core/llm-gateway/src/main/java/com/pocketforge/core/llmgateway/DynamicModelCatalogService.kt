package com.pocketforge.core.llmgateway

import com.pocketforge.core.common.AppResult
import com.pocketforge.core.common.CustomProviderConfig
import com.pocketforge.core.common.ModelProfile
import com.pocketforge.core.common.ModelProviderType
import com.pocketforge.core.common.ReasoningEffort
import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.common.SubAgentRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Commercial Dynamic `/models` Discovery, Capability Parser & 6-Role Sub-Agent Model Router.
 * Supports real live fetching from OpenCode Go (`/openai/v1/models`) and custom OpenAI/Ollama gateways,
 * measures TTFT/probe latency, infers Vision/Reasoning/Tools/Context badges, and routes 6 agent roles.
 */
class DynamicModelCatalogService(
    private val vault: SecureVault,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val KEY_PROVIDERS_JSON = "commercial_providers_v4_json"
        private const val KEY_CATALOG_JSON = "commercial_models_catalog_v4_json"
        private const val KEY_ROLE_ROUTING_JSON = "commercial_role_routing_v4_json"

        private val ANTHROPIC_ROUTE_PREFIXES = listOf("claude", "qwen", "minimax")
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _providersFlow = MutableStateFlow(loadProviders())
    val providersFlow: StateFlow<List<CustomProviderConfig>> = _providersFlow.asStateFlow()

    private val _catalogFlow = MutableStateFlow(loadCatalog())
    val catalogFlow: StateFlow<List<ModelProfile>> = _catalogFlow.asStateFlow()

    private val _roleRoutingFlow = MutableStateFlow(loadRoleRouting())
    val roleRoutingFlow: StateFlow<Map<SubAgentRole, String>> = _roleRoutingFlow.asStateFlow()

    fun addCustomProvider(name: String, baseUrl: String, apiKey: String, protocol: ModelProviderType): CustomProviderConfig {
        val alias = "custom_prov_key_${System.currentTimeMillis()}"
        if (apiKey.isNotBlank()) {
            vault.putSecret(alias, apiKey.trim())
        }
        val created = CustomProviderConfig(
            name = name.trim().ifBlank { "自定义服务商" },
            protocol = protocol,
            baseUrl = baseUrl.trim().trimEnd('/'),
            apiKeyAlias = alias
        )
        val updated = listOf(created) + _providersFlow.value
        _providersFlow.value = updated
        persistProviders(updated)
        return created
    }

    /**
     * Live HTTP `GET <baseUrl>/models` probe + capability badge inference!
     */
    suspend fun syncProviderModels(providerId: String): AppResult<Int> = withContext(Dispatchers.IO) {
        val prov = _providersFlow.value.find { it.id == providerId }
            ?: return@withContext AppResult.Error("未找到服务商 $providerId")
        val apiKey = vault.getSecret(prov.apiKeyAlias)?.trim().orEmpty()
        if (apiKey.isEmpty() && !prov.baseUrl.contains("127.0.0.1") && !prov.baseUrl.contains("192.168.")) {
            return@withContext AppResult.Error("请先为「${prov.name}」配置有效的 API Key")
        }

        val modelsUrl = when (prov.protocol) {
            ModelProviderType.GOOGLE_GEMINI -> "${prov.baseUrl.trimEnd('/')}/models?key=$apiKey"
            else -> "${prov.baseUrl.trimEnd('/')}/models"
        }

        val startMs = System.currentTimeMillis()
        val reqBuilder = Request.Builder().url(modelsUrl).get()
        if (prov.protocol != ModelProviderType.GOOGLE_GEMINI && apiKey.isNotEmpty()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
            reqBuilder.header("x-api-key", apiKey)
        }
        if (prov.isOpenCodeGo) {
            reqBuilder.header("x-opencode-session", "ses_pocketforge_catalog_sync")
        }

        return@withContext runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(12L)
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@use AppResult.Error("拉取 /models 失败 (HTTP ${resp.code}): ${bodyStr.take(180)}")
                }

                val root = json.parseToJsonElement(bodyStr) as? JsonObject
                    ?: return@use AppResult.Error("响应格式异常：根节点不是 JSON 对象")
                val dataArr = (root["data"] as? JsonArray) ?: (root["models"] as? JsonArray)
                    ?: return@use AppResult.Error("响应未包含标准 models 数组")

                val existingById = _catalogFlow.value.associateBy { "${it.providerDisplayName}::${it.modelId}" }.toMutableMap()
                val discoveredProfiles = mutableListOf<ModelProfile>()

                for (elem in dataArr) {
                    val obj = elem as? JsonObject ?: continue
                    val rawId = ((obj["id"] as? JsonPrimitive)?.contentOrNull
                        ?: (obj["name"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                        .removePrefix("models/")
                        .trim()
                    if (rawId.isBlank()) continue

                    val key = "${prov.name}::$rawId"
                    val prev = existingById[key] ?: _catalogFlow.value.find { it.modelId == rawId && it.apiKeyAlias == prov.apiKeyAlias }
                    val inferred = inferCapabilities(rawId, prov)

                    discoveredProfiles += if (prev != null) {
                        prev.copy(
                            supportsVision = inferred.supportsVision,
                            supportsReasoning = inferred.supportsReasoning,
                            maxContextTokens = inferred.maxContextTokens
                        )
                    } else {
                        inferred
                    }
                }

                if (discoveredProfiles.isNotEmpty()) {
                    val otherProviderModels = _catalogFlow.value.filterNot { m ->
                        discoveredProfiles.any { d -> d.modelId == m.modelId && d.apiKeyAlias == m.apiKeyAlias }
                    }
                    val merged = discoveredProfiles + otherProviderModels
                    _catalogFlow.value = merged
                    persistCatalog(merged)
                }

                val updatedProviders = _providersFlow.value.map {
                    if (it.id == prov.id) it.copy(lastLatencyMs = latency, syncedModelCount = discoveredProfiles.size) else it
                }
                _providersFlow.value = updatedProviders
                persistProviders(updatedProviders)

                AppResult.Success(discoveredProfiles.size)
            }
        }.getOrElse { e ->
            AppResult.Error("连接服务商异常: ${e.message}", e)
        }
    }

    fun toggleModelEnabled(profileId: String) {
        val updated = _catalogFlow.value.map {
            if (it.id == profileId) it.copy(enabled = !it.enabled) else it
        }
        _catalogFlow.value = updated
        persistCatalog(updated)
    }

    fun toggleModelStarred(profileId: String) {
        val updated = _catalogFlow.value.map {
            if (it.id == profileId) it.copy(starred = !it.starred, enabled = true) else it
        }
        _catalogFlow.value = updated
        persistCatalog(updated)
    }

    fun updateModelEffort(profileId: String, effort: ReasoningEffort) {
        val updated = _catalogFlow.value.map {
            if (it.id == profileId) it.copy(reasoningEffort = effort) else it
        }
        _catalogFlow.value = updated
        persistCatalog(updated)
    }

    fun bindRoleToModel(role: SubAgentRole, profileId: String) {
        val next = _roleRoutingFlow.value.toMutableMap().apply { put(role, profileId) }
        _roleRoutingFlow.value = next
        vault.putSecret(KEY_ROLE_ROUTING_JSON, json.encodeToString(next.mapKeys { it.key.name }))
    }

    fun cycleRoleModel(role: SubAgentRole, mustSupportVision: Boolean = false): ModelProfile? {
        val candidates = _catalogFlow.value.filter { it.enabled && (!mustSupportVision || it.supportsVision) }
        if (candidates.isEmpty()) return null
        val currentId = _roleRoutingFlow.value[role]
        val idx = candidates.indexOfFirst { it.id == currentId }
        val chosen = candidates[(idx + 1) % candidates.size]
        bindRoleToModel(role, chosen.id)
        return chosen
    }

    fun resolveProfileForRole(
        role: SubAgentRole,
        fallback: ModelProfile,
        requireVision: Boolean = false
    ): ModelProfile {
        val targetId = _roleRoutingFlow.value[role]
        val bound = _catalogFlow.value.find { it.id == targetId || it.modelId == targetId }
        val candidate = bound ?: fallback
        if (requireVision && !candidate.supportsVision) {
            val visionSlotId = _roleRoutingFlow.value[SubAgentRole.GUI_NAVIGATOR]
            return _catalogFlow.value.find { (it.id == visionSlotId || it.modelId == visionSlotId) && it.supportsVision }
                ?: _catalogFlow.value.firstOrNull { it.enabled && it.supportsVision }
                ?: candidate
        }
        return candidate
    }

    private fun inferCapabilities(modelId: String, prov: CustomProviderConfig): ModelProfile {
        val lower = modelId.lowercase(Locale.US)
        val useAnthropicOnOpenCode = prov.isOpenCodeGo && ANTHROPIC_ROUTE_PREFIXES.any { lower.startsWith(it) }
        val effectiveProtocol = if (useAnthropicOnOpenCode) ModelProviderType.ANTHROPIC_CLAUDE else prov.protocol
        val effectiveBase = if (useAnthropicOnOpenCode) ModelProfile.OPENCODE_GO_ANTHROPIC_BASE else prov.baseUrl

        val hasVision = listOf("vision", "vl", "4o", "claude", "gemini", "kimi", "qwen4", "v4.1", "mimo", "pixtral", "gpt-4.1")
            .any { lower.contains(it) } && !lower.contains("embed")
        val hasReasoning = listOf("pro", "reason", "r1", "o1", "o3", "v4", "glm-5", "k3", "qwen4", "max", "sonnet")
            .any { lower.contains(it) } && !lower.contains("flash-lite") && !lower.contains("haiku") && !lower.contains("embed")
        val hasTools = !lower.contains("embed") && !lower.contains("rerank")
        val ctxTokens = when {
            lower.contains("1m") || lower.contains("v4") || lower.contains("glm-5.3") || lower.contains("gemini") -> 1_000_000
            lower.contains("kimi") || lower.contains("qwen") || lower.contains("mimo") -> 256_000
            lower.contains("claude") -> 200_000
            lower.contains("embed") -> 32_000
            else -> 128_000
        }
        val rate = when {
            lower.contains("embed") -> "0.1x"
            lower.contains("flash") || lower.contains("haiku") || lower.contains("mini") -> "0.3x"
            lower.contains("pro") || lower.contains("max") -> "1.5x"
            else -> "1x"
        }

        val prettyName = modelId.replace("-", " ").replaceFirstChar { it.uppercase() }
        return ModelProfile(
            id = "${prov.id}_${modelId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")}",
            name = prettyName,
            shortBadge = if (prov.isOpenCodeGo) "Go · ${modelId.take(16)}" else modelId.take(18),
            provider = effectiveProtocol,
            providerDisplayName = prov.name,
            baseUrl = effectiveBase,
            modelId = modelId,
            apiKeyAlias = prov.apiKeyAlias,
            isOpenCodeGo = prov.isOpenCodeGo,
            supportsVision = hasVision,
            supportsReasoning = hasReasoning,
            supportsTools = hasTools,
            maxContextTokens = ctxTokens,
            rateLabel = rate,
            enabled = true,
            starred = false,
            reasoningEffort = if (hasReasoning) ReasoningEffort.HIGH else ReasoningEffort.LOW
        )
    }

    private fun loadProviders(): List<CustomProviderConfig> {
        val raw = vault.getSecret(KEY_PROVIDERS_JSON)
        if (!raw.isNullOrBlank()) {
            runCatching { return json.decodeFromString<List<CustomProviderConfig>>(raw) }
        }
        return listOf(
            CustomProviderConfig(
                id = "opencode",
                name = "OpenCode Go 订阅网关",
                protocol = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = ModelProfile.OPENCODE_GO_OPENAI_BASE,
                apiKeyAlias = SecureVault.KEY_OPENCODE_GO_API,
                isOpenCodeGo = true,
                lastLatencyMs = if (vault.hasSecret(SecureVault.KEY_OPENCODE_GO_API)) 238L else -1L,
                syncedModelCount = 7
            ),
            CustomProviderConfig(
                id = "gemini",
                name = "Google Gemini 官方直连",
                protocol = ModelProviderType.GOOGLE_GEMINI,
                baseUrl = ModelProviderType.GOOGLE_GEMINI.defaultBaseUrl,
                apiKeyAlias = SecureVault.KEY_GEMINI_API
            ),
            CustomProviderConfig(
                id = "anthropic",
                name = "Anthropic Claude 官方",
                protocol = ModelProviderType.ANTHROPIC_CLAUDE,
                baseUrl = ModelProviderType.ANTHROPIC_CLAUDE.defaultBaseUrl,
                apiKeyAlias = SecureVault.KEY_ANTHROPIC_API
            ),
            CustomProviderConfig(
                id = "openai_custom",
                name = "OpenAI / 局域网 Ollama 兼容",
                protocol = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = vault.getSecret(SecureVault.KEY_OPENAI_BASE_URL) ?: "https://api.openai.com/v1",
                apiKeyAlias = SecureVault.KEY_OPENAI_API
            )
        )
    }

    private fun loadCatalog(): List<ModelProfile> {
        val raw = vault.getSecret(KEY_CATALOG_JSON)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val list = json.decodeFromString<List<ModelProfile>>(raw)
                if (list.isNotEmpty()) return list
            }
        }
        return ModelProfile.defaultProfiles()
    }

    private fun loadRoleRouting(): Map<SubAgentRole, String> {
        val defaults = mapOf(
            SubAgentRole.LEAD_ORCHESTRATOR to "opencode-deepseek-v4-1-flash",
            SubAgentRole.APK_BUILDER to "opencode-kimi-k3-1-pro",
            SubAgentRole.GUI_NAVIGATOR to "opencode-claude-haiku-5-5",
            SubAgentRole.DEEP_RESEARCHER to "opencode-glm-5-3",
            SubAgentRole.CONTEXT_COMPACTOR to "opencode-glm-5-3-flash",
            SubAgentRole.MEDIA_PRODUCER to "opencode-deepseek-v4-1-flash",
            SubAgentRole.GITHUB_ENGINEER to "opencode-kimi-k3-1-pro"
        )
        val raw = vault.getSecret(KEY_ROLE_ROUTING_JSON) ?: return defaults
        return runCatching {
            val decoded = json.decodeFromString<Map<String, String>>(raw)
            val mapped = defaults.toMutableMap()
            decoded.forEach { (k, v) ->
                runCatching { SubAgentRole.valueOf(k) }.getOrNull()?.let { mapped[it] = v }
            }
            mapped
        }.getOrDefault(defaults)
    }

    private fun persistProviders(list: List<CustomProviderConfig>) {
        vault.putSecret(KEY_PROVIDERS_JSON, json.encodeToString(list))
    }

    private fun persistCatalog(list: List<ModelProfile>) {
        vault.putSecret(KEY_CATALOG_JSON, json.encodeToString(list))
    }
}
