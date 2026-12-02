package com.pocketforge.capabilities.docresearch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Base64
import com.pocketforge.core.llmgateway.ImageInlinePayload
import com.pocketforge.core.runtime.AgentTool
import com.pocketforge.core.runtime.ToolExecutionContext
import com.pocketforge.core.runtime.ToolOutput
import com.pocketforge.core.runtime.buildToolSchema
import com.pocketforge.core.runtime.optBoolean
import com.pocketforge.core.runtime.optInt
import com.pocketforge.core.runtime.optString
import com.pocketforge.core.runtime.reqString
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Pure On-Device Commercial Multi-Format Document Engine.
 * Supports reading & generating richly typeset PDF (headings, inline rich spans, bordered tables,
 * native vector bar/line/donut charts, KPI cards, callouts, code blocks & embedded images),
 * Word (.docx with native OOXML tables & styled blocks), Excel (.xlsx), PowerPoint (.pptx), Markdown, and CSV.
 */
class DocumentSuiteEngine(context: Context?) {

    init {
        if (context != null) {
            runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        }
    }

    suspend fun parseDocument(file: File): String = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext "文档不存在: ${file.absolutePath}"
        when (file.extension.lowercase()) {
            "pdf" -> parsePdfText(file)
            "docx" -> parseDocxStreaming(file)
            "xlsx" -> parseXlsxStreaming(file)
            "pptx" -> parsePptxStreaming(file)
            else -> file.readText(Charsets.UTF_8).take(25_000)
        }
    }

    suspend fun renderPdfPagesForVision(file: File, maxPages: Int = 2): List<ImageInlinePayload> =
        withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext emptyList()
            val images = mutableListOf<ImageInlinePayload>()
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val count = minOf(renderer.pageCount, maxPages.coerceIn(1, 5))
                    for (i in 0 until count) {
                        renderer.openPage(i).use { page ->
                            val bmp = Bitmap.createBitmap(
                                page.width * 2,
                                page.height * 2,
                                Bitmap.Config.ARGB_8888
                            )
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val baos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
                            bmp.recycle()
                            images += ImageInlinePayload(
                                mimeType = "image/jpeg",
                                base64Data = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                            )
                        }
                    }
                }
            }
            images
        }

    /**
     * Generates a richly typeset A4 PDF report supporting full Markdown AST:
     * - Executive cover header banner & running `Page X / N` footers
     * - Multi-level headings (`#`, `##`, `###`) with orphan protection
     * - Inline `**bold**`, `*italic*`, `` `code` ``, `[link](url)`
     * - GFM bordered zebra tables (`| col1 | col2 |`) with cross-page header repetition
     * - Native vector charts (` ```chart ` -> bar / line / donut) & KPI cards (` ```kpi `)
     * - Callout alert boxes (`> [!NOTE]` / `> [!WARNING]`) & shaded code blocks (` ```kotlin `)
     * - Embedded workspace images (`![说明](路径)`)
     */
    suspend fun generatePdfReport(
        outputFile: File,
        title: String,
        bodyContent: String,
        subtitle: String = "",
        baseDir: File? = outputFile.parentFile?.parentFile
    ): File = withContext(Dispatchers.IO) {
        outputFile.parentFile?.mkdirs()
        val blocks = RichDocumentAst.parse(bodyContent)

        val generatedViaAndroidPdf = runCatching {
            AndroidRichPdfRenderer.render(
                outputFile = outputFile,
                title = title,
                subtitle = subtitle,
                blocks = blocks,
                baseDir = baseDir
            )
        }.getOrDefault(false)

        // Pure JVM unit-test fallback (when Android Canvas/StaticLayout stubs are absent)
        if (!generatedViaAndroidPdf) {
            renderJvmPdfBoxFallback(outputFile, title, subtitle, blocks)
        }
        outputFile
    }

    /**
     * Generates a standards-compliant Microsoft Word `.docx` OOXML package supporting full UTF-8 Chinese/English,
     * headings (`#`, `##`, `###`), inline `**bold**`/`*italic*`/`` `code` ``, bordered & shaded tables,
     * callout boxes, checklists/lists, KPI rows, and shaded code blocks.
     */
    suspend fun generateDocxDocument(
        outputFile: File,
        title: String,
        markdownBody: String,
        subtitle: String = ""
    ): File = withContext(Dispatchers.IO) {
        outputFile.parentFile?.mkdirs()
        val blocks = RichDocumentAst.parse(markdownBody)

        val bodyXml = buildString {
            // Document Title & Subtitle
            append(docxStyledParagraph(listOf(InlineRun.Bold(title)), fontSizeHalfPt = 40, colorHex = "0F172A", spaceAfter = 100))
            if (subtitle.isNotBlank()) {
                append(docxStyledParagraph(listOf(InlineRun.Plain(subtitle)), fontSizeHalfPt = 20, colorHex = "64748B", spaceAfter = 200))
            }

            for (block in blocks) {
                when (block) {
                    is DocBlock.Heading -> {
                        val sz = when (block.level) {
                            1 -> 32
                            2 -> 27
                            else -> 24
                        }
                        val col = if (block.level == 1) "312E81" else "0F172A"
                        append(
                            docxStyledParagraph(
                                runs = listOf(InlineRun.Bold(RichDocumentAst.stripInlineMarkup(block.text))),
                                fontSizeHalfPt = sz,
                                colorHex = col,
                                spaceBefore = 220,
                                spaceAfter = 100,
                                bottomRule = block.level == 1
                            )
                        )
                    }

                    is DocBlock.Paragraph -> {
                        append(
                            docxStyledParagraph(
                                runs = RichDocumentAst.parseInlineRuns(block.text),
                                fontSizeHalfPt = 22,
                                colorHex = "1E293B",
                                spaceAfter = 120
                            )
                        )
                    }

                    is DocBlock.Callout -> {
                        val prefix = if (block.title.isNotBlank()) "**[${block.title}]** ${block.body}" else block.body
                        append(
                            docxStyledParagraph(
                                runs = RichDocumentAst.parseInlineRuns(prefix),
                                fontSizeHalfPt = 21,
                                colorHex = "1E293B",
                                fillHex = "EEF2FF",
                                leftBorderHex = "4F46E5",
                                spaceBefore = 120,
                                spaceAfter = 140
                            )
                        )
                    }

                    is DocBlock.BulletList -> {
                        for (item in block.items) {
                            val marker = when (item.checked) {
                                true -> "[x] "
                                false -> "[ ] "
                                null -> "${item.indexLabel} "
                            }
                            append(
                                docxStyledParagraph(
                                    runs = listOf(InlineRun.Bold(marker)) + RichDocumentAst.parseInlineRuns(item.text),
                                    fontSizeHalfPt = 22,
                                    colorHex = "1E293B",
                                    leftIndentTwips = 360,
                                    spaceAfter = 70
                                )
                            )
                        }
                    }

                    is DocBlock.KpiRow -> {
                        val headers = block.metrics.map { it.label }
                        val values = block.metrics.map {
                            if (it.delta.isNotBlank()) "${it.value} (${it.delta})" else it.value
                        }
                        append(docxTableXml(headers, listOf(values)))
                        append("<w:p/>")
                    }

                    is DocBlock.Table -> {
                        append(docxTableXml(block.headers, block.rows))
                        append("<w:p/>")
                    }

                    is DocBlock.Chart -> {
                        append(
                            docxStyledParagraph(
                                runs = listOf(InlineRun.Bold("图表：${block.title}")),
                                fontSizeHalfPt = 22,
                                colorHex = "4F46E5",
                                spaceBefore = 120,
                                spaceAfter = 60
                            )
                        )
                        val valHead = if (block.unit.isNotBlank()) "数值 (${block.unit})" else "数值"
                        append(
                            docxTableXml(
                                headers = listOf("维度", valHead),
                                rows = block.items.map { listOf(it.label, it.value.toString()) }
                            )
                        )
                        append("<w:p/>")
                    }

                    is DocBlock.CodeFence -> {
                        for (ln in block.code.lines()) {
                            append(
                                docxStyledParagraph(
                                    runs = listOf(InlineRun.Code(ln)),
                                    fontSizeHalfPt = 19,
                                    colorHex = "0F172A",
                                    fillHex = "F1F5F9",
                                    spaceAfter = 20
                                )
                            )
                        }
                        append("<w:p/>")
                    }

                    is DocBlock.ImageEmbed -> {
                        append(
                            docxStyledParagraph(
                                runs = listOf(InlineRun.Italic("[插图：${block.caption.ifBlank { block.path }}]")),
                                fontSizeHalfPt = 20,
                                colorHex = "64748B",
                                spaceAfter = 120
                            )
                        )
                    }

                    is DocBlock.Divider -> {
                        append(
                            docxStyledParagraph(
                                runs = emptyList(),
                                bottomRule = true,
                                spaceAfter = 120
                            )
                        )
                    }
                }
            }
        }

        FileOutputStream(outputFile).use { fos ->
            ZipOutputStream(fos).use { zos ->
                putZipText(
                    zos,
                    "[Content_Types].xml",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                        <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                        <Default Extension="xml" ContentType="application/xml"/>
                        <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                    </Types>""".trimIndent()
                )
                putZipText(
                    zos,
                    "_rels/.rels",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                        <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                    </Relationships>""".trimIndent()
                )
                putZipText(
                    zos,
                    "word/document.xml",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                        <w:body>
                            $bodyXml
                            <w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr>
                        </w:body>
                    </w:document>""".trimIndent()
                )
            }
        }
        outputFile
    }

    /**
     * Generates a standards-compliant 16:9 Widescreen PowerPoint `.pptx` presentation
     * supporting Cover, KPI Dashboard, Chart + Insights, Native Styled Tables, Two-Column Comparison,
     * Embedded Images, Numbered Feature Cards, and Speaker Notes.
     */
    suspend fun generatePptxPresentation(
        outputFile: File,
        title: String,
        slidesMarkdown: String,
        subtitle: String = "",
        theme: String = "obsidian",
        baseDir: File? = outputFile.parentFile?.parentFile
    ): File = withContext(Dispatchers.IO) {
        PptxDeckEngine.generatePptxFile(
            outputFile = outputFile,
            deckTitle = title,
            deckSubtitle = subtitle,
            markdownDeck = slidesMarkdown,
            theme = PptxThemePreset.fromName(theme),
            baseDir = baseDir
        )
    }

    /**
     * Renders any `.pptx` presentation into crisp 16:9 [RenderedPptxSlide] bitmaps + speaker notes
     * for in-app visual playback and Vision inspection.
     */
    suspend fun renderPptxSlides(file: File, renderWidthPx: Int = 1920): List<RenderedPptxSlide> =
        withContext(Dispatchers.IO) {
            PptxDeckEngine.renderPptxSlides(file, renderWidthPx)
        }

    /**
     * Generates a standards-compliant Excel `.xlsx` spreadsheet from CSV/pipe-separated rows.
     */
    suspend fun generateXlsxSpreadsheet(outputFile: File, sheetName: String, rows: List<List<String>>): File =
        withContext(Dispatchers.IO) {
            outputFile.parentFile?.mkdirs()
            val sheetRowsXml = buildString {
                rows.forEachIndexed { rIdx, cols ->
                    val rowNum = rIdx + 1
                    append("""<row r="$rowNum">""")
                    cols.forEachIndexed { cIdx, cellVal ->
                        val colRef = "${excelColName(cIdx)}$rowNum"
                        val num = cellVal.trim().toDoubleOrNull()
                        if (num != null) {
                            append("""<c r="$colRef"><v>$num</v></c>""")
                        } else {
                            append("""<c r="$colRef" t="inlineStr"><is><t>${escapeXml(cellVal)}</t></is></c>""")
                        }
                    }
                    append("</row>")
                }
            }

            FileOutputStream(outputFile).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    putZipText(
                        zos,
                        "[Content_Types].xml",
                        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                            <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                            <Default Extension="xml" ContentType="application/xml"/>
                            <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                            <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                        </Types>""".trimIndent()
                    )
                    putZipText(
                        zos,
                        "_rels/.rels",
                        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                        </Relationships>""".trimIndent()
                    )
                    putZipText(
                        zos,
                        "xl/workbook.xml",
                        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                            <sheets><sheet name="${escapeXml(sheetName.take(30))}" sheetId="1" r:id="rId1"/></sheets>
                        </workbook>""".trimIndent()
                    )
                    putZipText(
                        zos,
                        "xl/_rels/workbook.xml.rels",
                        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                            <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                        </Relationships>""".trimIndent()
                    )
                    putZipText(
                        zos,
                        "xl/worksheets/sheet1.xml",
                        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                            <sheetData>$sheetRowsXml</sheetData>
                        </worksheet>""".trimIndent()
                    )
                }
            }
            outputFile
        }

    private fun renderJvmPdfBoxFallback(
        outputFile: File,
        title: String,
        subtitle: String,
        blocks: List<DocBlock>
    ) {
        fun escPdf(s: String): String =
            sanitizeAscii(s).replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")

        val contentStream = buildString {
            // Indigo accent bar
            appendLine("0.31 0.27 0.90 rg 44 796 48 4 re f")
            appendLine("0.06 0.09 0.16 rg")
            appendLine("BT")
            appendLine("/F1 16 Tf")
            appendLine("44 774 Td")
            appendLine("(${escPdf(title).take(68)}) Tj")
            if (subtitle.isNotBlank()) {
                appendLine("/F1 10 Tf 0 -15 Td (${escPdf(subtitle).take(85)}) Tj")
            }
            appendLine("/F1 10 Tf")
            var remainingLines = 36
            for (block in blocks) {
                if (remainingLines <= 0) break
                val lines = when (block) {
                    is DocBlock.Heading -> listOf("", "[H${block.level}] ${block.text}")
                    is DocBlock.Paragraph -> wrapTextLines(RichDocumentAst.stripInlineMarkup(block.text), 76)
                    is DocBlock.Callout -> listOf("[${block.kind.name}] ${block.title}: ${block.body}")
                    is DocBlock.BulletList -> block.items.map { "  ${it.indexLabel} ${RichDocumentAst.stripInlineMarkup(it.text)}" }
                    is DocBlock.Table -> listOf("| " + block.headers.joinToString(" | ") + " |") +
                        block.rows.map { "| " + it.joinToString(" | ") + " |" }
                    is DocBlock.Chart -> listOf("[Chart: ${block.title}]") +
                        block.items.map { "  ${it.label}: ${it.value} ${block.unit}" }
                    is DocBlock.KpiRow -> block.metrics.map { "[KPI] ${it.label}: ${it.value} ${it.delta}" }
                    is DocBlock.CodeFence -> block.code.lines().map { "    $it" }
                    is DocBlock.ImageEmbed -> listOf("[Image: ${block.caption}]")
                    is DocBlock.Divider -> listOf("----------------------------------------")
                }
                for (ln in lines) {
                    if (remainingLines <= 0) break
                    appendLine("0 -15 Td (${escPdf(ln).take(84)}) Tj")
                    remainingLines--
                }
            }
            appendLine("ET")
        }

        val streamBytes = contentStream.toByteArray(Charsets.US_ASCII)
        val out = ByteArrayOutputStream()
        val offsets = mutableListOf<Int>()
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun startObj(id: Int) {
            offsets += out.size()
            writeAscii("$id 0 obj\n")
        }

        writeAscii("%PDF-1.4\n")
        startObj(1); writeAscii("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        startObj(2); writeAscii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
        startObj(3); writeAscii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>\nendobj\n")
        startObj(4); writeAscii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n")
        startObj(5); writeAscii("<< /Length ${streamBytes.size} >>\nstream\n")
        out.write(streamBytes)
        writeAscii("\nendstream\nendobj\n")

        val xrefStart = out.size()
        writeAscii("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (off in offsets) {
            writeAscii(String.format(java.util.Locale.US, "%010d 00000 n \n", off))
        }
        writeAscii("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xrefStart\n%%EOF\n")
        outputFile.writeBytes(out.toByteArray())
    }

    private fun parsePdfText(file: File): String =
        PDDocument.load(file).use { doc ->
            val stripper = PDFTextStripper()
            val text = stripper.getText(doc)
            "[PDF 共 ${doc.numberOfPages} 页]\n$text"
        }

    private fun parseDocxStreaming(file: File): String = ZipFile(file).use { zip ->
        val entry = zip.getEntry("word/document.xml") ?: return "无效 .docx 文件"
        val xmlBytes = zip.getInputStream(entry).readBytes()
        runCatching {
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
            val parser = factory.newPullParser()
            parser.setInput(xmlBytes.inputStream(), "UTF-8")
            val out = StringBuilder()
            var inTable = false
            val curRow = mutableListOf<String>()
            val curCell = StringBuilder()
            val curPara = StringBuilder()
            var insideText = false
            var ev = parser.eventType

            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "tbl" -> inTable = true
                        "tr" -> if (inTable) curRow.clear()
                        "tc" -> if (inTable) curCell.clear()
                        "p" -> if (!inTable) curPara.clear()
                        "t" -> insideText = true
                    }
                    XmlPullParser.TEXT -> if (insideText) {
                        if (inTable) curCell.append(parser.text) else curPara.append(parser.text)
                    }
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "t" -> insideText = false
                        "tc" -> if (inTable) curRow += curCell.toString().trim()
                        "tr" -> if (inTable && curRow.isNotEmpty()) {
                            out.appendLine("| ${curRow.joinToString(" | ")} |")
                        }
                        "tbl" -> {
                            inTable = false
                            out.append('\n')
                        }
                        "p" -> if (!inTable) {
                            out.appendLine(curPara.toString())
                        }
                    }
                }
                ev = parser.next()
            }
            out.toString().replace(Regex("\n{3,}"), "\n\n").trim()
        }.getOrElse {
            extractXmlTextTags(xmlBytes, paragraphBreakTag = "p", textTag = "t")
        }
    }

    private fun parsePptxStreaming(file: File): String = ZipFile(file).use { zip ->
        val slides = zip.entries().asSequence()
            .filter { it.name.startsWith("ppt/slides/slide") && it.name.endsWith(".xml") }
            .sortedBy { it.name }
            .toList()
        buildString {
            slides.forEachIndexed { idx, entry ->
                appendLine("--- Slide ${idx + 1} ---")
                appendLine(extractXmlTextTags(zip.getInputStream(entry).readBytes(), paragraphBreakTag = "p", textTag = "t"))
            }
        }
    }

    private fun parseXlsxStreaming(file: File): String = ZipFile(file).use { zip ->
        val sharedStrings = mutableListOf<String>()
        zip.getEntry("xl/sharedStrings.xml")?.let { ssEntry ->
            val factory = XmlPullParserFactory.newInstance()
            val parser = factory.newPullParser()
            parser.setInput(zip.getInputStream(ssEntry), "UTF-8")
            val cur = StringBuilder()
            var inSi = false
            var ev = parser.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && parser.name == "si") {
                    inSi = true; cur.clear()
                } else if (ev == XmlPullParser.TEXT && inSi) {
                    cur.append(parser.text)
                } else if (ev == XmlPullParser.END_TAG && parser.name == "si") {
                    sharedStrings += cur.toString(); inSi = false
                }
                ev = parser.next()
            }
        }

        val sheetEntry = zip.getEntry("xl/worksheets/sheet1.xml") ?: return "未找到工作表 sheet1.xml"
        val factory = XmlPullParserFactory.newInstance()
        val parser = factory.newPullParser()
        parser.setInput(zip.getInputStream(sheetEntry), "UTF-8")
        val sb = StringBuilder()
        val rowCells = mutableListOf<String>()
        var cellType: String? = null
        var lastVal = ""
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> rowCells.clear()
                    "c" -> {
                        cellType = parser.getAttributeValue(null, "t")
                        lastVal = ""
                    }
                }
                XmlPullParser.TEXT -> lastVal += parser.text
                XmlPullParser.END_TAG -> when (parser.name) {
                    "c" -> {
                        val resolved = if (cellType == "s") {
                            sharedStrings.getOrElse(lastVal.trim().toIntOrNull() ?: -1) { lastVal }
                        } else lastVal.trim()
                        rowCells += resolved
                    }
                    "row" -> if (rowCells.isNotEmpty()) sb.appendLine("| ${rowCells.joinToString(" | ")} |")
                }
            }
            ev = parser.next()
        }
        sb.toString()
    }

    private fun extractXmlTextTags(xmlBytes: ByteArray, paragraphBreakTag: String, textTag: String): String {
        val rawXml = String(xmlBytes, Charsets.UTF_8)
        return runCatching {
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
            val parser = factory.newPullParser()
            parser.setInput(xmlBytes.inputStream(), "UTF-8")
            val sb = StringBuilder()
            var insideText = false
            var ev = parser.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> if (parser.name == textTag) insideText = true
                    XmlPullParser.TEXT -> if (insideText) sb.append(parser.text)
                    XmlPullParser.END_TAG -> {
                        if (parser.name == textTag) insideText = false
                        if (parser.name == paragraphBreakTag) sb.append('\n')
                    }
                }
                ev = parser.next()
            }
            sb.toString().replace(Regex("\n{3,}"), "\n\n").trim()
        }.getOrElse {
            rawXml.replace(Regex("</\\w*:$paragraphBreakTag>"), "\n")
                .replace(Regex("<[^>]+>"), "")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .trim()
        }
    }

    private fun docxStyledParagraph(
        runs: List<InlineRun>,
        fontSizeHalfPt: Int = 22,
        colorHex: String = "1E293B",
        fillHex: String? = null,
        leftBorderHex: String? = null,
        bottomRule: Boolean = false,
        leftIndentTwips: Int = 0,
        spaceBefore: Int = 0,
        spaceAfter: Int = 80
    ): String {
        val pPr = buildString {
            append("<w:pPr>")
            append("""<w:spacing w:before="$spaceBefore" w:after="$spaceAfter"/>""")
            if (leftIndentTwips > 0) append("""<w:ind w:left="$leftIndentTwips"/>""")
            if (fillHex != null) append("""<w:shd w:val="clear" w:color="auto" w:fill="$fillHex"/>""")
            if (leftBorderHex != null || bottomRule) {
                append("<w:pBdr>")
                if (leftBorderHex != null) {
                    append("""<w:left w:val="single" w:sz="24" w:space="8" w:color="$leftBorderHex"/>""")
                }
                if (bottomRule) {
                    append("""<w:bottom w:val="single" w:sz="6" w:space="4" w:color="CBD5E1"/>""")
                }
                append("</w:pBdr>")
            }
            append("</w:pPr>")
        }
        val runsXml = runs.joinToString("") { run ->
            when (run) {
                is InlineRun.Plain ->
                    """<w:r><w:rPr><w:color w:val="$colorHex"/><w:sz w:val="$fontSizeHalfPt"/></w:rPr><w:t xml:space="preserve">${escapeXml(run.text)}</w:t></w:r>"""
                is InlineRun.Bold ->
                    """<w:r><w:rPr><w:b/><w:color w:val="0F172A"/><w:sz w:val="$fontSizeHalfPt"/></w:rPr><w:t xml:space="preserve">${escapeXml(run.text)}</w:t></w:r>"""
                is InlineRun.Italic ->
                    """<w:r><w:rPr><w:i/><w:color w:val="$colorHex"/><w:sz w:val="$fontSizeHalfPt"/></w:rPr><w:t xml:space="preserve">${escapeXml(run.text)}</w:t></w:r>"""
                is InlineRun.Code ->
                    """<w:r><w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New"/><w:shd w:val="clear" w:color="auto" w:fill="F1F5F9"/><w:color w:val="4F46E5"/><w:sz w:val="${fontSizeHalfPt - 2}"/></w:rPr><w:t xml:space="preserve">${escapeXml(run.text)}</w:t></w:r>"""
                is InlineRun.Link ->
                    """<w:r><w:rPr><w:u w:val="single"/><w:color w:val="2563EB"/><w:sz w:val="$fontSizeHalfPt"/></w:rPr><w:t xml:space="preserve">${escapeXml(run.label)}</w:t></w:r>"""
            }
        }
        return "<w:p>$pPr$runsXml</w:p>"
    }

    private fun docxTableXml(headers: List<String>, rows: List<List<String>>): String = buildString {
        val colCount = maxOf(1, headers.size)
        val cellWidthTwips = 9000 / colCount
        append("<w:tbl>")
        append(
            """<w:tblPr>
                <w:tblW w:w="5000" w:type="pct"/>
                <w:tblBorders>
                    <w:top w:val="single" w:sz="6" w:space="0" w:color="CBD5E1"/>
                    <w:left w:val="single" w:sz="6" w:space="0" w:color="CBD5E1"/>
                    <w:bottom w:val="single" w:sz="6" w:space="0" w:color="CBD5E1"/>
                    <w:right w:val="single" w:sz="6" w:space="0" w:color="CBD5E1"/>
                    <w:insideH w:val="single" w:sz="4" w:space="0" w:color="E2E8F0"/>
                    <w:insideV w:val="single" w:sz="4" w:space="0" w:color="E2E8F0"/>
                </w:tblBorders>
            </w:tblPr>""".trimIndent()
        )
        // Header Row
        append("<w:tr>")
        headers.forEach { h ->
            append(
                """<w:tc>
                    <w:tcPr><w:tcW w:w="$cellWidthTwips" w:type="dxa"/><w:shd w:val="clear" w:color="auto" w:fill="1E293B"/></w:tcPr>
                    <w:p><w:r><w:rPr><w:b/><w:color w:val="FFFFFF"/><w:sz w:val="20"/></w:rPr><w:t xml:space="preserve">${escapeXml(RichDocumentAst.stripInlineMarkup(h))}</w:t></w:r></w:p>
                </w:tc>""".trimIndent()
            )
        }
        append("</w:tr>")
        // Body Rows
        rows.forEachIndexed { rIdx, row ->
            val shd = if (rIdx % 2 == 1) """<w:shd w:val="clear" w:color="auto" w:fill="F8FAFC"/>""" else ""
            append("<w:tr>")
            for (cIdx in 0 until colCount) {
                val cellText = RichDocumentAst.stripInlineMarkup(row.getOrElse(cIdx) { "" })
                append(
                    """<w:tc>
                        <w:tcPr><w:tcW w:w="$cellWidthTwips" w:type="dxa"/>$shd</w:tcPr>
                        <w:p><w:r><w:rPr><w:color w:val="1E293B"/><w:sz w:val="20"/></w:rPr><w:t xml:space="preserve">${escapeXml(cellText)}</w:t></w:r></w:p>
                    </w:tc>""".trimIndent()
                )
            }
            append("</w:tr>")
        }
        append("</w:tbl>")
    }

    private fun putZipText(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun excelColName(index: Int): String {
        var n = index
        val sb = StringBuilder()
        while (n >= 0) {
            sb.insert(0, ('A'.code + (n % 26)).toChar())
            n = (n / 26) - 1
        }
        return sb.toString()
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun sanitizeAscii(s: String): String =
        s.map { if (it.code in 32..126 || it == '\n') it else '?' }.joinToString("")

    private fun wrapTextLines(text: String, maxChars: Int): List<String> =
        text.lines().flatMap { line ->
            if (line.isEmpty()) listOf("") else line.chunked(maxChars)
        }
}

object DocResearchTools {
    fun createAll(
        webEngine: WebIntelligenceEngine,
        docEngine: DocumentSuiteEngine
    ): List<AgentTool> = listOf(
        object : AgentTool {
            override val name = "web_multi_search"
            override val category = "Docs & Research"
            override val description = "执行全网情报搜索（自动路由 Tavily / Brave / DuckDuckGo），返回高质量网页标题、链接与摘要。"
            override val parametersSchema = buildToolSchema {
                stringParam("query", "搜索查询词", required = true)
                intParam("max_results", "返回结果数，默认 8")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val hits = webEngine.searchWeb(args.reqString("query"), args.optInt("max_results", 8))
                if (hits.isEmpty()) return ToolOutput(false, "未搜索到相关网页结果。")
                val formatted = buildString {
                    appendLine("### 全网检索结果 (${hits.first().engine})")
                    hits.forEachIndexed { idx, h ->
                        appendLine("${idx + 1}. **${h.title}**")
                        appendLine("   - URL: ${h.url}")
                        appendLine("   - 摘要: ${h.snippet}")
                    }
                }
                return ToolOutput(true, formatted)
            }
        },
        object : AgentTool {
            override val name = "web_extract_clean_markdown"
            override val category = "Docs & Research"
            override val description = "抓取指定网页并转换为去噪的干净 Markdown（可选开启端侧离屏 Chromium WebView 渲染动态 SPA 页面，并可选存入知识库）。"
            override val parametersSchema = buildToolSchema {
                stringParam("url", "目标网页完整 URL", required = true)
                booleanParam("render_js", "是否启用内置 WebView 执行动态 JS 渲染，默认 false")
                booleanParam("save_to_memory", "是否将该网页正文切片存入长期语义记忆库，默认 false")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val url = args.reqString("url")
                val md = webEngine.extractCleanMarkdown(url, args.optBoolean("render_js", false))
                if (args.optBoolean("save_to_memory", false)) {
                    context.memoryEngine.storeSemanticChunk("web_research", url.take(80), md.take(4_000))
                }
                return ToolOutput(true, md)
            }
        },
        object : AgentTool {
            override val name = "doc_parse_any"
            override val category = "Docs & Research"
            override val description = "解析本地 PDF、Word (.docx)、Excel (.xlsx)、PPT (.pptx)、Markdown 或文本资料，PDF 可选同时渲染高清图像帧供多模态视觉阅读公式/图表。"
            override val parametersSchema = buildToolSchema {
                stringParam("file_path", "文档文件路径", required = true)
                booleanParam("render_pdf_vision", "若为 PDF，是否额外渲染前 2 页为视觉图像帧，默认 false")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val file = context.workspace.resolveSafePath(args.reqString("file_path"))
                val text = docEngine.parseDocument(file)
                val imgs = if (args.optBoolean("render_pdf_vision", false) && file.extension.equals("pdf", true)) {
                    docEngine.renderPdfPagesForVision(file, 2)
                } else emptyList()
                return ToolOutput(true, text, attachedImages = imgs)
            }
        },
        object : AgentTool {
            override val name = "doc_generate_pdf"
            override val category = "Docs & Research"
            override val description = """在手机本地生成商业级富排版矢量 PDF 正式报告（绝非纯文本）。
支持完整扩展 Markdown 排版语法，请积极组合使用：
1. 多级标题：`# 一级章节`、`## 二级小节`、`### 三级要点`
2. 富文本强调：`**加粗**`、`*斜体*`、`` `行内代码` ``、`[链接](url)`
3. 核心指标卡：使用 ```kpi 代码块，每行 `指标名 | 数值 | 同比变化`
4. 原生矢量图表：使用 ```chart 代码块，支持 `type: bar|line|donut`、`title: 图表标题`、`unit: 单位` 及 `维度 | 数值` 数据行
5. 标准跨页表格：Markdown `| 列1 | 列2 |` 语法（自动绘制深色表头、斑马纹与跨页重复表头）
6. 语义提示框：`> [!IMPORTANT] 标题`、`> [!NOTE]`、`> [!WARNING]`
7. 代码块与本地插图：```语言 代码块，或 `![图片说明](本地图片路径)` 图文混排""".trimIndent()
            override val parametersSchema = buildToolSchema {
                stringParam("file_name", "输出文件名，如 architecture_report.pdf", required = true)
                stringParam("title", "报告主标题", required = true)
                stringParam("subtitle", "报告副标题或摘要抬头（可选）")
                stringParam("body", "富排版 Markdown 正文（建议包含标题、KPI卡、表格、chart矢量图表、提示框等）", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val rawName = args.reqString("file_name").let { if (it.endsWith(".pdf", true)) it else "$it.pdf" }
                val out = File(context.workspace.documentsDir, rawName)
                val body = args.optString("body").ifBlank { args.optString("markdown_body") }
                docEngine.generatePdfReport(
                    outputFile = out,
                    title = args.reqString("title"),
                    bodyContent = body,
                    subtitle = args.optString("subtitle"),
                    baseDir = context.workspace.rootDir
                )
                return ToolOutput(
                    true,
                    "已生成富排版矢量 PDF 报告: ${out.absolutePath} (${out.length() / 1024} KB)",
                    generatedFilePath = out.absolutePath
                )
            }
        },
        object : AgentTool {
            override val name = "doc_generate_docx"
            override val category = "Docs & Research"
            override val description = "将结构化 Markdown（含多级标题、加粗/行内代码、表格、提示框、代码块与列表）生成带原生边框表格与样式的 Microsoft Word (.docx) 文档。"
            override val parametersSchema = buildToolSchema {
                stringParam("file_name", "输出文件名，如 design_spec.docx", required = true)
                stringParam("title", "文档主标题", required = true)
                stringParam("subtitle", "文档副标题（可选）")
                stringParam("markdown_body", "富排版 Markdown 正文内容（支持标题、表格、列表、提示框、代码块）", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val rawName = args.reqString("file_name").let { if (it.endsWith(".docx", true)) it else "$it.docx" }
                val out = File(context.workspace.documentsDir, rawName)
                docEngine.generateDocxDocument(
                    outputFile = out,
                    title = args.reqString("title"),
                    markdownBody = args.reqString("markdown_body"),
                    subtitle = args.optString("subtitle")
                )
                return ToolOutput(
                    true,
                    "已生成富样式 Word 文档: ${out.absolutePath} (${out.length() / 1024} KB)",
                    generatedFilePath = out.absolutePath
                )
            }
        },
        object : AgentTool {
            override val name = "doc_generate_xlsx"
            override val category = "Docs & Research"
            override val description = "将多行表格数据（竖线 | 或逗号分隔）生成标准 Excel (.xlsx) 电子表格。"
            override val parametersSchema = buildToolSchema {
                stringParam("file_name", "输出文件名，如 data_analysis.xlsx", required = true)
                stringParam("sheet_name", "工作表名称", required = true)
                stringParam("rows_text", "每行一条记录，列之间用 | 分隔", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val rawName = args.reqString("file_name").let { if (it.endsWith(".xlsx", true)) it else "$it.xlsx" }
                val out = File(context.workspace.documentsDir, rawName)
                val rows = args.reqString("rows_text").lines()
                    .filter { it.isNotBlank() }
                    .map { line ->
                        val delim = if (line.contains("|")) "|" else ","
                        line.trim('|').split(delim).map { it.trim() }
                    }
                docEngine.generateXlsxSpreadsheet(out, args.reqString("sheet_name"), rows)
                return ToolOutput(
                    true,
                    "已生成 Excel 表格: ${out.absolutePath} (共 ${rows.size} 行)",
                    generatedFilePath = out.absolutePath
                )
            }
        },
        object : AgentTool {
            override val name = "doc_generate_pptx"
            override val category = "Docs & Research"
            override val description = """在手机端原生生成标准 16:9 宽屏 Microsoft PowerPoint (.pptx) 演示文稿（兼容 PowerPoint / WPS / Keynote 及应用内可视化幻灯片播放器）。
页与页之间使用 `---` 分隔（系统会自动生成首张封面页，无需重复手写封面）：
支持的 6 大商业幻灯片版式语法：
1. 核心指标看板页：页内使用 `# 页标题` + ```kpi 代码块（每行 `指标名 | 数值 | 变化率`）+ 要点列表
2. 可视化图表洞察页：页内使用 `# 页标题` + ```chart 代码块（支持 `type: bar|line|donut`、`title: 标题`、`unit: 单位` 及 `维度 | 数值`）+ 右侧洞察要点列表
3. 矩阵表格对比页：页内使用 `# 页标题` + 标准 Markdown `| 列1 | 列2 |` 表格 + 可选 `> [!IMPORTANT]` 底部总结条
4. 双栏对比页：页内使用 `# 页标题`，下设两个二级标题 `## 左栏标题`（跟要点）与 `## 右栏标题`（跟要点）
5. 图文混排页：页内使用 `# 页标题` + 要点列表 + `![说明](本地图片路径)`
6. 结构化编号卡片与演讲词：普通 `# 页标题` + 列表自动排版为编号圆角卡片；每页可用 `> note: 演讲者备注` 写入讲者逐字稿""".trimIndent()
            override val parametersSchema = buildToolSchema {
                stringParam("file_name", "输出文件名，如 architecture_deck.pptx", required = true)
                stringParam("title", "演示文稿主标题（封面大标题）", required = true)
                stringParam("subtitle", "封面副标题或汇报抬头（可选）")
                stringParam("theme", "主题配色：obsidian（默认曜石科技深色）、executive（商务白金浅色）、ocean（深海极光蓝）")
                stringParam("slides_markdown", "使用 --- 分页的多页幻灯片结构化 Markdown 内容", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val rawName = args.reqString("file_name").let { if (it.endsWith(".pptx", true)) it else "$it.pptx" }
                val out = File(context.workspace.documentsDir, rawName)
                val deckMd = args.optString("slides_markdown").ifBlank { args.optString("body") }
                docEngine.generatePptxPresentation(
                    outputFile = out,
                    title = args.reqString("title"),
                    slidesMarkdown = deckMd,
                    subtitle = args.optString("subtitle"),
                    theme = args.optString("theme", "obsidian"),
                    baseDir = context.workspace.rootDir
                )
                return ToolOutput(
                    true,
                    "已生成 16:9 宽屏 PowerPoint (.pptx) 演示文稿: ${out.absolutePath} (${out.length() / 1024} KB)",
                    generatedFilePath = out.absolutePath
                )
            }
        }
    )
}
