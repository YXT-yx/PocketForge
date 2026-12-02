package com.pocketforge.core.runtime

import com.pocketforge.core.memory.ProceduralSkill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

@Serializable
data class McpStoreItem(
    val id: String,
    val name: String,
    val category: String = "官方注册表",
    val summary: String = "",
    val endpointUrl: String,
    val requiresToken: Boolean = false,
    val tokenHint: String = "",
    val sourceTag: String = "在线注册表",
    val webUrl: String = ""
)

@Serializable
data class SkillStoreItem(
    val id: String,
    val name: String,
    val category: String = "GitHub 开源技能",
    val description: String = "",
    val triggers: List<String> = emptyList(),
    val markdownBody: String = "",
    val downloadUrl: String = "",
    val sourceTag: String = "GitHub 在线",
    val webUrl: String = ""
)

@Serializable
data class PluginMcpRef(
    val name: String,
    val endpointUrl: String,
    val requiresToken: Boolean = false
)

@Serializable
data class PluginBundleItem(
    val id: String,
    val name: String,
    val category: String = "云端插件包",
    val description: String = "",
    val mcpEndpoints: List<PluginMcpRef> = emptyList(),
    val skillUrls: List<String> = emptyList(),
    val badge: String = "在线拉取",
    val sourceTag: String = "云端源"
)

@Serializable
data class RemoteMarketplaceFeed(
    val name: String = "Remote Marketplace",
    val version: String = "1.0.0",
    val mcps: List<McpStoreItem> = emptyList(),
    val skills: List<SkillStoreItem> = emptyList(),
    val plugins: List<PluginBundleItem> = emptyList()
)

data class McpRegistryPage(
    val items: List<McpStoreItem>,
    val nextCursor: String? = null
)

@Serializable
data class ExtensionStoreCache(
    val updatedAtMs: Long = 0L,
    val mcps: List<McpStoreItem> = emptyList(),
    val skills: List<SkillStoreItem> = emptyList(),
    val plugins: List<PluginBundleItem> = emptyList()
)

/**
 * Fully online dynamic Extension Store engine:
 * 1. Official public MCP Registry API (`registry.modelcontextprotocol.io/v0.1/servers`) with pagination
 * 2. Live GitHub public `SKILL.md` repositories (`anthropics/skills` + user-defined GitHub repos)
 * 3. Subscribable remote `marketplace.json` catalog feeds (hot-updatable without rebuilding APK)
 * 4. Disk cache for instant cold-open and graceful offline fallback
 */
object ExtensionStoreCatalog {

