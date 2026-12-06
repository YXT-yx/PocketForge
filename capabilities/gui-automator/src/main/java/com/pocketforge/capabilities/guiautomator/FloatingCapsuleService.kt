package com.pocketforge.capabilities.guiautomator

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pocketforge.core.common.ApprovalDecision
import com.pocketforge.core.runtime.DurableAgentLoop
import com.pocketforge.core.runtime.LiveLoopState
import com.pocketforge.core.runtime.LoopPhase
import com.pocketforge.core.runtime.PlanStepStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * HyperOS Focus-Notification / Android 16 Live-Update Style Status-Bar Capsule (`灵动焦点胶囊`).
 *
 * Dual-Track Architecture:
 * 1. Track A (Native OS Live Updates on Android 16+ / API 36):
 *    Publishes a standards-compliant Promoted Ongoing Notification (`EXTRA_REQUEST_PROMOTED_ONGOING` +
 *    `Notification.ProgressStyle` + `shortCriticalText`) when backgrounded so supported ROMs show
 *    the native system status-bar chip & live card.
 * 2. Track B (Universal Pixel-Accurate Focus Pill & Frosted-Glass Card):
 *    - Auto-hides inside host app; appears right next to the left status-bar clock (`x ≈ 66dp`) when backgrounded.
 *    - Uses `TYPE_ACCESSIBILITY_OVERLAY` (ABOVE system status bar, 100% clickable) when AccessibilityService is on,
 *      with automatic fallback to `TYPE_APPLICATION_OVERLAY`.
 *    - Smoothly glides & morphs from the compact warm-coral status-bar pill into a centered frosted-glass
 *      Focus Card with live progress track & slider indicator, then smoothly glides back into the status bar on close.
 */
class FloatingCapsuleService : LifecycleService(), SavedStateRegistryOwner {

