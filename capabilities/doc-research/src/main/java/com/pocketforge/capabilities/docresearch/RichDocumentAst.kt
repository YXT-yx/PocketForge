package com.pocketforge.capabilities.docresearch

/**
 * Structured Rich Document AST parsed from extended GitHub-Flavored Markdown.
 * Supports headings, rich inline spans (**bold**, *italic*, `code`, [link](url)),
 * GFM tables, callouts (> [!NOTE]), checklists/lists, fenced code blocks,
 * native vector charts (```chart), executive KPI metric cards (```kpi), and embedded images (![alt](path)).
 */
sealed interface DocBlock {
    data class Heading(val level: Int, val text: String) : DocBlock
    data class Paragraph(val text: String) : DocBlock
    data class Callout(val kind: CalloutKind, val title: String, val body: String) : DocBlock
    data class BulletList(val ordered: Boolean, val items: List<DocListItem>) : DocBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : DocBlock
    data class CodeFence(val language: String, val code: String) : DocBlock
    data class Chart(
        val chartType: ChartKind,
        val title: String,
        val unit: String,
        val items: List<ChartDatum>
    ) : DocBlock
    data class KpiRow(val metrics: List<KpiMetric>) : DocBlock
    data class ImageEmbed(val caption: String, val path: String) : DocBlock
    data object Divider : DocBlock
}

enum class CalloutKind(val defaultLabel: String) {
    NOTE("说明"),
    TIP("建议"),
    IMPORTANT("核心要点"),
    WARNING("注意"),
    CAUTION("风险提示"),
    QUOTE("引用")
}

enum class ChartKind { BAR, LINE, DONUT }

data class ChartDatum(val label: String, val value: Float)

data class KpiMetric(val label: String, val value: String, val delta: String = "")

data class DocListItem(
    val indexLabel: String,
    val checked: Boolean?, // null = normal bullet/number, true = [x], false = [ ]
    val text: String
)

sealed interface InlineRun {
    data class Plain(val text: String) : InlineRun
    data class Bold(val text: String) : InlineRun
    data class Italic(val text: String) : InlineRun
    data class Code(val text: String) : InlineRun
    data class Link(val label: String, val url: String) : InlineRun
}

object RichDocumentAst {

    private val imageLineRegex = Regex("""^!\[([^\]]*)]\(([^)]+)\)\s*$""")
    private val orderedItemRegex = Regex("""^(\d+)\.\s+(.*)$""")
    private val unorderedItemRegex = Regex("""^[-*+]\s+(.*)$""")
    private val calloutTagRegex = Regex("""^\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\s*(.*)$""", RegexOption.IGNORE_CASE)

    fun parse(markdown: String): List<DocBlock> {
        val lines = markdown.replace("\r\n", "\n").lines()
        val blocks = mutableListOf<DocBlock>()
        var i = 0

        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()

            if (trimmed.isEmpty()) {
                i++
                continue
            }

            // 1. Fenced block: ```chart, ```kpi, or ```lang code
            if (trimmed.startsWith("```")) {
                val fenceTag = trimmed.removePrefix("```").trim()
                val buf = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    buf += lines[i]
                    i++
                }
                if (i < lines.size) i++ // consume closing ```
                when (fenceTag.lowercase()) {
                    "chart", "chart:bar", "chart:line", "chart:pie", "chart:donut" -> {
                        val parsedChart = parseChartFence(fenceTag, buf)
                        if (parsedChart != null) blocks += parsedChart
                        else blocks += DocBlock.CodeFence(fenceTag, buf.joinToString("\n"))
                    }
                    "kpi", "metrics" -> {
                        val metrics = parseKpiFence(buf)
                        if (metrics.isNotEmpty()) blocks += DocBlock.KpiRow(metrics)
                        else blocks += DocBlock.CodeFence(fenceTag, buf.joinToString("\n"))
                    }
                    else -> blocks += DocBlock.CodeFence(fenceTag.ifBlank { "text" }, buf.joinToString("\n"))
                }
                continue
            }

