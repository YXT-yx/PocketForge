package com.pocketforge.capabilities.docresearch

import android.webkit.CookieManager
import com.pocketforge.core.common.SecureVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URI
import java.util.UUID

data class AgentBrowserTab(
    val id: String = "tab_${UUID.randomUUID().toString().take(6)}",
    val title: String,
    val url: String,
    val isLoading: Boolean = false,
    val needHumanLogin: Boolean = false,
    val cleanMarkdownSnippet: String = ""
)

/**
 * Commercial Built-in Multi-Tab AI Collaborative Browser & Cookie Vault Manager.
 * Visualizes AI multi-tab research, detects login walls (GitHub private repos / intranet / docs),
 * allows seamless human WebView login handoff, and manages encrypted per-domain Cookie persistence.
 */
class AgentLiveBrowserManager(
    private val webEngine: WebIntelligenceEngine,
    private val vault: SecureVault
) {
    companion object {
        private const val KEY_AUTHORIZED_DOMAINS = "browser_authorized_cookie_domains"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _tabsFlow = MutableStateFlow(
        listOf(
            AgentBrowserTab(
                id = "tab_1",
                title = "Android 16 16KB 对齐规范",
                url = "https://developer.android.com/guide/practices/page-sizes",
                cleanMarkdownSnippet = "Android 15/16 requires uncompressed shared libraries and STORED DEX mappings to align on 16KB boundaries."
            ),
            AgentBrowserTab(
                id = "tab_2",
                title = "🔐 私有组织仓库 PR 审查",
                url = "https://github.com/login",
                needHumanLogin = true,
                cleanMarkdownSnippet = "检测到站点登录墙：支持在内置浏览器亲自完成一次登录 (Passkey / 2FA)，加密 Cookie 自动供 AI 后续复用。"
            ),
            AgentBrowserTab(
                id = "tab_3",
                title = "Temporal Knowledge Graph",
                url = "https://arxiv.org",
                cleanMarkdownSnippet = "Retiring conflicting edges via invalid_at timestamps prevents hallucinated stale facts across multi-day agent loops."
            )
        )
    )
    val tabsFlow: StateFlow<List<AgentBrowserTab>> = _tabsFlow.asStateFlow()

    private val _activeTabIndex = MutableStateFlow(0)
    val activeTabIndex: StateFlow<Int> = _activeTabIndex.asStateFlow()

    private val _savedCookieDomains = MutableStateFlow(loadSavedDomains())
    val savedCookieDomains: StateFlow<List<String>> = _savedCookieDomains.asStateFlow()

    fun selectTab(index: Int) {
        _activeTabIndex.value = index.coerceIn(0, (_tabsFlow.value.size - 1).coerceAtLeast(0))
    }

    fun openAndExtractTab(url: String, customTitle: String = "") {
        val normalized = if (url.startsWith("http")) url else "https://$url"
        val newTab = AgentBrowserTab(
            title = customTitle.ifBlank { extractDomain(normalized) },
            url = normalized,
            isLoading = true,
            cleanMarkdownSnippet = "正在渲染 DOM 并净化提取结构化正文..."
        )
        _tabsFlow.update { (listOf(newTab) + it).take(8) }
        _activeTabIndex.value = 0

        scope.launch {
            val extracted = runCatching { webEngine.extractCleanMarkdown(normalized, renderJsWithWebView = true) }
                .getOrElse { "加载提示: ${it.message}" }
            val hitLoginWall = extracted.contains("Sign in", ignoreCase = true) && normalized.contains("login")
            _tabsFlow.update { list ->
                list.map {
                    if (it.id == newTab.id) {
                        it.copy(
                            isLoading = false,
                            needHumanLogin = hitLoginWall,
                            cleanMarkdownSnippet = extracted.take(900)
                        )
                    } else it
                }
            }
        }
    }

    fun markHumanLoginCompleted(tabId: String, currentUrl: String) {
        val domain = extractDomain(currentUrl)
        runCatching { CookieManager.getInstance().flush() }
        if (domain.isNotBlank() && domain !in _savedCookieDomains.value) {
            val updated = listOf(domain) + _savedCookieDomains.value
            _savedCookieDomains.value = updated
            vault.putSecret(KEY_AUTHORIZED_DOMAINS, updated.joinToString(","))
        }
        _tabsFlow.update { list ->
            list.map {
                if (it.id == tabId) {
                    it.copy(
                        needHumanLogin = false,
                        title = it.title.removePrefix("🔐 "),
                        cleanMarkdownSnippet = "✓ 已持久化 $domain 登录态 Cookie，AI 现可免密读取受限文档与私有仓库内容。"
                    )
                } else it
            }
        }
    }

    fun clearCookiesForDomain(domain: String) {
        runCatching {
            val cm = CookieManager.getInstance()
            val existing = cm.getCookie("https://$domain").orEmpty()
            existing.split(";").forEach { pair ->
                val name = pair.substringBefore("=").trim()
                if (name.isNotEmpty()) {
                    cm.setCookie("https://$domain", "$name=; Max-Age=0")
                }
            }
            cm.flush()
        }
        val updated = _savedCookieDomains.value.filterNot { it == domain }
        _savedCookieDomains.value = updated
        vault.putSecret(KEY_AUTHORIZED_DOMAINS, updated.joinToString(","))
    }

    private fun extractDomain(url: String): String =
        runCatching { URI(url).host?.removePrefix("www.").orEmpty() }.getOrDefault(url.take(24))

    private fun loadSavedDomains(): List<String> {
        val raw = vault.getSecret(KEY_AUTHORIZED_DOMAINS)
        if (!raw.isNullOrBlank()) {
            return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        }
        return listOf("developer.android.com", "github.com")
    }
}
