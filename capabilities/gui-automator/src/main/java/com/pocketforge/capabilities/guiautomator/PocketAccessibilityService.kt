package com.pocketforge.capabilities.guiautomator

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.llmgateway.ImageInlinePayload
import com.pocketforge.core.runtime.AgentTool
import com.pocketforge.core.runtime.ToolExecutionContext
import com.pocketforge.core.runtime.ToolOutput
import com.pocketforge.core.runtime.buildToolSchema
import com.pocketforge.core.runtime.optInt
import com.pocketforge.core.runtime.optString
import com.pocketforge.core.runtime.reqString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume

data class SomUiElement(
    val markId: Int,
    val className: String,
    val text: String,
    val contentDesc: String,
    val viewId: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean
)

/**
 * Tri-Modal System Accessibility Service + Set-of-Mark (SoM) Visual Annotator.
 * Enables cross-app GUI automation across WeChat, Browsers, Settings, and newly built APKs!
 */
class PocketAccessibilityService : AccessibilityService() {

    companion object {
        private val _instanceFlow = MutableStateFlow<PocketAccessibilityService?>(null)
        val instanceFlow: StateFlow<PocketAccessibilityService?> = _instanceFlow.asStateFlow()

        private val _foregroundPackage = MutableStateFlow("")
        val foregroundPackage: StateFlow<String> = _foregroundPackage.asStateFlow()

        @Volatile
        var latestElements: List<SomUiElement> = emptyList()
            private set

        private val HIGH_RISK_UI_KEYWORDS = listOf(
            "确认支付", "立即支付", "去支付", "付款", "免密支付", "先用后付",
            "输入密码", "支付密码", "指纹支付", "人脸支付",
            "转账", "提现", "提交订单", "立即下单", "验证码", "短信验证",
            "确认删除", "彻底删除", "删除账号", "注销账号", "格式化", "恢复出厂", "卸载"
        )

        fun detectHighRiskKeyword(text: String): String? =
            HIGH_RISK_UI_KEYWORDS.firstOrNull { text.contains(it, ignoreCase = true) }
    }

    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        _instanceFlow.value = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.packageName?.toString()?.takeIf { it.isNotBlank() }?.let {
            _foregroundPackage.value = it
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        _instanceFlow.value = null
        screenshotExecutor.shutdown()
        super.onDestroy()
    }

    fun dumpInteractiveNodes(): Pair<List<SomUiElement>, Boolean> {
        val root = rootInActiveWindow ?: return (emptyList<SomUiElement>() to false)
        val collected = ArrayList<SomUiElement>(64)
        var markCounter = 1
        var hasPaymentOrPasswordGuard = false

        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null || !node.isVisibleToUser || markCounter > 75) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val txt = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (node.isPassword || HIGH_RISK_UI_KEYWORDS.any { txt.contains(it) || desc.contains(it) }) {
                hasPaymentOrPasswordGuard = true
            }

