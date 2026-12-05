package com.pocketforge.capabilities.docresearch

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.WorkspaceManager
import com.pocketforge.core.runtime.AgentTool
import com.pocketforge.core.runtime.ToolExecutionContext
import com.pocketforge.core.runtime.ToolOutput
import com.pocketforge.core.runtime.buildToolSchema
import com.pocketforge.core.runtime.optInt
import com.pocketforge.core.runtime.optString
import com.pocketforge.core.runtime.reqString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

@Serializable
data class WebAiExpert(
    val id: String,
    val name: String,
    val category: String,
    val url: String,
    val domain: String,
    val capabilities: String,
    val isLoggedIn: Boolean = false,
    val isCustom: Boolean = false,
    val lastUsedAtMs: Long = 0L
)

data class WebExpertDispatchResult(
    val success: Boolean,
    val expertId: String,
    val expertName: String,
    val needHumanAction: Boolean = false,
    val humanActionReason: String = "",
    val responseText: String = "",
    val mediaUrls: List<String> = emptyList(),
    val downloadedFiles: List<String> = emptyList(),
    val savedReportPath: String? = null
)

data class ExpertNetworkHealth(
    val status: String = "UNKNOWN", // UNKNOWN | ONLINE | SLOW | OFFLINE
    val latencyMs: Int = -1,
    val warmed: Boolean = false,
    val checkedAtMs: Long = 0L
)

