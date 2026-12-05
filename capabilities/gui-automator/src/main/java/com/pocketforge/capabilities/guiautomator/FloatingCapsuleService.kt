package com.pocketforge.capabilities.guiautomator

import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pocketforge.core.common.ApprovalDecision
import com.pocketforge.core.runtime.LiveLoopState
import com.pocketforge.core.runtime.DurableAgentLoop
import com.pocketforge.core.runtime.LoopPhase
import com.pocketforge.core.runtime.PlanStepStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Flagship Dynamic Island (`灵动岛`) Cross-App Overlay (`TYPE_APPLICATION_OVERLAY`).
 * - Anchors cleanly to the top center front-camera punch-hole bar (`LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`).
 * - Smooth spring morphing between Compact Camera Pill and Expanded Rich Detail Card.
 * - Tap outside to auto-collapse; auto-expands on High-Risk Approval / User Decision / Privacy Lock.
 * - Live waveform indicator, plan checklist progress, Swarm sub-agent badges, 1-tap Return to App & Emergency Stop.
 */
class FloatingCapsuleService : LifecycleService(), SavedStateRegistryOwner {

    companion object {
        var boundLoop: DurableAgentLoop? = null
        var boundPhantomEngine: PhantomVirtualDisplayEngine? = null
        var onOpenHostApp: (() -> Unit)? = null

        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()
    }

    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var windowManager: WindowManager? = null
    private var rootContainer: FrameLayout? = null
    private val expandedState = mutableStateOf(false)

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        _isRunningFlow.value = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val density = resources.displayMetrics.density
        val (anchorY, cutoutGapDp) = computeCameraCutoutMetrics(density)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = anchorY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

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
                if (loop != null) {
                    val state by loop.liveState.collectAsState()
                    val vdState = phantom?.stateFlow?.collectAsState()?.value

                    // Auto-expand smoothly when user action is urgently required!
                    LaunchedEffect(
                        state.pendingApproval?.id,
                        state.pendingAskUser?.requestId,
                        vdState?.passwordPrivacyIntercepted
                    ) {
                        if (state.pendingApproval != null ||
                            state.pendingAskUser != null ||
                            vdState?.passwordPrivacyIntercepted == true
                        ) {
                            expandedState.value = true
                        }
                    }

                    MaterialTheme {
                        DynamicIslandSurface(
                            state = state,
                            vdState = vdState,
                            expanded = expanded,
                            cutoutGapDp = cutoutGapDp,
                            onToggleExpand = { expandedState.value = !expandedState.value },
                            onCollapse = { expandedState.value = false },
                            onOpenApp = {
                                expandedState.value = false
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
                            onDragDelta = { dx, dy ->
                                params.x += dx.roundToInt()
                                params.y = (params.y + dy.roundToInt()).coerceIn(0, (360 * density).toInt())
                                runCatching { windowManager?.updateViewLayout(container, params) }
                            },
                            onDragEnd = {
                                // Magnetic snap back to center camera alignment if near horizontal center!
                                if (abs(params.x) < (48 * density).toInt()) {
                                    params.x = 0
                                    runCatching { windowManager?.updateViewLayout(container, params) }
                                }
                            }
                        )
                    }
                }
            }
        }

        container.addView(composeView)
        rootContainer = container
        runCatching { windowManager?.addView(container, params) }
    }

    /**
     * Detects the front camera DisplayCutout position on Android 11+ (API 30+)
     * so the Dynamic Island wraps naturally around the punch-hole bar.
     */
    private fun computeCameraCutoutMetrics(density: Float): Pair<Int, Dp> {
        val fallbackY = (8 * density).roundToInt()
        val cutout = runCatching {
            windowManager?.currentWindowMetrics?.windowInsets?.displayCutout
        }.getOrNull() ?: return fallbackY to 18.dp

        val topRect = cutout.boundingRectTop
        if (topRect.width() > 0 && topRect.height() > 0) {
            val yPx = (topRect.top - (3 * density)).roundToInt().coerceAtLeast((4 * density).roundToInt())
            val gapDp = ((topRect.width() / density) + 8f).coerceIn(22f, 56f).dp
            return yPx to gapDp
        }
        return fallbackY to 18.dp
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    override fun onDestroy() {
        _isRunningFlow.value = false
        rootContainer?.let { runCatching { windowManager?.removeView(it) } }
        rootContainer = null
        super.onDestroy()
    }
}