            val interactive = node.isClickable || node.isEditable || node.isScrollable || node.isCheckable
            if (rect.width() > 8 && rect.height() > 8 && (interactive || txt.isNotEmpty() || desc.isNotEmpty())) {
                collected += SomUiElement(
                    markId = markCounter++,
                    className = node.className?.toString()?.substringAfterLast('.') ?: "View",
                    text = txt,
                    contentDesc = desc,
                    viewId = node.viewIdResourceName?.substringAfterLast('/') ?: "",
                    bounds = rect,
                    clickable = node.isClickable,
                    editable = node.isEditable,
                    scrollable = node.isScrollable
                )
            }
            for (i in 0 until node.childCount) {
                traverse(node.getChild(i))
            }
        }
        traverse(root)
        latestElements = collected
        return collected to hasPaymentOrPasswordGuard
    }

    suspend fun captureAnnotatedSomScreen(): ImageInlinePayload? = withTimeoutOrNull(5_000L) {
        val elements = latestElements
        val rawBitmap = suspendCancellableCoroutine<Bitmap?> { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val hwBmp = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                        val softBmp = hwBmp?.copy(Bitmap.Config.ARGB_8888, true)
                        screenshot.hardwareBuffer.close()
                        hwBmp?.recycle()
                        if (cont.isActive) cont.resume(softBmp)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            )
        } ?: return@withTimeoutOrNull null

        withContext(Dispatchers.Default) {
            val canvas = Canvas(rawBitmap)
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 4f
                color = Color.rgb(16, 185, 129)
            }
            val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.argb(230, 15, 23, 42)
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(56, 189, 248)
                textSize = 26f
                isFakeBoldText = true
            }

            for (el in elements.filter { it.clickable || it.editable }) {
                canvas.drawRect(el.bounds, boxPaint)
                val tag = "#${el.markId}"
                val tw = textPaint.measureText(tag)
                val bx = el.bounds.left.toFloat().coerceAtLeast(4f)
                val by = el.bounds.top.toFloat().coerceAtLeast(32f)
                canvas.drawRect(bx, by - 30f, bx + tw + 14f, by + 4f, badgeBgPaint)
                canvas.drawText(tag, bx + 7f, by - 4f, textPaint)
            }

            val maxEdge = 1280
            val scale = minOf(1f, maxEdge.toFloat() / maxOf(rawBitmap.width, rawBitmap.height))
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    rawBitmap,
                    (rawBitmap.width * scale).toInt(),
                    (rawBitmap.height * scale).toInt(),
                    true
                )
            } else rawBitmap

            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 78, baos)
            if (scaled !== rawBitmap) scaled.recycle()
            rawBitmap.recycle()
            ImageInlinePayload(
                mimeType = "image/jpeg",
                base64Data = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            )
        }
    }

    suspend fun performMarkAction(markId: Int, actionType: String, inputText: String = ""): String {
        val target = latestElements.find { it.markId == markId }
            ?: return "未找到编号 [#$markId] 控件，请先重新调用 `gui_capture_som_screen`。"

        val cx = target.bounds.exactCenterX()
        val cy = target.bounds.exactCenterY()

        return when (actionType.lowercase()) {
            "click" -> {
                val ok = dispatchTapOrSwipe(cx, cy, cx, cy, 80L)
                "已点击控件 [#$markId] (${target.text.ifBlank { target.contentDesc }}) @ (${cx.toInt()}, ${cy.toInt()}) -> $ok"
            }
            "long_click" -> {
                val ok = dispatchTapOrSwipe(cx, cy, cx, cy, 650L)
                "已长按控件 [#$markId] -> $ok"
            }
            "set_text" -> {
                val filled = setNodeTextByBounds(target.bounds, inputText)
                "已向输入框 [#$markId] 填入文本 `$inputText` -> $filled"
            }
            else -> "不支持的节点操作类型: $actionType"
        }
    }

    suspend fun dispatchTapOrSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 220L
    ): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(40L, 3000L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )
        if (!dispatched && cont.isActive) cont.resume(false)
    }

    private fun setNodeTextByBounds(targetBounds: Rect, text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        var applied = false
        fun search(node: AccessibilityNodeInfo?) {
            if (node == null || applied) return
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r == targetBounds && node.isEditable) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                applied = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                return
            }
            for (i in 0 until node.childCount) search(node.getChild(i))
        }
        search(root)
        return applied
    }
}

enum class ShizukuBridgeStatus {
    NOT_RUNNING,
    RUNNING_UNGRANTED,
    GRANTED
}

/**
 * Shizuku Non-Root Privileged Binder Bridge (Android 11+ Wireless Debugging one-tap activation).
 * Supports both Automatic Elevation (auto-detects Shizuku binder & prompts once, then auto-elevates silently)
 * and Manual-Only Mode controlled from Settings.
 */
object ShizukuPrivilegeBridge {
    @Volatile
    var autoRequestEnabled: Boolean = true

    @Volatile
    private var autoPromptedThisSession: Boolean = false

    private val _statusFlow = MutableStateFlow(ShizukuBridgeStatus.NOT_RUNNING)
    val statusFlow: StateFlow<ShizukuBridgeStatus> = _statusFlow.asStateFlow()

    init {
        runCatching {
            Shizuku.addBinderReceivedListenerSticky {
                refreshStatus(allowAutoPrompt = autoRequestEnabled)
            }
            Shizuku.addBinderDeadListener {
                _statusFlow.value = ShizukuBridgeStatus.NOT_RUNNING
            }
            Shizuku.addRequestPermissionResultListener { _, _ ->
                refreshStatus(allowAutoPrompt = false)
            }
        }
        refreshStatus(allowAutoPrompt = false)
    }