data class WebExpertTaskSession(
    val taskId: String = "wx_${UUID.randomUUID().toString().take(8)}",
    val expertId: String,
    val expertName: String,
    val expertCategory: String = "",
    val expertUrl: String,
    val prompt: String,
    val stage: String = "CONNECTING", // CONNECTING | VERIFYING | INJECTING | STREAMING | DONE | NEED_HUMAN
    val status: String,
    val livePreviewText: String = "",
    val activeStreamCount: Int = 0,
    val charCount: Int = 0,
    val mediaCount: Int = 0,
    val isRunning: Boolean = true,
    val needHumanAction: Boolean = false,
    val startedAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

object WebAiExpertPresets {
    val defaults: List<WebAiExpert> = listOf(
        WebAiExpert(
            id = "keling",
            name = "可灵 AI (Kling)",
            category = "视频生成",
            url = "https://klingai.com/cn/",
            domain = "klingai.com",
            capabilities = "文生视频、图生视频、电影级镜头运动、高帧率短视频素材生成"
        ),
        WebAiExpert(
            id = "jimeng",
            name = "即梦 AI (Dreamina)",
            category = "视频/图像",
            url = "https://jimeng.jianying.com/ai-tool/home",
            domain = "jimeng.jianying.com",
            capabilities = "中文海报排版、高审美插画/概念图、AI 视频生成、数字人对口型"
        ),
        WebAiExpert(
            id = "suno",
            name = "Suno AI 音乐",
            category = "音乐音频",
            url = "https://suno.com/create",
            domain = "suno.com",
            capabilities = "定制背景音乐 BGM、原创歌曲作曲编曲与人声演唱"
        ),
        WebAiExpert(
            id = "kimi",
            name = "Kimi 长文与深度思考",
            category = "深度研究",
            url = "https://kimi.moonshot.cn/",
            domain = "kimi.moonshot.cn",
            capabilities = "超长文档分析、中文联网深度研究、Kimi PPT 助手"
        ),
        WebAiExpert(
            id = "doubao",
            name = "豆包 AI",
            category = "综合创作",
            url = "https://www.doubao.com/chat/",
            domain = "doubao.com",
            capabilities = "中文创意文案、图像生成、语音播客、快速全网检索"
        ),
        WebAiExpert(
            id = "perplexity",
            name = "Perplexity 深度检索",
            category = "深度研究",
            url = "https://www.perplexity.ai/",
            domain = "perplexity.ai",
            capabilities = "带实时引用来源的英文/全球科技学术深度调研报告"
        ),
        WebAiExpert(
            id = "notebooklm",
            name = "NotebookLM 知识播客",
            category = "深度研究",
            url = "https://notebooklm.google.com/",
            domain = "notebooklm.google.com",
            capabilities = "多文档交叉问答、双人深度播客音频概览、学习指南生成"
        ),
        WebAiExpert(
            id = "gamma",
            name = "Gamma AI PPT",
            category = "PPT/文档",
            url = "https://gamma.app/",
            domain = "gamma.app",
            capabilities = "一键生成高颜值商业演示文稿 PPT 与交互式网页卡片"
        ),
        WebAiExpert(
            id = "deepseek_web",
            name = "DeepSeek 网页版",
            category = "综合推理",
            url = "https://chat.deepseek.com/",
            domain = "chat.deepseek.com",
            capabilities = "深度逻辑推理、数学与算法推导、复杂架构方案审查"
        ),
        WebAiExpert(
            id = "gemini_web",
            name = "Gemini 网页版",
            category = "全能多模态",
            url = "https://gemini.google.com/app",
            domain = "gemini.google.com",
            capabilities = "Google Gemini 深度研究 (Deep Research)、Canvas 写作与代码协作、Imagen 绘图、超长上下文分析"
        )
    )
}

/**
 * Web AI Experts Hub Engine:
 * Manages curated & custom specialist web AI sites with persistent Android WebView Cookie sessions,
 * Human-in-the-Loop login/CAPTCHA handoff (never bypassing auth or bot checks),
 * safe prompt dispatch, and media/text result capture into the PocketForge workspace.
 */
class WebAiExpertEngine(
    private val appContext: Context,
    private val workspace: WorkspaceManager
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val storageFile = File(workspace.rootDir, "web_experts/experts.json")
    private val outputsDir = File(workspace.rootDir, "web_experts/outputs").apply { mkdirs() }

    private val _expertsFlow = MutableStateFlow(loadExperts())
    val expertsFlow: StateFlow<List<WebAiExpert>> = _expertsFlow.asStateFlow()

    private val _activeTaskFlow = MutableStateFlow<WebExpertTaskSession?>(null)
    val activeTaskFlow: StateFlow<WebExpertTaskSession?> = _activeTaskFlow.asStateFlow()

    /**
     * Live Window-Attached WebView exposed directly to the Chat Collaboration Card (Manus/Operator style).
     * Mounting it inside the visible card gives Chromium an active WindowAndroid input router so
     * native MotionEvent/KeyEvent (isTrusted=true) work 100% reliably AND the user sees live progress!
     */
    private val _activeWebViewFlow = MutableStateFlow<WebView?>(null)
    val activeWebViewFlow: StateFlow<WebView?> = _activeWebViewFlow.asStateFlow()

    private val _networkHealthFlow = MutableStateFlow<Map<String, ExpertNetworkHealth>>(emptyMap())
    val networkHealthFlow: StateFlow<Map<String, ExpertNetworkHealth>> = _networkHealthFlow.asStateFlow()

    // Human-in-the-loop takeover pause/resume gate (pauses timeout while user solves CAPTCHA/login in full-screen!)
    @Volatile
    private var humanTakeoverActive: Boolean = false
    @Volatile
    private var humanResumeGate: CompletableDeferred<Boolean>? = null

    fun enterHumanTakeover() {
        humanTakeoverActive = true
        if (humanResumeGate == null || humanResumeGate?.isCompleted == true) {
            humanResumeGate = CompletableDeferred()
        }
        _activeTaskFlow.update { cur ->
            cur?.copy(
                stage = "NEED_HUMAN",
                status = "你正在全屏接管操作（超时计时已暂停），完成后点右上角「完成操作」无缝继续…",
                needHumanAction = true,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun resumeAfterHumanTakeover(aborted: Boolean = false) {
        humanTakeoverActive = false
        humanResumeGate?.complete(!aborted)
        humanResumeGate = null
        if (!aborted) {
            _activeTaskFlow.update { cur ->
                cur?.copy(
                    stage = "STREAMING",
                    status = "已接回控制权，正在检查发送状态并继续接收回复…",
                    needHumanAction = false,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }
    }

    // Persistent LRU Warm WebView Pool (keeps up to 3 logged-in experts hydrated in RAM for 0s dispatch!)
    private val warmPool = LinkedHashMap<String, WebView>(4, 0.75f, true)
    private val maxWarmPoolSize = 3

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /**
     * Startup / on-demand network reachability check for all experts + lazy pre-warming
     * of up to 3 logged-in reachable experts into the persistent Warm WebView Pool.
     */
    suspend fun probeAllNetworksAndWarmPool(warmLoggedIn: Boolean = true) {
        val list = _expertsFlow.value
        val results = coroutineScope {
            list.map { exp ->
                async(Dispatchers.IO) {
                    val t0 = System.currentTimeMillis()
                    val ok = runCatching {
                        val req = Request.Builder()
                            .url(exp.url)
                            .head()
                            .addHeader("User-Agent", DESKTOP_CHROME_UA)
                            .build()
                        probeClient.newCall(req).execute().use { resp ->
                            resp.code in 200..499
                        }
                    }.getOrElse {
                        // Some sites block HEAD; quick GET fallback
                        runCatching {
                            val req = Request.Builder()
                                .url(exp.url)
                                .get()
                                .addHeader("User-Agent", DESKTOP_CHROME_UA)
                                .build()
                            probeClient.newCall(req).execute().use { resp ->
                                resp.code in 200..499
                            }
                        }.getOrDefault(false)
                    }
                    val rtt = (System.currentTimeMillis() - t0).toInt().coerceAtLeast(1)
                    val prev = _networkHealthFlow.value[exp.id]
                    val status = when {
                        !ok -> "OFFLINE"
                        rtt > 1500 -> "SLOW"
                        else -> "ONLINE"
                    }
                    exp.id to ExpertNetworkHealth(
                        status = status,
                        latencyMs = if (ok) rtt else -1,
                        warmed = prev?.warmed == true && warmPool.containsKey(exp.id),
                        checkedAtMs = System.currentTimeMillis()
                    )
                }
            }.awaitAll().toMap()
        }
        _networkHealthFlow.value = results

        if (!warmLoggedIn) return
        // Lazily pre-warm up to 3 logged-in & reachable experts serially (low memory footprint!)
        val toWarm = list
            .filter { it.isLoggedIn && results[it.id]?.status in setOf("ONLINE", "SLOW") }
            .sortedByDescending { it.lastUsedAtMs }
            .take(maxWarmPoolSize)
        for (exp in toWarm) {
            if (_activeWebViewFlow.value != null) break // Don't interfere with an active dispatch
            runCatching { preWarmSingleExpert(exp) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun preWarmSingleExpert(expert: WebAiExpert) {
        if (warmPool.containsKey(expert.id)) return
        val wv = createConfiguredWebView()
        withContext(Dispatchers.Main) {
            wv.measure(
                View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
            )
            wv.layout(0, 0, 1280, 900)
        }
        loadPageSuspend(wv, expert.url, 12_000L)
        delay(2_500L)
        synchronized(warmPool) {
            if (warmPool.size >= maxWarmPoolSize) {
                val eldestKey = warmPool.keys.firstOrNull()
                if (eldestKey != null) {
                    val evicted = warmPool.remove(eldestKey)
                    Handler(Looper.getMainLooper()).post {
                        runCatching {
                            (evicted?.parent as? ViewGroup)?.removeView(evicted)
                            evicted?.stopLoading()
                            evicted?.destroy()
                        }
                    }
                }
            }
            warmPool[expert.id] = wv
        }
        _networkHealthFlow.update { map ->
            val cur = map[expert.id] ?: ExpertNetworkHealth(status = "ONLINE")
            map + (expert.id to cur.copy(warmed = true))
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun createConfiguredWebView(): WebView = withContext(Dispatchers.Main) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        val wv = WebView(appContext.applicationContext)
        cm.setAcceptThirdPartyCookies(wv, true)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = false
            userAgentString = DESKTOP_CHROME_UA
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true
        wv
    }

    fun dismissActiveTask() {
        humanTakeoverActive = false
        humanResumeGate?.complete(false)
        humanResumeGate = null
        _activeTaskFlow.value = null
    }

    private fun loadExperts(): List<WebAiExpert> {
        val loaded = if (storageFile.exists()) {
            runCatching {
                json.decodeFromString<List<WebAiExpert>>(storageFile.readText(Charsets.UTF_8))
            }.getOrNull()
        } else null

        val merged = if (loaded.isNullOrEmpty()) {
            WebAiExpertPresets.defaults
        } else {
            val existingIds = loaded.map { it.id }.toSet()
            loaded + WebAiExpertPresets.defaults.filter { it.id !in existingIds }
        }
        return merged.map { verifyPersistedLoginNotEmpty(it) }
    }

    private fun persist(list: List<WebAiExpert>) {
        _expertsFlow.value = list
        runCatching {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(list), Charsets.UTF_8)
        }
    }

    fun refreshCookieStatusAll() {
        val updated = _expertsFlow.value.map { verifyPersistedLoginNotEmpty(it) }
        _expertsFlow.value = updated
    }

    /**
     * Never auto-mark as logged in just because a site dropped anonymous/tracking cookies!
     * Only keep isLoggedIn=true if the user explicitly confirmed login AND cookies still exist.
     */
    private fun verifyPersistedLoginNotEmpty(expert: WebAiExpert): WebAiExpert {
        if (!expert.isLoggedIn) return expert
        val hasAnyCookie = runCatching {
            val cm = CookieManager.getInstance()
            val c1 = cm.getCookie(expert.url).orEmpty()
            val c2 = cm.getCookie("https://${expert.domain}").orEmpty()
            c1.isNotBlank() || c2.isNotBlank()
        }.getOrDefault(false)
        return if (hasAnyCookie) expert else expert.copy(isLoggedIn = false)
    }

    fun isLoginPageUrl(url: String): Boolean {
        val low = url.lowercase()
        return low.contains("/login") ||
            low.contains("/sign_in") ||
            low.contains("/signin") ||
            low.contains("/auth") ||
            low.contains("passport.") ||
            low.contains("accounts.google.com")
    }

    fun getExpert(idOrName: String): WebAiExpert? {
        val q = idOrName.trim().lowercase()
        return _expertsFlow.value.firstOrNull {
            it.id.lowercase() == q ||
                it.name.lowercase().contains(q) ||
                it.domain.lowercase().contains(q)
        }
    }

    fun markLoginCompleted(
        expertId: String,
        currentUrl: String = "",
        forceAllowIfChatReady: Boolean = false
    ): Boolean {
        if (!forceAllowIfChatReady && currentUrl.isNotBlank() && isLoginPageUrl(currentUrl)) {
            return false
        }
        runCatching { CookieManager.getInstance().flush() }
        val updated = _expertsFlow.value.map { e ->
            if (e.id == expertId) {
                e.copy(
                    isLoggedIn = true,
                    url = if (currentUrl.startsWith("http") && currentUrl.contains(e.domain, ignoreCase = true) && !isLoginPageUrl(currentUrl)) currentUrl else e.url
                )
            } else e
        }
        persist(updated)
        _activeTaskFlow.update { cur ->
            if (cur?.expertId == expertId) cur.copy(needHumanAction = false, status = "已完成登录，可继续协作") else cur
        }
        return true
    }

    fun clearExpertLogin(expertId: String) {
        val target = _expertsFlow.value.firstOrNull { it.id == expertId } ?: return
        val cached = synchronized(warmPool) { warmPool.remove(expertId) }
        if (cached != null) {
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    (cached.parent as? ViewGroup)?.removeView(cached)
                    cached.stopLoading()
                    cached.destroy()
                }
            }
        }
        _networkHealthFlow.update { map ->
            val cur = map[expertId] ?: return@update map
            map + (expertId to cur.copy(warmed = false))
        }
        runCatching {
            val cm = CookieManager.getInstance()
            listOf(target.url, "https://${target.domain}").forEach { u ->
                cm.getCookie(u).orEmpty().split(";").forEach { pair ->
                    val name = pair.substringBefore("=").trim()
                    if (name.isNotEmpty()) cm.setCookie(u, "$name=; Max-Age=0")
                }
            }
            cm.flush()
        }
        persist(_expertsFlow.value.map { if (it.id == expertId) it.copy(isLoggedIn = false) else it })
    }

    fun addCustomExpert(
        name: String,
        url: String,
        category: String = "自定义专家",
        capabilities: String = "自定义网页大模型专家"
    ): WebAiExpert {
        val normalizedUrl = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
        val domain = extractDomain(normalizedUrl)
        val safeId = "custom_${domain.replace(Regex("[^a-z0-9]"), "_").take(20)}_${UUID.randomUUID().toString().take(4)}"
        val expert = WebAiExpert(
            id = safeId,
            name = name.trim().ifEmpty { domain },
            category = category.trim().ifEmpty { "自定义专家" },
            url = normalizedUrl,
            domain = domain,
            capabilities = capabilities.trim().ifEmpty { "自定义网页 AI 专家" },
            isCustom = true
        )
        persist(listOf(expert) + _expertsFlow.value)
        return expert
    }

    fun removeCustomExpert(expertId: String): Boolean {
        val target = _expertsFlow.value.firstOrNull { it.id == expertId } ?: return false
        if (!target.isCustom) return false
        persist(_expertsFlow.value.filterNot { it.id == expertId })
        return true
    }

    fun saveCapturedOutput(expert: WebAiExpert, prompt: String, outputText: String): File {
        outputsDir.mkdirs()
        val file = File(outputsDir, "${expert.id}_${System.currentTimeMillis()}.md")
        val md = buildString {
            appendLine("# ${expert.name} 协作产出")
            appendLine("- **来源站点**: ${expert.url}")
            if (prompt.isNotBlank()) {
                appendLine("- **派发 Prompt**: $prompt")
            }
            appendLine()
            appendLine("---")
            appendLine()
            appendLine(outputText.trim())
        }
        file.writeText(md, Charsets.UTF_8)
        return file
    }

    /**
     * Dispatches a prompt to a Web AI Expert using the user's persisted WebView login session.
     * Respects login walls and CAPTCHA/anti-bot gates strictly: never attempts to bypass them,
     * and instead pauses cleanly for human handoff in the built-in AI Experts WebView.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun dispatchToWebExpert(
        expert: WebAiExpert,
        prompt: String,
        waitSeconds: Int = 35,
        downloadMediaDir: String = "",
        onProgress: (String) -> Unit = {}
    ): WebExpertDispatchResult {
        val clampedWait = waitSeconds.coerceIn(10, 90)
        val startedAt = System.currentTimeMillis()
        val stableTaskId = "wx_${UUID.randomUUID().toString().take(8)}"
        fun emitStage(
            stage: String,
            status: String,
            preview: String = _activeTaskFlow.value?.livePreviewText.orEmpty(),
            streams: Int = _activeTaskFlow.value?.activeStreamCount ?: 0,
            chars: Int = _activeTaskFlow.value?.charCount ?: 0,
            media: Int = _activeTaskFlow.value?.mediaCount ?: 0,
            running: Boolean = true,
            needHuman: Boolean = false
        ) {
            _activeTaskFlow.value = WebExpertTaskSession(
                taskId = stableTaskId,
                expertId = expert.id,
                expertName = expert.name,
                expertCategory = expert.category,
                expertUrl = expert.url,
                prompt = prompt,
                stage = stage,
                status = status,
                livePreviewText = preview.takeLast(600),
                activeStreamCount = streams,
                charCount = chars,
                mediaCount = media,
                isRunning = running,
                needHumanAction = needHuman,
                startedAtMs = startedAt,
                updatedAtMs = System.currentTimeMillis()
            )
        }

        emitStage("CONNECTING", "正在建立 ${expert.name} 网页会话...")
        onProgress("正在连接 ${expert.name} (${expert.domain})...")
        persist(_expertsFlow.value.map { if (it.id == expert.id) it.copy(lastUsedAtMs = System.currentTimeMillis()) else it })

        val webOutcome = try {
            runWebViewDispatch(expert, prompt, clampedWait, onProgress, ::emitStage)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            _activeTaskFlow.value = null
            _activeWebViewFlow.value = null
            throw ce
        }
        if (webOutcome.needHumanAction) {
            emitStage(
                stage = "NEED_HUMAN",
                status = webOutcome.humanActionReason,
                running = false,
                needHuman = true
            )
            return webOutcome
        }

        // Download generated media URLs if requested
        val downloaded = mutableListOf<String>()
        if (downloadMediaDir.isNotBlank() && webOutcome.mediaUrls.isNotEmpty()) {
            emitStage("STREAMING", "正在下载 ${webOutcome.mediaUrls.size} 个生成媒体文件到工作区...")
            val targetDir = workspace.resolveSafePath(downloadMediaDir).apply { mkdirs() }
            val cookieHeader = runCatching { CookieManager.getInstance().getCookie(expert.url) }.getOrNull().orEmpty()
            webOutcome.mediaUrls.take(4).forEachIndexed { idx, mediaUrl ->
                runCatching {
                    val reqBuilder = Request.Builder()
                        .url(mediaUrl)
                        .addHeader("User-Agent", DESKTOP_CHROME_UA)
                    if (cookieHeader.isNotBlank()) reqBuilder.addHeader("Cookie", cookieHeader)
                    httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val ct = resp.header("Content-Type").orEmpty().lowercase()
                            val ext = when {
                                ct.contains("mp4") || mediaUrl.contains(".mp4", true) -> "mp4"
                                ct.contains("webm") -> "webm"
                                ct.contains("mpeg") || ct.contains("mp3") || mediaUrl.contains(".mp3", true) -> "mp3"
                                ct.contains("wav") -> "wav"
                                ct.contains("png") -> "png"
                                ct.contains("webp") -> "webp"
                                else -> "jpg"
                            }
                            val outFile = File(targetDir, "${expert.id}_${System.currentTimeMillis()}_$idx.$ext")
                            resp.body?.byteStream()?.use { input ->
                                outFile.outputStream().use { input.copyTo(it) }
                            }
                            if (outFile.length() > 1024) {
                                downloaded += outFile.relativeToOrSelf(workspace.rootDir).path.replace('\\', '/')
                            } else {
                                outFile.delete()
                            }
                        }
                    }
                }
            }
        }

        val savedFile = if (webOutcome.responseText.length >= 60) {
            saveCapturedOutput(expert, prompt, webOutcome.responseText)
        } else null

        emitStage(
            stage = if (webOutcome.success) "DONE" else "NEED_HUMAN",
            status = if (webOutcome.success) {
                "协作完成 · 已接收 ${webOutcome.responseText.length} 字" +
                    if (downloaded.isNotEmpty()) " + ${downloaded.size} 个媒体" else ""
            } else {
                "等待用户在网页中查看或接管"
            },
            preview = webOutcome.responseText.takeLast(600),
            streams = 0,
            chars = webOutcome.responseText.length,
            media = webOutcome.mediaUrls.size,
            running = false,
            needHuman = !webOutcome.success
        )

        return webOutcome.copy(
            downloadedFiles = downloaded,
            savedReportPath = savedFile?.relativeToOrSelf(workspace.rootDir)?.path?.replace('\\', '/')
        )
    }

    /**
     * Event-Driven Zero-Polling WebView Engine:
     * Uses MutationObserver (0ms DOM delta push) + window.fetch SSE stream hook (exact stream-end detection)
     * bridged directly to Kotlin via @JavascriptInterface.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun runWebViewDispatch(
        expert: WebAiExpert,
        prompt: String,
        waitSeconds: Int,
        onProgress: (String) -> Unit,
        emitStage: (stage: String, status: String, preview: String, streams: Int, chars: Int, media: Int, running: Boolean, needHuman: Boolean) -> Unit
    ): WebExpertDispatchResult {
        // Hard upper bound 5 minutes to allow calm human CAPTCHA/login takeover without ever timing out mid-click!
        val totalTimeoutMs = 300_000L
        return withTimeoutOrNull(totalTimeoutMs) {
            val mainHandler = Handler(Looper.getMainLooper())
            val completion = CompletableDeferred<WebExpertDispatchResult>()
            var baselineLen = 0
            var latestText = ""
            var latestReplyText = ""
            var latestMedia = emptyList<String>()
            var activeStreams = 0
            var pageGenerating = false
            var sawGrowth = false
            var settleRunnable: Runnable? = null
            val promptTailAnchor = prompt.trim().takeLast(16).trim()

            fun extractPureReply(fullText: String): String {
                if (promptTailAnchor.length >= 6) {
                    val idx = fullText.lastIndexOf(promptTailAnchor)
                    if (idx >= 0) {
                        val after = fullText.substring(idx + promptTailAnchor.length).trim()
                        // Strip common footer boilerplate at the very end of the page
                        return after
                            .removeSuffix("内容由 AI 生成，请仔细甄别")
                            .removeSuffix("以上内容由 AI 生成，仅供参考")
                            .trim()
                    }
                }
                return if (fullText.length > baselineLen) fullText.substring(baselineLen).trim() else ""
            }

            fun scheduleSettleCheck() {
                settleRunnable?.let { mainHandler.removeCallbacks(it) }
                if (!sawGrowth || pageGenerating) return
                // Wait 3.5s of DOM quiet (or 5.0s if a background heartbeat SSE stays open) AFTER real AI reply started!
                val delayMs = if (activeStreams == 0) 3_500L else 5_000L
                val r = Runnable {
                    if (!completion.isCompleted && sawGrowth && !pageGenerating) {
                        val finalReply = latestReplyText.ifBlank { extractPureReply(latestText) }
                        if (finalReply.length >= 20 || latestMedia.isNotEmpty()) {
                            completion.complete(
                                WebExpertDispatchResult(
                                    success = true,
                                    expertId = expert.id,
                                    expertName = expert.name,
                                    responseText = finalReply.take(12_000),
                                    mediaUrls = latestMedia.distinct().take(8)
                                )
                            )
                        }
                    }
                }
                settleRunnable = r
                mainHandler.postDelayed(r, delayMs)
            }

            val jsBridge = object {
                @JavascriptInterface
                fun onStreamState(count: Int) {
                    activeStreams = count.coerceAtLeast(0)
                    val deltaChars = (latestText.length - baselineLen).coerceAtLeast(0)
                    emitStage(
                        "STREAMING",
                        if (activeStreams > 0) {
                            "实时流式接收中 · 活跃网络流 $activeStreams · 已收 $deltaChars 字"
                        } else {
                            "网络流已结束 · 正在汇总最终内容 ($deltaChars 字)"
                        },
                        if (latestText.length > baselineLen) latestText.substring(baselineLen).takeLast(600) else latestText.takeLast(600),
                        activeStreams,
                        deltaChars,
                        latestMedia.size,
                        true,
                        false
                    )
                    if (activeStreams == 0 && sawGrowth) {
                        scheduleSettleCheck()
                    } else if (activeStreams > 0) {
                        settleRunnable?.let { mainHandler.removeCallbacks(it) }
                    }
                }

                @JavascriptInterface
                fun onDomDelta(url: String, fullText: String, mediaJson: String, generating: Boolean, hasCaptchaOverlay: Boolean) {
                    if (completion.isCompleted) return
                    val gate = if (hasCaptchaOverlay) {
                        "检测到页面弹出图形/滑块验证码，计时已暂停！请点「展开验证」完成后点「完成操作并继续」。"
                    } else {
                        detectAntiBotOrLoginGate(url, fullText, hasInput = true)
                    }
                    if (gate != null) {
                        // DO NOT ABORT! Pause cleanly for human CAPTCHA/login takeover in-place!
                        settleRunnable?.let { mainHandler.removeCallbacks(it) }
                        if (!humanTakeoverActive) {
                            enterHumanTakeover()
                            emitStage(
                                "NEED_HUMAN",
                                gate,
                                latestReplyText.takeLast(600),
                                activeStreams,
                                latestReplyText.length,
                                latestMedia.size,
                                true,
                                true
                            )
                        }
                        return
                    }
                    latestText = fullText
                    pageGenerating = generating
                    val mediaList = runCatching {
                        json.parseToJsonElement(mediaJson).jsonArray.mapNotNull { it.jsonPrimitive.content }
                    }.getOrDefault(emptyList())
                    if (mediaList.isNotEmpty()) latestMedia = mediaList

                    val pureReply = extractPureReply(fullText)
                    latestReplyText = pureReply
                    if (pureReply.length >= 25 || latestMedia.isNotEmpty()) {
                        sawGrowth = true
                    }
                    val preview = pureReply.takeLast(600)
                    if (!humanTakeoverActive) {
                        emitStage(
                            "STREAMING",
                            if (pageGenerating || activeStreams > 0) {
                                "专家正在输出 · 已收 ${pureReply.length} 字" +
                                    if (latestMedia.isNotEmpty()) " · ${latestMedia.size} 个媒体" else ""
                            } else if (sawGrowth) {
                                "输出趋稳确认中 · 已收 ${pureReply.length} 字"
                            } else {
                                "已发送 Prompt，等待 ${expert.name} 开始回复..."
                            },
                            preview,
                            activeStreams,
                            pureReply.length,
                            latestMedia.size,
                            true,
                            false
                        )
                    }
                    if (pageGenerating || humanTakeoverActive) {
                        settleRunnable?.let { mainHandler.removeCallbacks(it) }
                    } else if (sawGrowth) {
                        scheduleSettleCheck()
                    }
                }
            }

            val pooledWv = synchronized(warmPool) { warmPool.remove(expert.id) }
            val reusedWarm = pooledWv != null
            val holder = if (pooledWv != null) {
                withContext(Dispatchers.Main) {
                    pooledWv.isFocusable = true
                    pooledWv.isFocusableInTouchMode = true
                    pooledWv.removeJavascriptInterface("PFExpertBridge")
                    pooledWv.addJavascriptInterface(jsBridge, "PFExpertBridge")
                    pooledWv
                }
            } else {
                createConfiguredWebView().also { wv ->
                    withContext(Dispatchers.Main) {
                        wv.addJavascriptInterface(jsBridge, "PFExpertBridge")
                    }
                }
            }

            // Publish live WebView to the Chat Collaboration Card so Compose attaches it to the real Activity Window!
            _activeWebViewFlow.value = holder
            var attached = false
            for (i in 1..25) {
                attached = withContext(Dispatchers.Main) { holder.isAttachedToWindow && holder.width > 100 }
                if (attached) break
                delay(100L)
            }
            if (!attached) {
                withContext(Dispatchers.Main) {
                    holder.measure(
                        View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
                    )
                    holder.layout(0, 0, 1280, 900)
                }
            }

            try {
                // 1. If reused from Warm WebView Pool and already on target domain with mounted input, 0s instant start!
                val currentLiveUrl = withContext(Dispatchers.Main) { holder.url.orEmpty() }
                val alreadyOnTarget = reusedWarm && currentLiveUrl.contains(expert.domain, ignoreCase = true)
                val loadedUrl = if (alreadyOnTarget) {
                    emitStage("VERIFYING", "⚡ 命中常驻预热池 (${expert.name})，零冷启动校验输入框...", "", 0, 0, 0, true, false)
                    currentLiveUrl
                } else {
                    emitStage("CONNECTING", "正在加载 ${expert.name} 页面...", "", 0, 0, 0, true, false)
                    loadPageSuspend(holder, expert.url, 18_000L)
                }
                emitStage("VERIFYING", "正在等待 ${expert.name} 页面渲染与输入框加载...", "", 0, 0, 0, true, false)
                var probe: JsonObject? = null
                var pageUrl = loadedUrl
                var pageText = ""
                var hasInput = false
                for (hydrateTry in 1..25) {
                    delay(800L)
                    probe = evalJson(holder, JS_PROBE_PAGE)
                    pageUrl = probe?.get("url")?.jsonPrimitive?.content.orEmpty().ifBlank { loadedUrl }
                    pageText = probe?.get("text")?.jsonPrimitive?.content.orEmpty()
                    hasInput = probe?.get("hasInput")?.jsonPrimitive?.content == "true"
                    if (hasInput || isLoginPageUrl(pageUrl)) break
                    if (hydrateTry % 3 == 0) {
                        val waited = (hydrateTry * 800) / 1000
                        emitStage("VERIFYING", "网页正在加载渲染中 (${waited}s)，等待输入框出现...", "", 0, 0, 0, true, false)
                    }
                }

                val botGate = detectAntiBotOrLoginGate(pageUrl, pageText, hasInput)
                if (botGate != null) {
                    // Pause in-place instead of killing the workflow! Let the user log in / solve CAPTCHA right here and resume!
                    enterHumanTakeover()
                    emitStage("NEED_HUMAN", botGate, "", 0, 0, 0, true, true)
                    val gate = humanResumeGate
                    val continued = if (gate != null) {
                        withTimeoutOrNull(240_000L) { gate.await() } ?: false
                    } else false
                    if (!continued) {
                        return@withTimeoutOrNull WebExpertDispatchResult(
                            success = false,
                            expertId = expert.id,
                            expertName = expert.name,
                            needHumanAction = true,
                            humanActionReason = botGate
                        )
                    }
                    // Re-probe after human login/verification
                    delay(1_200L)
                    probe = evalJson(holder, JS_PROBE_PAGE)
                    pageUrl = probe?.get("url")?.jsonPrimitive?.content.orEmpty().ifBlank { loadedUrl }
                    pageText = probe?.get("text")?.jsonPrimitive?.content.orEmpty()
                    hasInput = probe?.get("hasInput")?.jsonPrimitive?.content == "true"
                    if (!hasInput) {
                        return@withTimeoutOrNull WebExpertDispatchResult(
                            success = false,
                            expertId = expert.id,
                            expertName = expert.name,
                            needHumanAction = true,
                            humanActionReason = "完成接管后仍未检测到 ${expert.name} 输入框，请确认已进入对话主界面。"
                        )
                    }
                }

                // 3. Install zero-polling MutationObserver + fetch SSE hook BEFORE submitting prompt!
                // Baseline includes prompt length so our own prompt text is never mistaken for the AI reply!
                baselineLen = pageText.length + prompt.length + 12
                emitStage("INJECTING", "已注入实时流式监听，正在向 ${expert.name} 发送 Prompt...", "", 0, 0, 0, true, false)
                onProgress("已连接 ${expert.name}，正在发送 Prompt 并实时监听流式输出...")
                withContext(Dispatchers.Main) {
                    holder.evaluateJavascript(JS_INSTALL_EVENT_STREAM_HOOK, null)
                }

                // 4. Inject prompt into editor, then submit with 100% REAL isTrusted=true native WebView MotionEvent/KeyEvent!
                val escapedPrompt = json.encodeToString(prompt)
                val submitRes = evalJson(holder, buildJsInjectAndLocateSend(escapedPrompt))
                val injected = submitRes?.get("injected")?.jsonPrimitive?.content == "true"
                if (!injected) {
                    return@withTimeoutOrNull WebExpertDispatchResult(
                        success = false,
                        expertId = expert.id,
                        expertName = expert.name,
                        needHumanAction = true,
                        humanActionReason = "未能自动定位 ${expert.name} 的输入框（页面可能改版或需要先选择功能模式）。Prompt 已为你准备好，点击「立即全屏接管」即可直接粘贴发送。"
                    )
                }

                // Wait 450ms for React/Slate to enable the send button after text insertion, then locate its exact viewport coords
                delay(450L)
                val btnCoords = evalJson(holder, JS_LOCATE_SEND_BUTTON)
                val btnX = btnCoords?.get("x")?.jsonPrimitive?.content?.toFloatOrNull() ?: -1f
                val btnY = btnCoords?.get("y")?.jsonPrimitive?.content?.toFloatOrNull() ?: -1f

                suspend fun triggerNativeSendOnce() {
                    val coords = evalJson(holder, JS_LOCATE_SEND_BUTTON)
                    val sx = coords?.get("x")?.jsonPrimitive?.content?.toFloatOrNull() ?: -1f
                    val sy = coords?.get("y")?.jsonPrimitive?.content?.toFloatOrNull() ?: -1f
                    withContext(Dispatchers.Main) {
                        if (sx > 0f && sy > 0f) {
                            val t0 = SystemClock.uptimeMillis()
                            val down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, sx, sy, 0)
                            val up = MotionEvent.obtain(t0, t0 + 45L, MotionEvent.ACTION_UP, sx, sy, 0)
                            holder.dispatchTouchEvent(down)
                            holder.dispatchTouchEvent(up)
                            down.recycle()
                            up.recycle()
                        } else {
                            holder.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                            holder.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                        }
                    }
                    delay(500L)
                    val stillHas = evalJson(holder, JS_CHECK_EDITOR_NON_EMPTY)
                        ?.get("nonEmpty")?.jsonPrimitive?.content == "true"
                    if (stillHas) {
                        withContext(Dispatchers.Main) {
                            holder.requestFocus()
                            holder.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                            holder.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                        }
                    }
                }

                // Initial native isTrusted=true send
                withContext(Dispatchers.Main) {
                    if (btnX > 0f && btnY > 0f) {
                        val t0 = SystemClock.uptimeMillis()
                        val down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, btnX, btnY, 0)
                        val up = MotionEvent.obtain(t0, t0 + 45L, MotionEvent.ACTION_UP, btnX, btnY, 0)
                        holder.dispatchTouchEvent(down)
                        holder.dispatchTouchEvent(up)
                        down.recycle()
                        up.recycle()
                    } else {
                        holder.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                        holder.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                    }
                }
                delay(500L)
                val stillHasPrompt = evalJson(holder, JS_CHECK_EDITOR_NON_EMPTY)
                    ?.get("nonEmpty")?.jsonPrimitive?.content == "true"
                if (stillHasPrompt) {
                    withContext(Dispatchers.Main) {
                        holder.requestFocus()
                        holder.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                        holder.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                    }
                }

                emitStage("STREAMING", "Prompt 已发送，等待 ${expert.name} 首字响应...", "", activeStreams, 0, 0, true, false)

                // 5. Pause-Aware Event-Driven Wait:
                // - If user clicks「展开画面」or a CAPTCHA pops up, timeout clock PAUSES cleanly!
                // - When user clicks「完成操作」, auto-resubmits if prompt is still unsent and resets generation timer!
                var remainingMs = waitSeconds * 1000L
                var res: WebExpertDispatchResult? = null
                while (remainingMs > 0L && res == null) {
                    if (humanTakeoverActive) {
                        val gate = humanResumeGate
                        val shouldContinue = if (gate != null) {
                            withTimeoutOrNull(240_000L) { gate.await() } ?: false
                        } else true
                        if (!shouldContinue) {
                            res = WebExpertDispatchResult(
                                success = false,
                                expertId = expert.id,
                                expertName = expert.name,
                                needHumanAction = true,
                                humanActionReason = "用户已取消本次 ${expert.name} 网页派发。"
                            )
                            break
                        }
                        // User finished CAPTCHA/interaction! Force immediate snapshot & auto-resubmit if prompt wasn't sent yet!
                        delay(500L)
                        withContext(Dispatchers.Main) {
                            holder.evaluateJavascript("if (window.__pfPushSnapshotNow) window.__pfPushSnapshotNow();", null)
                        }
                        delay(300L)
                        val unsentAfterHuman = evalJson(holder, JS_CHECK_EDITOR_NON_EMPTY)
                            ?.get("nonEmpty")?.jsonPrimitive?.content == "true"
                        if (unsentAfterHuman && !sawGrowth && !pageGenerating) {
                            emitStage("INJECTING", "验证已通过，正在自动补发 Prompt...", "", activeStreams, 0, 0, true, false)
                            triggerNativeSendOnce()
                        } else if (sawGrowth && !pageGenerating) {
                            scheduleSettleCheck()
                        }
                        // Give full fresh generation window after human takeover!
                        remainingMs = waitSeconds * 1000L
                        continue
                    }
                    val sliceMs = minOf(1_000L, remainingMs)
                    val got = withTimeoutOrNull(sliceMs) { completion.await() }
                    if (got != null) {
                        res = got
                        break
                    }
                    if (!humanTakeoverActive) {
                        remainingMs -= sliceMs
                    }
                }
                runCatching { CookieManager.getInstance().flush() }

                if (res != null) {
                    res
                } else {
                    // Timeout reached: ONLY mark success if real AI reply genuinely appeared after our prompt!
                    val diffText = latestReplyText.ifBlank { extractPureReply(latestText) }
                    if ((sawGrowth && diffText.length > 20) || latestMedia.isNotEmpty()) {
                        WebExpertDispatchResult(
                            success = true,
                            expertId = expert.id,
                            expertName = expert.name,
                            responseText = diffText.take(12_000),
                            mediaUrls = latestMedia.distinct().take(8)
                        )
                    } else {
                        WebExpertDispatchResult(
                            success = false,
                            expertId = expert.id,
                            expertName = expert.name,
                            needHumanAction = true,
                            humanActionReason = "未能收到 ${expert.name} 的新回复（可能发送按钮未触发或仍在排队生成）。请点击「立即全屏接管」查看页面状态或直接粘贴发送。"
                        )
                    }
                }
            } finally {
                settleRunnable?.let { mainHandler.removeCallbacks(it) }
                humanTakeoverActive = false
                humanResumeGate = null
                // Clear focus BEFORE Compose removes AndroidView so ViewGroup.removeViewInternal never triggers rootViewRequestFocus!
                mainHandler.post {
                    runCatching {
                        holder.isFocusable = false
                        holder.isFocusableInTouchMode = false
                        holder.clearFocus()
                        _activeWebViewFlow.value = null
                    }
                }
                // Return live WebView to the persistent Warm Pool (do NOT destroy!) so the next dispatch is 0s instant!
                mainHandler.postDelayed({
                    runCatching {
                        (holder.parent as? ViewGroup)?.removeView(holder)
                        holder.removeJavascriptInterface("PFExpertBridge")
                        // Reset hook flag so next turn installs a fresh bridge cleanly
                        holder.evaluateJavascript("window.__pfExpertHookInstalled = false;", null)
                        var evicted: WebView? = null
                        synchronized(warmPool) {
                            if (warmPool.size >= maxWarmPoolSize && !warmPool.containsKey(expert.id)) {
                                val eldest = warmPool.keys.firstOrNull()
                                if (eldest != null) evicted = warmPool.remove(eldest)
                            }
                            warmPool[expert.id] = holder
                        }
                        evicted?.let {
                            (it.parent as? ViewGroup)?.removeView(it)
                            it.stopLoading()
                            it.destroy()
                        }
                        _networkHealthFlow.update { map ->
                            val cur = map[expert.id] ?: ExpertNetworkHealth(status = "ONLINE")
                            map + (expert.id to cur.copy(warmed = true))
                        }
                    }
                }, 400L)
            }
        } ?: WebExpertDispatchResult(
            success = false,
            expertId = expert.id,
            expertName = expert.name,
            needHumanAction = true,
            humanActionReason = "等待 ${expert.name} 响应超时，可点击「全屏查看/接管」直接查看页面进度。"
        )
    }

    private suspend fun loadPageSuspend(webView: WebView, url: String, timeoutMs: Long): String =
        withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, loaded: String?) {
                            if (cont.isActive) cont.resume(loaded ?: url)
                        }
                    }
                    webView.loadUrl(url)
                }
            }
        } ?: url

    private suspend fun evalJson(webView: WebView, script: String): JsonObject? =
        withTimeoutOrNull(4_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    webView.evaluateJavascript(script) { raw ->
                        val parsed = runCatching {
                            val unquoted = json.decodeFromString<String>(raw)
                            json.parseToJsonElement(unquoted).jsonObject
                        }.getOrNull()
                        if (cont.isActive) cont.resume(parsed)
                    }
                }
            }
        }

    internal fun detectAntiBotOrLoginGate(url: String, pageText: String, hasInput: Boolean): String? {
        val lowUrl = url.lowercase()
        val lowText = pageText.lowercase()
        if (lowText.contains("verify you are human") ||
            lowText.contains("just a moment...") ||
            lowText.contains("cf-turnstile") ||
            lowText.contains("recaptcha") ||
            lowText.contains("人机验证") ||
            lowText.contains("安全验证") ||
            lowText.contains("拖动滑块")
        ) {
            return "检测到站点人机安全验证（CAPTCHA / Cloudflare）。请打开「协同浏览器 -> AI 专家工坊」亲自完成验证后继续。"
        }
        val loginUrlHit = lowUrl.contains("/login") || lowUrl.contains("/signin") || lowUrl.contains("accounts.google.com") || lowUrl.contains("passport.")
        if (loginUrlHit || (!hasInput && (lowText.contains("登录") || lowText.contains("sign in") || lowText.contains("log in")))) {
            return "该专家站点尚未登录或登录态已过期。请打开「协同浏览器 -> AI 专家工坊」亲自完成一次登录（Cookie 会自动持久化保存），然后告诉我继续。"
        }
        return null
    }

    private fun extractDomain(url: String): String =
        runCatching { URI(url).host?.removePrefix("www.").orEmpty() }.getOrDefault(url.take(32))

    companion object {
        // Desktop Chrome UA skips mobile "Download App" interstitials on Doubao / Jimeng / Kimi / Gemini
        private const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"

        private val JS_PROBE_PAGE = """
            (function() {
              try {
                function queryDeep(sel, root) {
                  var res = [];
                  try { res = Array.prototype.slice.call((root || document).querySelectorAll(sel)); } catch (e) {}
                  var all = (root || document).querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i].shadowRoot) res = res.concat(queryDeep(sel, all[i].shadowRoot));
                  }
                  return res;
                }
                var inputs = queryDeep('textarea, [contenteditable]:not([contenteditable="false"]), [role="textbox"], input[type="text"]');
                var visible = false;
                for (var i = 0; i < inputs.length; i++) {
                  var el = inputs[i];
                  if (el.disabled || el.readOnly) continue;
                  var r = el.getBoundingClientRect();
                  if ((r.width > 40 && r.height > 16) || (el.tagName === 'TEXTAREA' && el.offsetParent !== null)) {
                    visible = true; break;
                  }
                }
                var txt = (document.body && document.body.innerText) ? document.body.innerText.slice(0, 4000) : '';
                return JSON.stringify({ url: location.href, hasInput: visible, text: txt });
              } catch (e) {
                return JSON.stringify({ url: location.href, hasInput: false, text: '' });
              }
            })();
        """.trimIndent()

        private fun buildJsInjectAndLocateSend(jsonEncodedPrompt: String): String = """
            (function() {
              try {
                var promptText = $jsonEncodedPrompt;
                function queryDeep(sel, root) {
                  var res = [];
                  try { res = Array.prototype.slice.call((root || document).querySelectorAll(sel)); } catch (e) {}
                  var all = (root || document).querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i].shadowRoot) res = res.concat(queryDeep(sel, all[i].shadowRoot));
                  }
                  return res;
                }
                var all = queryDeep('textarea, [contenteditable]:not([contenteditable="false"]), [role="textbox"], input[type="text"]').filter(function(el) {
                  if (el.disabled || el.readOnly) return false;
                  var r = el.getBoundingClientRect();
                  return (r.width > 40 && r.height > 16) || el.tagName === 'TEXTAREA';
                });
                if (!all.length) return JSON.stringify({ injected: false, reason: 'no_input' });
                all.sort(function(a, b) {
                  var aIsEditor = (a.tagName === 'TEXTAREA' || a.isContentEditable || a.getAttribute('role') === 'textbox') ? 100000 : 0;
                  var bIsEditor = (b.tagName === 'TEXTAREA' || b.isContentEditable || b.getAttribute('role') === 'textbox') ? 100000 : 0;
                  var aScore = aIsEditor + (a.getBoundingClientRect().width * a.getBoundingClientRect().height);
                  var bScore = bIsEditor + (b.getBoundingClientRect().width * b.getBoundingClientRect().height);
                  return bScore - aScore;
                });
                var el = all[0];
                window.__pfActiveEditor = el;
                el.focus();
                if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') {
                  var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                  var setter = Object.getOwnPropertyDescriptor(proto, 'value');
                  if (setter && setter.set) setter.set.call(el, promptText);
                  else el.value = promptText;
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                } else {
                  var okExec = false;
                  try {
                    document.execCommand('selectAll', false, null);
                    okExec = document.execCommand('insertText', false, promptText);
                  } catch (e) {}
                  if (!okExec || (el.innerText || '').trim().length < 2) {
                    el.textContent = promptText;
                    el.dispatchEvent(new InputEvent('input', { bubbles: true, data: promptText, inputType: 'insertText' }));
                  }
                }
                return JSON.stringify({ injected: true });
              } catch (e) {
                return JSON.stringify({ injected: false, err: String(e) });
              }
            })();
        """.trimIndent()

        private val JS_LOCATE_SEND_BUTTON = """
            (function() {
              try {
                function queryDeep(sel, root) {
                  var res = [];
                  try { res = Array.prototype.slice.call((root || document).querySelectorAll(sel)); } catch (e) {}
                  var all = (root || document).querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i].shadowRoot) res = res.concat(queryDeep(sel, all[i].shadowRoot));
                  }
                  return res;
                }
                var dpr = window.devicePixelRatio || 1;
                function coordsOf(node) {
                  try { node.scrollIntoView({ block: 'center', inline: 'center' }); } catch (e) {}
                  var r = node.getBoundingClientRect();
                  return JSON.stringify({ x: Math.round((r.left + r.width / 2) * dpr), y: Math.round((r.top + r.height / 2) * dpr) });
                }
                // 1. Explicit send button selectors (Doubao, DeepSeek, Kimi, Gemini, ChatGPT, Claude)
                var explicit = queryDeep('[data-testid*="send" i], #flow-end-msg-send, button[type="submit"], [aria-label*="发送" i], [aria-label*="Send" i], [title*="发送" i]');
                for (var i = 0; i < explicit.length; i++) {
                  var eb = explicit[i];
                  if (eb.disabled || eb.getAttribute('aria-disabled') === 'true') continue;
                  var er = eb.getBoundingClientRect();
                  if (er.width > 14 && er.height > 14) return coordsOf(eb);
                }
                // 2. Labeled button
                var btns = queryDeep('button, [role="button"]');
                for (var j = 0; j < btns.length; j++) {
                  var b = btns[j];
                  var label = ((b.innerText || '') + ' ' + (b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('title') || '')).toLowerCase();
                  if (/发送|生成|创作|立即生成|send|submit|generate|create|ask/.test(label) && !b.disabled && b.getAttribute('aria-disabled') !== 'true') {
                    var r = b.getBoundingClientRect();
                    if (r.width > 14 && r.height > 14) return coordsOf(b);
                  }
                }
                // 3. Rightmost SVG icon button inside the editor's composer container
                var el = window.__pfActiveEditor;
                var box = el ? el.parentElement : null;
                for (var depth = 0; depth < 6 && box; depth++) {
                  var localBtns = Array.prototype.slice.call(box.querySelectorAll('button, [role="button"]')).filter(function(b) {
                    if (b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                    var meta = ((b.innerText || '') + ' ' + (b.getAttribute('aria-label') || '') + ' ' + (b.getAttribute('data-testid') || '')).trim().toLowerCase();
                    if (/深度思考|智能搜索|联网|搜索|附件|上传|语音|麦克风|通话|电话|deepthink|search|upload|attach|reason|mic|voice|call|phone/.test(meta)) return false;
                    var r = b.getBoundingClientRect();
                    return r.width >= 20 && r.height >= 20 && (b.querySelector('svg') || meta === '');
                  });
                  if (localBtns.length > 0) {
                    localBtns.sort(function(a, b) { return b.getBoundingClientRect().right - a.getBoundingClientRect().right; });
                    return coordsOf(localBtns[0]);
                  }
                  box = box.parentElement;
                }
                return JSON.stringify({ x: -1, y: -1 });
              } catch (e) {
                return JSON.stringify({ x: -1, y: -1 });
              }
            })();
        """.trimIndent()

        private val JS_CHECK_EDITOR_NON_EMPTY = """
            (function() {
              try {
                var el = window.__pfActiveEditor;
                if (!el) return JSON.stringify({ nonEmpty: false });
                var txt = (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') ? (el.value || '') : (el.innerText || el.textContent || '');
                return JSON.stringify({ nonEmpty: txt.trim().length > 8 });
              } catch (e) {
                return JSON.stringify({ nonEmpty: false });
              }
            })();
        """.trimIndent()

        private val JS_INSTALL_EVENT_STREAM_HOOK = """
            (function() {
              if (window.__pfExpertHookInstalled) return;
              window.__pfExpertHookInstalled = true;
              var activeStreams = 0;
              function notifyStreams() {
                try { if (window.PFExpertBridge) window.PFExpertBridge.onStreamState(activeStreams); } catch (e) {}
              }
              // 1. Non-destructive window.fetch SSE/stream lifecycle hook
              if (window.fetch) {
                var origFetch = window.fetch;
                window.fetch = function() {
                  activeStreams++;
                  notifyStreams();
                  var p = origFetch.apply(this, arguments);
                  p.then(function(resp) {
                    try {
                      var ct = (resp.headers && resp.headers.get('content-type')) ? resp.headers.get('content-type').toLowerCase() : '';
                      if (resp.body && (ct.indexOf('event-stream') >= 0 || ct.indexOf('stream') >= 0 || ct.indexOf('ndjson') >= 0)) {
                        var cloned = resp.clone();
                        var reader = cloned.body.getReader();
                        function pump() {
                          reader.read().then(function(chunk) {
                            if (chunk.done) {
                              activeStreams = Math.max(0, activeStreams - 1);
                              notifyStreams();
                            } else {
                              pump();
                            }
                          }).catch(function() {
                            activeStreams = Math.max(0, activeStreams - 1);
                            notifyStreams();
                          });
                        }
                        pump();
                        return;
                      }
                    } catch (e) {}
                    activeStreams = Math.max(0, activeStreams - 1);
                    notifyStreams();
                  }).catch(function() {
                    activeStreams = Math.max(0, activeStreams - 1);
                    notifyStreams();
                  });
                  return p;
                };
              }
              // 2. Zero-polling MutationObserver DOM delta push (debounced 180ms)
              var pushTimer = null;
              function pushSnapshot() {
                try {
                  if (!window.PFExpertBridge) return;
                  var txt = (document.body && document.body.innerText) ? document.body.innerText.slice(0, 14000) : '';
                  var media = [];
                  document.querySelectorAll('video source, video, audio source, audio, img').forEach(function(m) {
                    var src = m.currentSrc || m.src || '';
                    if (!src || src.indexOf('http') !== 0) return;
                    if (m.tagName === 'IMG') {
                      var r = m.getBoundingClientRect();
                      if (r.width < 220 || r.height < 160) return;
                    }
                    if (media.indexOf(src) === -1) media.push(src);
                  });
                  var generating = false;
                  var stopBtns = document.querySelectorAll('button, [role="button"]');
                  for (var s = 0; s < stopBtns.length; s++) {
                    var sb = stopBtns[s];
                    var sm = ((sb.innerText || '') + ' ' + (sb.getAttribute('aria-label') || '') + ' ' + (sb.getAttribute('data-testid') || '')).toLowerCase();
                    if (/停止生成|停止回答|停止输出|stop generating|stop_button|stop-button|break_btn/.test(sm)) {
                      var sr = sb.getBoundingClientRect();
                      if (sr.width > 10 && sr.height > 10) { generating = true; break; }
                    }
                  }
                  var hasCaptchaOverlay = false;
                  var capNodes = document.querySelectorAll(
                    'iframe[src*="captcha" i], iframe[src*="verify" i], iframe[src*="turnstile" i], iframe[src*="hcaptcha" i], iframe[src*="recaptcha" i], [class*="captcha" i][class*="modal" i], [class*="verify-wrap" i], #captcha_container'
                  );
                  for (var c = 0; c < capNodes.length; c++) {
                    var cr = capNodes[c].getBoundingClientRect();
                    if (cr.width > 120 && cr.height > 100) { hasCaptchaOverlay = true; break; }
                  }
                  window.PFExpertBridge.onDomDelta(location.href || '', txt, JSON.stringify(media.slice(0, 8)), generating, hasCaptchaOverlay);
                } catch (e) {}
              }
              window.__pfPushSnapshotNow = pushSnapshot;
              var observer = new MutationObserver(function() {
                if (pushTimer) return;
                pushTimer = setTimeout(function() {
                  pushTimer = null;
                  pushSnapshot();
                }, 600);
              });
              if (document.body) {
                observer.observe(document.body, { childList: true, subtree: true, characterData: true });
              }
            })();
        """.trimIndent()
    }
}

object WebExpertTools {
    fun createAll(
        engine: WebAiExpertEngine,
        browserManager: AgentLiveBrowserManager
    ): List<AgentTool> = listOf(
        object : AgentTool {
            override val name = "web_expert_list"
            override val category = "WebExperts"
            override val description = "列出「AI 专家工坊」中所有可协同调用的垂直领域网页大模型（如可灵视频、即梦绘图、Suno 音乐、Kimi、豆包、Perplexity、NotebookLM、Gamma 及用户自定义网站）及其登录态。"
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchema = buildToolSchema {}

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                engine.refreshCookieStatusAll()
                val experts = engine.expertsFlow.value
                val healthMap = engine.networkHealthFlow.value
                val text = buildString {
                    appendLine("### AI 专家工坊可用网页模型（共 ${experts.size} 个）")
                    experts.forEach { e ->
                        val loginBadge = if (e.isLoggedIn) "✅ 已登录" else "🔐 待登录"
                        val h = healthMap[e.id]
                        val netBadge = when (h?.status) {
                            "ONLINE" -> "🟢 ${h.latencyMs}ms"
                            "SLOW" -> "🟡 ${h.latencyMs}ms(慢)"
                            "OFFLINE" -> "🔴 网络不可达"
                            else -> "⚪ 未测速"
                        }
                        val warmBadge = if (h?.warmed == true) " ⚡常驻预热就绪" else ""
                        appendLine("- **`${e.id}`** | ${e.name} [${e.category}] ($loginBadge · $netBadge$warmBadge)")
                        appendLine("  擅长：${e.capabilities}")
                        appendLine("  入口：${e.url}")
                    }
                    appendLine("\n提示：优先选择 `✅ 已登录` 且 `🟢` 可达的专家；若 `🔴 网络不可达` 请勿盲目派发。")
                }
                return ToolOutput(true, text)
            }
        },
        object : AgentTool {
            override val name = "web_expert_dispatch"
            override val category = "WebExperts"
            override val description = "将精心编写的专业 Prompt 派发给指定的垂直领域网页大模型（复用用户在内置浏览器中的持久化登录态），自动获取回复文本或下载生成的图片/音视频素材到工作区。若遇未登录或人机验证，会安全暂停并交由用户接管。"
            override val riskLevel = RiskLevel.MODERATE
            override val parametersSchema = buildToolSchema {
                stringParam("expert_id", "专家 ID（通过 web_expert_list 查看，如 keling、jimeng、suno、kimi、perplexity、doubao）", required = true)
                stringParam("prompt", "要发送给该网页大模型的完整专业 Prompt", required = true)
                intParam("wait_seconds", "等待生成与轮询秒数（8~60 秒），默认 25")
                stringParam("download_media_dir", "可选：将网页生成的高清图片/视频/音频下载到工作区子目录，如 assets/web_gen")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val expertId = args.reqString("expert_id")
                val prompt = args.reqString("prompt")
                val waitSec = args.optInt("wait_seconds", 25)
                val dlDir = args.optString("download_media_dir")

                val expert = engine.getExpert(expertId)
                    ?: return ToolOutput(false, "未找到网页专家 `$expertId`。请先调用 web_expert_list 查看可用 ID，或用 web_expert_register 注册新网站。")

                // Sync to collaborative browser tabs so the user can inspect or take over in 1 tap
                browserManager.openAndExtractTab(expert.url, customTitle = "🤖 ${expert.name}")

                val res = engine.dispatchToWebExpert(
                    expert = expert,
                    prompt = prompt,
                    waitSeconds = waitSec,
                    downloadMediaDir = dlDir,
                    onProgress = context.onProgressLog
                )
                if (res.needHumanAction) {
                    return ToolOutput(
                        success = false,
                        text = "【需要用户接管 · ${expert.name}】\n${res.humanActionReason}\n\n建议直接告知用户打开「协同浏览器 -> AI 专家工坊 -> ${expert.name}」完成登录/验证或查看生成进度，准备好以下 Prompt 可一键复制：\n```\n$prompt\n```"
                    )
                }
                val summary = buildString {
                    appendLine("### ${expert.name} 协同产出")
                    if (res.savedReportPath != null) {
                        appendLine("- 完整文本已归档：`${res.savedReportPath}`")
                    }
                    if (res.downloadedFiles.isNotEmpty()) {
                        appendLine("- 已下载生成媒体文件：")
                        res.downloadedFiles.forEach { appendLine("  - `$it`") }
                    }
                    if (res.mediaUrls.isNotEmpty() && res.downloadedFiles.isEmpty()) {
                        appendLine("- 检测到页面媒体链接（可用 `http_request_and_download` 下载）：")
                        res.mediaUrls.take(5).forEach { appendLine("  - $it") }
                    }
                    if (res.responseText.isNotBlank()) {
                        appendLine("\n--- 网页返回内容摘要 ---")
                        appendLine(res.responseText.take(4000))
                    }
                }
                return ToolOutput(
                    success = res.success,
                    text = summary,
                    generatedFilePath = res.downloadedFiles.firstOrNull()?.let { context.workspace.resolveSafePath(it).absolutePath }
                        ?: res.savedReportPath?.let { context.workspace.resolveSafePath(it).absolutePath }
                )
            }
        },
        object : AgentTool {
            override val name = "web_expert_register"
            override val category = "WebExperts"
            override val description = "向「AI 专家工坊」添加自定义网页大模型网站（或删除已添加的自定义网站），如海螺 AI、Runway、Claude Web、Midjourney Web 等。"
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchema = buildToolSchema {
                stringParam("action", "操作：add（添加）或 remove（删除自定义专家）", required = true, enumValues = listOf("add", "remove"))
                stringParam("name", "add 必填：专家名称，如「海螺 AI 视频」")
                stringParam("url", "add 必填：网页入口 URL，如 https://hailuoai.com/video")
                stringParam("category", "add 可选：分类，如 视频生成 / 图像创作 / 音乐音频 / 深度研究")
                stringParam("capabilities", "add 可选：擅长领域描述")
                stringParam("expert_id", "remove 必填：要删除的自定义专家 ID")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                return when (args.reqString("action").lowercase()) {
                    "add" -> {
                        val name = args.reqString("name")
                        val url = args.reqString("url")
                        if (name.isEmpty() || url.isEmpty()) {
                            return ToolOutput(false, "添加失败：name 与 url 均为必填项。")
                        }
                        val created = engine.addCustomExpert(
                            name = name,
                            url = url,
                            category = args.optString("category", "自定义专家"),
                            capabilities = args.optString("capabilities", "自定义网页大模型专家")
                        )
                        ToolOutput(true, "已将「${created.name}」加入 AI 专家工坊 (id=`${created.id}`, url=${created.url})。用户可在「协同浏览器 -> AI 专家工坊」完成登录。")
                    }

                    "remove" -> {
                        val id = args.reqString("expert_id")
                        if (engine.removeCustomExpert(id)) {
                            ToolOutput(true, "已从 AI 专家工坊移除自定义专家 `$id`。")
                        } else {
                            ToolOutput(false, "移除失败：未找到自定义专家 `$id`（内置预设不可删除）。")
                        }
                    }

                    else -> ToolOutput(false, "不支持的 action，仅支持 add 或 remove。")
                }
            }
        }
    )
}
