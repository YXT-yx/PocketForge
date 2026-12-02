package com.pocketforge.agent.ui.design

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

/**
 * PocketForge V5 Calibrated Physics & Motion System
 * - Standard Spring: damping 0.82, stiffness 400
 * - Snappy Spring: damping 0.70, stiffness 600
 * - Tactile press scale (0.96f), Shimmer Skeletons, Pulsing Indicators & Streaming Caret
 */
object V5Motion {
    fun <T> standardSpring() = spring<T>(dampingRatio = 0.82f, stiffness = 400f)
    fun <T> snappySpring() = spring<T>(dampingRatio = 0.70f, stiffness = 600f)

    val standardOffsetSpring = spring<IntOffset>(dampingRatio = 0.82f, stiffness = 400f)
    val snappyFloatSpring = spring<Float>(dampingRatio = 0.70f, stiffness = 600f)

    fun drillInTransition(forward: Boolean): ContentTransform {
        val dir = if (forward) 1 else -1
        return (slideInHorizontally(standardOffsetSpring) { full -> (full * 0.18f * dir).toInt() } +
            fadeIn(tween(200))) togetherWith
            (slideOutHorizontally(standardOffsetSpring) { full -> (-full * 0.12f * dir).toInt() } +
                fadeOut(tween(150)))
    }

    fun tabSwitchTransition(forward: Boolean): ContentTransform {
        val dir = if (forward) 1 else -1
        return (slideInHorizontally(standardOffsetSpring) { full -> (full * 0.08f * dir).toInt() } +
            fadeIn(tween(180))) togetherWith
            (slideOutHorizontally(standardOffsetSpring) { full -> (-full * 0.08f * dir).toInt() } +
                fadeOut(tween(140)))
    }

    fun containerExpandTransition(): ContentTransform =
        (scaleIn(initialScale = 0.92f, animationSpec = standardSpring()) + fadeIn(tween(220))) togetherWith
            (scaleOut(targetScale = 0.94f, animationSpec = standardSpring()) + fadeOut(tween(160)))
}

/**
 * Tactile scale-down on press (0.96f) with snappy spring rebound and optional haptic feedback.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.v5Pressable(
    enabled: Boolean = true,
    hapticOnTap: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.96f else 1f,
        animationSpec = V5Motion.snappyFloatSpring,
        label = "v5PressScale"
    )

    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .then(
            if (onLongClick != null) {
                Modifier.combinedClickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    onClick = {
                        if (hapticOnTap) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    }
                )
            } else {
                Modifier.clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    onClick = {
                        if (hapticOnTap) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    }
                )
            }
        )
}

/**
 * 1.2s cyclic pulsing dot for active execution & Dynamic Status Island.
 */
@Composable
fun V5PulseDot(
    color: Color = V5Tokens.Colors.Brand,
    size: Dp = 8.dp,
    pulsing: Boolean = true
) {
    if (!pulsing) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(color)
        )
        return
    }
    val inf = rememberInfiniteTransition(label = "v5Pulse")
    val ringScale by inf.animateFloat(
        initialValue = 1f,
        targetValue = 2.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ringScale"
    )
    val ringAlpha by inf.animateFloat(
        initialValue = 0.55f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ringAlpha"
    )
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size * 2.2f)) {
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    scaleX = ringScale
                    scaleY = ringScale
                    alpha = ringAlpha
                }
                .clip(CircleShape)
                .background(color)
        )
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(color)
        )
    }
}

/**
 * 900ms blinking caret appended to live streaming AI responses.
 */
@Composable
fun V5StreamingCaret(color: Color = V5Tokens.Colors.Brand) {
    val inf = rememberInfiniteTransition(label = "v5Caret")
    val alpha by inf.animateFloat(
        initialValue = 1f,
        targetValue = 0.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(450, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "caretAlpha"
    )
    Box(
        modifier = Modifier
            .width(6.dp)
            .height(15.dp)
            .graphicsLayer { this.alpha = alpha }
            .clip(RoundedCornerShape(2.dp))
            .background(color)
    )
}

/**
 * 1.4s Shimmer Skeleton bar replacing generic spinning loaders during thinking / fetching.
 */
@Composable
fun V5ShimmerBar(
    modifier: Modifier = Modifier
        .fillMaxWidth(0.72f)
        .height(12.dp),
    cornerRadius: Dp = 6.dp
) {
    val inf = rememberInfiniteTransition(label = "v5Shimmer")
    val progress by inf.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmerX"
    )
    val brush = Brush.linearGradient(
        colors = listOf(
            V5Tokens.Colors.S2,
            V5Tokens.Colors.S3,
            V5Tokens.Colors.S2
        ),
        start = Offset(progress, 0f),
        end = Offset(progress + 260f, 80f)
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(brush)
    )
}
