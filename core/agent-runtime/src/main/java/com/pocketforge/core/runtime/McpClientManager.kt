package com.pocketforge.core.runtime

import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.common.SubAgentRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class McpServerConfig(
    val id: String = "mcp_${UUID.randomUUID().toString().take(8)}",
    val name: String,
    val endpointUrl: String,
    val bearerToken: String = "",
    val enabled: Boolean = true
)

data class McpServerStatus(
    val config: McpServerConfig,
    val connected: Boolean = false,
    val toolCount: Int = 0,
    val toolNames: List<String> = emptyList(),
    val lastError: String? = null
)

/**
 * Open Model Context Protocol (MCP) Streamable HTTP / JSON-RPC 2.0 client.
 *
 * Connects to external MCP servers (Notion, Feishu, NAS, GitHub, custom APIs),
 * discovers remote tools via `initialize` + `tools/list`, and dynamically mounts
 * them into PocketForge's [ToolRegistry] as first-class [AgentTool]s.
 */
class McpClientManager(
    private val vault: SecureVault? = null,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        const val MCP_TOOL_PREFIX = "mcp_"
        private const val PROTOCOL_VERSION = "2024-11-05"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val rpcIdCounter = AtomicInteger(1)
    private val sessionIds = mutableMapOf<String, String>()
    private val discoveredToolsByServer = linkedMapOf<String, List<AgentTool>>()

    private val _serversFlow = MutableStateFlow<List<McpServerConfig>>(loadSavedConfigs())
    val serversFlow: StateFlow<List<McpServerConfig>> = _serversFlow.asStateFlow()

    private val _statusesFlow = MutableStateFlow<List<McpServerStatus>>(
        _serversFlow.value.map { McpServerStatus(config = it) }
    )
    val statusesFlow: StateFlow<List<McpServerStatus>> = _statusesFlow.asStateFlow()

    private fun loadSavedConfigs(): List<McpServerConfig> {
        val raw = vault?.getSecret(SecureVault.KEY_MCP_SERVERS_JSON).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<McpServerConfig>>(raw) }.getOrDefault(emptyList())
    }

    private fun persistConfigs(list: List<McpServerConfig>) {
        _serversFlow.value = list
        vault?.putSecret(SecureVault.KEY_MCP_SERVERS_JSON, json.encodeToString(list))
    }

    fun upsertServer(
        name: String,
        endpointUrl: String,
        bearerToken: String = "",
        enabled: Boolean = true,
        existingId: String? = null
    ): McpServerConfig {
        val cleanName = name.trim().ifEmpty { "MCP Server" }
        val cleanUrl = endpointUrl.trim()
        val current = _serversFlow.value.toMutableList()
        val cfg = McpServerConfig(
            id = existingId ?: "mcp_${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            endpointUrl = cleanUrl,
            bearerToken = bearerToken.trim(),
            enabled = enabled
        )
        val idx = current.indexOfFirst { it.id == cfg.id }
        if (idx >= 0) current[idx] = cfg else current.add(cfg)
        persistConfigs(current)
        _statusesFlow.value = current.map { server ->
            _statusesFlow.value.firstOrNull { it.config.id == server.id }?.copy(config = server)
                ?: McpServerStatus(config = server)
        }
        return cfg
    }

    fun removeServer(serverId: String) {
        val updated = _serversFlow.value.filterNot { it.id == serverId }
        discoveredToolsByServer.remove(serverId)
        sessionIds.remove(serverId)
        persistConfigs(updated)
        _statusesFlow.value = _statusesFlow.value.filterNot { it.config.id == serverId }
    }

    fun setServerEnabled(serverId: String, enabled: Boolean) {
        val updated = _serversFlow.value.map {
            if (it.id == serverId) it.copy(enabled = enabled) else it
        }
        if (!enabled) {
            discoveredToolsByServer.remove(serverId)
        }
        persistConfigs(updated)
        _statusesFlow.value = _statusesFlow.value.map { st ->
            if (st.config.id == serverId) {
                st.copy(
                    config = st.config.copy(enabled = enabled),
                    connected = if (enabled) st.connected else false,
                    toolCount = if (enabled) st.toolCount else 0,
                    toolNames = if (enabled) st.toolNames else emptyList()
                )
            } else st
        }
    }

    /**
     * Connects to all enabled MCP servers, refreshes their remote tool lists,
     * and synchronizes them into [registry] (plus optional [onToolsUpdated] hook).
     */
    suspend fun syncAllServers(
        registry: ToolRegistry,
        onToolsUpdated: ((List<AgentTool>) -> Unit)? = null
    ): List<McpServerStatus> = withContext(Dispatchers.IO) {
        val configs = _serversFlow.value
        val results = mutableListOf<McpServerStatus>()

        for (cfg in configs) {
            if (!cfg.enabled) {
                discoveredToolsByServer.remove(cfg.id)
                results += McpServerStatus(config = cfg, connected = false, toolCount = 0)
                continue
            }
            val status = connectAndDiscover(cfg)
            results += status
        }

        val activeTools = discoveredToolsByServer.values.flatten()
        registry.removeByPrefix(MCP_TOOL_PREFIX)
        registry.registerAll(activeTools)
        onToolsUpdated?.invoke(activeTools)
        _statusesFlow.value = results
        results
    }

    suspend fun connectAndDiscover(config: McpServerConfig): McpServerStatus = withContext(Dispatchers.IO) {
        if (config.endpointUrl.isBlank()) {
            return@withContext McpServerStatus(config = config, connected = false, lastError = "Endpoint URL 不能为空")
        }
        try {
            val initParams = buildJsonObject {
                put("protocolVersion", PROTOCOL_VERSION)
                put("capabilities", buildJsonObject {})
                put("clientInfo", buildJsonObject {
                    put("name", "PocketForge")
                    put("version", "1.0.12")
                })
            }
            sendJsonRpc(config, "initialize", initParams)

            // Best-effort initialized notification per MCP spec
            runCatching {
                sendNotification(config, "notifications/initialized")
            }

            val listResult = sendJsonRpc(config, "tools/list", buildJsonObject {})
            val toolsArr = listResult["tools"]?.jsonArray ?: JsonArray(emptyList())
            val slug = sanitizeSlug(config.name)
            val wrappedTools = toolsArr.mapNotNull { elem ->
                val obj = elem.jsonObject
                val remoteName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (remoteName.isEmpty()) return@mapNotNull null
                val remoteDesc = obj["description"]?.jsonPrimitive?.contentOrNull?.trim()
                    .orEmpty()
                    .ifEmpty { "MCP 外部工具: $remoteName" }
                val inputSchema = obj["inputSchema"] as? JsonObject ?: buildToolSchema {}
                wrapRemoteTool(
                    config = config,
                    localToolName = buildLocalToolName(slug, remoteName),
                    remoteToolName = remoteName,
                    remoteDescription = "[MCP:${config.name}] $remoteDesc",
                    schema = normalizeToolSchema(inputSchema)
                )
            }

            discoveredToolsByServer[config.id] = wrappedTools
            McpServerStatus(
                config = config,
                connected = true,
                toolCount = wrappedTools.size,
                toolNames = wrappedTools.map { it.name },
                lastError = null
            )
        } catch (e: Throwable) {
            discoveredToolsByServer.remove(config.id)
            McpServerStatus(
                config = config,
                connected = false,
                toolCount = 0,
                toolNames = emptyList(),
                lastError = e.message?.take(220) ?: e::class.java.simpleName
            )
        }
    }

    private fun wrapRemoteTool(
        config: McpServerConfig,
        localToolName: String,
        remoteToolName: String,
        remoteDescription: String,
        schema: JsonObject
    ): AgentTool = object : AgentTool {
        override val name: String = localToolName
        override val category: String = "MCP · ${config.name}"
        override val description: String = remoteDescription
        override val riskLevel: RiskLevel = RiskLevel.MODERATE
        override val allowedRoles: Set<SubAgentRole> = setOf(
            SubAgentRole.LEAD_ORCHESTRATOR,
            SubAgentRole.DEEP_RESEARCHER,
            SubAgentRole.APK_BUILDER,
            SubAgentRole.GUI_NAVIGATOR
        )
        override val parametersSchema: JsonObject = schema

        override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput =
            callRemoteTool(config, remoteToolName, args)
    }

    internal suspend fun callRemoteTool(
        config: McpServerConfig,
        remoteToolName: String,
        args: JsonObject
    ): ToolOutput = withContext(Dispatchers.IO) {
        try {
            val callParams = buildJsonObject {
                put("name", remoteToolName)
                put("arguments", args)
            }
            val resultObj = sendJsonRpc(config, "tools/call", callParams)
            val isError = resultObj["isError"]?.jsonPrimitive?.booleanOrNull == true
            val text = extractMcpContentText(resultObj)
            ToolOutput(
                success = !isError,
                text = text.ifBlank { if (isError) "MCP 工具调用失败 ($remoteToolName)" else "MCP 工具执行成功（无文本输出）" }
            )
        } catch (e: Throwable) {
            ToolOutput(false, "MCP 调用异常 [${config.name}/$remoteToolName]: ${e.message}")
        }
    }

    private fun sendNotification(config: McpServerConfig, method: String) {
        val bodyObj = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
        }
        val req = buildRequest(config, json.encodeToString(bodyObj))
        httpClient.newCall(req).execute().use { /* ignore 202/204 */ }
    }

    private fun sendJsonRpc(config: McpServerConfig, method: String, params: JsonObject): JsonObject {
        val id = rpcIdCounter.getAndIncrement()
        val bodyObj = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        val req = buildRequest(config, json.encodeToString(bodyObj))
        httpClient.newCall(req).execute().use { resp ->
            val sessionHeader = resp.header("Mcp-Session-Id")?.trim()
            if (!sessionHeader.isNullOrEmpty()) {
                sessionIds[config.id] = sessionHeader
            }
            val rawBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}: ${rawBody.take(200)}")
            }
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val rpcObj = parseRpcPayload(rawBody, contentType)
            val errObj = rpcObj["error"]
            if (errObj != null && errObj !is JsonPrimitive) {
                val errMsg = runCatching { errObj.jsonObject["message"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                throw IllegalStateException("MCP RPC Error: ${errMsg ?: errObj.toString().take(200)}")
            }
            return rpcObj["result"]?.jsonObject ?: buildJsonObject {}
        }
    }

    private fun buildRequest(config: McpServerConfig, payload: String): Request {
        val builder = Request.Builder()
            .url(config.endpointUrl)
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
        if (config.bearerToken.isNotBlank()) {
            builder.header("Authorization", "Bearer ${config.bearerToken}")
        }
        sessionIds[config.id]?.let { sid ->
            builder.header("Mcp-Session-Id", sid)
        }
        return builder.build()
    }

    internal fun parseRpcPayload(rawBody: String, contentType: String): JsonObject {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return buildJsonObject {}

        // Support both plain JSON and Streamable HTTP SSE (`event: message\ndata: {...}`)
        if (contentType.contains("text/event-stream") || trimmed.startsWith("event:") || trimmed.startsWith("data:")) {
            val dataLines = trimmed.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("data:") }
                .map { it.removePrefix("data:").trim() }
                .filter { it.isNotEmpty() && it != "[DONE]" }
                .toList()
            for (candidate in dataLines.asReversed()) {
                val parsed = runCatching { json.parseToJsonElement(candidate).jsonObject }.getOrNull()
                if (parsed != null && ("result" in parsed || "error" in parsed)) {
                    return parsed
                }
            }
            val first = dataLines.firstOrNull() ?: throw IllegalStateException("空 SSE 响应")
            return json.parseToJsonElement(first).jsonObject
        }

        return json.parseToJsonElement(trimmed).jsonObject
    }

    private fun extractMcpContentText(resultObj: JsonObject): String {
        val contentArr = resultObj["content"] as? JsonArray
        if (contentArr != null && contentArr.isNotEmpty()) {
            val parts = contentArr.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull item.toString()
                val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: "text"
                when (type) {
                    "text" -> obj["text"]?.jsonPrimitive?.contentOrNull
                    "resource" -> obj["resource"]?.toString()
                    else -> obj.toString()
                }
            }
            if (parts.isNotEmpty()) return parts.joinToString("\n").take(12_000)
        }
        return resultObj.toString().take(12_000)
    }

    private fun normalizeToolSchema(schema: JsonObject): JsonObject {
        if (schema["type"] != null) return schema
        val map = LinkedHashMap<String, JsonElement>(schema)
        map["type"] = JsonPrimitive("object")
        if ("properties" !in map) {
            map["properties"] = buildJsonObject {}
        }
        return JsonObject(map)
    }

    internal fun sanitizeSlug(raw: String): String {
        val clean = raw.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(18)
        return clean.ifEmpty { "srv" }
    }

    internal fun buildLocalToolName(serverSlug: String, remoteToolName: String): String {
        val cleanTool = remoteToolName.lowercase()
            .replace(Regex("[^a-z0-9_]+"), "_")
            .trim('_')
            .ifEmpty { "tool" }
        return "${MCP_TOOL_PREFIX}${serverSlug}_${cleanTool}".take(64)
    }
}