    companion object {
        private const val LIVE_CHANNEL_ID = "pocketforge_live_focus"
        private const val LIVE_NOTIFICATION_ID = 7791
        private const val ACTION_EMERGENCY_STOP = "com.pocketforge.agent.action.LIVE_EMERGENCY_STOP"
        private const val ACTION_APPROVE_ONCE = "com.pocketforge.agent.action.LIVE_APPROVE_ONCE"
        private const val ACTION_DENY = "com.pocketforge.agent.action.LIVE_DENY"

        var boundLoop: DurableAgentLoop? = null
        var boundPhantomEngine: PhantomVirtualDisplayEngine? = null
        var onOpenHostApp: (() -> Unit)? = null

        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

        private val _hostInForeground = MutableStateFlow(true)
        fun setHostAppForeground(inForeground: Boolean) {
            _hostInForeground.value = inForeground
        }

        fun canUseNativeLiveUpdates(context: android.content.Context): Boolean {
            if (Build.VERSION.SDK_INT < 36) return false
            val nm = context.getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return false
            return runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)
        }
    }

    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var windowManager: WindowManager? = null
    private var attachedWindowType: Int = -1
    private var rootContainer: FrameLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private val expandedState = mutableStateOf(false)
    private val canvasExpandedState = mutableStateOf(false)

    private var pillAnchorXPx: Int = 0
    private var pillAnchorYPx: Int = 0
    private var statusBarHeightPx: Int = 0

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        val nativeLiveReady = canUseNativeLiveUpdates(this)
        val initialA11y = PocketAccessibilityService.instanceFlow.value
        if (!nativeLiveReady && initialA11y == null && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        _isRunningFlow.value = true

        // On Android 16+ (e.g. Samsung One UI 8 with "Live notifications for all apps" enabled),
        // use 100% native OS Live Updates (Status Bar Capsule + Now Bar) without attaching a
        // duplicate WindowManager overlay!
        if (nativeLiveReady) {
            lifecycleScope.launch {
                _hostInForeground.collect { inForeground ->
                    if (inForeground) {
                        cancelNativeLiveUpdateNotification()
                    } else {
                        boundLoop?.liveState?.value?.let { publishNativeLiveUpdateNotification(it) }
                    }
                }
            }
            boundLoop?.let { loop ->
                lifecycleScope.launch {
                    combine(loop.liveState, _hostInForeground) { st, fg -> st to fg }.collect { (st, fg) ->
                        if (!fg) {
                            publishNativeLiveUpdateNotification(st)
                        }
                    }
                }
            }
            return
        }

        windowManager = (initialA11y?.getSystemService(WINDOW_SERVICE) ?: getSystemService(WINDOW_SERVICE)) as WindowManager

        val density = resources.displayMetrics.density
        val metrics = computeStatusBarPillMetrics(density)
        pillAnchorXPx = metrics.pillXPx
        pillAnchorYPx = metrics.pillYPx
        statusBarHeightPx = metrics.statusBarHeightPx

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (initialA11y != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pillAnchorXPx
            y = pillAnchorYPx
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                fitInsetsSides = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        layoutParams = params

        val container = object : FrameLayout(this) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.action == MotionEvent.ACTION_OUTSIDE && expandedState.value) {
                    expandedState.value = false
                    return true
                }
                return super.onTouchEvent(event)
            }
        }.apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            setViewTreeLifecycleOwner(this@FloatingCapsuleService)
            setViewTreeSavedStateRegistryOwner(this@FloatingCapsuleService)
        }

        val composeView = ComposeView(this).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setViewTreeLifecycleOwner(this@FloatingCapsuleService)
            setViewTreeSavedStateRegistryOwner(this@FloatingCapsuleService)
            setContent {
                val loop = boundLoop
                val phantom = boundPhantomEngine
                val expanded by expandedState
                val canvasExpanded by canvasExpandedState
                if (loop != null) {
                    val state by loop.liveState.collectAsState()
                    val vdState = phantom?.stateFlow?.collectAsState()?.value

                    // Auto-expand into Focus Card when urgent user approval or decision is needed!
                    LaunchedEffect(
                        state.pendingApproval?.id,
                        state.pendingAskUser?.requestId,
                        vdState?.passwordPrivacyIntercepted
                    ) {
                        if (!_hostInForeground.value && (
                                state.pendingApproval != null ||
                                    state.pendingAskUser != null ||
                                    vdState?.passwordPrivacyIntercepted == true
                                )
                        ) {
                            enterExpandedCanvas()
                        }
                    }

                    MaterialTheme {
                        FocusIslandOverlay(
                            state = state,
                            vdState = vdState,
                            expanded = expanded,
                            canvasExpanded = canvasExpanded,
                            pillAnchorXPx = pillAnchorXPx,
                            pillAnchorYPx = pillAnchorYPx,
                            statusBarHeightPx = statusBarHeightPx,
                            onExpand = { enterExpandedCanvas() },
                            onCollapse = { expandedState.value = false },
                            onCollapseAnimationFinished = {
                                if (!expandedState.value) {
                                    exitExpandedCanvas()
                                }
                            },
                            onOpenApp = {
                                expandedState.value = false
                                exitExpandedCanvas()
                                onOpenHostApp?.invoke() ?: run {
                                    packageManager.getLaunchIntentForPackage(packageName)?.apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                        startActivity(this)
                                    }
                                }
                            },
                            onApproveOnce = { loop.resolveApproval(ApprovalDecision.APPROVE_ONCE) },
                            onApproveSession = { loop.resolveApproval(ApprovalDecision.APPROVE_SESSION) },
                            onDeny = { loop.resolveApproval(ApprovalDecision.DENY) },
                            onStopTask = { loop.emergencyStop() },
                            onCloseIsland = { stopSelf() },
                            onDragPillDelta = { dx, dy ->
                                if (!canvasExpandedState.value) {
                                    val maxX = (resources.displayMetrics.widthPixels - (90 * density)).roundToInt().coerceAtLeast(0)
                                    val maxY = (statusBarHeightPx * 2).coerceAtLeast((80 * density).roundToInt())
                                    pillAnchorXPx = (pillAnchorXPx + dx.roundToInt()).coerceIn((8 * density).roundToInt(), maxX)
                                    pillAnchorYPx = (pillAnchorYPx + dy.roundToInt()).coerceIn((2 * density).roundToInt(), maxY)
                                    params.x = pillAnchorXPx
                                    params.y = pillAnchorYPx
                                    runCatching { windowManager?.updateViewLayout(container, params) }
                                }
                            }
                        )
                    }
                }
            }
        }

        container.addView(composeView)
        container.visibility = if (_hostInForeground.value) View.GONE else View.VISIBLE
        rootContainer = container

        // Dynamically attach via TYPE_ACCESSIBILITY_OVERLAY (ABOVE status bar, 100% clickable)
        // whenever PocketAccessibilityService is connected, with automatic fallback to TYPE_APPLICATION_OVERLAY.
        lifecycleScope.launch {
            PocketAccessibilityService.instanceFlow.collect { a11yService ->
                attachToBestWindowManager(a11yService, container, params)
            }
        }

        // Auto-hide inside host app; appear inside status bar the instant app goes to background!
        lifecycleScope.launch {
            _hostInForeground.collect { inForeground ->
                if (inForeground) {
                    expandedState.value = false
                    exitExpandedCanvas()
                    rootContainer?.visibility = View.GONE
                    cancelNativeLiveUpdateNotification()
                } else {
                    rootContainer?.visibility = View.VISIBLE
                    boundLoop?.liveState?.value?.let { publishNativeLiveUpdateNotification(it) }
                }
            }
        }

        // Keep Android 16+ Native Live Updates notification in sync while backgrounded
        boundLoop?.let { loop ->
            lifecycleScope.launch {
                combine(loop.liveState, _hostInForeground) { st, fg -> st to fg }.collect { (st, fg) ->
                    if (!fg) {
                        publishNativeLiveUpdateNotification(st)
                    }
                }
            }
        }
    }

    private fun enterExpandedCanvas() {
        val params = layoutParams ?: return
        val container = rootContainer ?: return
        if (!canvasExpandedState.value) {
            params.width = WindowManager.LayoutParams.MATCH_PARENT
            params.height = (340 * resources.displayMetrics.density).roundToInt()
            params.x = 0
            params.y = 0
            runCatching {
                if (container.isAttachedToWindow) {
                    windowManager?.updateViewLayout(container, params)
                }
            }
            canvasExpandedState.value = true
        }
        expandedState.value = true
    }

    private fun exitExpandedCanvas() {
        val params = layoutParams ?: return
        val container = rootContainer ?: return
        canvasExpandedState.value = false
        params.width = WindowManager.LayoutParams.WRAP_CONTENT
        params.height = WindowManager.LayoutParams.WRAP_CONTENT
        params.x = pillAnchorXPx
        params.y = pillAnchorYPx
        runCatching {
            if (container.isAttachedToWindow) {
                windowManager?.updateViewLayout(container, params)
            }
        }
    }

    private fun attachToBestWindowManager(
        a11yService: PocketAccessibilityService?,
        container: FrameLayout,
        params: WindowManager.LayoutParams
    ) {
        val desiredType: Int
        val desiredWm: WindowManager
        if (a11yService != null) {
            desiredType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            desiredWm = a11yService.getSystemService(WINDOW_SERVICE) as WindowManager
        } else if (Settings.canDrawOverlays(this)) {
            desiredType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            desiredWm = getSystemService(WINDOW_SERVICE) as WindowManager
        } else {
            return
        }

        if (attachedWindowType == desiredType && windowManager === desiredWm && container.isAttachedToWindow) {
            return
        }

        if (container.isAttachedToWindow) {
            runCatching { windowManager?.removeViewImmediate(container) }
        }

        params.type = desiredType
        val added = runCatching {
            desiredWm.addView(container, params)
            true
        }.getOrDefault(false)

        if (added) {
            windowManager = desiredWm
            attachedWindowType = desiredType
        } else if (desiredType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY && Settings.canDrawOverlays(this)) {
            val fallbackWm = getSystemService(WINDOW_SERVICE) as WindowManager
            params.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            if (runCatching { fallbackWm.addView(container, params); true }.getOrDefault(false)) {
                windowManager = fallbackWm
                attachedWindowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            }
        }
    }

    private data class StatusBarPillMetrics(
        val pillXPx: Int,
        val pillYPx: Int,
        val statusBarHeightPx: Int
    )

    private fun computeStatusBarPillMetrics(density: Float): StatusBarPillMetrics {
        val pillHeightPx = 22f * density
        val defaultX = (66 * density).roundToInt() // Right next to left status-bar clock ("4:31")
        val insets = runCatching { windowManager?.currentWindowMetrics?.windowInsets }.getOrNull()
        val sbHeight = runCatching {
            insets?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())?.top ?: 0
        }.getOrDefault(0).takeIf { it > 0 } ?: (34 * density).roundToInt()

        val pillY = ((sbHeight - pillHeightPx) / 2f).roundToInt().coerceAtLeast((3 * density).roundToInt())
        return StatusBarPillMetrics(
            pillXPx = defaultX,
            pillYPx = pillY,
            statusBarHeightPx = sbHeight
        )
    }

    /**
     * Track A: Native Android 16 (API 36) / Samsung One UI 8 Live Updates (`Notification.ProgressStyle` +
     * `setRequestPromotedOngoing(true)` + `setShortCriticalText`).
     * Automatically surfaces inside the OS status bar capsule & Now Bar with zero overlay overlap.
     */
    private fun publishNativeLiveUpdateNotification(state: LiveLoopState) {
        if (Build.VERSION.SDK_INT < 36) return
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            if (nm.getNotificationChannel(LIVE_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        LIVE_CHANNEL_ID,
                        "灵动实时通知",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        setSound(null, null)
                        enableVibration(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
                )
            }

            val isBusy = state.phase in setOf(
                LoopPhase.MEMORY_RECALL,
                LoopPhase.PLANNING,
                LoopPhase.ACTING,
                LoopPhase.VERIFYING,
                LoopPhase.REFLECTING,
                LoopPhase.COMPACTING
            )
            val pendingApproval = state.pendingApproval
            val pendingAsk = state.pendingAskUser
            val vdTakeover = boundPhantomEngine?.stateFlow?.value?.passwordPrivacyIntercepted == true
            val vdTakeoverNote = boundPhantomEngine?.stateFlow?.value?.stepSubtitle.orEmpty()
            val done = state.planSteps.count { it.status == PlanStepStatus.DONE }
            val total = state.planSteps.size
            val activeStep = state.planSteps.firstOrNull { it.status == PlanStepStatus.IN_PROGRESS }

            val accentColorInt = when {
                pendingApproval != null || pendingAsk != null || vdTakeover -> 0xFFF59E0B.toInt()
                state.phase == LoopPhase.COMPLETED -> 0xFF10B981.toInt()
                else -> 0xFFFF6B35.toInt()
            }

            // Concise <= 4-char CJK text so Samsung One UI 8 status-bar pill NEVER clips or truncates
            val shortPhaseLabel = when (state.phase) {
                LoopPhase.MEMORY_RECALL -> "回忆中"
                LoopPhase.PLANNING -> "规划中"
                LoopPhase.ACTING -> "执行中"
                LoopPhase.VERIFYING -> "核验中"
                LoopPhase.REFLECTING -> "反思中"
                LoopPhase.COMPACTING -> "整理中"
                LoopPhase.COMPLETED -> "已完成"
                else -> "Loom"
            }
            val shortChip = when {
                vdTakeover -> "待接管"
                pendingApproval != null -> "待确认"
                pendingAsk != null -> "待决策"
                isBusy && total > 0 -> "执行$done/$total"
                else -> shortPhaseLabel
            }

            val titleText = when {
                vdTakeover -> "Loom · 请您主屏接管"
                pendingApproval != null -> "待确认 · ${pendingApproval.toolName}"
                pendingAsk != null -> "待决策 · ${pendingAsk.title}"
                isBusy && total > 0 -> "Loom · ${state.phase.label} ($done/$total)"
                isBusy -> "Loom · ${state.phase.label}"
                state.phase == LoopPhase.COMPLETED -> "Loom · 任务已完成"
                else -> "Loom · 智能待命"
            }

            val subtitleText = when {
                vdTakeover && vdTakeoverNote.isNotBlank() -> vdTakeoverNote
                pendingApproval != null -> "点击允许或拒绝本次高危操作"
                activeStep != null -> activeStep.title
                state.statusHeadline.isNotBlank() -> state.statusHeadline
                else -> "端侧智能体后台运行中"
            }

            val progressPct = when {
                state.phase == LoopPhase.COMPLETED -> 100
                total > 0 -> ((done * 100f) / total.coerceAtLeast(1)).roundToInt().coerceIn(12, 95)
                isBusy -> 38
                else -> 10
            }

            val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val openAppPi = launchIntent?.let {
                PendingIntent.getActivity(this, 100, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }

            val appIconRes = applicationInfo.icon.takeIf { it != 0 } ?: R.drawable.ic_stat_pocketforge
            val progressStyle = Notification.ProgressStyle()
                .setStyledByProgress(true)
                .addProgressSegment(Notification.ProgressStyle.Segment(100).setColor(accentColorInt))
                .setProgress(progressPct)

            val builder = Notification.Builder(this, LIVE_CHANNEL_ID)
                // Use monochrome transparent-background vector icon so Android renders a crisp white spark, never a white square!
                .setSmallIcon(R.drawable.ic_stat_pocketforge)
                .setLargeIcon(android.graphics.drawable.Icon.createWithResource(this, appIconRes))
                .setContentTitle(titleText)
                .setContentText(subtitleText)
                .setColor(accentColorInt)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setStyle(progressStyle)
                .setShortCriticalText(shortChip)
                .addExtras(android.os.Bundle().apply {
                    putBoolean("android.requestPromotedOngoing", true)
                })
                .setContentIntent(openAppPi)

            if (pendingApproval != null) {
                val approvePi = PendingIntent.getService(
                    this, 101,
                    Intent(this, FloatingCapsuleService::class.java).setAction(ACTION_APPROVE_ONCE),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val denyPi = PendingIntent.getService(
                    this, 102,
                    Intent(this, FloatingCapsuleService::class.java).setAction(ACTION_DENY),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(Notification.Action.Builder(null, "允许", approvePi).build())
                builder.addAction(Notification.Action.Builder(null, "拒绝", denyPi).build())
            } else {
                if (openAppPi != null) {
                    builder.addAction(Notification.Action.Builder(null, "查看详情", openAppPi).build())
                }
                if (isBusy) {
                    val stopPi = PendingIntent.getService(
                        this, 103,
                        Intent(this, FloatingCapsuleService::class.java).setAction(ACTION_EMERGENCY_STOP),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    builder.addAction(Notification.Action.Builder(null, "急停任务", stopPi).build())
                }
            }

            nm.notify(LIVE_NOTIFICATION_ID, builder.build())
        }
    }

    private fun cancelNativeLiveUpdateNotification() {
        runCatching {
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(LIVE_NOTIFICATION_ID)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_EMERGENCY_STOP -> boundLoop?.emergencyStop()
            ACTION_APPROVE_ONCE -> boundLoop?.resolveApproval(ApprovalDecision.APPROVE_ONCE)
            ACTION_DENY -> boundLoop?.resolveApproval(ApprovalDecision.DENY)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        _isRunningFlow.value = false
        cancelNativeLiveUpdateNotification()
        rootContainer?.let {
            if (it.isAttachedToWindow) {
                runCatching { windowManager?.removeViewImmediate(it) }
            }
        }
        rootContainer = null
        super.onDestroy()
    }
}

@Composable
private fun FocusIslandOverlay(
    state: LiveLoopState,
    vdState: PhantomVirtualScreenState?,
    expanded: Boolean,
    canvasExpanded: Boolean,
    pillAnchorXPx: Int,
    pillAnchorYPx: Int,
    statusBarHeightPx: Int,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onCollapseAnimationFinished: () -> Unit,
    onOpenApp: () -> Unit,
    onApproveOnce: () -> Unit,
    onApproveSession: () -> Unit,
    onDeny: () -> Unit,
    onStopTask: () -> Unit,
    onCloseIsland: () -> Unit,
    onDragPillDelta: (Float, Float) -> Unit
) {
    val isBusy = state.phase in setOf(
        LoopPhase.MEMORY_RECALL,
        LoopPhase.PLANNING,
        LoopPhase.ACTING,
        LoopPhase.VERIFYING,
        LoopPhase.REFLECTING,
        LoopPhase.COMPACTING
    )
    val needsAttention = state.pendingApproval != null ||
        state.pendingAskUser != null ||
        vdState?.passwordPrivacyIntercepted == true

    val doneSteps = state.planSteps.count { it.status == PlanStepStatus.DONE }
    val totalSteps = state.planSteps.size

    val pillBgColor by animateColorAsState(
        targetValue = when {
            needsAttention -> Color(0xF0F59E0B)
            state.phase == LoopPhase.COMPLETED -> Color(0xF010B981)
            isBusy -> Color(0xF0FF8B5E) // Warm DiDi/HyperOS coral-orange capsule
            else -> Color(0xEBFF9B76)
        },
        animationSpec = tween(240),
        label = "focusPillBg"
    )

    val accentColor by animateColorAsState(
        targetValue = when {
            needsAttention -> Color(0xFFF59E0B)
            state.phase == LoopPhase.COMPLETED -> Color(0xFF10B981)
            else -> Color(0xFFFF6B35)
        },
        animationSpec = tween(240),
        label = "focusAccent"
    )

    val pillLabel = when {
        needsAttention -> "待确认"
        isBusy && totalSteps > 0 -> "${state.phase.label} $doneSteps/$totalSteps"
        isBusy -> state.phase.label
        state.phase == LoopPhase.COMPLETED -> "已完成"
        else -> "Muse"
    }

    val morphProgress = remember { Animatable(if (expanded) 1f else 0f) }
    LaunchedEffect(expanded) {
        if (expanded) {
            morphProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.78f,
                    stiffness = 360f
                )
            )
        } else {
            morphProgress.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.88f,
                    stiffness = 460f
                )
            )
            onCollapseAnimationFinished()
        }
    }

    if (!canvasExpanded) {
        // Compact HyperOS-style Status-Bar Capsule right next to clock ("4:31")
        Surface(
            onClick = onExpand,
            modifier = Modifier
                .height(22.dp)
                .pointerInput(Unit) {
                    detectDragGesturesAfterLongPress { change, dragAmount ->
                        change.consume()
                        onDragPillDelta(dragAmount.x, dragAmount.y)
                    }
                },
            shape = RoundedCornerShape(999.dp),
            color = pillBgColor,
            shadowElevation = 0.dp
        ) {
            StatusBarCompactPillContent(
                label = pillLabel,
                accentColor = accentColor,
                needsAttention = needsAttention
            )
        }
    } else {
        // Explicit finite canvas dimensions (screenWidthDp x 340.dp) guarantee bounded Constraints
        // even on frame 0 while WindowManager.updateViewLayout transitions from WRAP_CONTENT!
        val screenWidthDp = LocalConfiguration.current.screenWidthDp.dp
        Box(
            modifier = Modifier
                .width(screenWidthDp)
                .height(340.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onCollapse
                )
        ) {
            val p = morphProgress.value
            val clampedP = p.coerceIn(0f, 1f)
            val cornerRadius = lerp(11.dp, 28.dp, clampedP)

            SubcomposeLayout(modifier = Modifier.fillMaxSize()) { constraints ->
                val safeMaxW = if (constraints.hasBoundedWidth) constraints.maxWidth.coerceAtLeast(1) else screenWidthDp.roundToPx()
                val safeMaxH = if (constraints.hasBoundedHeight) constraints.maxHeight.coerceAtLeast(1) else 340.dp.roundToPx()
                val pillHPx = 22.dp.roundToPx().coerceAtMost(safeMaxH)
                val pillMeasured = subcompose("pill_measure") {
                    StatusBarCompactPillContent(
                        label = pillLabel,
                        accentColor = accentColor,
                        needsAttention = needsAttention
                    )
                }.firstOrNull()?.measure(Constraints(minHeight = 0, maxHeight = pillHPx))
                val minPillW = 72.dp.roundToPx().coerceAtMost(safeMaxW)
                val maxPillW = 150.dp.roundToPx().coerceAtLeast(minPillW).coerceAtMost(safeMaxW)
                val pillWPx = (pillMeasured?.width ?: 96.dp.roundToPx()).coerceIn(minPillW, maxPillW)

                // Wait cleanly if WindowManager hasn't delivered the expanded MATCH_PARENT frame yet
                val marginPx = 28.dp.roundToPx()
                val cardMaxW = (safeMaxW - marginPx)
                    .coerceAtMost(360.dp.roundToPx())
                    .coerceAtLeast(pillWPx)
                    .coerceAtMost(safeMaxW)
                val cardMeasured = subcompose("card_measure") {
                    FrostedFocusCardContent(
                        state = state,
                        vdState = vdState,
                        isBusy = isBusy,
                        needsAttention = needsAttention,
                        accentColor = accentColor,
                        onCollapse = onCollapse,
                        onOpenApp = onOpenApp,
                        onApproveOnce = onApproveOnce,
                        onApproveSession = onApproveSession,
                        onDeny = onDeny,
                        onStopTask = onStopTask,
                        onCloseIsland = onCloseIsland
                    )
                }.firstOrNull()?.measure(Constraints.fixedWidth(cardMaxW))
                val cardHPx = (cardMeasured?.height ?: 176.dp.roundToPx())
                    .coerceAtLeast(pillHPx)
                    .coerceAtMost(safeMaxH)

                val targetCardX = ((safeMaxW - cardMaxW) / 2).coerceAtLeast(0)
                val targetCardY = (statusBarHeightPx + 10.dp.roundToPx()).coerceAtMost((safeMaxH - cardHPx).coerceAtLeast(0))

                val curWPx = (pillWPx + (cardMaxW - pillWPx) * p).roundToInt().coerceIn(pillWPx, safeMaxW)
                val curHPx = (pillHPx + (cardHPx - pillHPx) * p).roundToInt().coerceIn(pillHPx, safeMaxH)
                val curX = (pillAnchorXPx + (targetCardX - pillAnchorXPx) * p).roundToInt()
                    .coerceIn(0, (safeMaxW - curWPx).coerceAtLeast(0))
                val curY = (pillAnchorYPx + (targetCardY - pillAnchorYPx) * p).roundToInt()
                    .coerceIn(0, (safeMaxH - curHPx).coerceAtLeast(0))

                // Smoothly blend pill coral -> frosted icy-glass card surface
                val glassTop = lerpColor(pillBgColor, Color(0xE8DDEEF9), clampedP)
                val glassMid = lerpColor(pillBgColor, Color(0xEEBFE2F5), clampedP)
                val glassBottom = lerpColor(pillBgColor, Color(0xECF1F7FC), clampedP)
                val rimColor = Color.White.copy(alpha = 0.62f * clampedP)

                val morphPlaceable = subcompose("focus_morph_body") {
                    Surface(
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            if (!expanded) onExpand()
                        },
                        shape = RoundedCornerShape(cornerRadius),
                        color = Color.Transparent,
                        border = if (clampedP > 0.1f) BorderStroke(1.dp, rimColor) else null,
                        shadowElevation = 0.dp
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.linearGradient(listOf(glassTop, glassMid, glassBottom))
                                ),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            if (p < 0.38f) {
                                Box(
                                    modifier = Modifier
                                        .height(22.dp)
                                        .graphicsLayer {
                                            alpha = (1f - (p / 0.30f)).coerceIn(0f, 1f)
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    StatusBarCompactPillContent(
                                        label = pillLabel,
                                        accentColor = accentColor,
                                        needsAttention = needsAttention
                                    )
                                }
                            }
                            if (p > 0.16f) {
                                val cardAlpha = ((p - 0.16f) / 0.56f).coerceIn(0f, 1f)
                                val cardScale = 0.92f + 0.08f * clampedP
                                Box(
                                    modifier = Modifier
                                        .requiredWidth(cardMaxW.toDp())
                                        .graphicsLayer {
                                            alpha = cardAlpha
                                            scaleX = cardScale
                                            scaleY = cardScale
                                            transformOrigin = TransformOrigin(0.5f, 0f)
                                        }
                                ) {
                                    FrostedFocusCardContent(
                                        state = state,
                                        vdState = vdState,
                                        isBusy = isBusy,
                                        needsAttention = needsAttention,
                                        accentColor = accentColor,
                                        onCollapse = onCollapse,
                                        onOpenApp = onOpenApp,
                                        onApproveOnce = onApproveOnce,
                                        onApproveSession = onApproveSession,
                                        onDeny = onDeny,
                                        onStopTask = onStopTask,
                                        onCloseIsland = onCloseIsland
                                    )
                                }
                            }
                        }
                    }
                }.first().measure(Constraints.fixed(curWPx, curHPx))

                layout(safeMaxW, safeMaxH) {
                    morphPlaceable.placeRelative(x = curX, y = curY)
                }
            }
        }
    }
}

