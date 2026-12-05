package com.pocketforge.agent.ui.design

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * V5 Dynamic Status Island
 * Replaces the cluttered 7-chip debug HUD strip:
 * - Completely hidden when idle & unexpanded (maximizing pure reading space).
 * - Floats down with snappy spring when executing or when user taps the top status trigger.
 * - Morphs with `animateContentSize` between compact live pill and 4-quadrant control card.
 */
@Composable
fun DynamicStatusIsland(
    visible: Boolean,
    expanded: Boolean,
    isRunning: Boolean,
    headline: String,
    contextFillPct: Int,
    contextSummaryText: String,
    deliverableCount: Int,
    residualMb: Double,
    virtualDisplayId: Int,
    virtualAlert: Boolean,
    browserTabCount: Int,
    onToggleExpand: () -> Unit,
    onDismiss: () -> Unit,
    onOpenContext: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenVirtualScreen: () -> Unit,
    onOpenBrowser: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(V5Motion.standardOffsetSpring) { -it - 16 } + fadeIn(),
        exit = slideOutVertically(V5Motion.standardOffsetSpring) { -it - 16 } + fadeOut(),
        modifier = modifier
    ) {
        Surface(
            color = V5Tokens.Colors.S1,
            shape = RoundedCornerShape(if (expanded) V5Tokens.Radius.lg else V5Tokens.Radius.pill),
            shadowElevation = if (V5Tokens.isDark) 6.dp else 10.dp,
            border = BorderStroke(
                width = 0.9.dp,
                color = if (virtualAlert) V5Tokens.Colors.Warning.copy(alpha = 0.6f)
                else V5Tokens.Colors.CardBorder
            ),
            modifier = Modifier.widthIn(max = 380.dp)
        ) {
            Box(
                modifier = Modifier.animateContentSize(animationSpec = V5Motion.standardSpring())
            ) {
                AnimatedContent(
                targetState = expanded,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "islandMorph"
            ) { isExpanded ->
                if (!isExpanded) {
                    // Compact Floating Pill
                    Row(
                        modifier = Modifier
                            .v5Pressable(onClick = onToggleExpand)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        V5PulseDot(
                            color = when {
                                virtualAlert -> V5Tokens.Colors.Warning
                                isRunning -> V5Tokens.Colors.Brand
                                contextFillPct >= 75 -> V5Tokens.Colors.Warning
                                else -> V5Tokens.Colors.Success
                            },
                            size = 7.dp,
                            pulsing = isRunning || virtualAlert
                        )
                        Text(
                            text = headline,
                            color = V5Tokens.Colors.TextPrimary,
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    // Expanded 4-Quadrant Telemetry & Quick-Launch Card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(V5Tokens.Space.lg),
                        verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.md)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                V5PulseDot(
                                    color = if (isRunning) V5Tokens.Colors.Brand else V5Tokens.Colors.Success,
                                    size = 8.dp,
                                    pulsing = isRunning
                                )
                                Text(
                                    text = headline,
                                    color = V5Tokens.Colors.TextPrimary,
                                    fontSize = V5Tokens.TypeSize.caption,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            V5IconButton(
                                icon = Icons.Rounded.Close,
                                size = 26.dp,
                                iconSize = 15.dp,
                                containerColor = V5Tokens.Colors.S2,
                                onClick = onDismiss
                            )
                        }

                        // Context Progress Bar
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(V5Tokens.Radius.md))
                                .background(V5Tokens.Colors.S2)
                                .v5Pressable(onClick = onOpenContext)
                                .padding(V5Tokens.Space.md),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Rounded.Compress, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(15.dp))
                                    Text("上下文窗口", color = V5Tokens.Colors.TextPrimary, fontSize = V5Tokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                                }
                                Text(
                                    contextSummaryText,
                                    color = if (contextFillPct >= 75) V5Tokens.Colors.Warning else V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.micro,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            LinearProgressIndicator(
                                progress = { (contextFillPct / 100f).coerceIn(0.02f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp)),
                                color = if (contextFillPct >= 75) V5Tokens.Colors.Warning else V5Tokens.Colors.Brand,
                                trackColor = V5Tokens.Colors.S1
                            )
                        }

                        // 3 Quick Container Tiles: Session Files · Virtual Display · Browser
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(V5Tokens.Space.sm)
                        ) {
                            IslandQuadTile(
                                icon = Icons.Rounded.FolderOpen,
                                title = "会话文件",
                                subtitle = if (residualMb > 0.05) "$deliverableCount 项 · 待清" else "$deliverableCount 项",
                                hasBadge = residualMb > 0.05,
                                badgeColor = V5Tokens.Colors.Warning,
                                onClick = onOpenFiles,
                                modifier = Modifier.weight(1f)
                            )
                            IslandQuadTile(
                                icon = Icons.Rounded.Smartphone,
                                title = "虚拟屏 #$virtualDisplayId",
                                subtitle = if (virtualAlert) "需口令接管" else "离屏静默",
                                hasBadge = virtualAlert,
                                badgeColor = V5Tokens.Colors.Warning,
                                onClick = onOpenVirtualScreen,
                                modifier = Modifier.weight(1f)
                            )
                            IslandQuadTile(
                                icon = Icons.Rounded.Language,
                                title = "协同浏览",
                                subtitle = "$browserTabCount 个标签",
                                hasBadge = false,
                                badgeColor = V5Tokens.Colors.Brand,
                                onClick = onOpenBrowser,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun IslandQuadTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    hasBadge: Boolean,
    badgeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(V5Tokens.Radius.md))
            .background(V5Tokens.Colors.S2)
            .v5Pressable(onClick = onClick)
            .padding(V5Tokens.Space.sm)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(icon, contentDescription = null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(16.dp))
                if (hasBadge) {
                    Box(modifier = Modifier.size(6.dp).clip(RoundedCornerShape(999.dp)).background(badgeColor))
                }
            }
            Text(title, color = V5Tokens.Colors.TextPrimary, fontSize = V5Tokens.TypeSize.micro, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(subtitle, color = V5Tokens.Colors.TextSecondary, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