    const val OFFICIAL_MCP_REGISTRY_API = "https://registry.modelcontextprotocol.io/v0.1/servers"
    const val DEFAULT_GITHUB_SKILL_REPO = "anthropics/skills"
    const val DEFAULT_GITHUB_SKILL_SUBPATH = "skills"
    const val DEFAULT_MARKETPLACE_FEED_URL =
        "https://raw.githubusercontent.com/YXT-yx/PocketForge/main/marketplace.json"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /**
     * Fetches remote Streamable-HTTP / SSE MCP servers live from the official
     * public MCP Registry API with optional search query and cursor pagination.
     */
    suspend fun fetchOnlineMcpServers(
        query: String = "",
        cursor: String? = null,
        limit: Int = 40,
        client: OkHttpClient = httpClient
    ): McpRegistryPage = withContext(Dispatchers.IO) {
        val params = mutableListOf("limit=$limit")
        val q = query.trim()
        if (q.isNotEmpty()) {
            params += "search=${URLEncoder.encode(q, "UTF-8")}"
        }
        if (!cursor.isNullOrBlank()) {
            params += "cursor=${URLEncoder.encode(cursor, "UTF-8")}"
        }
        val url = "$OFFICIAL_MCP_REGISTRY_API?${params.joinToString("&")}"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "PocketForge-Android/1.0.12")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("MCP Registry HTTP ${resp.code}")
            }
            val body = resp.body?.string().orEmpty()
            parseOfficialRegistryPage(body)
        }
    }

    internal fun parseOfficialRegistryPage(rawJson: String): McpRegistryPage {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return McpRegistryPage(emptyList(), null)
        val serversArr = root["servers"] as? JsonArray ?: return McpRegistryPage(emptyList(), null)
        val nextCursor = (root["metadata"] as? JsonObject)
            ?.get("nextCursor")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

        val out = mutableListOf<McpStoreItem>()
        val seenUrls = mutableSetOf<String>()

        for (entry in serversArr) {
            val wrapper = entry as? JsonObject ?: continue
            val serverObj = (wrapper["server"] as? JsonObject) ?: wrapper
            val remotes = serverObj["remotes"] as? JsonArray ?: continue
            val remoteUrl = remotes.firstNotNullOfOrNull { rem ->
                val remObj = rem as? JsonObject ?: return@firstNotNullOfOrNull null
                val type = remObj["type"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                val url = remObj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val isRemoteHttp = (type.contains("http") || type.contains("sse") || type.isEmpty()) &&
                    (url.startsWith("https://") || url.startsWith("http://")) &&
                    !url.contains("{")
                if (isRemoteHttp) url else null
            } ?: continue

            if (!seenUrls.add(remoteUrl.lowercase())) continue

            val rawName = serverObj["title"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.ifEmpty { null }
                ?: serverObj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (rawName.isEmpty()) continue
            val desc = serverObj["description"]?.jsonPrimitive?.contentOrNull?.trim()
                .orEmpty()
                .ifEmpty { "来自 MCP 官方开放注册表的远程 Streamable HTTP 服务" }
            val websiteUrl = serverObj["websiteUrl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifEmpty {
                    (serverObj["repository"] as? JsonObject)
                        ?.get("url")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                }
                .ifEmpty {
                    runCatching {
                        val u = java.net.URI(remoteUrl)
                        if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}" else remoteUrl
                    }.getOrDefault(remoteUrl)
                }

            out += McpStoreItem(
                id = "reg_${rawName.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(28)}",
                name = rawName.substringAfterLast('/'),
                category = "官方注册表",
                summary = desc.take(180),
                endpointUrl = remoteUrl,
                requiresToken = false,
                tokenHint = "如服务端需要鉴权，可在挂载弹窗填写 Bearer Token；公开服务留空即可",
                sourceTag = "MCP Registry",
                webUrl = websiteUrl
            )
        }
        return McpRegistryPage(items = out, nextCursor = nextCursor)
    }

    /**
     * Fetches live `SKILL.md` directories from a public GitHub repository
     * (default: `anthropics/skills` under `skills/`).
     */
    suspend fun fetchOnlineGitHubSkills(
        repoSlug: String = DEFAULT_GITHUB_SKILL_REPO,
        subPath: String = DEFAULT_GITHUB_SKILL_SUBPATH,
        branch: String = "main",
        githubToken: String? = null,
        client: OkHttpClient = httpClient
    ): List<SkillStoreItem> = withContext(Dispatchers.IO) {
        val cleanRepo = repoSlug.trim().removePrefix("https://github.com/").trim('/')
        val cleanPath = subPath.trim('/')
        val apiUrl = if (cleanPath.isEmpty()) {
            "https://api.github.com/repos/$cleanRepo/contents"
        } else {
            "https://api.github.com/repos/$cleanRepo/contents/$cleanPath"
        }
        val reqBuilder = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "PocketForge-Android/1.0.12")
        if (!githubToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer ${githubToken.trim()}")
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("GitHub 技能仓拉取失败 ($cleanRepo): HTTP ${resp.code}")
            }
            val body = resp.body?.string().orEmpty()
            parseGitHubSkillsDirectoryJson(body, cleanRepo, cleanPath, branch)
        }
    }

    internal fun parseGitHubSkillsDirectoryJson(
        rawJson: String,
        repoSlug: String,
        subPath: String,
        branch: String = "main"
    ): List<SkillStoreItem> {
        val arr = runCatching { json.parseToJsonElement(rawJson).jsonArray }.getOrNull() ?: return emptyList()
        val prefix = if (subPath.isBlank()) "" else "${subPath.trim('/')}/"
        val repoLabel = repoSlug.substringAfterLast('/')
        return arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val dirName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (type != "dir" || dirName.isEmpty() || dirName.startsWith(".")) return@mapNotNull null
            val rawUrl = "https://raw.githubusercontent.com/$repoSlug/$branch/$prefix$dirName/SKILL.md"
            val htmlUrl = "https://github.com/$repoSlug/blob/$branch/$prefix$dirName/SKILL.md"
            val displayName = dirName.split('-', '_')
                .filter { it.isNotBlank() }
                .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
            SkillStoreItem(
                id = "gh_${repoLabel.lowercase()}_${dirName.lowercase().replace(Regex("[^a-z0-9]+"), "_")}".take(48),
                name = displayName,
                category = "GitHub · $repoSlug",
                description = "在线拉取自 $repoSlug/$prefix$dirName/SKILL.md，点击查看详情或直接在线下载安装。",
                triggers = listOf(dirName, displayName),
                markdownBody = "",
                downloadUrl = rawUrl,
                sourceTag = "GitHub 实时",
                webUrl = htmlUrl
            )
        }
    }

    /**
     * Fetches a subscribable remote `marketplace.json` feed (MCPs + Skills + Plugin Bundles).
     */
    suspend fun fetchRemoteMarketplaceFeed(
        feedUrl: String,
        githubToken: String? = null,
        client: OkHttpClient = httpClient
    ): RemoteMarketplaceFeed = withContext(Dispatchers.IO) {
        val normalized = normalizeRawUrl(feedUrl)
        val reqBuilder = Request.Builder()
            .url(normalized)
            .header("Accept", "application/json")
            .header("User-Agent", "PocketForge-Android/1.0.12")
        if (!githubToken.isNullOrBlank() && normalized.contains("githubusercontent.com")) {
            reqBuilder.header("Authorization", "Bearer ${githubToken.trim()}")
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("拉取商店源失败 ($normalized): HTTP ${resp.code}")
            }
            val body = resp.body?.string().orEmpty()
            parseRemoteMarketplaceFeedJson(body)
        }
    }

    internal fun parseRemoteMarketplaceFeedJson(rawJson: String): RemoteMarketplaceFeed {
        return json.decodeFromString<RemoteMarketplaceFeed>(rawJson)
    }

    /**
     * Fetches a remote SKILL.md from an HTTPS URL (auto-converts github.com/blob to raw) and parses it.
     */
    suspend fun fetchSkillFromUrl(
        url: String,
        githubToken: String? = null,
        client: OkHttpClient = httpClient
    ): ProceduralSkill = withContext(Dispatchers.IO) {
        val cleanUrl = normalizeRawUrl(url)
        val reqBuilder = Request.Builder()
            .url(cleanUrl)
            .header("User-Agent", "PocketForge-Android/1.0.12")
        if (!githubToken.isNullOrBlank() && cleanUrl.contains("githubusercontent.com")) {
            reqBuilder.header("Authorization", "Bearer ${githubToken.trim()}")
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("拉取 SKILL.md 失败: HTTP ${resp.code}")
            val text = resp.body?.string().orEmpty()
            if (text.isBlank()) throw IllegalStateException("目标链接内容为空")
            val fallbackName = cleanUrl.substringBefore('?')
                .removeSuffix("/SKILL.md")
                .substringAfterLast('/')
                .removeSuffix(".md")
                .ifBlank { "imported_skill" }
            parseImportedSkillMarkdown(text, fallbackName)
        }
    }

    fun normalizeRawUrl(url: String): String {
        val raw = url.trim()
        return if (raw.startsWith("https://github.com/") && raw.contains("/blob/")) {
            raw.replace("https://github.com/", "https://raw.githubusercontent.com/")
                .replace("/blob/", "/")
        } else {
            raw
        }
    }

    fun parseImportedSkillMarkdown(rawMarkdown: String, fallbackName: String = "custom_skill"): ProceduralSkill {
        var id = ""
        var name = ""
        var desc = ""
        var triggers = listOf<String>()
        var body = rawMarkdown.trim()

        if (body.startsWith("---")) {
            val endIdx = body.indexOf("\n---", startIndex = 3)
            if (endIdx > 3) {
                val fm = body.substring(3, endIdx)
                body = body.substring(endIdx + 4).trim()
                fm.lineSequence().forEach { line ->
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        val k = line.substring(0, idx).trim().lowercase()
                        val v = line.substring(idx + 1).trim().trim('"', '\'')
                        when (k) {
                            "id" -> id = v
                            "name" -> name = v
                            "description" -> desc = v
                            "triggers" -> triggers = v.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
                        }
                    }
                }
            }
        }

        val resolvedName = name.ifBlank {
            body.lineSequence().firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim()
                ?: fallbackName
        }
        val resolvedId = id.ifBlank {
            "skill_" + resolvedName.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(28)
                .ifEmpty { System.currentTimeMillis().toString().takeLast(6) }
        }
        val resolvedDesc = desc.ifBlank {
            body.lineSequence().firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.take(120)
                ?: "在线拉取的 SKILL.md 技能"
        }
        val resolvedTriggers = triggers.ifEmpty {
            listOf(resolvedName.take(18))
        }
        return ProceduralSkill(
            id = resolvedId,
            name = resolvedName,
            description = resolvedDesc,
            triggers = resolvedTriggers,
            markdownBody = body.ifBlank { rawMarkdown.trim() }
        )
    }

    fun saveCache(cacheFile: File, cache: ExtensionStoreCache) {
        runCatching {
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeText(json.encodeToString(cache), Charsets.UTF_8)
        }
    }

    fun loadCache(cacheFile: File): ExtensionStoreCache? {
        if (!cacheFile.exists()) return null
        return runCatching {
            json.decodeFromString<ExtensionStoreCache>(cacheFile.readText(Charsets.UTF_8))
        }.getOrNull()
    }
}