            // 2. Horizontal Rule
            if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
                blocks += DocBlock.Divider
                i++
                continue
            }

            // 3. Headings (#, ##, ###, ####)
            if (trimmed.startsWith("#")) {
                val hashes = trimmed.takeWhile { it == '#' }.length
                if (hashes in 1..4 && trimmed.length > hashes && trimmed[hashes] == ' ') {
                    blocks += DocBlock.Heading(
                        level = hashes.coerceAtMost(3),
                        text = trimmed.substring(hashes + 1).trim()
                    )
                    i++
                    continue
                }
            }

            // 4. Standalone Embedded Image ![caption](path)
            val imgMatch = imageLineRegex.matchEntire(trimmed)
            if (imgMatch != null) {
                blocks += DocBlock.ImageEmbed(
                    caption = imgMatch.groupValues[1].trim(),
                    path = imgMatch.groupValues[2].trim()
                )
                i++
                continue
            }

            // 5. GFM Table
            if (trimmed.contains("|") && i + 1 < lines.size && isTableSeparatorLine(lines[i + 1].trim())) {
                val headers = splitTableCells(trimmed)
                i += 2 // skip header + separator
                val rows = mutableListOf<List<String>>()
                while (i < lines.size) {
                    val rowLine = lines[i].trim()
                    if (rowLine.isEmpty() || !rowLine.contains("|")) break
                    if (!isTableSeparatorLine(rowLine)) {
                        val cells = splitTableCells(rowLine)
                        val normalized = List(headers.size) { idx -> cells.getOrElse(idx) { "" } }
                        rows += normalized
                    }
                    i++
                }
                if (headers.isNotEmpty()) {
                    blocks += DocBlock.Table(headers, rows)
                }
                continue
            }

            // 6. Blockquote / Callout (> ...)
            if (trimmed.startsWith(">")) {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoteLines += lines[i].trim().removePrefix(">").trimStart()
                    i++
                }
                val first = quoteLines.firstOrNull().orEmpty()
                val tagMatch = calloutTagRegex.matchEntire(first)
                if (tagMatch != null) {
                    val kind = runCatching {
                        CalloutKind.valueOf(tagMatch.groupValues[1].uppercase())
                    }.getOrDefault(CalloutKind.NOTE)
                    val customTitle = tagMatch.groupValues[2].trim().ifBlank { kind.defaultLabel }
                    val body = quoteLines.drop(1).joinToString("\n").trim()
                    blocks += DocBlock.Callout(kind, customTitle, body.ifBlank { customTitle })
                } else {
                    blocks += DocBlock.Callout(
                        kind = CalloutKind.QUOTE,
                        title = "",
                        body = quoteLines.joinToString("\n").trim()
                    )
                }
                continue
            }

            // 7. Bullet or Ordered List
            val isUnordered = unorderedItemRegex.matches(trimmed)
            val isOrdered = orderedItemRegex.matches(trimmed)
            if (isUnordered || isOrdered) {
                val items = mutableListOf<DocListItem>()
                var autoNum = 1
                while (i < lines.size) {
                    val l = lines[i].trim()
                    val uMatch = unorderedItemRegex.matchEntire(l)
                    val oMatch = orderedItemRegex.matchEntire(l)
                    if (uMatch != null) {
                        val content = uMatch.groupValues[1].trim()
                        val (checked, cleanText) = parseTaskPrefix(content)
                        items += DocListItem("•", checked, cleanText)
                        i++
                    } else if (oMatch != null) {
                        val content = oMatch.groupValues[2].trim()
                        val (checked, cleanText) = parseTaskPrefix(content)
                        items += DocListItem("${autoNum}.", checked, cleanText)
                        autoNum++
                        i++
                    } else {
                        break
                    }
                }
                blocks += DocBlock.BulletList(ordered = isOrdered, items = items)
                continue
            }

            // 8. Standard Paragraph (merge consecutive plain lines)
            val paraLines = mutableListOf<String>()
            while (i < lines.size) {
                val l = lines[i].trim()
                if (l.isEmpty() ||
                    l.startsWith("#") ||
                    l.startsWith("```") ||
                    l.startsWith(">") ||
                    l == "---" || l == "***" ||
                    imageLineRegex.matches(l) ||
                    unorderedItemRegex.matches(l) ||
                    orderedItemRegex.matches(l) ||
                    (l.contains("|") && i + 1 < lines.size && isTableSeparatorLine(lines[i + 1].trim()))
                ) {
                    break
                }
                paraLines += l
                i++
            }
            if (paraLines.isNotEmpty()) {
                blocks += DocBlock.Paragraph(paraLines.joinToString("\n"))
            } else {
                // Fallback safety if a line started with `#` without space, etc.
                blocks += DocBlock.Paragraph(trimmed)
                i++
            }
        }

        return blocks
    }

    /**
     * Parses inline runs: **bold**, `code`, [label](url), *italic*
     */
    fun parseInlineRuns(text: String): List<InlineRun> {
        if (text.isEmpty()) return emptyList()
        val runs = mutableListOf<InlineRun>()
        val tokenRegex = Regex("""(\*\*[^*]+\*\*|`[^`]+`|\[[^\]]+]\([^)]+\)|\*[^*\n]+\*)""")
        var cursor = 0
        for (match in tokenRegex.findAll(text)) {
            if (match.range.first > cursor) {
                runs += InlineRun.Plain(text.substring(cursor, match.range.first))
            }
            val tok = match.value
            when {
                tok.startsWith("**") && tok.endsWith("**") && tok.length > 4 ->
                    runs += InlineRun.Bold(tok.substring(2, tok.length - 2))
                tok.startsWith("`") && tok.endsWith("`") && tok.length > 2 ->
                    runs += InlineRun.Code(tok.substring(1, tok.length - 1))
                tok.startsWith("[") && tok.contains("](") && tok.endsWith(")") -> {
                    val splitIdx = tok.indexOf("](")
                    val label = tok.substring(1, splitIdx)
                    val url = tok.substring(splitIdx + 2, tok.length - 1)
                    runs += InlineRun.Link(label, url)
                }
                tok.startsWith("*") && tok.endsWith("*") && tok.length > 2 ->
                    runs += InlineRun.Italic(tok.substring(1, tok.length - 1))
                else -> runs += InlineRun.Plain(tok)
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) {
            runs += InlineRun.Plain(text.substring(cursor))
        }
        return runs
    }

    fun stripInlineMarkup(text: String): String =
        parseInlineRuns(text).joinToString("") { run ->
            when (run) {
                is InlineRun.Plain -> run.text
                is InlineRun.Bold -> run.text
                is InlineRun.Italic -> run.text
                is InlineRun.Code -> run.text
                is InlineRun.Link -> run.label
            }
        }

    private fun parseTaskPrefix(content: String): Pair<Boolean?, String> = when {
        content.startsWith("[x] ", ignoreCase = true) -> true to content.substring(4).trim()
        content.startsWith("[ ] ") -> false to content.substring(4).trim()
        else -> null to content
    }

    private fun isTableSeparatorLine(line: String): Boolean {
        if (!line.contains("-")) return false
        val cleaned = line.trim().trim('|').trim()
        if (cleaned.isEmpty()) return false
        return cleaned.all { it == '-' || it == ':' || it == '|' || it == ' ' }
    }

    private fun splitTableCells(line: String): List<String> =
        line.trim().trim('|').split("|").map { it.trim() }

    private fun parseChartFence(fenceTag: String, lines: List<String>): DocBlock.Chart? {
        var kind = when {
            fenceTag.endsWith(":line", true) -> ChartKind.LINE
            fenceTag.endsWith(":pie", true) || fenceTag.endsWith(":donut", true) -> ChartKind.DONUT
            else -> ChartKind.BAR
        }
        var title = "关键数据图表"
        var unit = ""
        val items = mutableListOf<ChartDatum>()

        for (raw in lines) {
            val l = raw.trim()
            if (l.isEmpty()) continue
            when {
                l.startsWith("type:", true) -> {
                    val v = l.substringAfter(":").trim().lowercase()
                    kind = when (v) {
                        "line" -> ChartKind.LINE
                        "pie", "donut", "ring" -> ChartKind.DONUT
                        else -> ChartKind.BAR
                    }
                }
                l.startsWith("title:", true) -> title = l.substringAfter(":").trim()
                l.startsWith("unit:", true) -> unit = l.substringAfter(":").trim()
                l.contains("|") || l.contains(",") || l.contains(":") -> {
                    val delim = when {
                        l.contains("|") -> "|"
                        l.contains(",") -> ","
                        else -> ":"
                    }
                    val parts = l.split(delim).map { it.trim() }
                    if (parts.size >= 2) {
                        val num = parts[1].replace(Regex("[^0-9.-]"), "").toFloatOrNull()
                        if (num != null) {
                            items += ChartDatum(parts[0], num)
                        }
                    }
                }
            }
        }
        if (items.isEmpty()) return null
        return DocBlock.Chart(kind, title, unit, items)
    }

    private fun parseKpiFence(lines: List<String>): List<KpiMetric> {
        val metrics = mutableListOf<KpiMetric>()
        for (raw in lines) {
            val l = raw.trim()
            if (l.isEmpty()) continue
            val parts = l.split("|").map { it.trim() }
            if (parts.size >= 2) {
                metrics += KpiMetric(
                    label = parts[0],
                    value = parts[1],
                    delta = parts.getOrElse(2) { "" }
                )
            }
        }
        return metrics
    }
}