@Composable
private fun DynamicIslandSurface(
    state: LiveLoopState,
    vdState: PhantomVirtualScreenState?,
    expanded: Boolean,
    cutoutGapDp: Dp,
    onToggleExpand: () -> Unit,
    onCollapse: () -> Unit,
    onOpenApp: () -> Unit,
    onApproveOnce: () -> Unit,
    onApproveSession: () -> Unit,
    onDeny: () -> Unit,
    onStopTask: () -> Unit,
    onCloseIsland: () -> Unit,
    onDragDelta: (Float, Float) -> Unit,
    onDragEnd: () -> Unit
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

    val accentColor by animateColorAsState(
        targetValue = when {
            needsAttention -> Color(0xFFF59E0B)
            isBusy -> Color(0xFF38BDF8)
            state.phase == LoopPhase.COMPLETED -> Color(0xFF34D399)
            else -> Color(0xFFE07A5F)
        },
        animationSpec = tween(260),
        label = "islandAccent"
    )

    val targetWidth by animateDpAsState(
        targetValue = when {
            expanded -> 346.dp
            needsAttention -> 244.dp
            isBusy -> 228.dp
            else -> 148.dp
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "islandWidth"
    )

    val targetCorner by animateDpAsState(
        targetValue = if (expanded) 28.dp else 20.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "islandCorner"
    )

    val borderColor by animateColorAsState(
        targetValue = when {
            needsAttention -> Color(0xAAF59E0B)
            expanded -> Color(0x38FFFFFF)
            isBusy -> Color(0x5538BDF8)
            else -> Color(0x28FFFFFF)
        },
        animationSpec = tween(260),
        label = "islandBorder"
    )

    Surface(
        modifier = Modifier
            .width(targetWidth)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragEnd() }
                ) { change, dragAmount ->
                    change.consume()
                    onDragDelta(dragAmount.x, dragAmount.y)
                }
            },
        shape = RoundedCornerShape(targetCorner),
        color = if (expanded) Color(0xF70A0C12) else Color(0xFF000000),
        border = BorderStroke(if (needsAttention) 1.1.dp else 0.75.dp, borderColor),
        shadowElevation = 0.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
        ) {
            AnimatedContent(
                targetState = expanded,
                transitionSpec = {
                    fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                },
                label = "islandModeSwitch"
            ) { isExpanded ->
                if (!isExpanded) {
                    CompactIslandPill(
                        state = state,
                        isBusy = isBusy,
                        needsAttention = needsAttention,
                        accentColor = accentColor,
                        cutoutGapDp = cutoutGapDp,
                        onClick = onToggleExpand
                    )
                } else {
                    ExpandedIslandCard(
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
}

@Composable
private fun CompactIslandPill(
    state: LiveLoopState,
    isBusy: Boolean,
    needsAttention: Boolean,
    accentColor: Color,
    cutoutGapDp: Dp,
    onClick: () -> Unit
) {
    val doneSteps = state.planSteps.count { it.status == PlanStepStatus.DONE }
    val totalSteps = state.planSteps.size
    val swarmCount = state.activeSubAgents.count { it.running }

    val leftText = when {
        needsAttention -> "待确认"
        swarmCount > 0 -> "协同×$swarmCount"
        isBusy -> when (state.phase) {
            LoopPhase.PLANNING -> "规划中"
            LoopPhase.ACTING -> "执行中"
            LoopPhase.VERIFYING -> "核验中"
            else -> "思考中"
        }
        state.phase == LoopPhase.COMPLETED -> "已完成"
        else -> "Muse"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Left Wing (left of camera punch-hole)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IslandPulseOrb(color = accentColor, pulsing = isBusy || needsAttention, size = 8.dp)
            Text(
                text = leftText,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }

        // Center Camera Punch-Hole Safe Gap
        Spacer(Modifier.width(cutoutGapDp))

        // Right Wing (right of camera punch-hole)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            when {
                needsAttention -> {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF59E0B)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.PriorityHigh,
                            contentDescription = "待处理",
                            tint = Color.Black,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
                isBusy -> {
                    if (totalSteps > 0) {
                        Text(
                            text = "$doneSteps/$totalSteps",
                            color = Color(0xFF94A3B8),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    IslandLiveWaveform(color = accentColor)
                }
                else -> {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpandedIslandCard(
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
    val latestNote = state.progressLog.lastOrNull().orEmpty()
        .ifBlank { vdState?.stepSubtitle?.takeIf { vdState.targetPackage.isNotBlank() }.orEmpty() }
        .ifBlank { state.streamingAnswer.lines().lastOrNull { it.isNotBlank() }.orEmpty() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                IslandPulseOrb(color = accentColor, pulsing = isBusy || needsAttention, size = 10.dp)
                Text(
                    text = "PocketForge · Muse",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Surface(
                    color = accentColor.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = if (isBusy && state.currentIteration > 0) "${state.phase.label} · #${state.currentIteration}" else state.phase.label,
                        color = accentColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color(0x22FFFFFF))
                        .clickable(onClick = onCollapse),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.KeyboardArrowUp, "收起", tint = Color(0xFFCBD5E1), modifier = Modifier.size(16.dp))
                }
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color(0x22FFFFFF))
                        .clickable(onClick = onCloseIsland),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Close, "关闭灵动岛", tint = Color(0xFF94A3B8), modifier = Modifier.size(14.dp))
                }
            }
        }

        // 2. Live Headline + Progress Bar
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = state.statusHeadline.ifBlank { "端侧智能体待命中，随时响应指令" },
                color = Color(0xFFF8FAFC),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (isBusy) {
                if (totalSteps > 0) {
                    LinearProgressIndicator(
                        progress = { (doneSteps.toFloat() / totalSteps.coerceAtLeast(1)).coerceIn(0.08f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = accentColor,
                        trackColor = Color(0x22FFFFFF)
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = accentColor,
                        trackColor = Color(0x22FFFFFF)
                    )
                }
            }
        }

        // 3. Active Tools / Swarm Sub-Agents / Current Plan Step
        if (state.activeSubAgents.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.activeSubAgents.take(4).forEach { sub ->
                    val running = sub.running
                    Surface(
                        color = Color(0x1AFFFFFF),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            IslandPulseOrb(
                                color = if (running) Color(0xFF38BDF8) else Color(0xFF34D399),
                                pulsing = running,
                                size = 6.dp
                            )
                            Text(
                                text = sub.roleBadge.take(12),
                                color = Color(0xFFE2E8F0),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        } else if (state.activeToolNames.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.activeToolNames.take(3).forEach { toolName ->
                    Surface(
                        color = Color(0x1A38BDF8),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = toolName,
                            color = Color(0xFF7DD3FC),
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }

        if (activeStep != null || latestNote.isNotBlank()) {
            Surface(
                color = Color(0x14FFFFFF),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    if (activeStep != null) {
                        Text(
                            text = "进行中 ($doneSteps/$totalSteps)：${activeStep.title}",
                            color = Color(0xFFE2E8F0),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (latestNote.isNotBlank()) {
                        Text(
                            text = latestNote,
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 4. Contextual Interactive Action Bar (Approval / AskUser / Standard Controls)
        val pendingApproval = state.pendingApproval
        val pendingAsk = state.pendingAskUser
        when {
            pendingApproval != null -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "高危操作确认：${pendingApproval.toolName}",
                        color = Color(0xFFFBBF24),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IslandActionButton(
                            label = "拒绝",
                            bg = Color(0x2EF87171),
                            fg = Color(0xFFFCA5A5),
                            onClick = onDeny,
                            modifier = Modifier.weight(1f)
                        )
                        IslandActionButton(
                            label = "本次允许",
                            bg = Color(0x2E38BDF8),
                            fg = Color(0xFF7DD3FC),
                            onClick = onApproveSession,
                            modifier = Modifier.weight(1f)
                        )
                        IslandActionButton(
                            label = "允许",
                            bg = Color(0xFF10B981),
                            fg = Color.Black,
                            onClick = onApproveOnce,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            pendingAsk != null -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "需要决策：${pendingAsk.title}",
                        color = Color(0xFFFBBF24),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IslandActionButton(
                        label = "立即返回选择",
                        bg = Color(0xFFF59E0B),
                        fg = Color.Black,
                        onClick = onOpenApp
                    )
                }
            }

            else -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IslandActionButton(
                        label = "返回主界面",
                        bg = Color(0x24FFFFFF),
                        fg = Color.White,
                        icon = Icons.Rounded.OpenInNew,
                        onClick = onOpenApp,
                        modifier = Modifier.weight(1f)
                    )
                    if (isBusy) {
                        IslandActionButton(
                            label = "急停任务",
                            bg = Color(0x33F87171),
                            fg = Color(0xFFFCA5A5),
                            icon = Icons.Rounded.Stop,
                            onClick = onStopTask,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        IslandActionButton(
                            label = "收起胶囊",
                            bg = Color(0x18FFFFFF),
                            fg = Color(0xFFCBD5E1),
                            onClick = onCollapse,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IslandActionButton(
    label: String,
    bg: Color,
    fg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    Surface(
        onClick = onClick,
        color = bg,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(5.dp))
            }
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

@Composable
private fun IslandPulseOrb(color: Color, pulsing: Boolean, size: Dp) {
    val alpha = if (pulsing) {
        val transition = rememberInfiniteTransition(label = "islandOrbPulse")
        val a by transition.animateFloat(
            initialValue = 0.4f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(720, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "orbAlpha"
        )
        a
    } else 1f

    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(color.copy(alpha = alpha))
    )
}

@Composable
private fun IslandLiveWaveform(color: Color) {
    val transition = rememberInfiniteTransition(label = "islandWaveform")
    val h1 by transition.animateFloat(
        initialValue = 4f, targetValue = 13f,
        animationSpec = infiniteRepeatable(tween(420, easing = LinearEasing), RepeatMode.Reverse),
        label = "bar1"
    )
    val h2 by transition.animateFloat(
        initialValue = 12f, targetValue = 5f,
        animationSpec = infiniteRepeatable(tween(340, easing = LinearEasing), RepeatMode.Reverse),
        label = "bar2"
    )
    val h3 by transition.animateFloat(
        initialValue = 6f, targetValue = 14f,
        animationSpec = infiniteRepeatable(tween(480, easing = LinearEasing), RepeatMode.Reverse),
        label = "bar3"
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        listOf(h1, h2, h3).forEach { h ->
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(h.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(color)
            )
        }
    }
}
