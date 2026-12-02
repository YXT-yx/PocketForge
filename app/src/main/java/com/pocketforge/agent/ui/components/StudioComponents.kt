package com.pocketforge.agent.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.agent.ui.theme.StudioColors

/**
 * Tactile Warm Studio Panel (adaptive Light & Dark).
 */
@Composable
fun StudioPanel(
    modifier: Modifier = Modifier,
    containerColor: Color = StudioColors.BgSurface,
    borderColor: Color = Color.Transparent,
    cornerRadius: Dp = 18.dp,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val resolvedBorder = when {
        borderColor != Color.Transparent && borderColor != StudioColors.BorderSubtle -> BorderStroke(1.dp, borderColor)
        else -> BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder)
    }
    Surface(
        modifier = modifier,
        color = containerColor,
        shape = RoundedCornerShape(cornerRadius),
        shadowElevation = if (V5Tokens.isDark) 0.dp else 1.dp,
        border = resolvedBorder
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

/**
 * Soft Tonal Status Pill Badge.
 */
@Composable
fun StatusPill(
    text: String,
    accentColor: Color,
    pulsingDot: Boolean = false,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(accentColor.copy(alpha = 0.13f))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (pulsingDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = text,
            color = accentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

/**
 * Warm Pill Segmented Tab Row.
 */
@Composable
fun SegmentedTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(V5Tokens.Colors.S2)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        tabs.forEachIndexed { index, title ->
            val selected = index == selectedIndex
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onSelect(index) },
                color = if (selected) V5Tokens.Colors.S1 else Color.Transparent,
                shape = RoundedCornerShape(999.dp),
                shadowElevation = if (selected && !V5Tokens.isDark) 1.dp else 0.dp
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = title,
                        color = if (selected) StudioColors.TextPrimary else StudioColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

/**
 * Compact Studio Action Pill Button.
 */
@Composable
fun StudioPrimaryButton(
    text: String,
    icon: ImageVector? = null,
    accent: Color = V5Tokens.Colors.Ink,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val contentCol = if (accent == V5Tokens.Colors.Ink) V5Tokens.Colors.OnInk else Color.White
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(999.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = accent,
            contentColor = contentCol,
            disabledContainerColor = StudioColors.BgElevated,
            disabledContentColor = StudioColors.TextMuted
        ),
        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 5.dp),
        modifier = modifier.height(32.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun StudioGhostButton(
    text: String,
    icon: ImageVector? = null,
    textColor: Color = StudioColors.TextPrimary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(999.dp))
            .clickable { onClick() },
        color = StudioColors.BgElevated,
        shape = RoundedCornerShape(999.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = textColor, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(text, color = textColor, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/**
 * Bento Telemetry Metric Card.
 */
@Composable
fun MetricStatCard(
    label: String,
    value: String,
    subtext: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    StudioPanel(
        modifier = modifier,
        contentPadding = PaddingValues(14.dp),
        borderColor = accent.copy(alpha = 0.24f)
    ) {
        Text(label, color = StudioColors.TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        Text(value, color = StudioColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(subtext, color = accent, fontSize = 11.5.sp)
    }
}

/**
 * Muse Editorial Markdown & Adaptive Syntax-Colored Code Block Renderer.
 * Warm readable typography, generous line spacing, and full Light/Dark contrast support.
 */
@Composable
fun RichMarkdownView(
    markdown: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val blocks = parseMarkdownBlocks(markdown)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in blocks) {
            when (block) {
                is MdBlock.Heading -> {
                    val size = when (block.level) {
                        1 -> 17.sp
                        2 -> 15.5.sp
                        else -> 14.5.sp
                    }
                    Text(
                        text = renderInlineMarkdown(block.text),
                        fontSize = size,
                        lineHeight = (size.value + 6).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = StudioColors.TextPrimary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                is MdBlock.CodeFence -> {
                    Surface(
                        color = V5Tokens.Colors.CodeSurface,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(V5Tokens.Colors.S2.copy(alpha = 0.65f))
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = block.language.ifBlank { "code" }.lowercase(),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    color = StudioColors.TextSecondary,
                                    fontWeight = FontWeight.Medium
                                )
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable { copyToClipboard(context, block.code) }
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        contentDescription = "复制代码",
                                        tint = StudioColors.TextSecondary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("复制", fontSize = 11.sp, color = StudioColors.TextSecondary)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(13.dp)
                            ) {
                                Text(
                                    text = highlightSyntaxCode(block.code),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.5.sp,
                                    lineHeight = 19.sp
                                )
                            }
                        }
                    }
                }
                is MdBlock.Quote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(V5Tokens.Colors.BrandSoft.copy(alpha = 0.5f))
                            .padding(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(20.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(V5Tokens.Colors.Brand)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = renderInlineMarkdown(block.text),
                            fontSize = 14.sp,
                            lineHeight = 21.sp,
                            color = StudioColors.TextSecondary
                        )
                    }
                }
                is MdBlock.Bullet -> {
                    Row(modifier = Modifier.fillMaxWidth().padding(start = 2.dp)) {
                        Text(
                            text = block.prefix,
                            color = V5Tokens.Colors.Brand,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.5.sp,
                            modifier = Modifier.width(22.dp)
                        )
                        Text(
                            text = renderInlineMarkdown(block.text),
                            fontSize = 15.sp,
                            lineHeight = 23.sp,
                            color = StudioColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MdBlock.Table -> {
                    Surface(
                        color = V5Tokens.Colors.S1,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            block.rows.forEachIndexed { rIdx, cols ->
                                val isHeader = rIdx == 0
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(if (isHeader) V5Tokens.Colors.S2 else Color.Transparent)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    cols.forEach { cell ->
                                        Text(
                                            text = renderInlineMarkdown(cell),
                                            fontSize = 12.5.sp,
                                            fontWeight = if (isHeader) FontWeight.SemiBold else FontWeight.Normal,
                                            color = StudioColors.TextPrimary,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                if (rIdx < block.rows.lastIndex) {
                                    Box(modifier = Modifier.fillMaxWidth().height(0.7.dp).background(StudioColors.BorderSubtle))
                                }
                            }
                        }
                    }
                }
                is MdBlock.DividerRule -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .height(0.8.dp)
                            .background(StudioColors.BorderSubtle)
                    )
                }
                is MdBlock.Paragraph -> {
                    Text(
                        text = renderInlineMarkdown(block.text),
                        fontSize = 15.sp,
                        lineHeight = 23.5.sp,
                        color = StudioColors.TextPrimary
                    )
                }
            }
        }
    }
}

fun highlightSyntaxCode(code: String): AnnotatedString = buildAnnotatedString {
    val isDark = V5Tokens.isDark
    val strCol = if (isDark) Color(0xFF7DD3A8) else Color(0xFF1F7A54)
    val annCol = if (isDark) Color(0xFFE6A545) else Color(0xFFB36812)
    val kwCol = if (isDark) Color(0xFFE87756) else Color(0xFFC44D2B)
    val typeCol = if (isDark) Color(0xFF7AB2E8) else Color(0xFF285F96)
    val numCol = if (isDark) Color(0xFFDF7B98) else Color(0xFFA63E60)
    val commentCol = if (isDark) Color(0xFF7B766D) else Color(0xFF8C867C)

    val lines = code.lines()
    lines.forEachIndexed { idx, line ->
        val trimmed = line.trimStart()
        when {
            trimmed.startsWith("//") || trimmed.startsWith("#") || trimmed.startsWith("<!--") -> {
                withStyle(SpanStyle(color = commentCol, fontStyle = FontStyle.Italic)) {
                    append(line)
                }
            }
            line.startsWith("+") && !line.startsWith("+++") -> {
                withStyle(SpanStyle(color = V5Tokens.Colors.Success, background = V5Tokens.Colors.SuccessSoft)) {
                    append(line)
                }
            }
            line.startsWith("-") && !line.startsWith("---") -> {
                withStyle(SpanStyle(color = V5Tokens.Colors.Danger, background = V5Tokens.Colors.DangerSoft)) {
                    append(line)
                }
            }
            else -> {
                var pos = 0
                for (match in CODE_TOKEN_REGEX.findAll(line)) {
                    if (match.range.first > pos) {
                        withStyle(SpanStyle(color = StudioColors.TextPrimary)) {
                            append(line.substring(pos, match.range.first))
                        }
                    }
                    val tok = match.value
                    val tokenColor = when {
                        tok.startsWith("\"") || tok.startsWith("'") -> strCol
                        tok.startsWith("@") -> annCol
                        tok in CODE_KEYWORDS -> kwCol
                        tok.firstOrNull()?.isUpperCase() == true -> typeCol
                        tok.all { it.isDigit() } -> numCol
                        else -> StudioColors.TextPrimary
                    }
                    withStyle(SpanStyle(color = tokenColor)) {
                        append(tok)
                    }
                    pos = match.range.last + 1
                }
                if (pos < line.length) {
                    withStyle(SpanStyle(color = StudioColors.TextPrimary)) {
                        append(line.substring(pos))
                    }
                }
            }
        }
        if (idx < lines.lastIndex) append('\n')
    }
}

private val CODE_KEYWORDS = setOf(
    "package", "import", "class", "interface", "object", "fun", "val", "var", "public", "private",
    "protected", "static", "final", "void", "int", "boolean", "return", "if", "else", "for", "while",
    "when", "new", "override", "suspend", "true", "false", "null", "extends", "implements", "try", "catch"
)

private val CODE_TOKEN_REGEX = Regex(""""[^"\\]*(?:\\.[^"\\]*)*"|@[a-zA-Z0-9_]+|\b[a-zA-Z_][a-zA-Z0-9_]*\b|\b\d+\b""")

private sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class CodeFence(val language: String, val code: String) : MdBlock()
    data class Quote(val text: String) : MdBlock()
    data class Bullet(val prefix: String, val text: String) : MdBlock()
    data class Table(val rows: List<List<String>>) : MdBlock()
    data object DividerRule : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val lines = raw.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trim = line.trim()
        when {
            trim.startsWith("```") -> {
                val lang = trim.removePrefix("```").trim()
                val buf = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    if (buf.isNotEmpty()) buf.append('\n')
                    buf.append(lines[i])
                    i++
                }
                blocks += MdBlock.CodeFence(lang, buf.toString())
            }
            trim.startsWith("|") && trim.endsWith("|") -> {
                val tableRows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].trim().let { it.startsWith("|") && it.endsWith("|") }) {
                    val rowLine = lines[i].trim().trim('|')
                    val cells = rowLine.split("|").map { it.trim() }
                    val isSeparator = cells.all { c -> c.all { ch -> ch == '-' || ch == ':' || ch == ' ' } && c.isNotEmpty() }
                    if (!isSeparator && cells.isNotEmpty()) {
                        tableRows += cells
                    }
                    i++
                }
                if (tableRows.isNotEmpty()) {
                    blocks += MdBlock.Table(tableRows)
                }
                continue
            }
            trim == "---" || trim == "***" || trim == "___" -> blocks += MdBlock.DividerRule
            trim.startsWith("### ") -> blocks += MdBlock.Heading(3, trim.removePrefix("### "))
            trim.startsWith("## ") -> blocks += MdBlock.Heading(2, trim.removePrefix("## "))
            trim.startsWith("# ") -> blocks += MdBlock.Heading(1, trim.removePrefix("# "))
            trim.startsWith("> ") -> blocks += MdBlock.Quote(trim.removePrefix("> "))
            trim.startsWith("- ") || trim.startsWith("* ") || trim.startsWith("• ") ->
                blocks += MdBlock.Bullet("•", trim.drop(2).trim())
            NUMBERED_REGEX.containsMatchIn(trim) -> {
                val num = trim.substringBefore('.') + "."
                val rest = trim.substringAfter('.').trim()
                blocks += MdBlock.Bullet(num, rest)
            }
            trim.isNotEmpty() -> blocks += MdBlock.Paragraph(line)
        }
        i++
    }
    return blocks
}

private val NUMBERED_REGEX = Regex("""^\d+\.\s+""")
private val INLINE_MD_REGEX = Regex("""`([^`]+)`|\*\*([^*]+)\*\*""")

private fun renderInlineMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    var lastIdx = 0
    for (match in INLINE_MD_REGEX.findAll(text)) {
        if (match.range.first > lastIdx) {
            append(text.substring(lastIdx, match.range.first))
        }
        val codeSpan = match.groups[1]?.value
        val boldSpan = match.groups[2]?.value
        if (codeSpan != null) {
            withStyle(
                SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    color = V5Tokens.Colors.Brand,
                    background = V5Tokens.Colors.S2,
                    fontSize = 13.sp
                )
            ) {
                append(" $codeSpan ")
            }
        } else if (boldSpan != null) {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = StudioColors.TextPrimary)) {
                append(boldSpan)
            }
        }
        lastIdx = match.range.last + 1
    }
    if (lastIdx < text.length) {
        append(text.substring(lastIdx))
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("PocketForge Code", text))
    Toast.makeText(context, "代码已复制", Toast.LENGTH_SHORT).show()
}
