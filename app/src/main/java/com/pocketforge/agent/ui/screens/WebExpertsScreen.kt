package com.pocketforge.agent.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.design.V5Button
import com.pocketforge.agent.ui.design.V5SurfaceCard
import com.pocketforge.agent.ui.design.V5Tokens
import kotlinx.serialization.json.Json

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebExpertsFullScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val experts by vm.webExpertsFlow.collectAsState()
    val networkHealth by vm.webExpertNetworkHealthFlow.collectAsState()
    val activeExpertTask by vm.activeWebExpertTaskFlow.collectAsState()
    val tabs by vm.browserTabsFlow.collectAsState()
    val activeIdx by vm.browserActiveTabFlow.collectAsState()
    val curTab = tabs.getOrNull(activeIdx) ?: tabs.first()

    var mode by remember { mutableStateOf("experts") }
    var selectedExpertId by remember { mutableStateOf(activeExpertTask?.expertId.orEmpty()) }
    var showAddForm by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    var newCategory by remember { mutableStateOf("自定义专家") }
    var newCaps by remember { mutableStateOf("") }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var currentLoadedUrl by remember { mutableStateOf("") }
    var pageProgress by remember { mutableStateOf(100) }

    var browserUrlInput by remember(curTab.id) { mutableStateOf(curTab.url) }
    var browserWebViewRef by remember { mutableStateOf<WebView?>(null) }

    val ctx = LocalContext.current
    val openedExpert = experts.firstOrNull { it.id == selectedExpertId }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(V5Tokens.Colors.Bg)
    ) {
        if (mode == "experts" && openedExpert != null) {
            // Ultra-slim 48dp full-width top bar so WebView gets >92% of the entire screen!
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(V5Tokens.Colors.S1)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(
                    onClick = { selectedExpertId = "" },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回列表", tint = V5Tokens.Colors.TextPrimary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        openedExpert.name,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = V5Tokens.Colors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        currentLoadedUrl.ifBlank { openedExpert.domain },
                        fontSize = 11.sp,
                        color = V5Tokens.Colors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = { webViewRef?.reload() },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = V5Tokens.Colors.TextSecondary, modifier = Modifier.size(18.dp))
                }
                if (activeExpertTask?.expertId == openedExpert.id && activeExpertTask?.prompt?.isNotBlank() == true) {
                    Surface(
                        color = V5Tokens.Colors.S2,
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        modifier = Modifier.clickable {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Prompt", activeExpertTask!!.prompt))
                            vm.showToastMessage("已复制派发 Prompt")
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, null, tint = V5Tokens.Colors.TextPrimary, modifier = Modifier.size(14.dp))
                            Text("复制词", fontSize = 11.sp, color = V5Tokens.Colors.TextPrimary)
                        }
                    }
                }
                Surface(
                    color = V5Tokens.Colors.S2,
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    modifier = Modifier.clickable {
                        webViewRef?.evaluateJavascript("(document.body && document.body.innerText) ? document.body.innerText.slice(0, 12000) : ''") { raw ->
                            val decoded = runCatching { Json.decodeFromString<String>(raw) }.getOrDefault(raw.trim('"'))
                            vm.saveWebExpertCapturedText(openedExpert, decoded)
                        } ?: vm.showToastMessage("网页尚未加载完成")
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.Download, null, tint = V5Tokens.Colors.TextPrimary, modifier = Modifier.size(14.dp))
                        Text("抓取", fontSize = 11.sp, color = V5Tokens.Colors.TextPrimary)
                    }
                }
                Surface(
                    color = V5Tokens.Colors.Brand,
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    modifier = Modifier.clickable {
                        val wv = webViewRef
                        if (wv == null) {
                            vm.showToastMessage("网页尚未加载完成")
                        } else {
                            wv.evaluateJavascript(
                                """
                                (function(){
                                  try {
                                    var href = location.href || '';
                                    var pwd = document.querySelector('input[type="password"]');
                                    var hasPwd = !!(pwd && pwd.getBoundingClientRect().width > 20 && pwd.getBoundingClientRect().height > 10);
                                    var inputs = document.querySelectorAll('textarea, [contenteditable="true"]');
                                    var hasChat = false;
                                    for (var i = 0; i < inputs.length; i++) {
                                      var r = inputs[i].getBoundingClientRect();
                                      if (r.width > 80 && r.height > 18) { hasChat = true; break; }
                                    }
                                    var hasAuthStorage = false;
                                    try {
                                      for (var j = 0; j < localStorage.length; j++) {
                                        var k = (localStorage.key(j) || '').toLowerCase();
                                        if (/token|auth|user|session|sid|uid|account|login/.test(k)) { hasAuthStorage = true; break; }
                                      }
                                    } catch (e) {}
                                    return JSON.stringify({ url: href, hasPwd: hasPwd, hasChat: hasChat, hasAuthStorage: hasAuthStorage });
                                  } catch (e) {
                                    return JSON.stringify({ url: location.href || '', hasPwd: false, hasChat: false, hasAuthStorage: false });
                                  }
                                })();
                                """.trimIndent()
                            ) { raw ->
                                val decoded = runCatching { Json.decodeFromString<String>(raw) }.getOrDefault("{}")
                                val obj = runCatching { Json.parseToJsonElement(decoded) as? kotlinx.serialization.json.JsonObject }.getOrNull()
                                val liveUrl = obj?.get("url")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
                                    .ifBlank { wv.url.orEmpty().ifBlank { currentLoadedUrl } }
                                val hasPwd = obj?.get("hasPwd")?.toString() == "true"
                                val hasChat = obj?.get("hasChat")?.toString() == "true"
                                val hasAuthStorage = obj?.get("hasAuthStorage")?.toString() == "true"
                                if (liveUrl.isNotBlank()) currentLoadedUrl = liveUrl
                                vm.verifyAndSaveWebExpertLogin(
                                    expertId = openedExpert.id,
                                    liveUrl = liveUrl,
                                    hasPasswordInput = hasPwd,
                                    hasChatInput = hasChat,
                                    hasAuthStorage = hasAuthStorage
                                )
                            }
                        }
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = Color.White, modifier = Modifier.size(14.dp))
                        Text("保存登录态", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                }
            }

            if (pageProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { pageProgress / 100f },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = V5Tokens.Colors.Brand
                )
            } else {
                HorizontalDivider(thickness = 0.5.dp, color = V5Tokens.Colors.CardBorder)
            }

            // Full-bleed edge-to-edge WebView (no height cap, no outer verticalScroll conflict!)
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                AndroidView(
                    factory = { c ->
                        StableInputWebView(c).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                setSupportZoom(true)
                                builtInZoomControls = true
                                displayZoomControls = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                javaScriptCanOpenWindowsAutomatically = true
                                userAgentString = "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    pageProgress = newProgress
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) currentLoadedUrl = url
                                    runCatching { CookieManager.getInstance().flush() }
                                }

                                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    if (!url.isNullOrBlank()) currentLoadedUrl = url
                                }
                            }
                            webViewRef = this
                            loadUrl(openedExpert.url)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
            return@Column
        }

        // Top Navigation Bar for Directory / Collaborative Browser
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(V5Tokens.Colors.S1)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = V5Tokens.Colors.TextPrimary)
            }
            Text(
                if (mode == "experts") "AI 专家工坊" else "协同浏览器",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = V5Tokens.Colors.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            listOf("experts" to "AI 专家", "browser" to "协同浏览").forEach { (id, label) ->
                val sel = mode == id
                Surface(
                    color = if (sel) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.S2,
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    border = if (sel) BorderStroke(1.dp, V5Tokens.Colors.Brand) else null,
                    modifier = Modifier.clickable { mode = id }
                ) {
                    Text(
                        label,
                        fontSize = 12.sp,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (sel) V5Tokens.Colors.Brand else V5Tokens.Colors.TextSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
            if (mode == "experts") {
                IconButton(
                    onClick = { vm.refreshWebExpertNetworkHealth() },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "检测网络与预热", tint = V5Tokens.Colors.TextSecondary, modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = { showAddForm = !showAddForm },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "添加自定义 AI 网站", tint = V5Tokens.Colors.Brand)
                }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = V5Tokens.Colors.CardBorder)

        if (mode == "experts") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                activeExpertTask?.let { task ->
                    V5SurfaceCard(
                        color = if (task.needHumanAction) V5Tokens.Colors.WarningSoft else V5Tokens.Colors.BrandSoft,
                        padding = PaddingValues(14.dp)
                    ) {
                        Text(
                            "${task.expertName} · ${if (task.needHumanAction) "需要你接管/登录" else "协同任务中"}",
                            fontSize = V5Tokens.TypeSize.body,
                            fontWeight = FontWeight.SemiBold,
                            color = if (task.needHumanAction) V5Tokens.Colors.Warning else V5Tokens.Colors.Brand
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(task.status, fontSize = V5Tokens.TypeSize.caption, color = V5Tokens.Colors.TextSecondary)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            V5Button("全屏打开该专家", onClick = { selectedExpertId = task.expertId }, modifier = Modifier.weight(1f))
                            V5Button(
                                "复制 Prompt",
                                primary = false,
                                onClick = {
                                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("Prompt", task.prompt))
                                    vm.showToastMessage("已复制派发 Prompt")
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                if (showAddForm) {
                    V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(14.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("添加自定义网页 AI 专家", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                            OutlinedTextField(
                                value = newName,
                                onValueChange = { newName = it },
                                label = { Text("名称，如 海螺 AI 视频 / Claude Web") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = newUrl,
                                onValueChange = { newUrl = it },
                                label = { Text("入口 URL，如 https://hailuoai.com/video") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = newCategory,
                                    onValueChange = { newCategory = it },
                                    label = { Text("分类") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = newCaps,
                                    onValueChange = { newCaps = it },
                                    label = { Text("擅长领域") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1.5f)
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                V5Button("取消", primary = false, onClick = { showAddForm = false }, modifier = Modifier.weight(1f))
                                V5Button(
                                    "保存专家",
                                    onClick = {
                                        if (newName.isNotBlank() && newUrl.isNotBlank()) {
                                            vm.addCustomWebExpert(newName, newUrl, newCategory, newCaps)
                                            newName = ""
                                            newUrl = ""
                                            newCaps = ""
                                            showAddForm = false
                                        } else {
                                            vm.showToastMessage("请填写名称与 URL")
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                Text(
                    "点击任意专家全屏打开网页完成登录，登录态自动持久化保存。之后在对话中直接让 Agent 外包给对应专家即可。",
                    fontSize = V5Tokens.TypeSize.caption,
                    color = V5Tokens.Colors.TextSecondary
                )

                experts.forEach { exp ->
                    V5SurfaceCard(
                        color = V5Tokens.Colors.S1,
                        padding = PaddingValues(14.dp),
                        onClick = {
                            currentLoadedUrl = exp.url
                            selectedExpertId = exp.id
                        }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(exp.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = V5Tokens.Colors.TextPrimary)
                                    Text(
                                        exp.category,
                                        fontSize = 10.sp,
                                        color = V5Tokens.Colors.Brand,
                                        modifier = Modifier
                                            .background(V5Tokens.Colors.BrandSoft, RoundedCornerShape(V5Tokens.Radius.pill))
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                    val nh = networkHealth[exp.id]
                                    if (nh != null && nh.status != "UNKNOWN") {
                                        val (netLabel, netColor) = when (nh.status) {
                                            "ONLINE" -> "${nh.latencyMs}ms" to V5Tokens.Colors.Success
                                            "SLOW" -> "${nh.latencyMs}ms 慢" to V5Tokens.Colors.Warning
                                            else -> "不可达" to V5Tokens.Colors.Danger
                                        }
                                        Text(
                                            if (nh.warmed) "⚡$netLabel" else netLabel,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = netColor,
                                            modifier = Modifier
                                                .background(netColor.copy(alpha = 0.12f), RoundedCornerShape(V5Tokens.Radius.pill))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(exp.capabilities, fontSize = V5Tokens.TypeSize.caption, color = V5Tokens.Colors.TextSecondary, maxLines = 2)
                            }
                            Spacer(Modifier.width(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    if (exp.isLoggedIn) "已登录" else "去登录",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (exp.isLoggedIn) V5Tokens.Colors.Success else V5Tokens.Colors.Warning
                                )
                                if (exp.isLoggedIn) {
                                    Text(
                                        "重置",
                                        fontSize = 11.sp,
                                        color = V5Tokens.Colors.TextSecondary,
                                        modifier = Modifier.clickable { vm.clearWebExpertLogin(exp.id) }
                                    )
                                }
                                if (exp.isCustom) {
                                    IconButton(
                                        onClick = { vm.removeCustomWebExpert(exp.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = V5Tokens.Colors.Danger, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        } else {
            // Full-screen Collaborative Browser Tab mode
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                tabs.forEachIndexed { idx, tab ->
                    val sel = idx == activeIdx
                    Surface(
                        color = if (sel) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.S1,
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        border = if (sel) BorderStroke(1.dp, V5Tokens.Colors.Brand) else null,
                        modifier = Modifier.clickable {
                            vm.container.browserManager.selectTab(idx)
                            browserWebViewRef?.loadUrl(tab.url)
                        }
                    ) {
                        Text(
                            tab.title.replace(Regex("^[\\p{So}\\p{Cn}\\s]+"), "").take(18),
                            fontSize = 12.sp,
                            color = if (sel) V5Tokens.Colors.Brand else V5Tokens.Colors.TextSecondary,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = browserUrlInput,
                    onValueChange = { browserUrlInput = it },
                    singleLine = true,
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    modifier = Modifier.weight(1f)
                )
                V5Button("访问", onClick = {
                    val normalized = if (browserUrlInput.startsWith("http")) browserUrlInput else "https://$browserUrlInput"
                    vm.container.browserManager.openAndExtractTab(normalized)
                    browserWebViewRef?.loadUrl(normalized)
                })
                V5Button("存登录态", primary = false, onClick = {
                    vm.completeBrowserLogin(curTab.id, browserUrlInput)
                })
            }
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                AndroidView(
                    factory = { c ->
                        StableInputWebView(c).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                setSupportZoom(true)
                                builtInZoomControls = true
                                displayZoomControls = false
                                userAgentString = "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"
                            }
                            webChromeClient = WebChromeClient()
                            webViewClient = WebViewClient()
                            browserWebViewRef = this
                            loadUrl(curTab.url)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

/**
 * Custom WebView that fixes the cursor-jump-to-index-0 bug (e.g. typing "yxt" -> "txy")
 * seen when hosting Chromium WebView inside Jetpack Compose AndroidView on emulators / hardware keyboards
 * whose IME sends commitText(text, newCursorPosition = 0).
 */
private class StableInputWebView(context: Context) : WebView(context) {
    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
            if (!hasFocus()) requestFocus()
        }
        return super.onTouchEvent(event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val fixedPos = if (!text.isNullOrEmpty() && newCursorPosition == 0) 1 else newCursorPosition
                return super.commitText(text, fixedPos)
            }

            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val fixedPos = if (!text.isNullOrEmpty() && newCursorPosition == 0) 1 else newCursorPosition
                return super.setComposingText(text, fixedPos)
            }
        }
    }
}