    fun refreshStatus(allowAutoPrompt: Boolean = false): ShizukuBridgeStatus {
        if (WirelessAdbPrivilegeEngine.isConnected()) {
            _statusFlow.value = ShizukuBridgeStatus.GRANTED
            return ShizukuBridgeStatus.GRANTED
        }
        val current = runCatching {
            if (!Shizuku.pingBinder()) {
                ShizukuBridgeStatus.NOT_RUNNING
            } else if (Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                ShizukuBridgeStatus.GRANTED
            } else {
                if (allowAutoPrompt && !autoPromptedThisSession) {
                    autoPromptedThisSession = true
                    runCatching { Shizuku.requestPermission(1001) }
                }
                ShizukuBridgeStatus.RUNNING_UNGRANTED
            }
        }.getOrDefault(ShizukuBridgeStatus.NOT_RUNNING)
        _statusFlow.value = current
        return current
    }

    fun isAvailableAndGranted(): Boolean {
        if (WirelessAdbPrivilegeEngine.isConnected()) return true
        val st = refreshStatus(allowAutoPrompt = autoRequestEnabled)
        return st == ShizukuBridgeStatus.GRANTED
    }

    fun requestPermissionIfPossible(): String = runCatching {
        if (WirelessAdbPrivilegeEngine.isConnected()) {
            refreshStatus(false)
            "内置无线调试特权通道 (UID 2000) 已自动提权生效！"
        } else if (!Shizuku.pingBinder()) {
            refreshStatus(false)
            "尚未检测到特权通道：你可以直接在下方完成一次「无线调试配对」，此后只要打开系统无线调试就会全自动无感提权！"
        } else if (Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            refreshStatus(false)
            "Shizuku 已完成授权，静默安装与跨屏特权通道已生效！"
        } else {
            Shizuku.requestPermission(1001)
            "已向 Shizuku 发起授权弹窗请求，请在弹窗中点击「允许」。"
        }
    }.getOrElse { "特权状态检查异常: ${it.message}" }

    @Suppress("DEPRECATION")
    suspend fun executePrivilegedShell(command: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        // Priority 1: Built-in Wireless Debugging Auto-Elevated TLS Shell (zero external Shizuku app needed!)
        if (WirelessAdbPrivilegeEngine.isConnected() ||
            (WirelessAdbPrivilegeEngine.autoElevateEnabled && WirelessAdbPrivilegeEngine.tryAutoElevateSilently())
        ) {
            val res = WirelessAdbPrivilegeEngine.executeShell(command)
            if (res.first != -1 || !res.second.contains("未连接")) {
                return@withContext res
            }
        }

        // Priority 2: External Shizuku Binder fallback
        if (!isAvailableAndGranted()) {
            return@withContext (-1 to "无线调试/Shizuku 特权未就绪")
        }
        runCatching {
            val newProcMethod = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
            val proc = newProcMethod.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            val stdout = proc.inputStream.bufferedReader().readText()
            val stderr = proc.errorStream.bufferedReader().readText()
            val code = proc.waitFor()
            code to (stdout + if (stderr.isNotBlank()) "\n$stderr" else "").trim()
        }.getOrElse { e ->
            -1 to "特权命令执行异常: ${e.message}"
        }
    }
}

