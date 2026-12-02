package com.pocketforge.agent.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketforge.core.runtime.ContextBreakdownSnapshot

/**
 * Compact, always-visible context-window gauge.
 *
 * Default state shows the percentage inside a colored ring. Tap opens the
 * full Context Studio (token breakdown, threshold, strategy, manual compaction).
 */
@Composable
fun ContextUsageIndicator(
    snapshot: ContextBreakdownSnapshot,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rawProgress = (snapshot.fillPercent / 100f).coerceIn(0f, 1f)
    val progress by animateFloatAsState(
        targetValue = rawProgress,
        animationSpec = V5Motion.standardSpring(),
        label = "contextUsageProgress"
    )
    val targetColor = when {
        snapshot.fillPercent >= 90 -> V5Tokens.Colors.Danger
        snapshot.fillPercent >= 75 -> V5Tokens.Colors.Warning
        else -> V5Tokens.Colors.Brand
    }
    val color by animateColorAsState(
        targetValue = targetColor,
        animationSpec = V5Motion.standardSpring(),
        label = "contextUsageColor"
    )

    Box(
        modifier = modifier
            .size(32.dp)
            .v5Pressable(onClick = onClick)
            .semantics {
                contentDescription = "上下文使用量 ${snapshot.fillPercent}%，点击查看详细数据"
            },
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(
            progress = { progress },
            modifier = Modifier.size(30.dp),
            strokeWidth = 2.4.dp,
            strokeCap = StrokeCap.Round,
            color = color,
            trackColor = V5Tokens.Colors.S2
        )
        Text(
            text = "${snapshot.fillPercent}%",
            color = color,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}
