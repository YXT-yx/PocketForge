package com.pocketforge.capabilities.guiautomator

import android.content.Intent
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pocketforge.core.common.ApprovalDecision
import com.pocketforge.core.runtime.DurableAgentLoop
import kotlin.math.roundToInt

/**
 * Global Draggable Floating Overlay Capsule (`TYPE_APPLICATION_OVERLAY`).
 * Stays visible on top of third-party apps during GUI Agent runs, displaying live phase,
 * High-Risk Approval buttons, and 1-Tap Emergency Stop!
 */
class FloatingCapsuleService : LifecycleService(), SavedStateRegistryOwner {

    companion object {
        var boundLoop: DurableAgentLoop? = null
        var boundPhantomEngine: PhantomVirtualDisplayEngine? = null
    }

    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var windowManager: WindowManager? = null
    private var composeView: ComposeView? = null

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 110
        }

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@FloatingCapsuleService)
            setViewTreeSavedStateRegistryOwner(this@FloatingCapsuleService)
            setContent {
                val loop = boundLoop
                val phantom = boundPhantomEngine
                if (loop != null) {
                    val state by loop.liveState.collectAsState()
                    val vdState = phantom?.stateFlow?.collectAsState()?.value
                    MaterialTheme {
                        Surface(
                            modifier = Modifier
                                .widthIn(min = 230.dp, max = 360.dp)
                                .pointerInput(Unit) {
                                    detectDragGestures { change, dragAmount ->
                                        change.consume()
                                        params.x += dragAmount.x.roundToInt()
                                        params.y += dragAmount.y.roundToInt()
                                        windowManager?.updateViewLayout(this@apply, params)
                                    }
                                },
                            shape = RoundedCornerShape(22.dp),
                            color = Color(0xF00B0F19),
                            shadowElevation = 14.dp
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Spacer(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (vdState?.passwordPrivacyIntercepted == true) Color(0xFFF59E0B)
                                                else Color(0xFF10B981)
                                            )
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (vdState != null) "虚拟屏#${vdState.displayId} (零抢屏) · ${state.phase.label}"
                                            else "掌上智造 · ${state.phase.label}",
                                            color = Color(0xFF38BDF8),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = vdState?.stepSubtitle?.takeIf { vdState.targetPackage.isNotBlank() } ?: state.statusHeadline,
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    FilledTonalIconButton(
                                        onClick = { loop.emergencyStop() },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.StopCircle,
                                            contentDescription = "急停",
                                            tint = Color(0xFFF87171)
                                        )
                                    }
                                }

                                state.pendingApproval?.let { req ->
                                    Row(
                                        modifier = Modifier.padding(top = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "确认执行 `${req.toolName}`?",
                                            color = Color(0xFFFBBF24),
                                            fontSize = 11.sp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        FilledTonalIconButton(
                                            onClick = { loop.resolveApproval(ApprovalDecision.APPROVE_ONCE) },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(Icons.Default.Check, "允许", tint = Color(0xFF34D399))
                                        }
                                        FilledTonalIconButton(
                                            onClick = { loop.resolveApproval(ApprovalDecision.DENY) },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(Icons.Default.Close, "拒绝", tint = Color(0xFFF87171))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        composeView = view
        windowManager?.addView(view, params)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    override fun onDestroy() {
        composeView?.let { runCatching { windowManager?.removeView(it) } }
        composeView = null
        super.onDestroy()
    }
}