object GuiAutomatorTools {
    fun createAll(
        appContext: android.content.Context?,
        phantomEngine: PhantomVirtualDisplayEngine? = null
    ): List<AgentTool> = listOf(
        object : AgentTool {
            override val name = "phantom_virtual_launch_app"
            override val category = "Phantom Virtual Screen"
            override val description = "在后台独立离屏虚拟屏幕 (VirtualDisplay) 中静默启动目标应用或刚编译签名的 APK，完全不抢占用户的物理主屏幕！"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("package_name", "目标应用包名，如 com.pocketforge.focus 或 com.tencent.mm", required = true)
                stringParam("label", "展示在虚拟副屏小窗标题栏的任务说明")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val pkg = args.reqString("package_name")
                val label = args.optString("label", pkg)
                val engine = phantomEngine ?: return ToolOutput(false, "虚拟副屏引擎未初始化")
                val msg = engine.launchPackageInVirtualDisplay(pkg, label)
                val frame = engine.captureFrameForLlm()
                return ToolOutput(true, msg, attachedImages = listOfNotNull(frame))
            }
        },
        object : AgentTool {
            override val name = "phantom_virtual_set_orientation"
            override val category = "Phantom Virtual Screen"
            override val description = "切换后台离屏虚拟屏幕方向：auto 按目标应用 manifest 自动识别，portrait 强制 720×1440，landscape 强制 1440×720。宽屏应用或网页在竖屏虚拟屏中留白时立即调用即可适配。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("orientation", "auto / portrait / landscape", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val engine = phantomEngine ?: return ToolOutput(false, "虚拟副屏引擎未初始化")
                val mode = when (args.reqString("orientation").lowercase()) {
                    "landscape", "横屏" -> VirtualScreenOrientation.LANDSCAPE
                    "portrait", "竖屏" -> VirtualScreenOrientation.PORTRAIT
                    else -> VirtualScreenOrientation.AUTO
                }
                val msg = engine.setOrientationMode(mode)
                return ToolOutput(true, msg, attachedImages = listOfNotNull(engine.captureFrameForLlm()))
            }
        },
        object : AgentTool {
            override val name = "phantom_virtual_screenshot"
            override val category = "Phantom Virtual Screen"
            override val description = "刷新并获取后台离屏虚拟屏幕的最新带标尺截图与多源控件/OCR文字索引（不执行任何点击）。当页面刚加载动画中或不确定弹窗是否已消失时调用。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {}

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val engine = phantomEngine ?: return ToolOutput(false, "虚拟副屏引擎未初始化")
                val msg = engine.refreshLiveVirtualScreenSnapshot()
                return ToolOutput(true, msg, attachedImages = listOfNotNull(engine.captureFrameForLlm()))
            }
        },
        object : AgentTool {
            override val name = "phantom_virtual_tap"
            override val category = "Phantom Virtual Screen"
            override val description = "向后台离屏虚拟屏幕注入精准点击事件（绝不干扰物理主屏幕），并返回最新带标尺截图与元素树。优先传 `mark_id` 直接命中 `[#N]` 控件中心；若点击截图中未标号图标（如弹窗右上角或正下方的圆形 `×` 关闭图标），请严格对照截图顶部 X 标尺与左侧 Y 标尺传像素 `x`/`y`。内置高危风控拦截：遇到提交订单、支付、免密支付、先用后付、密码、验证码等自动暂停并要求交由用户接管。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                intParam("mark_id", "推荐优先使用：直接传入元素树或截图上的编号（如 3 表示点击 [#3] 中心），传此项时无需手算 x/y")
                intParam("x", "虚拟屏像素 X 坐标 (对照截图顶部标尺 0..当前虚拟屏宽度)")
                intParam("y", "虚拟屏像素 Y 坐标 (对照截图左侧标尺 0..当前虚拟屏高度)")
                stringParam("note", "动作说明，如 点击[#1]关闭广告弹窗 或 点击搜索框")
                booleanParam("user_confirmed_risk", "仅当用户已在接管交互中明确批准该风险操作时传 true，默认 false")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val engine = phantomEngine ?: return ToolOutput(false, "虚拟副屏引擎未初始化")
                val markId = args.optInt("mark_id", -1)
                val note = args.optString("note", "虚拟屏点击")
                val confirmed = args["user_confirmed_risk"]?.toString()?.trim()?.lowercase() == "true"
                val nodeLabel = if (markId > 0) {
                    engine.stateFlow.value.somNodes.firstOrNull { it.markId == markId }?.text.orEmpty()
                } else ""
                val riskHit = PocketAccessibilityService.detectHighRiskKeyword("$note $nodeLabel")
                if (riskHit != null && !confirmed) {
                    return ToolOutput(
                        false,
                        "[RISK_TAKEOVER_REQUIRED] 虚拟副屏高危拦截：动作「$note $nodeLabel」触发风险词「$riskHit」。请立即调用 `phantom_virtual_handoff_to_user` 将应用拉到主屏交由用户本人核对操作，再调用 `ask_user_question` 等待用户点「我已操作完成，切回后台继续」。"
                    )
                }
                val msg = engine.injectTapInVirtualDisplay(
                    x = args.optInt("x", 360),
                    y = args.optInt("y", 720),
                    actionNote = note,
                    markId = markId
                )
                return ToolOutput(true, msg, attachedImages = listOfNotNull(engine.captureFrameForLlm()))
            }
        },
        object : AgentTool {
            override val name = "phantom_virtual_open_url"
            override val category = "Phantom Virtual Screen"
            override val description = "在后台离屏虚拟屏幕内打开真实交互网页沙盒，并返回网页渲染截图。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.DEEP_RESEARCHER)
            override val parametersSchema = buildToolSchema {
                stringParam("url", "目标网页链接，如 https://news.ycombinator.com", required = true)
                stringParam("title", "虚拟副屏窗口标题")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val engine = phantomEngine ?: return ToolOutput(false, "虚拟副屏引擎未初始化")
                val msg = engine.launchWebUrlInVirtualDisplay(
                    url = args.reqString("url"),
                    title = args.optString("title", "离屏网页沙盒")
                )
                return ToolOutput(true, msg, attachedImages = listOfNotNull(engine.captureFrameForLlm()))
            }
        },
        object : AgentTool {
            override val name = "phantom_virtual_input_text"
            override val category = "Phantom Virtual Screen"
            override val description = "向后台离屏虚拟屏幕内的已聚焦输入框填入中英文文本（支持可选自动回车搜索），并返回最新虚拟屏画面。注意：调用前请确保已点击目标输入框使其进入输入状态；在淘宝/美团/浏览器搜索框输入关键词时建议传 `submit=true` 直接触发搜索（若页面未跳转再点击右上角「搜索」按钮）。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("text", "需要填入输入框的文本内容（支持中文、英文、数字）", required = true)
                booleanParam("submit", "填入后是否立即发送回车/搜索键 (KEYCODE_ENTER)，搜索商品时建议传 true，默认 false")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val engine = phantomEngine ?: return ToolOutput(false, "虚拟副屏引擎未初始化")
                val submit = args["submit"]?.toString()?.trim()?.lowercase() == "true"
                val msg = engine.injectTextInVirtualDisplay(args.reqString("text"), submitEnter = submit)
                return ToolOutput(true, msg, attachedImages = listOfNotNull(engine.captureFrameForLlm()))
            }
        },
        object : AgentTool {
            override val name = "phantom_virtual_swipe"
            override val category = "Phantom Virtual Screen"
            override val description = "在后台离屏虚拟屏幕内执行平滑滑动翻页手势（使用当前虚拟屏坐标系）。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                intParam("start_x", "起点 X (0..当前虚拟屏宽度)", required = true)
                intParam("start_y", "起点 Y (0..当前虚拟屏高度)", required = true)
                intParam("end_x", "终点 X (0..当前虚拟屏宽度)", required = true)
                intParam("end_y", "终点 Y (0..当前虚拟屏高度)", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val engine = phantomEngine ?: return ToolOutput(false, "虚拟副屏引擎未初始化")
                val msg = engine.injectSwipeInVirtualDisplay(
                    startX = args.optInt("start_x", 360),
                    startY = args.optInt("start_y", 1050),
                    endX = args.optInt("end_x", 360),
                    endY = args.optInt("end_y", 350)
                )
                return ToolOutput(true, msg, attachedImages = listOfNotNull(engine.captureFrameForLlm()))
            }
        },
        object : AgentTool {
            override val name = "phantom_virtual_back"
            override val category = "Phantom Virtual Screen"
            override val description = "在后台离屏虚拟屏幕内执行「返回上一页 (BACK)」按键（不影响物理主屏幕），并返回最新虚拟屏画面。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {}

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val engine = phantomEngine ?: return ToolOutput(false, "虚拟副屏引擎未初始化")
                val msg = engine.pressBackInVirtualDisplay()
                return ToolOutput(true, msg, attachedImages = listOfNotNull(engine.captureFrameForLlm()))
            }
        },
        object : AgentTool {
            override val name = "phantom_virtual_handoff_to_user"
            override val category = "Phantom Virtual Screen"
            override val description = "当后台虚拟副屏遇到需要用户亲自处理的风险或验证环节（支付、下单确认、输入密码、验证码、滑块、登录）时，暂停后台操作并一键将目标应用拉到用户主屏交由用户操作；用户操作完毕后可无缝切回后台虚拟副屏继续执行。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)
            override val parametersSchema = buildToolSchema {
                stringParam("reason", "需要用户主屏接管的清晰原因，如：已进入淘宝确认订单页，请核对价格与收货地址并完成支付", required = true)
                booleanParam("bring_to_main_screen", "是否将目标应用自动拉到物理主屏前台，默认 true")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val engine = phantomEngine ?: return ToolOutput(false, "虚拟副屏引擎未初始化")
                val reason = args.reqString("reason")
                val bring = args["bring_to_main_screen"]?.toString()?.trim()?.lowercase() != "false"
                val msg = engine.handoffToMainScreenForUser(reason, bring)
                return ToolOutput(true, msg)
            }
        },
        object : AgentTool {
            override val name = "gui_capture_som_screen"
            override val category = "GUI Agent"
            override val description = "截取手机当前实时画面，自动叠加 Set-of-Mark ([#1]..[#N]) 交互控件编号与结构化控件树，用于精准跨 App 操作。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {}

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val svc = PocketAccessibilityService.instanceFlow.value
                    ?: return ToolOutput(
                        false,
                        "无障碍服务 `PocketAccessibilityService` 尚未开启。请引导用户在「左上角菜单 ☰ -> 设置与密钥 -> 权限与安全审计」一键开启无障碍服务。"
                    )
                val (elements, hitSensitiveGuard) = svc.dumpInteractiveNodes()
                val somImage = svc.captureAnnotatedSomScreen()

                val textTree = buildString {
                    appendLine("### 当前前台包名: `${PocketAccessibilityService.foregroundPackage.value}`")
                    if (hitSensitiveGuard) {
                        appendLine("⚠️ **[安全护栏预警] 当前屏幕检测到支付/密码/高危确认元素，严禁自动点击提交，请暂停并交由用户本人操作！**")
                    }
                    appendLine("#### 可交互 Set-of-Mark 控件索引 (共 ${elements.size} 项)：")
                    elements.forEach { el ->
                        val flags = buildList {
                            if (el.clickable) add("CLICK")
                            if (el.editable) add("EDIT")
                            if (el.scrollable) add("SCROLL")
                        }.joinToString(",")
                        val label = listOf(el.text, el.contentDesc, el.viewId).filter { it.isNotBlank() }.joinToString(" / ")
                        appendLine("[#${el.markId}] (${el.className} | $flags) bounds=${el.bounds.toShortString()} -> $label")
                    }
                }
                return ToolOutput(
                    success = true,
                    text = textTree,
                    attachedImages = listOfNotNull(somImage)
                )
            }
        },
        object : AgentTool {
            override val name = "gui_perform_node_action"
            override val category = "GUI Agent"
            override val description = "对 Set-of-Mark 编号控件执行点击 (click)、长按 (long_click) 或文本输入 (set_text)，或执行系统全局导航 (back/home/recents/notifications/quick_settings)。内置风险接管护栏：遇到支付、密码、转账、下单、删除、卸载等高危按钮会自动拦截并要求弹出用户接管交互。"
            override val riskLevel = RiskLevel.MODERATE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam(
                    "action",
                    "动作类型",
                    required = true,
                    enumValues = listOf("click", "long_click", "set_text", "back", "home", "recents", "notifications", "quick_settings")
                )
                intParam("mark_id", "Set-of-Mark 控件编号 (如 5)")
                stringParam("input_text", "当 action=set_text 时填入的文本")
                booleanParam("user_confirmed_risk", "仅当用户已在接管交互中明确批准该风险操作时传 true，默认 false")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val svc = PocketAccessibilityService.instanceFlow.value
                    ?: return ToolOutput(false, "无障碍服务未开启。")
                return when (val act = args.reqString("action").lowercase()) {
                    "back" -> {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        ToolOutput(true, "已执行系统返回键 (BACK)")
                    }
                    "home" -> {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                        ToolOutput(true, "已返回手机桌面 (HOME)")
                    }
                    "recents" -> {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                        ToolOutput(true, "已打开最近任务视图 (RECENTS)")
                    }
                    "notifications" -> {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                        ToolOutput(true, "已展开系统通知栏 (NOTIFICATIONS)")
                    }
                    "quick_settings" -> {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                        ToolOutput(true, "已展开系统快捷控制中心 (QUICK_SETTINGS)")
                    }
                    else -> {
                        val targetId = args.optInt("mark_id", -1)
                        val confirmed = args["user_confirmed_risk"]?.toString()?.trim()?.lowercase() == "true"
                        val targetElem = PocketAccessibilityService.latestElements.firstOrNull { it.markId == targetId }
                        val combinedLabel = "${targetElem?.text.orEmpty()} ${targetElem?.contentDesc.orEmpty()}"
                        val riskHit = PocketAccessibilityService.detectHighRiskKeyword(combinedLabel)
                        if (riskHit != null && !confirmed) {
                            return ToolOutput(
                                false,
                                "[RISK_TAKEOVER_REQUIRED] 安全接管拦截：控件 #$targetId（$combinedLabel）触发高危关键词「$riskHit」。请立即暂停自动点击，调用 `ask_user_question` 弹出风险接管交互卡片（提供「本人手动接管操作」或「明确授权 Loom 继续点击」），切勿擅自执行。"
                            )
                        }
                        val res = svc.performMarkAction(
                            markId = targetId,
                            actionType = act,
                            inputText = args.optString("input_text")
                        )
                        ToolOutput(true, res)
                    }
                }
            }
        },
        object : AgentTool {
            override val name = "gui_dispatch_gesture"
            override val category = "GUI Agent"
            override val description = "在屏幕任意物理像素坐标执行平滑滑动手势或精确点击（适用于列表上下翻页、自绘游戏/Canvas界面）。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)
            override val parametersSchema = buildToolSchema {
                intParam("start_x", "起点 X 坐标", required = true)
                intParam("start_y", "起点 Y 坐标", required = true)
                intParam("end_x", "终点 X 坐标", required = true)
                intParam("end_y", "终点 Y 坐标", required = true)
                intParam("duration_ms", "手势持续时间毫秒，默认 260")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val svc = PocketAccessibilityService.instanceFlow.value
                    ?: return ToolOutput(false, "无障碍服务未开启。")
                val ok = svc.dispatchTapOrSwipe(
                    startX = args.optInt("start_x", 500).toFloat(),
                    startY = args.optInt("start_y", 1200).toFloat(),
                    endX = args.optInt("end_x", 500).toFloat(),
                    endY = args.optInt("end_y", 400).toFloat(),
                    durationMs = args.optInt("duration_ms", 260).toLong()
                )
                return ToolOutput(ok, "手势执行完成 -> $ok")
            }
        },
        object : AgentTool {
            override val name = "gui_launch_app"
            override val category = "GUI Agent"
            override val description = "根据包名直接拉起手机内已安装的第三方应用或刚编译好的目标 APK。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("package_name", "目标应用包名，如 com.tencent.mm", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val ctx = appContext ?: return ToolOutput(false, "无 Context")
                val pkg = args.reqString("package_name")
                val launchIntent = ctx.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                } ?: return ToolOutput(false, "本机未找到包名为 `$pkg` 的可启动应用。")
                ctx.startActivity(launchIntent)
                return ToolOutput(true, "已成功拉起应用 `$pkg`。")
            }
        },
        object : AgentTool {
            override val name = "system_privilege_status"
            override val category = "System Privilege"
            override val description = "精确检测本机当前的系统特权状态（包括内置无线调试 TLS 自动提权、外部 Shizuku 授权、系统无障碍服务与离屏虚拟副屏），若特权已激活还会实时返回 `id` 实测凭证。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {}

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val wConnected = WirelessAdbPrivilegeEngine.isConnected() ||
                    (WirelessAdbPrivilegeEngine.autoElevateEnabled && WirelessAdbPrivilegeEngine.tryAutoElevateSilently())
                val wState = WirelessAdbPrivilegeEngine.stateFlow.value
                val extShizukuRunning = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
                val extShizukuGranted = extShizukuRunning && runCatching {
                    Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
                val effectivePrivileged = wConnected || extShizukuGranted
                val liveIdProof = if (effectivePrivileged) {
                    val (code, out) = ShizukuPrivilegeBridge.executePrivilegedShell("id && getprop ro.build.version.release")
                    if (code == 0) out else "返回码=$code: $out"
                } else {
                    "未提权"
                }
                val a11yReady = PocketAccessibilityService.instanceFlow.value != null
                val vdState = phantomEngine?.stateFlow?.value

                val report = buildString {
                    appendLine("### 系统特权与执行环境实时诊断报告")
                    appendLine("- **综合特权状态 (UID 2000 Shell)**: ${if (effectivePrivileged) "✅ **已提权生效**（等效于并兼容 Shizuku 特权！）" else "❌ 未提权"}")
                    appendLine("- **内置无线调试直连通道**: ${if (wConnected) "✅ 已连接 (${wState.connectHost}:${wState.connectPort})" else "⚪ 未连接 (${wState.statusDetail})"}")
                    appendLine("- **外部 Shizuku 应用通道**: ${when { extShizukuGranted -> "✅ 已授权"; extShizukuRunning -> "⚠️ 运行中但未授权"; else -> "⚪ 未启动（内置无线调试已生效时无需安装外部 Shizuku）" }}")
                    appendLine("- **特权 Shell `id` 实测回执**: `$liveIdProof`")
                    appendLine("- **系统无障碍服务**: ${if (a11yReady) "✅ 已开启" else "⚪ 未开启"}")
                    if (vdState != null) {
                        appendLine("- **离屏虚拟副屏**: ${if (vdState.isReady) "✅ Display #${vdState.displayId} (${vdState.width}×${vdState.height})" else "⚪ 未就绪"}")
                    }
                }
                return ToolOutput(true, report)
            }
        },
        object : AgentTool {
            override val name = "privileged_shell_exec"
            override val category = "System Privilege"
            override val description = "在已激活的无线调试或 Shizuku 特权通道 (`UID 2000 shell`) 中直接执行 Android 系统级 Shell 命令（如 `pm list packages`、`pm install -r`、`dumpsys`、`am start`、`wm`、`input`、`getprop`、`logcat -d -t 50` 等）。"
            override val riskLevel = RiskLevel.MODERATE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("command", "要在 UID 2000 特权 Shell 中执行的命令，例如 id 或 pm list packages -3", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val cmd = args.reqString("command").trim()
                val selfPkg = appContext?.packageName ?: "com.pocketforge.agent"
                val auditFile = java.io.File(context.workspace.rootDir, "audit/privileged_shell_audit.jsonl")
                val verdict = PrivilegedShellGuard.evaluate(cmd, selfPackageName = selfPkg)
                if (!verdict.allowed) {
                    PrivilegedShellGuard.recordAudit(
                        auditFile = auditFile,
                        sessionId = context.sessionId,
                        command = cmd,
                        verdict = verdict,
                        exitCode = -403,
                        durationMs = 0L
                    )
                    return ToolOutput(false, "安全护栏已拦截破坏性系统指令（${verdict.reason}）: `$cmd`")
                }
                val startMs = System.currentTimeMillis()
                val (code, out) = ShizukuPrivilegeBridge.executePrivilegedShell(cmd)
                val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                PrivilegedShellGuard.recordAudit(
                    auditFile = auditFile,
                    sessionId = context.sessionId,
                    command = cmd,
                    verdict = verdict,
                    exitCode = code,
                    durationMs = durationMs
                )
                if (code == -1 && out.contains("未就绪")) {
                    return ToolOutput(
                        false,
                        "当前特权通道尚未连接。请引导用户在「设置与密钥 -> 权限与安全审计」开启系统无线调试完成自动提权。"
                    )
                }
                return ToolOutput(
                    success = (code == 0),
                    text = "Risk: ${verdict.risk.name} | ExitCode: $code | ${durationMs}ms\n${out.ifBlank { "(命令执行成功，无标准输出)" }.take(8000)}"
                )
            }
        }
    )
}
