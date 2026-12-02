package com.pocketforge.agent.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Muse Tactile Surface Card:
 * Warm paper/slate elevation with whisper-thin organic hairline border (`CardBorder`)
 * and stronger coral accent stroke when `selected = true`.
 */
@Composable
fun V5SurfaceCard(
    modifier: Modifier = Modifier,
    color: Color = V5Tokens.Colors.S1,
    radius: Dp = V5Tokens.Radius.lg,
    selected: Boolean = false,
    elevation: Dp = if (V5Tokens.isDark) 0.dp else 1.dp,
    padding: PaddingValues = PaddingValues(V5Tokens.Space.lg),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val interactiveMod = if (onClick != null) {
        modifier.v5Pressable(onClick = onClick)
    } else modifier

    val stroke = when {
        selected -> BorderStroke(1.5.dp, V5Tokens.Colors.BrandBorder)
        color == V5Tokens.Colors.S1 -> BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder)
        else -> null
    }

    Surface(
        modifier = interactiveMod,
        color = color,
        shape = RoundedCornerShape(radius),
        shadowElevation = elevation,
        border = stroke
    ) {
        Column(modifier = Modifier.padding(padding), content = content)
    }
}

/**
 * Muse Tactile Pill Button:
 * Primary buttons use Muse's high-contrast Charcoal Ink (`Ink` / `OnInk`) pill aesthetic,
 * avoiding shouty neon gradients while staying unmistakably tappable.
 */
@Composable
fun V5Button(
    text: String,
    icon: ImageVector? = null,
    primary: Boolean = true,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = when {
        !enabled -> V5Tokens.Colors.S2.copy(alpha = 0.55f)
        danger -> V5Tokens.Colors.DangerSoft
        primary -> V5Tokens.Colors.Ink
        else -> V5Tokens.Colors.S2
    }
    val fg = when {
        !enabled -> V5Tokens.Colors.TextMuted
        danger -> V5Tokens.Colors.Danger
        primary -> V5Tokens.Colors.OnInk
        else -> V5Tokens.Colors.TextPrimary
    }

    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(V5Tokens.Radius.pill))
            .background(bg)
            .v5Pressable(enabled = enabled, hapticOnTap = primary, onClick = onClick)
            .padding(horizontal = V5Tokens.Space.lg),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = text,
                color = fg,
                fontSize = V5Tokens.TypeSize.caption,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

/**
 * Circular Tonal Icon Button.
 */
@Composable
fun V5IconButton(
    icon: ImageVector,
    contentDescription: String? = null,
    tint: Color = V5Tokens.Colors.TextSecondary,
    containerColor: Color = Color.Transparent,
    size: Dp = 36.dp,
    iconSize: Dp = 19.dp,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(containerColor)
            .v5Pressable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * Muse Companion Presence Avatar (Anti-Robot / Anti-Sparkle Organic Pebble Emblem).
 * Gives the agent a warm, recognizable, human-friendly presence in threads & headers.
 */
@Composable
fun MuseCompanionAvatar(
    size: Dp = 28.dp,
    isThinking: Boolean = false,
    accentColor: Color = V5Tokens.Colors.Brand,
    modifier: Modifier = Modifier
) {
    val scale = if (isThinking) {
        val inf = rememberInfiniteTransition(label = "museBreath")
        val anim by inf.animateFloat(
            initialValue = 0.94f,
            targetValue = 1.07f,
            animationSpec = infiniteRepeatable(
                animation = tween(1100, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "museBreathScale"
        )
        anim
    } else 1f

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(percent = 38))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        accentColor,
                        accentColor.copy(alpha = 0.78f)
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(size * 0.24f)) {
            val w = this.size.width
            val h = this.size.height
            // Friendly warm eyes ("Jolly" / Muse companion motif)
            val eyeW = w * 0.22f
            val eyeH = h * 0.44f
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(w * 0.16f, h * 0.28f),
                size = Size(eyeW, eyeH),
                cornerRadius = CornerRadius(eyeW / 2f, eyeW / 2f)
            )
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(w * 0.62f, h * 0.28f),
                size = Size(eyeW, eyeH),
                cornerRadius = CornerRadius(eyeW / 2f, eyeW / 2f)
            )
        }
    }
}

/**
 * Muse Segmented Pill Control (Warm stone S2 track, crisp S1 elevated pill thumb).
 */
@Composable
fun V5SegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(V5Tokens.Radius.pill))
            .background(V5Tokens.Colors.S2)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val bg by animateColorAsState(
                targetValue = if (selected) V5Tokens.Colors.S1 else Color.Transparent,
                animationSpec = V5Motion.standardSpring(),
                label = "segBg"
            )
            val fg by animateColorAsState(
                targetValue = if (selected) V5Tokens.Colors.TextPrimary else V5Tokens.Colors.TextSecondary,
                animationSpec = V5Motion.standardSpring(),
                label = "segFg"
            )
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .v5Pressable { onSelect(idx) },
                color = bg,
                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                shadowElevation = if (selected && !V5Tokens.isDark) 1.dp else 0.dp
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                    Text(
                        text = label,
                        color = fg,
                        fontSize = V5Tokens.TypeSize.caption,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Muse Grouped Settings Card & Row.
 */
@Composable
fun V5SettingsGroup(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                color = V5Tokens.Colors.TextMuted,
                fontSize = V5Tokens.TypeSize.micro,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 6.dp, bottom = 8.dp)
            )
        }
        Surface(
            color = V5Tokens.Colors.S1,
            shape = RoundedCornerShape(V5Tokens.Radius.lg),
            border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
            shadowElevation = if (V5Tokens.isDark) 0.dp else 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(content = content)
        }
    }
}

@Composable
fun V5SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    trailingText: String? = null,
    iconTint: Color = V5Tokens.Colors.Brand,
    showDivider: Boolean = true,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val rowMod = if (onClick != null) {
        Modifier.fillMaxWidth().v5Pressable(onClick = onClick)
    } else Modifier.fillMaxWidth()

    Column(modifier = rowMod) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = V5Tokens.Space.lg, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(iconTint.copy(alpha = 0.13f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
            }

            Spacer(Modifier.width(V5Tokens.Space.md))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = V5Tokens.Colors.TextPrimary,
                    fontSize = V5Tokens.TypeSize.body,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = V5Tokens.Colors.TextSecondary,
                        fontSize = V5Tokens.TypeSize.caption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (trailingContent != null) {
                Spacer(Modifier.width(V5Tokens.Space.sm))
                trailingContent()
            } else {
                if (!trailingText.isNullOrBlank()) {
                    Text(
                        text = trailingText,
                        color = V5Tokens.Colors.TextMuted,
                        fontSize = V5Tokens.TypeSize.caption,
                        maxLines = 1
                    )
                    Spacer(Modifier.width(4.dp))
                }
                if (onClick != null) {
                    Icon(
                        Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = V5Tokens.Colors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 62.dp),
                thickness = 0.6.dp,
                color = V5Tokens.Colors.Divider
            )
        }
    }
}

/**
 * Semantic Status Tag (Soft tonal pill).
 */
@Composable
fun V5Tag(
    text: String,
    color: Color = V5Tokens.Colors.TextSecondary,
    containerColor: Color = V5Tokens.Colors.S2
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(V5Tokens.Radius.pill))
            .background(containerColor)
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = V5Tokens.TypeSize.micro,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}
