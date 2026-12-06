package com.pocketforge.capabilities.guiautomator

import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.HandlerThread
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.Keep
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs inside Shell UID 2000 (`ShellVirtualDisplayDaemon` / `ShellVirtualDisplayService`).
 * Connects `UiAutomation` with `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES` (1) so normal
 * AccessibilityServices stay alive while allowing full window-tree inspection and direct
 * `ACTION_SET_TEXT` on non-TRUSTED secondary VirtualDisplays!
 */
@Keep
@SuppressLint("PrivateApi", "BlockedPrivateApi")
object ShellUiTreeInspector {

    private const val TAG = "ShellUiInspector"
    private const val FLAG_DONT_SUPPRESS_A11Y = 1

    private val lock = Any()
    private var uiThread: HandlerThread? = null
    @Volatile
    private var automation: UiAutomation? = null
    @Volatile
    private var initAttempted = false

    private val CLOSE_ID_HINTS = listOf(
        "close", "dismiss", "cancel", "iv_close", "btn_close", "dialog_close",
        "popup_close", "skip", "iv_cancel", "close_btn", "ic_close", "guanbi"
    )

    fun getOrConnect(): UiAutomation? {
        automation?.let { return it }
        synchronized(lock) {
            automation?.let { return it }
            if (initAttempted) return null
            initAttempted = true
            return try {
                val ht = HandlerThread("LoomShellUiAuto").apply { start() }
                uiThread = ht
                val connClass = Class.forName("android.app.UiAutomationConnection")
                val conn = connClass.getDeclaredConstructor().newInstance()
                val iConnClass = Class.forName("android.app.IUiAutomationConnection")
                val ctor = UiAutomation::class.java.getDeclaredConstructor(
                    android.os.Looper::class.java,
                    iConnClass
                ).apply { isAccessible = true }
                val auto = ctor.newInstance(ht.looper, conn) as UiAutomation
                try {
                    // MUST pass FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES (1) so PocketAccessibilityService is never killed!
                    UiAutomation::class.java
                        .getMethod("connect", Int::class.javaPrimitiveType)
                        .invoke(auto, FLAG_DONT_SUPPRESS_A11Y)
                } catch (_: NoSuchMethodException) {
                    UiAutomation::class.java.getMethod("connect").invoke(auto)
                }
                val info = auto.serviceInfo ?: AccessibilityServiceInfo()
                info.flags = info.flags or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                auto.serviceInfo = info
                automation = auto
                Log.i(TAG, "UiAutomation connected with FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES")
                auto
            } catch (t: Throwable) {
                Log.w(TAG, "UiAutomation connect unavailable: ${t.message}")
                null
            }
        }
    }

