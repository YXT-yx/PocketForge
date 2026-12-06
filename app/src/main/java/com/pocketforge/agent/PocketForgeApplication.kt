package com.pocketforge.agent

import android.app.Application
import android.content.Context
import com.pocketforge.capabilities.apkbuilder.ApkBuilderTools
import com.pocketforge.capabilities.apkbuilder.ApkInstallerVerifier
import com.pocketforge.capabilities.apkbuilder.OnDeviceApkBuildEngine
import com.pocketforge.capabilities.docresearch.AgentLiveBrowserManager
import com.pocketforge.capabilities.docresearch.DocResearchTools
import com.pocketforge.capabilities.docresearch.DocumentSuiteEngine
import com.pocketforge.capabilities.docresearch.WebAiExpertEngine
import com.pocketforge.capabilities.docresearch.WebExpertTools
import com.pocketforge.capabilities.docresearch.WebIntelligenceEngine
import com.pocketforge.capabilities.github.GitHubPlatformClient
import com.pocketforge.capabilities.github.GitHubTools
import com.pocketforge.capabilities.github.LocalGitEngine
import com.pocketforge.capabilities.guiautomator.FloatingCapsuleService
import com.pocketforge.capabilities.guiautomator.GuiAutomatorTools
import com.pocketforge.capabilities.guiautomator.PhantomVirtualDisplayEngine
import com.pocketforge.capabilities.guiautomator.ShizukuPrivilegeBridge
import com.pocketforge.capabilities.guiautomator.WirelessAdbPrivilegeEngine
import com.pocketforge.capabilities.mediastudio.MediaStudioEngine
import com.pocketforge.capabilities.mediastudio.MediaStudioTools
import com.pocketforge.core.common.ArtifactBlobStore
import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.common.SessionSandboxGcManager
import com.pocketforge.core.common.WorkspaceManager
import com.pocketforge.core.llmgateway.DynamicModelCatalogService
import com.pocketforge.core.llmgateway.MultiProviderLlmClient
import com.pocketforge.core.memory.HybridMemoryEngine
import com.pocketforge.core.memory.SleepConsolidationWorker
import com.pocketforge.core.runtime.DurableAgentLoop
import com.pocketforge.core.runtime.ToolRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    val workspace = WorkspaceManager(appContext)
    val vault = SecureVault(appContext)
    val sandboxGc = SessionSandboxGcManager(workspace, vault)
    val artifactStore = ArtifactBlobStore(workspace.artifactsDir)
    val memoryEngine = HybridMemoryEngine(appContext, workspace)
    val cloudEmbeddingClient = com.pocketforge.core.memory.CloudEmbeddingClient(vault)
    val catalogService = DynamicModelCatalogService(vault)
    val llmClient = MultiProviderLlmClient(vault)

    val apkBuildEngine = OnDeviceApkBuildEngine(workspace)
    val apkInstallerVerifier = ApkInstallerVerifier(
        appContext = appContext,
        fileUriProvider = { apkFile ->
            androidx.core.content.FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                apkFile
            )
        },
        shellRunner = { cmd ->
            if (ShizukuPrivilegeBridge.isAvailableAndGranted()) {
                ShizukuPrivilegeBridge.executePrivilegedShell(cmd)
            } else {
                -1 to "Shizuku not active"
            }
        }
    )

    val phantomVirtualEngine = PhantomVirtualDisplayEngine(appContext, workspace)
    val localGitEngine = LocalGitEngine(workspace, vault)
    val githubClient = GitHubPlatformClient(vault)
    val webEngine = WebIntelligenceEngine(appContext, vault)
    val browserManager = AgentLiveBrowserManager(webEngine, vault)
    val webExpertEngine = WebAiExpertEngine(appContext, workspace)
    val docEngine = DocumentSuiteEngine(appContext)
    val mediaEngine = MediaStudioEngine(appContext, workspace)
    val mcpClientManager = com.pocketforge.core.runtime.McpClientManager(vault)
    val remoteDeviceHub = com.pocketforge.agent.service.RemoteDeviceHubManager(appContext, vault)
    val automationStore = com.pocketforge.core.runtime.AutomationRuleStore(
        File(workspace.rootDir, "automations/rules.json")
    )

    val toolRegistry = ToolRegistry().apply {
        registerAll(ApkBuilderTools.createAll(apkBuildEngine, apkInstallerVerifier))
        registerAll(GitHubTools.createAll(localGitEngine, githubClient))
        registerAll(DocResearchTools.createAll(webEngine, docEngine))
        registerAll(WebExpertTools.createAll(webExpertEngine, browserManager))
        registerAll(MediaStudioTools.createAll(mediaEngine))
        registerAll(GuiAutomatorTools.createAll(appContext, phantomVirtualEngine))
        registerAll(com.pocketforge.agent.service.NativeDeviceOsTools.createAll(appContext))
        registerAll(com.pocketforge.agent.service.PhoneTakeoverTools.createAll(appContext))
        registerAll(com.pocketforge.agent.service.LocalHttpWebServerTools.createAll(appContext, workspace))
        registerAll(com.pocketforge.agent.service.RemoteDeviceTools.createAll(remoteDeviceHub))
        registerAll(com.pocketforge.agent.service.AutomationTools.createAll(appContext, automationStore))
    }

    val agentLoop = DurableAgentLoop(
        workspace = workspace,
        artifactStore = artifactStore,
        memoryEngine = memoryEngine,
        llmClient = llmClient,
        toolRegistry = toolRegistry,
        catalogService = catalogService,
        sandboxGc = sandboxGc
    )

    init {
        memoryEngine.cloudEmbeddingProvider = { text, isQuery ->
            if (isQuery) cloudEmbeddingClient.embedQuery(text) else cloudEmbeddingClient.embedPassage(text)
        }
        memoryEngine.dreamReflector = { sysPrompt, userPrompt ->
            val activeId = vault.getSecret(SecureVault.KEY_ACTIVE_PROFILE_ID)
            val catalog = catalogService.catalogFlow.value
            val activeProfile = catalog.find { it.id == activeId }
                ?.takeIf { !vault.getSecret(it.apiKeyAlias).isNullOrBlank() }
                ?: catalog.firstOrNull { it.enabled && !vault.getSecret(it.apiKeyAlias).isNullOrBlank() }
            if (activeProfile == null) {
                null
            } else {
                val res = llmClient.streamChatCompletion(
                    profile = activeProfile,
                    messages = listOf(
                        com.pocketforge.core.llmgateway.ChatMessagePayload(
                            role = com.pocketforge.core.llmgateway.ChatRole.SYSTEM,
                            content = sysPrompt
                        ),
                        com.pocketforge.core.llmgateway.ChatMessagePayload(
                            role = com.pocketforge.core.llmgateway.ChatRole.USER,
                            content = userPrompt
                        )
                    ),
                    tools = emptyList(),
                    sessionId = "dream_consolidation",
                    temperature = 0.2
                ) {}
                (res as? com.pocketforge.core.common.AppResult.Success)?.data?.assistantText?.trim()
            }
        }
        SleepConsolidationWorker.engineProvider = { memoryEngine }
        phantomVirtualEngine.onDemandProjectCompiler = { projDir ->
            val res = apkBuildEngine.compileAndSignProject(projDir, injectCrashProbe = true)
            res.signedApkPath?.let(::File)
        }
        agentLoop.runtimeEnvironmentProvider = {
            val wState = WirelessAdbPrivilegeEngine.stateFlow.value
            val shizukuGranted = ShizukuPrivilegeBridge.isAvailableAndGranted()
            val a11yReady = com.pocketforge.capabilities.guiautomator.PocketAccessibilityService.instanceFlow.value != null
            val vdState = phantomVirtualEngine.stateFlow.value
            buildString {
                appendLine(
                    when {
                        WirelessAdbPrivilegeEngine.isConnected() ->
                            "- **系统特权通道 (Wireless ADB / Shizuku)**: 已提权生效！内置无线调试 TLS 直连已激活 (${wState.connectHost}:${wState.connectPort} · `UID 2000 shell`)，可直接调用 `system_privilege_status` 与 `privileged_shell_exec` 执行特权命令或静默安装 APK。"
                        shizukuGranted ->
                            "- **系统特权通道 (Wireless ADB / Shizuku)**: 已提权生效！外部 Shizuku Binder 已授权 (`UID 2000 shell`)，可直接调用 `privileged_shell_exec`。"
                        else ->
                            "- **系统特权通道 (Wireless ADB / Shizuku)**: 当前未激活 (${wState.statusDetail})。"
                    }
                )
                appendLine("- **系统无障碍服务**: ${if (a11yReady) "已激活运行中" else "未开启"}")
                appendLine("- **离屏虚拟副屏**: ${if (vdState.isReady) "已挂载 Display #${vdState.displayId} (${vdState.width}×${vdState.height})" else "未就绪"}")
                val hubState = remoteDeviceHub.stateFlow.value
                if (hubState.connected && hubState.nodes.isNotEmpty()) {
                    val summary = hubState.nodes.joinToString("、") { "${it.name}(node_id=`${it.nodeId}`)" }
                    appendLine("- **多端互联设备**: 已连云中枢，在线设备：$summary（可调用 `remote_shell_exec` / `remote_file_read` / `remote_file_write` / `remote_file_edit` / `remote_file_delete` / `remote_grep_search` / `remote_desktop_screenshot` / `remote_desktop_click` / `remote_desktop_type` / `remote_desktop_hotkey` 远程操控）")
                }
            }
        }
        agentLoop.onAskUserRequested = { req ->
            runCatching {
                val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                if (nm != null) {
                    val chId = "pf_ask_user_channel"
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        val ch = android.app.NotificationChannel(
                            chId,
                            "Agent 决策确认",
                            android.app.NotificationManager.IMPORTANCE_HIGH
                        ).apply {
                            description = "当 Agent 在执行中途需要你确认方案时提醒"
                        }
                        nm.createNotificationChannel(ch)
                    }
                    val openIntent = android.content.Intent(appContext, MainActivity::class.java).apply {
                        flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                    val pi = android.app.PendingIntent.getActivity(
                        appContext,
                        req.requestId.hashCode(),
                        openIntent,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                    )
                    val firstQ = req.questions.firstOrNull()?.question.orEmpty()
                    val builder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        android.app.Notification.Builder(appContext, chId)
                    } else {
                        @Suppress("DEPRECATION")
                        android.app.Notification.Builder(appContext)
                    }
                    val notif = builder
                        .setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle("PocketForge 需要你确认：${req.title}")
                        .setContentText(firstQ.ifBlank { "点击返回对话做出选择" })
                        .setAutoCancel(true)
                        .setContentIntent(pi)
                        .build()
                    nm.notify(req.requestId.hashCode(), notif)
                }
            }
        }
        FloatingCapsuleService.boundLoop = agentLoop
        FloatingCapsuleService.boundPhantomEngine = phantomVirtualEngine
        FloatingCapsuleService.onOpenHostApp = {
            val intent = android.content.Intent(appContext, MainActivity::class.java).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            appContext.startActivity(intent)
        }
    }
}

class PocketForgeApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Track host app foreground/background so the Dynamic Island auto-hides in-app
        // and immediately appears inside the top status bar when switching out of the app.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var startedActivities = 0
            override fun onActivityStarted(activity: android.app.Activity) {
                startedActivities++
                FloatingCapsuleService.setHostAppForeground(true)
            }
            override fun onActivityStopped(activity: android.app.Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) {
                    FloatingCapsuleService.setHostAppForeground(false)
                }
            }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) {}
            override fun onActivityResumed(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
        val autoElevate = (container.vault.getSecret(SecureVault.KEY_SHIZUKU_AUTO_AUTH) ?: "true")
            .toBooleanStrictOrNull() ?: true
        ShizukuPrivilegeBridge.autoRequestEnabled = autoElevate
        WirelessAdbPrivilegeEngine.initializeAndWatch(this, autoEnabled = autoElevate)
        SleepConsolidationWorker.schedule(this)
        com.pocketforge.agent.service.AutomationSchedulerWorker.syncAllEnabledRules(
            this,
            container.automationStore.rulesFlow.value
        )

        appScope.launch {
            container.memoryEngine.initializeSeedData()
            runCatching { container.remoteDeviceHub.autoConnectIfConfigured() }
            // Sync any saved external MCP servers into live ToolRegistry on startup
            runCatching {
                container.mcpClientManager.syncAllServers(container.toolRegistry) { tools ->
                    container.agentLoop.syncDynamicToolsByPrefix(
                        com.pocketforge.core.runtime.McpClientManager.MCP_TOOL_PREFIX,
                        tools
                    )
                }
            }
            container.agentLoop.restoreLastCheckpointIfAvailable()
            container.memoryEngine.recordSecurityAudit(
                "引擎自检",
                "虚拟副屏 #${container.phantomVirtualEngine.stateFlow.value.displayId} 离屏沙盒与 AES-256 密钥库已就绪"
            )

            val starterDir = File(container.workspace.projectsDir, "FocusTimerPro")
            if (!starterDir.exists()) {
                container.apkBuildEngine.scaffoldSampleProject(
                    projectName = "FocusTimerPro",
                    packageName = "com.pocketforge.focus",
                    appTitle = "极光番茄专注钟",
                    customBodyFeature = "纯端侧直编 APK + 后台虚拟副屏零抢屏自测闭环"
                )
            }
            seedSamplePreviewAssetsIfNeeded(container)
            val knownIds = container.agentLoop.sessionsFlow.value.map { it.sessionId }.toSet()
            container.sandboxGc.scanAllStorage(knownIds, container.agentLoop.liveState.value.sessionId)
            // Background network health check + lazy warm-pool pre-warming for logged-in Web AI Experts
            runCatching {
                kotlinx.coroutines.delay(2_500L)
                container.webExpertEngine.probeAllNetworksAndWarmPool(warmLoggedIn = true)
            }
        }
    }

    private suspend fun seedSamplePreviewAssetsIfNeeded(c: AppContainer) {
        val sampleImg = File(c.workspace.mediaOutputDir, "PocketForge_Studio_Poster.png")
        if (!sampleImg.exists()) {
            runCatching {
                val bmp = android.graphics.Bitmap.createBitmap(960, 540, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                canvas.drawColor(android.graphics.Color.parseColor("#0B0F19"))
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.parseColor("#7C6CFF")
                    textSize = 42f
                    isFakeBoldText = true
                }
                canvas.drawText("POCKETFORGE STUDIO V5", 72f, 180f, paint)
                paint.color = android.graphics.Color.parseColor("#22C55E")
                paint.textSize = 28f
                canvas.drawText("On-Device APK · VirtualDisplay · Rich Vector PDF", 72f, 260f, paint)
                paint.color = android.graphics.Color.parseColor("#F8FAFC")
                paint.textSize = 24f
                canvas.drawText("电子凭证编号: PF-2026-88901 · 双指缩放或点击提取 OCR 文字", 72f, 350f, paint)
                sampleImg.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 95, it) }
                bmp.recycle()
            }
        }

        val samplePdf = File(c.workspace.documentsDir, "PocketForge_Architecture_2026.pdf")
        // Upgrade old plain-text seed PDF (< 8 KB) to full rich vector typeset PDF
        if (!samplePdf.exists() || samplePdf.length() < 8_000L) {
            val richPdfMarkdown = """
                ```kpi
                渲染帧耗时 (P50) | 5.0 ms | -64%
                混合记忆检索 | 1.4 ms | RRF 重排
                上下文压缩率 | 78% | 零事实丢失
                离屏主屏干扰 | 0 次 | 物理隔离
                ```

                > [!IMPORTANT] 架构设计总纲
                > **掌上智造 PocketForge** 在单部 Android 设备内闭环完成 `代码编译签名`、`离屏虚拟屏操控`、`多源情报深研` 与 **矢量富排版正式文档交付**，无需依赖外部容器或云端沙箱。

                # 一、端侧六大专职模型路由矩阵

                系统通过动态拉取 `/models` 目录自动推断上下文窗口、视觉多模态与推理能力，并为不同子智能体绑定最优算力槽位：

                | 专职角色槽位 | 默认绑定模型 | 上下文窗口 | 首字响应 | 核心职责说明 |
                | --- | --- | --- | --- | --- |
                | 主控编排大脑 | DeepSeek V4.1 Flash | 1000K | 238 ms | 复杂任务拆解、工具调度与自检闭环 |
                | 端侧工程编码 | Kimi K3.1 Pro | 256K | 310 ms | 编写源码、资源布局与构建排错 |
                | 虚拟屏视觉领航 | Claude Haiku 5.5 | 200K | 190 ms | 离屏副屏 Set-of-Mark 视觉定位 |
                | 多源深研分析师 | GLM-5.3 Pro | 256K | 265 ms | 全网检索交叉核验与富文档撰写 |
                | 上下文压缩专员 | GLM-5.3 Flash | 256K | 145 ms | 里程碑无损摘要与 L2 记忆归档 |

                ```chart
                type: bar
                title: 各专职角色首字响应延迟对比
                unit: ms
                主控大脑 | 238
                工程编码 | 310
                视觉领航 | 190
                深研分析 | 265
                压缩专员 | 145
                ```

                # 二、离屏虚拟副屏与安全门禁机制

                - [x] **零抢屏后台执行**：基于 `DisplayManager.createVirtualDisplay` 创建独立离屏表面，用户前台聊天娱乐互不干扰。
                - [x] **硬件级隐私断流**：检测到支付或 6 位口令框时立即切断 AI 截屏流，转交人工安全接管。
                - [x] **双仓沙箱垃圾回收**：自动分离正式交付物（`deliverables/`）与编译临时缓存（`residuals/`）。

                ```kotlin
                val virtualDisplay = displayManager.createVirtualDisplay(
                    "PocketForge-Phantom", 1080, 2400, 420,
                    imageReader.surface, VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                )
                ```

                ![端侧视觉工作台实拍凭证](PocketForge_Studio_Poster.png)
            """.trimIndent()

            c.docEngine.generatePdfReport(
                outputFile = samplePdf,
                title = "掌上智造 V5 · 端侧自主智能体架构白皮书",
                bodyContent = richPdfMarkdown,
                subtitle = "涵盖离屏虚拟副屏、六角色模型路由、混合记忆与原生矢量富排版引擎",
                baseDir = c.workspace.rootDir
            )
        }

        val sampleXlsx = File(c.workspace.documentsDir, "Agent_Model_Benchmark_2026.xlsx")
        if (!sampleXlsx.exists()) {
            c.docEngine.generateXlsxSpreadsheet(
                sampleXlsx,
                "模型路由性能对比",
                listOf(
                    listOf("专职角色槽", "绑定模型", "窗口上限", "计费倍率", "平均首字延迟"),
                    listOf("主控编排大脑", "DeepSeek V4.1 Flash", "1000K", "1.0x", "238ms"),
                    listOf("端侧工程编码", "Kimi K3.1 Pro", "256K", "1.5x", "310ms"),
                    listOf("虚拟屏视觉领航", "Claude Haiku 5.5", "200K", "0.5x", "190ms"),
                    listOf("上下文压缩专员", "GLM-5.3 Flash", "256K", "0.2x", "145ms")
                )
            )
        }

        val sampleDocx = File(c.workspace.documentsDir, "Deep_Research_Report_2026.docx")
        if (!sampleDocx.exists() || sampleDocx.length() < 2_200L) {
            c.docEngine.generateDocxDocument(
                outputFile = sampleDocx,
                title = "2026 移动端自主智能体深研报告",
                subtitle = "PocketForge V5 结构化 Word 交付样本",
                markdownBody = """
                    # 一、核心设计理念
                    > [!NOTE] 零抢屏体验准则
                    > 所有手机自动化操作均在独立 `VirtualDisplay` 离屏执行，绝不抢占用户物理主屏幕。

                    | 对比维度 | 传统无障碍脚本 | PocketForge 离屏副屏 |
                    | --- | --- | --- |
                    | 前台屏幕占用 | 强行抢占主屏 | 后台静默零打扰 |
                    | 密码框防窥 | 无保护 | 硬件级断流接管 |

                    # 二、四层混合记忆架构
                    结合端侧 **256 维稠密向量** 与 `SQLite FTS` 全文检索 RRF 重排，平均检索延迟低于 `1.5ms`。
                """.trimIndent()
            )
        }

        val samplePptx = File(c.workspace.documentsDir, "PocketForge_Product_Deck_2026.pptx")
        if (!samplePptx.exists()) {
            c.docEngine.generatePptxPresentation(
                outputFile = samplePptx,
                title = "掌上智造 PocketForge V5 产品架构汇报",
                subtitle = "纯端侧自主智能体 · 离屏副屏 · 富文档与原生 PPT 工坊",
                theme = "obsidian",
                baseDir = c.workspace.rootDir,
                slidesMarkdown = """
                    # 核心执行指标看板
                    ```kpi
                    APK 端侧编译 | 538 ms | 16KB 对齐
                    主屏渲染帧率 | 60 fps | P50 5ms
                    混合记忆召回 | 1.4 ms | RRF 重排
                    前台抢屏打扰 | 0 次 | 离屏隔离
                    ```
                    - 无需外部 Linux 容器即可闭环编译、签名与自动化实测
                    - 支持 PDF / PPTX / Word / Excel 全套商业级原生交付
                    > note: 第一页核心展示端侧硬核工程指标，突出零云端沙箱依赖与零抢屏体验。
                    ---
                    # 六角色模型路由延迟实测
                    ```chart
                    type: bar
                    title: 子智能体首字响应延迟对比
                    unit: ms
                    主控大脑 | 238
                    工程编码 | 310
                    视觉领航 | 190
                    深研分析 | 265
                    压缩专员 | 145
                    ```
                    - 动态拉取服务商 `/models` 自动识别多模态与上下文上限
                    - 高频轻量压缩任务交由 0.2x 低成本 Flash 模型分担
                    > note: 结合柱状图说明分角色模型路由同时兼顾推理深度与 Token 成本控制。
                    ---
                    # 手机操控架构代际对比
                    ## 传统无障碍抢屏方案
                    - 强行接管物理主屏幕，打断用户当前操作
                    - 缺乏密码与支付页面硬件级视觉断流保护
                    - 过程截图与临时编译产物散落混乱
                    ## PocketForge 离屏副屏方案
                    - 独立 VirtualDisplay 后台静默运行目标应用
                    - 识别口令框毫秒级熔断截屏流并提示人工接管
                    - 交付资产与中间缓存双仓隔离自动垃圾回收
                    > [!IMPORTANT] 核心壁垒
                    > 真正把手机端 AI 从「抢屏幕的玩具脚本」升级为「后台静默协同的生产力工作站」。
                    > note: 通过双栏对比直观呈现离屏虚拟屏相对传统方案的体验优势。
                """.trimIndent()
            )
        }

        val sampleMp4 = File(c.workspace.mediaOutputDir, "VirtualScreen_Highlight_Demo.mp4")
        if (!sampleMp4.exists()) {
            generateSampleMp4Clip(sampleMp4)
        }
    }

    private fun generateSampleMp4Clip(outFile: File) {
        runCatching {
            val width = 640
            val height = 360
            val format = android.media.MediaFormat.createVideoFormat(android.media.MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(android.media.MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(android.media.MediaFormat.KEY_BIT_RATE, 1_200_000)
                setInteger(android.media.MediaFormat.KEY_FRAME_RATE, 15)
                setInteger(android.media.MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val encoder = android.media.MediaCodec.createEncoderByType(android.media.MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, android.media.MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = encoder.createInputSurface()
            encoder.start()

            val muxer = android.media.MediaMuxer(outFile.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val bufferInfo = android.media.MediaCodec.BufferInfo()
            var trackIndex = -1
            var muxerStarted = false

            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 28f
                isFakeBoldText = true
            }

            fun drain(endOfStream: Boolean) {
                if (endOfStream) encoder.signalEndOfInputStream()
                while (true) {
                    val status = encoder.dequeueOutputBuffer(bufferInfo, 10_000L)
                    if (status == android.media.MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (!endOfStream) break
                    } else if (status == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        trackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    } else if (status >= 0) {
                        val encoded = encoder.getOutputBuffer(status)
                        if (encoded != null && bufferInfo.size > 0 && muxerStarted) {
                            encoded.position(bufferInfo.offset)
                            encoded.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, encoded, bufferInfo)
                        }
                        encoder.releaseOutputBuffer(status, false)
                        if ((bufferInfo.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }

            for (frame in 0 until 30) {
                val c = inputSurface.lockCanvas(null)
                c.drawColor(android.graphics.Color.rgb(11, 15, 25))
                paint.color = android.graphics.Color.rgb(99, 102, 241)
                c.drawRect(40f + frame * 12f, 230f, 160f + frame * 12f, 260f, paint)
                paint.color = android.graphics.Color.WHITE
                c.drawText("PocketForge Media3 Demo · Frame #${frame + 1}/30", 42f, 120f, paint)
                paint.color = android.graphics.Color.rgb(16, 185, 129)
                c.drawText("Off-Screen VirtualDisplay Automated Run", 42f, 175f, paint)
                inputSurface.unlockCanvasAndPost(c)
                drain(false)
                Thread.sleep(20)
            }
            drain(true)
            encoder.stop()
            encoder.release()
            inputSurface.release()
            if (muxerStarted) muxer.stop()
            muxer.release()
        }
    }
}