@Composable
private fun StatusBarCompactPillContent(
    label: String,
    accentColor: Color,
    needsAttention: Boolean
) {
    Row(
        modifier = Modifier
            .height(22.dp)
            .padding(start = 4.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(15.dp)
                .clip(CircleShape)
                .background(Color.White),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (needsAttention) Icons.Rounded.PriorityHigh else Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(10.dp)
            )
        }
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * HyperOS Focus-Notification Frosted Glass Card (matching DiDi live card layout):
 * - Rounded-square coral app badge + Bold dark title + clean subtitle
 * - Thick horizontal live progress bar with glowing sliding indicator node
 * - Clean centered "查看详情" action (plus inline approval/stop buttons when active)
 */
@Composable
private fun FrostedFocusCardContent(
    state: LiveLoopState,
    vdState: PhantomVirtualScreenState?,
    isBusy: Boolean,
    needsAttention: Boolean,
    accentColor: Color,
    onCollapse: () -> Unit,
    onOpenApp: () -> Unit,
    onApproveOnce: () -> Unit,
    onApproveSession: () -> Unit,
    onDeny: () -> Unit,
    onStopTask: () -> Unit,
    onCloseIsland: () -> Unit
) {
    val doneSteps = state.planSteps.count { it.status == PlanStepStatus.DONE }
    val totalSteps = state.planSteps.size
    val activeStep = state.planSteps.firstOrNull { it.status == PlanStepStatus.IN_PROGRESS }

    val titleText = when {
        state.pendingApproval != null -> "高危操作 · 待您确认"
        state.pendingAskUser != null -> "需要决策 · ${state.pendingAskUser?.title.orEmpty()}"
        vdState?.passwordPrivacyIntercepted == true -> "隐私安全 · 等待接管"
        isBusy && totalSteps > 0 -> "Muse · ${state.phase.label} ($doneSteps/$totalSteps)"
        isBusy -> "Muse · ${state.phase.label}"
        state.phase == LoopPhase.COMPLETED -> "Muse · 任务已完成"
        else -> "PocketForge · Muse"
    }

    val subtitleText = when {
        state.pendingApproval != null -> "请求执行：${state.pendingApproval?.toolName}"
        activeStep != null -> activeStep.title
        state.statusHeadline.isNotBlank() -> state.statusHeadline
        else -> "端侧智能体后台待命中"
    }

    // Compute progress fraction [0f..1f]
    val targetProgress = when {
        state.phase == LoopPhase.COMPLETED -> 1f
        totalSteps > 0 -> (doneSteps.toFloat() / totalSteps.coerceAtLeast(1)).coerceIn(0.12f, 0.96f)
        isBusy -> -1f // Indeterminate gliding orb
        else -> 0.15f
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Header: App Badge + Bold Title & Subtitle + Subtle Close
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accentColor),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (needsAttention) Icons.Rounded.PriorityHigh else Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(26.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = titleText,
                    color = Color(0xFF0F172A),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitleText,
                    color = Color(0xFF334155),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Color(0x160F172A))
                    .clickable(onClick = onCloseIsland),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = "关闭灵动胶囊",
                    tint = Color(0xFF475569),
                    modifier = Modifier.size(14.dp)
                )
            }
        }

        // 2. DiDi/HyperOS-Style Live Progress Track with Sliding Indicator Orb
        FocusProgressTrack(
            progress = targetProgress,
            accentColor = accentColor
        )

        // 3. Bottom Action Area: Contextual Approval OR Clean Centered "查看详情"
        val pendingApproval = state.pendingApproval
        if (pendingApproval != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FocusPillButton(
                    label = "拒绝",
                    bg = Color(0x28EF4444),
                    fg = Color(0xFFB91C1C),
                    onClick = onDeny,
                    modifier = Modifier.weight(1f)
                )
                FocusPillButton(
                    label = "本次允许",
                    bg = Color(0x280284C7),
                    fg = Color(0xFF0369A1),
                    onClick = onApproveSession,
                    modifier = Modifier.weight(1f)
                )
                FocusPillButton(
                    label = "允许",
                    bg = Color(0xFF10B981),
                    fg = Color.White,
                    onClick = onApproveOnce,
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "查看详情",
                    color = Color(0xFF1E293B),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onOpenApp)
                        .padding(horizontal = 18.dp, vertical = 6.dp)
                )
                if (isBusy) {
                    Spacer(Modifier.width(12.dp))
                    Surface(
                        onClick = onStopTask,
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0x22EF4444)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.Stop, null, tint = Color(0xFFDC2626), modifier = Modifier.size(13.dp))
                            Text("急停", color = Color(0xFFDC2626), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FocusProgressTrack(
    progress: Float, // -1f = indeterminate smooth glide
    accentColor: Color
) {
    val fraction = if (progress < 0f) {
        val transition = rememberInfiniteTransition(label = "focusGlide")
        val animated by transition.animateFloat(
            initialValue = 0.14f,
            targetValue = 0.86f,
            animationSpec = infiniteRepeatable(
                animation = tween(1600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "focusGlideFraction"
        )
        animated
    } else {
        progress.coerceIn(0.06f, 1f)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(20.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val totalWidth = maxWidth
        val thumbW = 24.dp
        val travelWidth = (totalWidth - thumbW).coerceAtLeast(0.dp)
        val thumbOffsetX = travelWidth * fraction

        // Unfilled pure-white track
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color.White.copy(alpha = 0.92f))
        )

        // Filled coral/status track up to sliding thumb
        Box(
            modifier = Modifier
                .width((thumbOffsetX + thumbW / 2).coerceAtMost(totalWidth))
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(accentColor)
        )

        // Sleek sliding capsule indicator node (like DiDi's car icon on the progress bar)
        Surface(
            modifier = Modifier
                .offset { IntOffset(thumbOffsetX.roundToPx(), 0) }
                .size(width = thumbW, height = 14.dp),
            shape = RoundedCornerShape(999.dp),
            color = Color.White,
            border = BorderStroke(1.2.dp, accentColor),
            shadowElevation = 0.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
            }
        }
    }
}

@Composable
private fun FocusPillButton(
    label: String,
    bg: Color,
    fg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        color = bg,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = fg,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}