    fun trySetTextOnDisplay(displayId: Int, text: String): Boolean {
        val auto = getOrConnect() ?: return false
        return try {
            val windows = auto.windowsOnAllDisplays.get(displayId).orEmpty()
                .sortedByDescending { it.layer }
            val edits = mutableListOf<AccessibilityNodeInfo>()
            fun collectEdits(n: AccessibilityNodeInfo?) {
                if (n == null) return
                if (n.isEditable && n.isVisibleToUser) {
                    edits += n
                }
                for (i in 0 until n.childCount) {
                    collectEdits(n.getChild(i))
                }
            }
            for (w in windows) {
                collectEdits(w.root)
            }
            val target = edits.firstOrNull { it.isFocused } ?: edits.firstOrNull() ?: return false
            if (!target.isFocused) {
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (t: Throwable) {
            Log.w(TAG, "trySetTextOnDisplay failed: ${t.message}")
            false
        }
    }

    fun dumpDisplayNodesJson(displayId: Int, displayW: Int = 720, displayH: Int = 1440): String {
        val auto = getOrConnect() ?: return """{"ok":false,"reason":"uiautomation_unavailable","nodes":[]}"""
        return try {
            val rawWindows: List<AccessibilityWindowInfo> = auto.windowsOnAllDisplays.get(displayId).orEmpty()
            if (rawWindows.isEmpty()) {
                return """{"ok":true,"popupDetected":false,"windowCount":0,"nodes":[]}"""
            }
            // CRITICAL: Sort windows TOP-DOWN by layer so modal popups/dialogs ALWAYS get [#1..#K] first!
            val sortedWindows = rawWindows.sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.layer }
                    .thenByDescending { it.isFocused }
                    .thenByDescending { it.isActive }
            )

            val screenArea = (displayW * displayH).coerceAtLeast(1)
            val topBounds = Rect()
            sortedWindows.first().getBoundsInScreen(topBounds)
            val topArea = (topBounds.width() * topBounds.height()).coerceAtLeast(0)
            var popupDetected = sortedWindows.size > 1 && topArea in 1 until (screenArea * 92 / 100)

            val nodesArray = JSONArray()
            val seenBoundsAndRole = HashSet<String>()

            for ((winIdx, win) in sortedWindows.withIndex()) {
                val root = win.root ?: continue
                val winRect = Rect()
                win.getBoundsInScreen(winRect)
                val isOverlayWin = winIdx == 0 && sortedWindows.size > 1 &&
                    (winRect.width() * winRect.height()) < (screenArea * 92 / 100)

                fun extractSubtreeLabel(node: AccessibilityNodeInfo, depth: Int = 0): Pair<String, String> {
                    if (depth > 3) return "" to ""
                    val directText = listOfNotNull(
                        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ).joinToString(" / ")
                    val directId = node.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
                    if (directText.isNotEmpty()) return directText to directId
                    val childTexts = mutableListOf<String>()
                    var bestChildId = directId
                    for (i in 0 until node.childCount) {
                        val c = node.getChild(i) ?: continue
                        val (ct, cid) = extractSubtreeLabel(c, depth + 1)
                        if (ct.isNotEmpty() && childTexts.size < 3) childTexts += ct
                        if (bestChildId.isEmpty() && cid.isNotEmpty()) bestChildId = cid
                    }
                    return childTexts.joinToString(" ") to bestChildId
                }

                fun walk(n: AccessibilityNodeInfo?) {
                    if (n == null || !n.isVisibleToUser || nodesArray.length() >= 80) return
                    val rect = Rect()
                    n.getBoundsInScreen(rect)
                    val rw = rect.width()
                    val rh = rect.height()
                    if (rw >= 12 && rh >= 12 && rect.right > 0 && rect.bottom > 0 && rect.left < displayW && rect.top < displayH) {
                        val isEdit = n.isEditable
                        val isClick = n.isClickable || n.isLongClickable || isEdit
                        val (aggLabel, aggViewId) = extractSubtreeLabel(n)
                        val lowerId = aggViewId.lowercase()
                        val isCloseById = CLOSE_ID_HINTS.any { lowerId.contains(it) }
                        val isCloseByText = aggLabel in setOf("×", "✕", "✖", "X", "x", "关闭", "跳过", "暂不", "以后再说", "我知道了", "取消")
                        if (isCloseById || (winIdx == 0 && isCloseByText)) {
                            popupDetected = true
                        }

                        // Detect unlabeled small square icon buttons (typical × close icon at top-right or bottom-center of popup!)
                        val aspect = rw.toFloat() / rh.toFloat().coerceAtLeast(1f)
                        val isSmallIconBtn = isClick && aggLabel.isEmpty() && rw in 14..150 && rh in 14..150 && aspect in 0.55f..1.8f

                        val finalLabel = when {
                            aggLabel.isNotEmpty() && isCloseById && !aggLabel.contains("关闭") -> "$aggLabel [关闭按钮:$aggViewId]"
                            aggLabel.isNotEmpty() -> aggLabel
                            isCloseById -> "[关闭/取消按钮:$aggViewId]"
                            isSmallIconBtn && (isOverlayWin || winIdx == 0) -> {
                                val posHint = when {
                                    rect.centerX() in (displayW * 35 / 100)..(displayW * 65 / 100) && rect.centerY() > displayH * 55 / 100 -> "[底部居中图标按钮(常为弹窗×关闭)]"
                                    rect.centerX() > displayW * 68 / 100 && rect.centerY() < displayH * 45 / 100 -> "[右上角图标按钮(常为×关闭/搜索)]"
                                    else -> "[图标按钮${if (aggViewId.isNotEmpty()) ":$aggViewId" else ""}]"
                                }
                                posHint
                            }
                            aggViewId.isNotEmpty() && isClick -> "[按钮:$aggViewId]"
                            else -> ""
                        }

                        if (isClick || isEdit || finalLabel.isNotEmpty()) {
                            val boundedLeft = rect.left.coerceIn(0, displayW)
                            val boundedTop = rect.top.coerceIn(0, displayH)
                            val boundedRight = rect.right.coerceIn(0, displayW)
                            val boundedBottom = rect.bottom.coerceIn(0, displayH)
                            if (boundedRight - boundedLeft >= 8 && boundedBottom - boundedTop >= 8) {
                                val dedupKey = "${boundedLeft / 6}_${boundedTop / 6}_${boundedRight / 6}_${boundedBottom / 6}_${isClick}_${isEdit}"
                                if (seenBoundsAndRole.add(dedupKey)) {
                                    nodesArray.put(
                                        JSONObject().apply {
                                            put("type", n.className?.toString()?.substringAfterLast('.') ?: "View")
                                            put("text", finalLabel.take(90))
                                            put("viewId", aggViewId)
                                            put("clickable", isClick)
                                            put("editable", isEdit)
                                            put("topOverlay", isOverlayWin || (winIdx == 0 && sortedWindows.size > 1))
                                            put("left", boundedLeft)
                                            put("top", boundedTop)
                                            put("right", boundedRight)
                                            put("bottom", boundedBottom)
                                        }
                                    )
                                }
                            }
                        }
                    }
                    for (i in 0 until n.childCount) {
                        walk(n.getChild(i))
                    }
                }
                walk(root)
            }

            JSONObject().apply {
                put("ok", true)
                put("popupDetected", popupDetected)
                put("windowCount", sortedWindows.size)
                put("nodes", nodesArray)
            }.toString()
        } catch (t: Throwable) {
            Log.w(TAG, "dumpDisplayNodesJson failed: ${t.message}")
            """{"ok":false,"reason":"${t.javaClass.simpleName}","nodes":[]}"""
        }
    }
}
