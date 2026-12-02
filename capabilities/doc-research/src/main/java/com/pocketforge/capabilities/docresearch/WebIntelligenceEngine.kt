package com.pocketforge.capabilities.docresearch

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import com.pocketforge.core.common.SecureVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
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
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class WebSearchHit(
    val title: String,
    val url: String,
    val snippet: String,
    val engine: String
)

/**
 * Dual-Engine Web Intelligence & Offscreen Chromium WebView Extractor.
 * - Aggregates Tavily AI Search, Brave Search, and zero-key DuckDuckGo HTML fallback.
 * - Extracts clean Markdown from both static pages (Jsoup) and JS-heavy SPAs (Offscreen Android WebView).
 */
class WebIntelligenceEngine(
    private val appContext: Context?,
    private val vault: SecureVault,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun searchWeb(query: String, maxResults: Int = 8): List<WebSearchHit> = withContext(Dispatchers.IO) {
        val tavilyKey = vault.getSecret(SecureVault.KEY_TAVILY_SEARCH)?.trim()
        if (!tavilyKey.isNullOrEmpty()) {
            val hits = runCatching { searchViaTavily(query, tavilyKey, maxResults) }.getOrDefault(emptyList())
            if (hits.isNotEmpty()) return@withContext hits
        }

        val braveKey = vault.getSecret(SecureVault.KEY_BRAVE_SEARCH)?.trim()
        if (!braveKey.isNullOrEmpty()) {
            val hits = runCatching { searchViaBrave(query, braveKey, maxResults) }.getOrDefault(emptyList())
            if (hits.isNotEmpty()) return@withContext hits
        }

        // Zero-key automatic fallback chain: DuckDuckGo HTML -> Bing HTML
        val ddgHits = runCatching { searchViaDuckDuckGoHtml(query, maxResults) }.getOrDefault(emptyList())
        if (ddgHits.isNotEmpty()) return@withContext ddgHits

        runCatching { searchViaBingHtml(query, maxResults) }.getOrDefault(emptyList())
    }

    suspend fun extractCleanMarkdown(url: String, renderJsWithWebView: Boolean = false): String {
        val initialHtml = if (renderJsWithWebView && appContext != null) {
            renderDynamicHtmlViaWebView(appContext, url) ?: fetchStaticHtml(url)
        } else {
            fetchStaticHtml(url)
        }
        val firstMd = parseHtmlToCleanMarkdown(initialHtml, url)
        // Auto-upgrade SPA / JS-rendered pages when static fetch yields an empty shell (< 180 chars body)
        val ctx = appContext
        if (!renderJsWithWebView && ctx != null && firstMd.length < 180) {
            val dynamicHtml = runCatching { renderDynamicHtmlViaWebView(ctx, url) }.getOrNull()
            if (!dynamicHtml.isNullOrBlank()) {
                val dynamicMd = parseHtmlToCleanMarkdown(dynamicHtml, url)
                if (dynamicMd.length > firstMd.length) return dynamicMd
            }
        }
        return firstMd
    }

    private suspend fun parseHtmlToCleanMarkdown(html: String, url: String): String = withContext(Dispatchers.Default) {
        val doc: Document = Jsoup.parse(html, url)
        doc.select("script, style, noscript, iframe, nav, footer, aside, .ads, .advertisement, .cookie-banner").remove()
        val title = doc.title().ifBlank { url }
        val mainRoot: Element = doc.selectFirst("article, main, [role=main], .markdown-body, .post-content, .article-content")
            ?: doc.body()
            ?: doc

        buildString {
            appendLine("# $title")
            appendLine("> Source: $url")
            appendLine()
            convertDomToMarkdown(mainRoot, this)
        }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun searchViaBingHtml(query: String, maxResults: Int): List<WebSearchHit> {
        val url = "https://www.bing.com/search?q=${URLEncoder.encode(query, "UTF-8")}&count=$maxResults"
        val req = Request.Builder()
            .url(url)
            .addHeader(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            )
            .addHeader("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val doc = Jsoup.parse(resp.body?.string().orEmpty(), url)
            return doc.select("li.b_algo").take(maxResults).mapNotNull { item ->
                val a = item.selectFirst("h2 a") ?: return@mapNotNull null
                val href = a.absUrl("href").ifBlank { a.attr("href") }
                if (!href.startsWith("http")) return@mapNotNull null
                val snippet = item.selectFirst(".b_caption p, p")?.text().orEmpty()
                WebSearchHit(
                    title = a.text().trim(),
                    url = href,
                    snippet = snippet.trim(),
                    engine = "Bing"
                )
            }
        }
    }

    private fun fetchStaticHtml(url: String): String {
        val req = Request.Builder()
            .url(url)
            .addHeader(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 15; PocketForge) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            )
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} fetching $url")
            return resp.body?.string().orEmpty()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun renderDynamicHtmlViaWebView(context: Context, url: String): String? =
        withTimeoutOrNull(14_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val webView = WebView(context.applicationContext)
                    webView.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        loadsImagesAutomatically = false
                    }
                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, loadedUrl: String?) {
                            view.postDelayed({
                                if (!cont.isActive) return@postDelayed
                                view.evaluateJavascript("document.documentElement.outerHTML") { rawJsonStr ->
                                    val decoded = runCatching {
                                        json.decodeFromString<String>(rawJsonStr)
                                    }.getOrNull()
                                    view.destroy()
                                    if (cont.isActive) cont.resume(decoded)
                                }
                            }, 900L)
                        }
                    }
                    // Cancellation (e.g. withTimeoutOrNull) can run on a background
                    // dispatcher. Every WebView method, including destroy(), must run
                    // on the main thread — otherwise Android throws and kills the app.
                    cont.invokeOnCancellation {
                        Handler(Looper.getMainLooper()).post {
                            runCatching {
                                webView.stopLoading()
                                webView.destroy()
                            }
                        }
                    }
                    webView.loadUrl(url)
                }
            }
        }

    private fun convertDomToMarkdown(element: Element, out: StringBuilder) {
        for (child in element.children()) {
            when (child.tagName().lowercase()) {
                "h1" -> out.appendLine("\n# ${child.text().trim()}\n")
                "h2" -> out.appendLine("\n## ${child.text().trim()}\n")
                "h3" -> out.appendLine("\n### ${child.text().trim()}\n")
                "h4", "h5", "h6" -> out.appendLine("\n#### ${child.text().trim()}\n")
                "p" -> {
                    val t = child.text().trim()
                    if (t.isNotEmpty()) out.appendLine("$t\n")
                }
                "pre", "code" -> {
                    val code = child.wholeText().trim()
                    if (code.isNotEmpty()) out.appendLine("\n```\n$code\n```\n")
                }
                "ul", "ol" -> {
                    child.select("> li").forEachIndexed { idx, li ->
                        val bullet = if (child.tagName().equals("ol", true)) "${idx + 1}." else "-"
                        out.appendLine("$bullet ${li.text().trim()}")
                    }
                    out.appendLine()
                }
                "table" -> {
                    val rows = child.select("tr")
                    rows.forEachIndexed { rIdx, tr ->
                        val cells = tr.select("th, td").map { it.text().trim().replace("|", "\\|") }
                        if (cells.isNotEmpty()) {
                            out.appendLine("| ${cells.joinToString(" | ")} |")
                            if (rIdx == 0) {
                                out.appendLine("| ${cells.joinToString(" | ") { "---" }} |")
                            }
                        }
                    }
                    out.appendLine()
                }
                else -> convertDomToMarkdown(child, out)
            }
        }
    }

    private fun searchViaTavily(query: String, apiKey: String, maxResults: Int): List<WebSearchHit> {
        val payload = buildJsonObject {
            put("api_key", apiKey)
            put("query", query)
            put("max_results", maxResults)
        }
        val req = Request.Builder()
            .url("https://api.tavily.com/search")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["results"]?.jsonArray.orEmpty()
            return arr.map { el ->
                val o = el.jsonObject
                WebSearchHit(
                    title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    url = o["url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    snippet = o["content"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    engine = "Tavily"
                )
            }
        }
    }

    private fun searchViaBrave(query: String, apiKey: String, maxResults: Int): List<WebSearchHit> {
        val url = "https://api.search.brave.com/res/v1/web/search?q=${URLEncoder.encode(query, "UTF-8")}&count=$maxResults"
        val req = Request.Builder()
            .url(url)
            .addHeader("X-Subscription-Token", apiKey)
            .addHeader("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val arr = json.parseToJsonElement(resp.body?.string().orEmpty())
                .jsonObject["web"]?.jsonObject?.get("results")?.jsonArray.orEmpty()
            return arr.map { el ->
                val o = el.jsonObject
                WebSearchHit(
                    title = o["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    url = o["url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    snippet = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    engine = "Brave"
                )
            }
        }
    }

    private fun searchViaDuckDuckGoHtml(query: String, maxResults: Int): List<WebSearchHit> {
        val url = "https://html.duckduckgo.com/html/?q=${URLEncoder.encode(query, "UTF-8")}"
        val req = Request.Builder()
            .url(url)
            .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val html = resp.body?.string().orEmpty()
            val doc = Jsoup.parse(html)
            return doc.select(".result").take(maxResults).mapNotNull { item ->
                val linkEl = item.selectFirst(".result__a") ?: return@mapNotNull null
                var href = linkEl.attr("href")
                if (href.contains("uddg=")) {
                    href = URLDecoder.decode(href.substringAfter("uddg=").substringBefore("&"), "UTF-8")
                }
                val snippet = item.selectFirst(".result__snippet")?.text().orEmpty()
                WebSearchHit(
                    title = linkEl.text().trim(),
                    url = href,
                    snippet = snippet,
                    engine = "DuckDuckGo"
                )
            }
        }
    }
}
