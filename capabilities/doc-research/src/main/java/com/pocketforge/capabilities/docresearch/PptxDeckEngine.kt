package com.pocketforge.capabilities.docresearch

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Rendered 16:9 Slide Page for in-app visual Slide Deck Player & Vision inspection.
 */
data class RenderedPptxSlide(
    val slideNumber: Int,
    val title: String,
    val speakerNotes: String,
    val bitmap: Bitmap
)

enum class PptxThemePreset(
    val id: String,
    val bgHex: String,
    val cardHex: String,
    val cardAltHex: String,
    val borderHex: String,
    val accentHex: String,
    val secondaryHex: String,
    val textPrimaryHex: String,
    val textSecondaryHex: String,
    val tableHeaderHex: String
) {
    OBSIDIAN(
        id = "obsidian",
        bgHex = "0B0F19",
        cardHex = "141B2D",
        cardAltHex = "1B243B",
        borderHex = "283552",
        accentHex = "7C6CFF",
        secondaryHex = "22C55E",
        textPrimaryHex = "F8FAFC",
        textSecondaryHex = "94A3B8",
        tableHeaderHex = "1E293B"
    ),
    EXECUTIVE(
        id = "executive",
        bgHex = "F8FAFC",
        cardHex = "FFFFFF",
        cardAltHex = "EEF2FF",
        borderHex = "CBD5E1",
        accentHex = "4F46E5",
        secondaryHex = "0EA5E9",
        textPrimaryHex = "0F172A",
        textSecondaryHex = "64748B",
        tableHeaderHex = "1E293B"
    ),
    OCEAN(
        id = "ocean",
        bgHex = "071324",
        cardHex = "0F213A",
        cardAltHex = "162E4F",
        borderHex = "234470",
        accentHex = "38BDF8",
        secondaryHex = "34D399",
        textPrimaryHex = "F1F5F9",
        textSecondaryHex = "94A3B8",
        tableHeaderHex = "0F294A"
    );

    companion object {
        fun fromName(raw: String): PptxThemePreset = when (raw.trim().lowercase()) {
            "light", "executive", "white", "corporate" -> EXECUTIVE
            "ocean", "blue", "cyber" -> OCEAN
            else -> OBSIDIAN
        }
    }
}

data class PptxSlideDraft(
    val title: String,
    val subtitle: String = "",
    val blocks: List<DocBlock> = emptyList(),
    val twoColumns: Pair<Pair<String, List<String>>, Pair<String, List<String>>>? = null,
    val speakerNotes: String = "",
    val forceCover: Boolean = false
)

/**
 * Pure On-Device Commercial 16:9 OOXML PowerPoint (.pptx) Generator & Visual Slide Renderer.
 *
 * - Generates 100% standards-compliant `.pptx` packages (`12192000 x 6858000` EMUs = 16:9 widescreen,
 *   960x540 pt) compatible with Microsoft PowerPoint, WPS Office, Apple Keynote, and Google Slides.
 * - Automatically composes 6 executive layouts: Cover Slide, KPI Dashboard, Chart + Insights Split,
 *   Native Styled Table Slide, Two-Column Comparison Cards, and Numbered Feature Cards + Speaker Notes.
 * - Includes an OOXML DrawingML Canvas Renderer (`renderPptxSlides`) that renders both generated and
 *   imported `.pptx` decks into crisp 1920x1080 16:9 Bitmaps for in-app slide playback.
 */
object PptxDeckEngine {

    private const val EMU_PER_PT = 12_700L
    private const val SLIDE_W_PT = 960f
    private const val SLIDE_H_PT = 540f
    private const val SLIDE_W_EMU = 12_192_000L // 960 * 12700
    private const val SLIDE_H_EMU = 6_858_000L  // 540 * 12700

    private fun pt(v: Float): Long = (v * EMU_PER_PT).toLong()

    private data class SlideTextRun(
        val text: String,
        val fontSizePt: Float,
        val colorHex: String,
        val bold: Boolean = false,
        val mono: Boolean = false
    )

    private data class SlideParagraph(
        val runs: List<SlideTextRun>,
        val align: String = "l", // l, ctr, r
        val spaceAfterPt: Float = 4f
    )

    private data class MediaAttachment(
        val rId: String,
        val zipMediaName: String,
        val pngBytes: ByteArray
    )

    /**
     * Parses a multi-slide Markdown deck into structured [PptxSlideDraft]s.
     * Slides can be separated by `---` horizontal rules, or if no `---` is present,
     * automatically split at top-level `# ` headings.
     */
    fun parseMarkdownDeck(
        deckTitle: String,
        deckSubtitle: String,
        markdownDeck: String
    ): List<PptxSlideDraft> {
        val normalized = markdownDeck.replace("\r\n", "\n").trim()
        val rawChunks = splitIntoSlideChunks(normalized)
        val slides = mutableListOf<PptxSlideDraft>()

        // Always start with a dedicated Cover Slide unless chunk 0 is already a pure title-only cover
        val firstChunk = rawChunks.firstOrNull().orEmpty()
        val firstHasBodyBlocks = firstChunk.lines().count {
            val t = it.trim()
            t.isNotEmpty() && !t.startsWith("#") && !t.startsWith("> note:", true)
        } > 2

        if (rawChunks.isEmpty() || firstHasBodyBlocks) {
            slides += PptxSlideDraft(
                title = deckTitle,
                subtitle = deckSubtitle.ifBlank {
                    "掌上智造 PocketForge · 端侧结构化演示文稿 · " +
                        SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date())
                },
                forceCover = true,
                speakerNotes = "开场介绍《$deckTitle》的核心背景与整体目标。"
            )
        }

        rawChunks.forEachIndexed { idx, chunk ->
            val lines = chunk.lines()
            val noteLines = mutableListOf<String>()
            val contentLines = mutableListOf<String>()
            var inNotesFence = false

            for (ln in lines) {
                val t = ln.trim()
                if (t.startsWith("```notes", true) || t.startsWith("```speaker", true)) {
                    inNotesFence = true
                    continue
                }
                if (inNotesFence && t.startsWith("```")) {
                    inNotesFence = false
                    continue
                }
                if (inNotesFence) {
                    noteLines += ln
                    continue
                }
                if (t.startsWith("> note:", true) || t.startsWith("> 备注:") || t.startsWith("> 演讲词:")) {
                    noteLines += t.substringAfter(":").trim()
                    continue
                }
                contentLines += ln
            }

            var slideTitle = ""
            var slideSub = ""
            val bodyLines = mutableListOf<String>()
            val h2Count = contentLines.count { it.trim().startsWith("## ") }

            for (ln in contentLines) {
                val t = ln.trim()
                if (slideTitle.isEmpty() && t.startsWith("# ")) {
                    slideTitle = t.removePrefix("# ").trim()
                } else if (slideTitle.isEmpty() && h2Count == 1 && t.startsWith("## ")) {
                    slideTitle = t.removePrefix("## ").trim()
                } else if (slideTitle.isNotEmpty() && slideSub.isEmpty() && bodyLines.isEmpty() && h2Count == 1 && t.startsWith("## ")) {
                    slideSub = t.removePrefix("## ").trim()
                } else {
                    bodyLines += ln
                }
            }

            if (slideTitle.isEmpty()) {
                slideTitle = if (idx == 0) deckTitle else "核心专题 ${idx + 1}"
            }

            val bodyMd = bodyLines.joinToString("\n").trim()
            val blocks = RichDocumentAst.parse(bodyMd)

            // Detect Two-Column structure: two H2/H3 headings each followed by bullets/paragraphs
            val twoCol = extractTwoColumnIfPresent(blocks)

            val isPureCover = idx == 0 && !firstHasBodyBlocks
            slides += PptxSlideDraft(
                title = RichDocumentAst.stripInlineMarkup(slideTitle),
                subtitle = RichDocumentAst.stripInlineMarkup(
                    if (isPureCover && slideSub.isBlank()) deckSubtitle else slideSub
                ),
                blocks = blocks,
                twoColumns = twoCol,
                speakerNotes = noteLines.joinToString("\n").trim(),
                forceCover = isPureCover
            )
        }

        return slides
    }

    fun generatePptxFile(
        outputFile: File,
        deckTitle: String,
        deckSubtitle: String = "",
        markdownDeck: String,
        theme: PptxThemePreset = PptxThemePreset.OBSIDIAN,
        baseDir: File? = outputFile.parentFile?.parentFile
    ): File {
        outputFile.parentFile?.mkdirs()
        val slides = parseMarkdownDeck(deckTitle, deckSubtitle, markdownDeck)
        val totalSlides = slides.size
        var mediaCounter = 1
        val allMediaEntries = mutableListOf<Pair<String, ByteArray>>()
        val slideXmls = mutableListOf<String>()
        val slideRelXmls = mutableListOf<String>()
        val notesXmls = mutableListOf<String>()
        val notesRelXmls = mutableListOf<String>()

        slides.forEachIndexed { idx, draft ->
            val slideNum = idx + 1
            val slideMedia = mutableListOf<MediaAttachment>()

            fun attachPng(bytes: ByteArray): String {
                val rId = "rIdImg${slideMedia.size + 1}"
                val mediaName = "image${mediaCounter++}.png"
                slideMedia += MediaAttachment(rId, mediaName, bytes)
                allMediaEntries += ("ppt/media/$mediaName" to bytes)
                return rId
            }

            val xml = buildSingleSlideXml(
                draft = draft,
                slideNum = slideNum,
                totalSlides = totalSlides,
                deckTitle = deckTitle,
                theme = theme,
                baseDir = baseDir,
                attachPng = ::attachPng
            )
            slideXmls += xml

            val hasNotes = draft.speakerNotes.isNotBlank()
            val relSb = StringBuilder()
            relSb.appendLine("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            relSb.appendLine("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
            relSb.appendLine("""  <Relationship Id="rIdLayout" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>""")
            if (hasNotes) {
                relSb.appendLine("""  <Relationship Id="rIdNotes" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/notesSlide" Target="../notesSlides/notesSlide$slideNum.xml"/>""")
                notesXmls += buildNotesSlideXml(draft.speakerNotes, slideNum)
                notesRelXmls += """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                        <Relationship Id="rIdSlide" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="../slides/slide$slideNum.xml"/>
                    </Relationships>""".trimIndent()
            } else {
                notesXmls += ""
                notesRelXmls += ""
            }
            for (m in slideMedia) {
                relSb.appendLine("""  <Relationship Id="${m.rId}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/${m.zipMediaName}"/>""")
            }
            relSb.appendLine("</Relationships>")
            slideRelXmls += relSb.toString()
        }

        FileOutputStream(outputFile).use { fos ->
            ZipOutputStream(fos).use { zos ->
                // 1. [Content_Types].xml
                val overrides = buildString {
                    appendLine("""  <Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>""")
                    appendLine("""  <Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>""")
                    appendLine("""  <Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>""")
                    appendLine("""  <Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>""")
                    for (s in 1..totalSlides) {
                        appendLine("""  <Override PartName="/ppt/slides/slide$s.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
                        if (notesXmls[s - 1].isNotBlank()) {
                            appendLine("""  <Override PartName="/ppt/notesSlides/notesSlide$s.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.notesSlide+xml"/>""")
                        }
                    }
                }
                putZipUtf8(
                    zos,
                    "[Content_Types].xml",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                      <Default Extension="xml" ContentType="application/xml"/>
                      <Default Extension="png" ContentType="image/png"/>
                      <Default Extension="jpg" ContentType="image/jpeg"/>
                    $overrides
                    </Types>""".trimIndent()
                )

                // 2. _rels/.rels
                putZipUtf8(
                    zos,
                    "_rels/.rels",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
                    </Relationships>""".trimIndent()
                )

                // 3. ppt/presentation.xml & rels
                val sldIds = (1..totalSlides).joinToString("\n") { s ->
                    """    <p:sldId id="${255 + s}" r:id="rIdSlide$s"/>"""
                }
                putZipUtf8(
                    zos,
                    "ppt/presentation.xml",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                                    xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                      <p:sldMasterIdLst>
                        <p:sldMasterId id="2147483648" r:id="rIdMaster1"/>
                      </p:sldMasterIdLst>
                      <p:sldIdLst>
                    $sldIds
                      </p:sldIdLst>
                      <p:sldSz cx="$SLIDE_W_EMU" cy="$SLIDE_H_EMU"/>
                      <p:notesSz cx="$SLIDE_H_EMU" cy="$SLIDE_W_EMU"/>
                    </p:presentation>""".trimIndent()
                )

                val presRels = buildString {
                    appendLine("""  <Relationship Id="rIdMaster1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>""")
                    appendLine("""  <Relationship Id="rIdTheme1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>""")
                    for (s in 1..totalSlides) {
                        appendLine("""  <Relationship Id="rIdSlide$s" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide$s.xml"/>""")
                    }
                }
                putZipUtf8(
                    zos,
                    "ppt/_rels/presentation.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    $presRels
                    </Relationships>""".trimIndent()
                )

                // 4. Master, Layout & Theme
                putZipUtf8(zos, "ppt/slideMasters/slideMaster1.xml", buildSlideMasterXml(theme))
                putZipUtf8(
                    zos,
                    "ppt/slideMasters/_rels/slideMaster1.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rIdLayout1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
                      <Relationship Id="rIdTheme1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>
                    </Relationships>""".trimIndent()
                )
                putZipUtf8(zos, "ppt/slideLayouts/slideLayout1.xml", buildSlideLayoutXml())
                putZipUtf8(
                    zos,
                    "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rIdMaster1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
                    </Relationships>""".trimIndent()
                )
                putZipUtf8(zos, "ppt/theme/theme1.xml", buildThemeXml(theme))

                // 5. Slides, Notes & Embedded Media
                for (s in 1..totalSlides) {
                    putZipUtf8(zos, "ppt/slides/slide$s.xml", slideXmls[s - 1])
                    putZipUtf8(zos, "ppt/slides/_rels/slide$s.xml.rels", slideRelXmls[s - 1])
                    if (notesXmls[s - 1].isNotBlank()) {
                        putZipUtf8(zos, "ppt/notesSlides/notesSlide$s.xml", notesXmls[s - 1])
                        putZipUtf8(zos, "ppt/notesSlides/_rels/notesSlide$s.xml.rels", notesRelXmls[s - 1])
                    }
                }
                for ((entryPath, bytes) in allMediaEntries) {
                    zos.putNextEntry(ZipEntry(entryPath))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
        }
        return outputFile
    }

    // =========================================================================================
    // Slide Layout Builder (6 Commercial 16:9 Layouts)
    // =========================================================================================

    private fun buildSingleSlideXml(
        draft: PptxSlideDraft,
        slideNum: Int,
        totalSlides: Int,
        deckTitle: String,
        theme: PptxThemePreset,
        baseDir: File?,
        attachPng: (ByteArray) -> String
    ): String {
        var shapeId = 2
        fun nextId() = shapeId++

        val shapes = StringBuilder()

        if (draft.forceCover) {
            // --- LAYOUT 1: EXECUTIVE COVER SLIDE ---
            // Decorative top-right soft orb & left vertical accent bar
            shapes.append(
                shapeXml(
                    id = nextId(),
                    name = "DecorOrb",
                    xPt = 700f, yPt = -60f, wPt = 320f, hPt = 320f,
                    geom = "ellipse",
                    fillHex = theme.cardAltHex,
                    strokeHex = theme.borderHex
                )
            )
            shapes.append(
                shapeXml(
                    id = nextId(),
                    name = "CoverAccentPill",
                    xPt = 68f, yPt = 136f, wPt = 64f, hPt = 6f,
                    geom = "roundRect",
                    fillHex = theme.accentHex
                )
            )
            shapes.append(
                shapeXml(
                    id = nextId(),
                    name = "CoverBadge",
                    xPt = 68f, yPt = 156f, wPt = 260f, hPt = 28f,
                    geom = "roundRect",
                    fillHex = theme.cardHex,
                    strokeHex = theme.borderHex,
                    paragraphs = listOf(
                        SlideParagraph(
                            listOf(SlideTextRun("POCKETFORGE PRESENTATION", 10.5f, theme.accentHex, bold = true)),
                            align = "ctr",
                            spaceAfterPt = 0f
                        )
                    )
                )
            )
            shapes.append(
                shapeXml(
                    id = nextId(),
                    name = "CoverTitle",
                    xPt = 68f, yPt = 202f, wPt = 800f, hPt = 128f,
                    geom = "rect",
                    fillHex = null,
                    paragraphs = listOf(
                        SlideParagraph(
                            listOf(SlideTextRun(draft.title, 38f, theme.textPrimaryHex, bold = true)),
                            spaceAfterPt = 8f
                        )
                    )
                )
            )
            if (draft.subtitle.isNotBlank()) {
                shapes.append(
                    shapeXml(
                        id = nextId(),
                        name = "CoverSubtitle",
                        xPt = 68f, yPt = 334f, wPt = 760f, hPt = 64f,
                        geom = "rect",
                        fillHex = null,
                        paragraphs = listOf(
                            SlideParagraph(
                                listOf(SlideTextRun(draft.subtitle, 16.5f, theme.textSecondaryHex)),
                                spaceAfterPt = 0f
                            )
                        )
                    )
                )
            }
            // Bottom meta bar
            val dateLabel = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
            shapes.append(
                shapeXml(
                    id = nextId(),
                    name = "CoverFooter",
                    xPt = 68f, yPt = 472f, wPt = 824f, hPt = 30f,
                    geom = "rect",
                    fillHex = null,
                    paragraphs = listOf(
                        SlideParagraph(
                            listOf(SlideTextRun("掌上智造 PocketForge · 16:9 宽屏演示文稿 · $dateLabel", 11f, theme.textSecondaryHex)),
                            spaceAfterPt = 0f
                        )
                    )
                )
            )
        } else {
            // --- STANDARD SLIDE HEADER + FOOTER CHROME ---
            shapes.append(
                shapeXml(
                    id = nextId(),
                    name = "HeaderBar",
                    xPt = 52f, yPt = 36f, wPt = 5f, hPt = 32f,
                    geom = "roundRect",
                    fillHex = theme.accentHex
                )
            )
            shapes.append(
                shapeXml(
                    id = nextId(),
                    name = "SlideTitle",
                    xPt = 68f, yPt = 30f, wPt = 760f, hPt = 42f,
                    geom = "rect",
                    fillHex = null,
                    paragraphs = listOf(
                        SlideParagraph(
                            listOf(SlideTextRun(draft.title, 24f, theme.textPrimaryHex, bold = true)),
                            spaceAfterPt = 0f
                        )
                    )
                )
            )
            if (draft.subtitle.isNotBlank()) {
                shapes.append(
                    shapeXml(
                        id = nextId(),
                        name = "SlideSub",
                        xPt = 68f, yPt = 72f, wPt = 780f, hPt = 24f,
                        geom = "rect",
                        fillHex = null,
                        paragraphs = listOf(
                            SlideParagraph(
                                listOf(SlideTextRun(draft.subtitle, 12.5f, theme.textSecondaryHex)),
                                spaceAfterPt = 0f
                            )
                        )
                    )
                )
            }

            val contentTop = if (draft.subtitle.isNotBlank()) 106f else 92f
            val kpiBlock = draft.blocks.filterIsInstance<DocBlock.KpiRow>().firstOrNull()
            val chartBlock = draft.blocks.filterIsInstance<DocBlock.Chart>().firstOrNull()
            val tableBlock = draft.blocks.filterIsInstance<DocBlock.Table>().firstOrNull()
            val imageBlock = draft.blocks.filterIsInstance<DocBlock.ImageEmbed>().firstOrNull()
            val calloutBlock = draft.blocks.filterIsInstance<DocBlock.Callout>().firstOrNull()
            val bulletItems = extractFlatBulletPoints(draft.blocks)

            when {
                // --- LAYOUT 2: KPI METRICS DASHBOARD ---
                kpiBlock != null -> {
                    val cards = kpiBlock.metrics.take(4)
                    val gap = 16f
                    val totalW = 856f
                    val cardW = (totalW - gap * (cards.size - 1)) / cards.size
                    val cardH = if (bulletItems.isNotEmpty() || calloutBlock != null) 148f else 210f

                    cards.forEachIndexed { cIdx, m ->
                        val cx = 52f + cIdx * (cardW + gap)
                        val stripHex = if (cIdx % 2 == 0) theme.accentHex else theme.secondaryHex
                        shapes.append(
                            shapeXml(
                                id = nextId(),
                                name = "KpiCard$cIdx",
                                xPt = cx, yPt = contentTop, wPt = cardW, hPt = cardH,
                                geom = "roundRect",
                                fillHex = theme.cardHex,
                                strokeHex = theme.borderHex,
                                padPt = 18f,
                                paragraphs = buildList {
                                    add(SlideParagraph(listOf(SlideTextRun(m.label, 12.5f, theme.textSecondaryHex, bold = true)), spaceAfterPt = 12f))
                                    add(SlideParagraph(listOf(SlideTextRun(m.value, 30f, theme.textPrimaryHex, bold = true)), spaceAfterPt = 10f))
                                    if (m.delta.isNotBlank()) {
                                        add(SlideParagraph(listOf(SlideTextRun(m.delta, 12f, stripHex, bold = true)), spaceAfterPt = 0f))
                                    }
                                }
                            )
                        )
                        shapes.append(
                            shapeXml(
                                id = nextId(),
                                name = "KpiAccent$cIdx",
                                xPt = cx + 18f, yPt = contentTop, wPt = 48f, hPt = 4f,
                                geom = "roundRect",
                                fillHex = stripHex
                            )
                        )
                    }

                    var lowerY = contentTop + cardH + 18f
                    if (bulletItems.isNotEmpty()) {
                        val remH = (484f - lowerY - (if (calloutBlock != null) 62f else 0f)).coerceAtLeast(80f)
                        shapes.append(
                            shapeXml(
                                id = nextId(),
                                name = "KpiTakeaways",
                                xPt = 52f, yPt = lowerY, wPt = 856f, hPt = remH,
                                geom = "roundRect",
                                fillHex = theme.cardHex,
                                strokeHex = theme.borderHex,
                                padPt = 16f,
                                paragraphs = bulletItems.take(4).map { b ->
                                    SlideParagraph(
                                        listOf(
                                            SlideTextRun("▸  ", 13.5f, theme.accentHex, bold = true),
                                            SlideTextRun(b, 13.5f, theme.textPrimaryHex)
                                        ),
                                        spaceAfterPt = 8f
                                    )
                                }
                            )
                        )
                        lowerY += remH + 12f
                    }
                    if (calloutBlock != null && lowerY + 48f <= 492f) {
                        shapes.append(buildCalloutBannerXml(nextId(), calloutBlock, 52f, lowerY, 856f, 50f, theme))
                    }
                }

                // --- LAYOUT 3: CHART + INSIGHTS SPLIT ---
                chartBlock != null -> {
                    val chartPng = renderChartSlideImagePng(chartBlock, theme)
                    val hasInsights = bulletItems.isNotEmpty() || calloutBlock != null
                    val chartW = if (hasInsights) 520f else 856f
                    val chartH = 368f

                    if (chartPng != null) {
                        val rId = attachPng(chartPng)
                        shapes.append(
                            picXml(
                                id = nextId(),
                                name = "ChartImage",
                                rId = rId,
                                xPt = 52f, yPt = contentTop, wPt = chartW, hPt = chartH
                            )
                        )
                    } else {
                        // Headless JVM unit-test fallback: native table of chart data
                        shapes.append(
                            tableXml(
                                id = nextId(),
                                xPt = 52f, yPt = contentTop, wPt = chartW, hPt = chartH,
                                headers = listOf("维度 (${chartBlock.title})", if (chartBlock.unit.isNotBlank()) "数值 (${chartBlock.unit})" else "数值"),
                                rows = chartBlock.items.map { listOf(it.label, it.value.toString()) },
                                theme = theme
                            )
                        )
                    }

                    if (hasInsights) {
                        val rightX = 52f + chartW + 18f
                        val rightW = 856f - chartW - 18f
                        val insightLines = bulletItems.ifEmpty {
                            listOfNotNull(calloutBlock?.body?.let { RichDocumentAst.stripInlineMarkup(it) })
                        }
                        shapes.append(
                            shapeXml(
                                id = nextId(),
                                name = "InsightCard",
                                xPt = rightX, yPt = contentTop, wPt = rightW, hPt = chartH,
                                geom = "roundRect",
                                fillHex = theme.cardHex,
                                strokeHex = theme.borderHex,
                                padPt = 18f,
                                paragraphs = buildList {
                                    add(SlideParagraph(listOf(SlideTextRun("关键洞察与结论", 15f, theme.accentHex, bold = true)), spaceAfterPt = 12f))
                                    insightLines.take(5).forEach { ptText ->
                                        add(
                                            SlideParagraph(
                                                listOf(
                                                    SlideTextRun("• ", 13f, theme.secondaryHex, bold = true),
                                                    SlideTextRun(ptText, 13f, theme.textPrimaryHex)
                                                ),
                                                spaceAfterPt = 10f
                                            )
                                        )
                                    }
                                }
                            )
                        )
                    }
                }

                // --- LAYOUT 4: NATIVE WIDESCREEN TABLE ---
                tableBlock != null -> {
                    val tblH = if (calloutBlock != null) 304f else 368f
                    shapes.append(
                        tableXml(
                            id = nextId(),
                            xPt = 52f, yPt = contentTop, wPt = 856f, hPt = tblH,
                            headers = tableBlock.headers,
                            rows = tableBlock.rows.take(8),
                            theme = theme
                        )
                    )
                    if (calloutBlock != null) {
                        shapes.append(buildCalloutBannerXml(nextId(), calloutBlock, 52f, contentTop + tblH + 14f, 856f, 52f, theme))
                    }
                }

                // --- LAYOUT 5: IMAGE + CONTENT SPLIT ---
                imageBlock != null -> {
                    val imgBytes = resolveAndReadImagePng(imageBlock.path, baseDir)
                    val imgW = if (bulletItems.isNotEmpty()) 430f else 720f
                    val imgX = if (bulletItems.isNotEmpty()) 478f else 120f
                    if (imgBytes != null) {
                        val rId = attachPng(imgBytes)
                        shapes.append(picXml(nextId(), "SlideVisual", rId, imgX, contentTop, imgW, 340f))
                    }
                    if (bulletItems.isNotEmpty()) {
                        shapes.append(
                            shapeXml(
                                id = nextId(),
                                name = "ImageBulletsCard",
                                xPt = 52f, yPt = contentTop, wPt = 408f, hPt = 360f,
                                geom = "roundRect",
                                fillHex = theme.cardHex,
                                strokeHex = theme.borderHex,
                                padPt = 18f,
                                paragraphs = bulletItems.take(5).map { b ->
                                    SlideParagraph(
                                        listOf(
                                            SlideTextRun("▸ ", 14f, theme.accentHex, bold = true),
                                            SlideTextRun(b, 14f, theme.textPrimaryHex)
                                        ),
                                        spaceAfterPt = 12f
                                    )
                                }
                            )
                        )
                    }
                }

                // --- LAYOUT 6A: TWO-COLUMN COMPARISON CARDS ---
                draft.twoColumns != null -> {
                    val (leftCol, rightCol) = draft.twoColumns
                    val colW = 418f
                    val colH = if (calloutBlock != null) 304f else 368f
                    listOf(0 to leftCol, 1 to rightCol).forEach { (cIdx, colData) ->
                        val x = 52f + cIdx * (colW + 20f)
                        val badgeHex = if (cIdx == 0) theme.accentHex else theme.secondaryHex
                        shapes.append(
                            shapeXml(
                                id = nextId(),
                                name = "ColCard$cIdx",
                                xPt = x, yPt = contentTop, wPt = colW, hPt = colH,
                                geom = "roundRect",
                                fillHex = theme.cardHex,
                                strokeHex = theme.borderHex,
                                padPt = 18f,
                                paragraphs = buildList {
                                    add(SlideParagraph(listOf(SlideTextRun(colData.first, 17f, badgeHex, bold = true)), spaceAfterPt = 14f))
                                    colData.second.take(6).forEach { item ->
                                        add(
                                            SlideParagraph(
                                                listOf(
                                                    SlideTextRun("•  ", 13.5f, badgeHex, bold = true),
                                                    SlideTextRun(item, 13.5f, theme.textPrimaryHex)
                                                ),
                                                spaceAfterPt = 10f
                                            )
                                        )
                                    }
                                }
                            )
                        )
                    }
                    if (calloutBlock != null) {
                        shapes.append(buildCalloutBannerXml(nextId(), calloutBlock, 52f, contentTop + colH + 14f, 856f, 52f, theme))
                    }
                }

                // --- LAYOUT 6B: STRUCTURED NUMBERED CARDS / CODE ---
                else -> {
                    val codeFence = draft.blocks.filterIsInstance<DocBlock.CodeFence>().firstOrNull()
                    if (codeFence != null && bulletItems.size <= 2) {
                        val topNoteH = if (bulletItems.isNotEmpty()) 64f else 0f
                        if (bulletItems.isNotEmpty()) {
                            shapes.append(
                                shapeXml(
                                    id = nextId(),
                                    name = "CodeLead",
                                    xPt = 52f, yPt = contentTop, wPt = 856f, hPt = 54f,
                                    geom = "roundRect",
                                    fillHex = theme.cardHex,
                                    strokeHex = theme.borderHex,
                                    padPt = 12f,
                                    paragraphs = listOf(
                                        SlideParagraph(listOf(SlideTextRun(bulletItems.first(), 13.5f, theme.textPrimaryHex)))
                                    )
                                )
                            )
                        }
                        shapes.append(
                            shapeXml(
                                id = nextId(),
                                name = "CodeCard",
                                xPt = 52f, yPt = contentTop + topNoteH, wPt = 856f, hPt = 368f - topNoteH,
                                geom = "roundRect",
                                fillHex = theme.cardHex,
                                strokeHex = theme.borderHex,
                                padPt = 16f,
                                paragraphs = codeFence.code.lines().take(15).map { ln ->
                                    SlideParagraph(listOf(SlideTextRun(ln, 11.5f, theme.textPrimaryHex, mono = true)), spaceAfterPt = 3f)
                                }
                            )
                        )
                    } else {
                        val items = bulletItems.ifEmpty { listOf("核心架构特性与执行闭环设计") }.take(4)
                        val availH = if (calloutBlock != null) 302f else 368f
                        val gap = 12f
                        val cardH = (availH - gap * (items.size - 1)) / items.size

                        items.forEachIndexed { bIdx, text ->
                            val cy = contentTop + bIdx * (cardH + gap)
                            val numStr = String.format(Locale.US, "%02d", bIdx + 1)
                            shapes.append(
                                shapeXml(
                                    id = nextId(),
                                    name = "PointCard$bIdx",
                                    xPt = 52f, yPt = cy, wPt = 856f, hPt = cardH,
                                    geom = "roundRect",
                                    fillHex = theme.cardHex,
                                    strokeHex = theme.borderHex,
                                    padPt = 14f,
                                    paragraphs = listOf(
                                        SlideParagraph(
                                            listOf(
                                                SlideTextRun("$numStr   ", 15f, theme.accentHex, bold = true),
                                                SlideTextRun(text, 14.5f, theme.textPrimaryHex)
                                            ),
                                            spaceAfterPt = 0f
                                        )
                                    )
                                )
                            )
                        }

                        if (calloutBlock != null) {
                            shapes.append(buildCalloutBannerXml(nextId(), calloutBlock, 52f, contentTop + availH + 14f, 856f, 52f, theme))
                        }
                    }
                }
            }

            // Running Slide Footer + Page Number
            shapes.append(
                shapeXml(
                    id = nextId(),
                    name = "FooterDeckName",
                    xPt = 52f, yPt = 504f, wPt = 600f, hPt = 22f,
                    geom = "rect",
                    fillHex = null,
                    paragraphs = listOf(
                        SlideParagraph(listOf(SlideTextRun(deckTitle.take(44), 9.5f, theme.textSecondaryHex)), spaceAfterPt = 0f)
                    )
                )
            )
            shapes.append(
                shapeXml(
                    id = nextId(),
                    name = "FooterPageNum",
                    xPt = 780f, yPt = 504f, wPt = 128f, hPt = 22f,
                    geom = "rect",
                    fillHex = null,
                    paragraphs = listOf(
                        SlideParagraph(
                            listOf(
                                SlideTextRun(
                                    String.format(Locale.US, "%02d / %02d", slideNum, totalSlides),
                                    10f,
                                    theme.accentHex,
                                    bold = true
                                )
                            ),
                            align = "r",
                            spaceAfterPt = 0f
                        )
                    )
                )
            )
        }

        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
               xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
               xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
          <p:cSld>
            <p:bg>
              <p:bgPr>
                <a:solidFill><a:srgbClr val="${theme.bgHex}"/></a:solidFill>
                <a:effectLst/>
              </p:bgPr>
            </p:bg>
            <p:spTree>
              <p:nvGrpSpPr>
                <p:cNvPr id="1" name=""/>
                <p:cNvGrpSpPr/>
                <p:nvPr/>
              </p:nvGrpSpPr>
              <p:grpSpPr>
                <a:xfrm>
                  <a:off x="0" y="0"/>
                  <a:ext cx="0" cy="0"/>
                  <a:chOff x="0" y="0"/>
                  <a:chExt cx="0" cy="0"/>
                </a:xfrm>
              </p:grpSpPr>
              $shapes
            </p:spTree>
          </p:cSld>
          <p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>
        </p:sld>""".trimIndent()
    }

    private fun buildCalloutBannerXml(
        id: Int,
        callout: DocBlock.Callout,
        xPt: Float,
        yPt: Float,
        wPt: Float,
        hPt: Float,
        theme: PptxThemePreset
    ): String {
        val label = callout.title.ifBlank { callout.kind.defaultLabel }
        val cleanBody = RichDocumentAst.stripInlineMarkup(callout.body).replace("\n", " ")
        return shapeXml(
            id = id,
            name = "CalloutBanner",
            xPt = xPt, yPt = yPt, wPt = wPt, hPt = hPt,
            geom = "roundRect",
            fillHex = theme.cardAltHex,
            strokeHex = theme.accentHex,
            padPt = 12f,
            paragraphs = listOf(
                SlideParagraph(
                    listOf(
                        SlideTextRun("[$label]  ", 12.5f, theme.accentHex, bold = true),
                        SlideTextRun(cleanBody, 12.5f, theme.textPrimaryHex)
                    ),
                    spaceAfterPt = 0f
                )
            )
        )
    }

    // =========================================================================================
    // OOXML DrawingML Visual Slide Renderer (Renders ANY .pptx to 1920x1080 Bitmaps!)
    // =========================================================================================

    fun renderPptxSlides(pptxFile: File, renderWidthPx: Int = 1920): List<RenderedPptxSlide> {
        if (!pptxFile.exists()) return emptyList()
        val renderHeightPx = (renderWidthPx * 9) / 16
        val scalePtToPx = renderWidthPx / SLIDE_W_PT
        val scaleEmuToPx = renderWidthPx.toFloat() / SLIDE_W_EMU.toFloat()

        ZipFile(pptxFile).use { zip ->
            val slideEntries = zip.entries().asSequence()
                .filter { it.name.matches(Regex("""ppt/slides/slide\d+\.xml""")) }
                .sortedBy { it.name.removePrefix("ppt/slides/slide").removeSuffix(".xml").toIntOrNull() ?: 0 }
                .toList()

            return slideEntries.mapIndexed { idx, entry ->
                val slideNum = idx + 1
                val relEntry = zip.getEntry("ppt/slides/_rels/slide$slideNum.xml.rels")
                val relTargets = if (relEntry != null) {
                    parseRelationshipMap(zip.getInputStream(relEntry).readBytes())
                } else emptyMap()

                val notesText = relTargets.values
                    .firstOrNull { it.contains("notesSlide") }
                    ?.let { relTarget ->
                        val clean = "ppt/" + relTarget.removePrefix("../")
                        zip.getEntry(clean)?.let { ne -> extractPlainNotes(zip.getInputStream(ne).readBytes()) }
                    }.orEmpty()

                val bmp = Bitmap.createBitmap(renderWidthPx, renderHeightPx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                val detectedTitle = drawSlideXmlOntoCanvas(
                    canvas = canvas,
                    zip = zip,
                    slideXmlBytes = zip.getInputStream(entry).readBytes(),
                    relMap = relTargets,
                    emuToPx = scaleEmuToPx,
                    ptToPx = scalePtToPx
                )

                RenderedPptxSlide(
                    slideNumber = slideNum,
                    title = detectedTitle.ifBlank { "Slide $slideNum" },
                    speakerNotes = notesText,
                    bitmap = bmp
                )
            }
        }
    }

    private fun drawSlideXmlOntoCanvas(
        canvas: Canvas,
        zip: ZipFile,
        slideXmlBytes: ByteArray,
        relMap: Map<String, String>,
        emuToPx: Float,
        ptToPx: Float
    ): String {
        // Default canvas background
        canvas.drawColor(Color.parseColor("#0B0F19"))

        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
        val p = factory.newPullParser()
        p.setInput(slideXmlBytes.inputStream(), "UTF-8")

        var firstTitle = ""
        var inBg = false
        var inSp = false
        var inPic = false
        var inGraphicFrame = false
        var inLn = false
        var inTxBody = false
        var inTc = false
        var inTcPr = false

        var xPx = 0f; var yPx = 0f; var wPx = 0f; var hPx = 0f
        var geom = "rect"
        var shapeFill: Int? = null
        var shapeStroke: Int? = null
        var strokeW = 1.5f
        var picEmbedId = ""

        data class ParsedRun(val text: String, val sizePt: Float, val color: Int, val bold: Boolean, val mono: Boolean)
        data class ParsedPara(val align: String, val runs: MutableList<ParsedRun> = mutableListOf())

        val shapeParas = mutableListOf<ParsedPara>()
        var curPara: ParsedPara? = null
        var curRunBold = false
        var curRunSizePt = 14f
        var curRunColor: Int? = null
        var curRunMono = false
        var insideTextTag = false
        val curRunText = StringBuilder()

        // Table state
        val gridColsPx = mutableListOf<Float>()
        data class ParsedCell(val text: String, val fill: Int?, val textColor: Int, val bold: Boolean)
        val tableRows = mutableListOf<Pair<Float, MutableList<ParsedCell>>>()
        var curRowH = 36f
        var curCellFill: Int? = null
        var curCellTextCol: Int? = null
        var curCellBold = false
        val curCellText = StringBuilder()

        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "bg" -> inBg = true
                    "sp" -> {
                        inSp = true; geom = "rect"; shapeFill = null; shapeStroke = null
                        shapeParas.clear(); xPx = 0f; yPx = 0f; wPx = 0f; hPx = 0f
                    }
                    "pic" -> {
                        inPic = true; picEmbedId = ""
                        xPx = 0f; yPx = 0f; wPx = 0f; hPx = 0f
                    }
                    "graphicFrame" -> {
                        inGraphicFrame = true
                        gridColsPx.clear(); tableRows.clear()
                        xPx = 0f; yPx = 0f; wPx = 0f; hPx = 0f
                    }
                    "off" -> if ((inSp || inPic || inGraphicFrame) && !inTc) {
                        xPx = (p.getAttributeValue(null, "x")?.toLongOrNull() ?: 0L) * emuToPx
                        yPx = (p.getAttributeValue(null, "y")?.toLongOrNull() ?: 0L) * emuToPx
                    }
                    "ext" -> if ((inSp || inPic || inGraphicFrame) && !inTc) {
                        wPx = (p.getAttributeValue(null, "cx")?.toLongOrNull() ?: 0L) * emuToPx
                        hPx = (p.getAttributeValue(null, "cy")?.toLongOrNull() ?: 0L) * emuToPx
                    }
                    "prstGeom" -> if (inSp) {
                        geom = p.getAttributeValue(null, "prst") ?: "rect"
                    }
                    "ln" -> if (inSp) {
                        inLn = true
                        val wEmu = p.getAttributeValue(null, "w")?.toLongOrNull() ?: 12_700L
                        strokeW = max(1f, wEmu * emuToPx)
                    }
                    "txBody" -> if (inSp) inTxBody = true
                    "p" -> if (inTxBody && !inGraphicFrame) {
                        val algn = p.getAttributeValue(null, "algn") ?: "l"
                        curPara = ParsedPara(algn)
                        shapeParas += curPara!!
                    }
                    "pPr" -> if (inTxBody && curPara != null) {
                        val algn = p.getAttributeValue(null, "algn")
                        if (algn != null) {
                            val idx = shapeParas.lastIndex
                            shapeParas[idx] = shapeParas[idx].copy(align = algn)
                            curPara = shapeParas[idx]
                        }
                    }
                    "r" -> if (inTxBody || inTc) {
                        curRunBold = false
                        curRunSizePt = 14f
                        curRunColor = null
                        curRunMono = false
                        curRunText.clear()
                    }
                    "rPr" -> if (inTxBody || inTc) {
                        curRunBold = p.getAttributeValue(null, "b") == "1"
                        val szHundredths = p.getAttributeValue(null, "sz")?.toFloatOrNull()
                        if (szHundredths != null) curRunSizePt = szHundredths / 100f
                        if (inTc && curRunBold) curCellBold = true
                    }
                    "latin" -> if (inTxBody) {
                        val tf = p.getAttributeValue(null, "typeface").orEmpty()
                        if (tf.contains("Mono", true) || tf.contains("Consolas", true) || tf.contains("Courier", true)) {
                            curRunMono = true
                        }
                    }
                    "srgbClr" -> {
                        val hex = p.getAttributeValue(null, "val")
                        val col = parseHexSafe(hex)
                        if (col != null) {
                            when {
                                inBg -> canvas.drawColor(col)
                                inTcPr -> curCellFill = col
                                inTc -> curCellTextCol = col
                                inTxBody -> curRunColor = col
                                inLn -> shapeStroke = col
                                inSp -> shapeFill = col
                            }
                        }
                    }
                    "t" -> if (inTxBody || inTc) insideTextTag = true
                    "blip" -> if (inPic) {
                        for (a in 0 until p.attributeCount) {
                            if (p.getAttributeName(a) == "embed") {
                                picEmbedId = p.getAttributeValue(a)
                            }
                        }
                    }
                    "gridCol" -> if (inGraphicFrame) {
                        gridColsPx += (p.getAttributeValue(null, "w")?.toLongOrNull() ?: 1_500_000L) * emuToPx
                    }
                    "tr" -> if (inGraphicFrame) {
                        curRowH = (p.getAttributeValue(null, "h")?.toLongOrNull() ?: 450_000L) * emuToPx
                        tableRows += (curRowH to mutableListOf())
                    }
                    "tc" -> if (inGraphicFrame) {
                        inTc = true
                        curCellFill = null
                        curCellTextCol = null
                        curCellBold = false
                        curCellText.clear()
                    }
                    "tcPr" -> if (inTc) inTcPr = true
                }

                XmlPullParser.TEXT -> if (insideTextTag) {
                    if (inTc) curCellText.append(p.text)
                    else if (inTxBody) curRunText.append(p.text)
                }

                XmlPullParser.END_TAG -> when (p.name) {
                    "bg" -> inBg = false
                    "ln" -> inLn = false
                    "t" -> insideTextTag = false
                    "r" -> if (inTxBody && !inGraphicFrame && curPara != null && curRunText.isNotEmpty()) {
                        curPara!!.runs += ParsedRun(
                            text = curRunText.toString(),
                            sizePt = curRunSizePt,
                            color = curRunColor ?: Color.WHITE,
                            bold = curRunBold,
                            mono = curRunMono
                        )
                    }
                    "txBody" -> inTxBody = false
                    "sp" -> {
                        if (wPx > 1f && hPx > 1f) {
                            val rect = RectF(xPx, yPx, xPx + wPx, yPx + hPx)
                            val radius = when (geom) {
                                "roundRect" -> min(14f * ptToPx, min(wPx, hPx) / 2f)
                                else -> 0f
                            }
                            shapeFill?.let { fill ->
                                val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill; style = Paint.Style.FILL }
                                when (geom) {
                                    "ellipse" -> canvas.drawOval(rect, fp)
                                    "roundRect" -> canvas.drawRoundRect(rect, radius, radius, fp)
                                    else -> canvas.drawRect(rect, fp)
                                }
                            }
                            shapeStroke?.let { st ->
                                val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color = st
                                    style = Paint.Style.STROKE
                                    strokeWidth = strokeW
                                }
                                when (geom) {
                                    "ellipse" -> canvas.drawOval(rect, sp)
                                    "roundRect" -> canvas.drawRoundRect(rect, radius, radius, sp)
                                    else -> canvas.drawRect(rect, sp)
                                }
                            }

                            val nonEmptyParas = shapeParas.filter { it.runs.isNotEmpty() }
                            if (nonEmptyParas.isNotEmpty()) {
                                if (firstTitle.isBlank()) {
                                    val maxRun = nonEmptyParas.flatMap { it.runs }.maxByOrNull { it.sizePt }
                                    if (maxRun != null && maxRun.sizePt >= 20f) {
                                        firstTitle = maxRun.text.trim()
                                    }
                                }
                                val pad = if (shapeFill != null) 14f * ptToPx else 2f * ptToPx
                                val availTextW = max(32, (wPx - pad * 2).toInt())
                                var textCursorY = yPx + (if (shapeFill != null && nonEmptyParas.size == 1 && hPx < 46f * ptToPx) {
                                    max(4f, (hPx - nonEmptyParas.first().runs.first().sizePt * ptToPx * 1.3f) / 2f)
                                } else pad)

                                for (para in nonEmptyParas) {
                                    val dominant = para.runs.first()
                                    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                                        color = dominant.color
                                        textSize = dominant.sizePt * ptToPx
                                        typeface = when {
                                            dominant.mono -> Typeface.MONOSPACE
                                            dominant.bold -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                                            else -> Typeface.SANS_SERIF
                                        }
                                    }
                                    val ssb = android.text.SpannableStringBuilder()
                                    for (r in para.runs) {
                                        val st = ssb.length
                                        ssb.append(r.text)
                                        ssb.setSpan(
                                            android.text.style.ForegroundColorSpan(r.color),
                                            st, ssb.length,
                                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                                        )
                                        if (r.bold) {
                                            ssb.setSpan(
                                                android.text.style.StyleSpan(Typeface.BOLD),
                                                st, ssb.length,
                                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                                            )
                                        }
                                    }
                                    val align = when (para.align) {
                                        "ctr" -> Layout.Alignment.ALIGN_CENTER
                                        "r" -> Layout.Alignment.ALIGN_OPPOSITE
                                        else -> Layout.Alignment.ALIGN_NORMAL
                                    }
                                    val sl = StaticLayout.Builder.obtain(ssb, 0, ssb.length, tp, availTextW)
                                        .setAlignment(align)
                                        .setLineSpacing(0f, 1.22f)
                                        .setIncludePad(false)
                                        .build()
                                    if (textCursorY + sl.height <= yPx + hPx + 12f * ptToPx) {
                                        canvas.save()
                                        canvas.translate(xPx + pad, textCursorY)
                                        sl.draw(canvas)
                                        canvas.restore()
                                    }
                                    textCursorY += sl.height + 6f * ptToPx
                                }
                            }
                        }
                        inSp = false
                    }
                    "pic" -> {
                        val relTarget = relMap[picEmbedId]
                        if (relTarget != null && wPx > 2f && hPx > 2f) {
                            val zipPath = "ppt/" + relTarget.removePrefix("../")
                            zip.getEntry(zipPath)?.let { imgEntry ->
                                val bytes = zip.getInputStream(imgEntry).readBytes()
                                val imgBmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                if (imgBmp != null) {
                                    val dst = RectF(xPx, yPx, xPx + wPx, yPx + hPx)
                                    canvas.save()
                                    val clip = Path().apply { addRoundRect(dst, 10f * ptToPx, 10f * ptToPx, Path.Direction.CW) }
                                    canvas.clipPath(clip)
                                    canvas.drawBitmap(imgBmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
                                    canvas.restore()
                                    imgBmp.recycle()
                                }
                            }
                        }
                        inPic = false
                    }
                    "tcPr" -> inTcPr = false
                    "tc" -> if (inGraphicFrame && tableRows.isNotEmpty()) {
                        tableRows.last().second += ParsedCell(
                            text = curCellText.toString().trim(),
                            fill = curCellFill,
                            textColor = curCellTextCol ?: Color.WHITE,
                            bold = curCellBold
                        )
                        inTc = false
                    }
                    "graphicFrame" -> {
                        if (tableRows.isNotEmpty()) {
                            var rowTop = yPx
                            val colCount = max(1, gridColsPx.size.takeIf { it > 0 } ?: tableRows.first().second.size)
                            val colWidths = if (gridColsPx.isNotEmpty()) gridColsPx else List(colCount) { wPx / colCount }
                            val borderP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = Color.argb(90, 148, 163, 184)
                                style = Paint.Style.STROKE
                                strokeWidth = max(1f, 0.8f * ptToPx)
                            }
                            tableRows.forEach { (nomH, cells) ->
                                val cellLayouts = cells.mapIndexed { cIdx, cell ->
                                    val cw = max(36, (colWidths.getOrElse(cIdx) { wPx / colCount } - 16f * ptToPx).toInt())
                                    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                                        color = cell.textColor
                                        textSize = 11.5f * ptToPx
                                        typeface = if (cell.bold) Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) else Typeface.SANS_SERIF
                                    }
                                    StaticLayout.Builder.obtain(cell.text, 0, cell.text.length, tp, cw)
                                        .setIncludePad(false)
                                        .build()
                                }
                                val actualRowH = max(nomH, (cellLayouts.maxOfOrNull { it.height } ?: 20) + 14f * ptToPx)
                                var cellX = xPx
                                cells.forEachIndexed { cIdx, cell ->
                                    val cw = colWidths.getOrElse(cIdx) { wPx / colCount }
                                    val r = RectF(cellX, rowTop, cellX + cw, rowTop + actualRowH)
                                    cell.fill?.let { f ->
                                        canvas.drawRect(r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = f })
                                    }
                                    canvas.drawRect(r, borderP)
                                    val cl = cellLayouts[cIdx]
                                    canvas.save()
                                    canvas.translate(cellX + 8f * ptToPx, rowTop + (actualRowH - cl.height) / 2f)
                                    cl.draw(canvas)
                                    canvas.restore()
                                    cellX += cw
                                }
                                rowTop += actualRowH
                            }
                        }
                        inGraphicFrame = false
                    }
                }
            }
            ev = p.next()
        }
        return firstTitle
    }

    // =========================================================================================
    // High-DPI Vector Chart Image Renderer for PPTX Embedding
    // =========================================================================================

    private fun renderChartSlideImagePng(chart: DocBlock.Chart, theme: PptxThemePreset): ByteArray? = runCatching {
        val w = 1040
        val h = 736
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgCol = parseHexSafe(theme.cardHex) ?: Color.rgb(20, 27, 45)
        val borderCol = parseHexSafe(theme.borderHex) ?: Color.rgb(40, 53, 82)
        val textPri = parseHexSafe(theme.textPrimaryHex) ?: Color.WHITE
        val textSec = parseHexSafe(theme.textSecondaryHex) ?: Color.LTGRAY

        val card = RectF(2f, 2f, w - 2f, h - 2f)
        canvas.drawRoundRect(card, 24f, 24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgCol })
        canvas.drawRoundRect(card, 24f, 24f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderCol
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        })

        val titleP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textPri
            textSize = 30f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val fullTitle = if (chart.unit.isNotBlank()) "${chart.title} (${chart.unit})" else chart.title
        canvas.drawText(fullTitle.take(32), 40f, 62f, titleP)

        val palette = intArrayOf(
            parseHexSafe(theme.accentHex) ?: Color.rgb(124, 108, 255),
            parseHexSafe(theme.secondaryHex) ?: Color.rgb(34, 197, 94),
            Color.rgb(56, 189, 248),
            Color.rgb(245, 158, 11),
            Color.rgb(236, 72, 153),
            Color.rgb(168, 85, 247)
        )

        val items = chart.items.take(7)
        if (items.isNotEmpty()) {
            val plotL = 110f
            val plotR = w - 48f
            val plotT = 118f
            val plotB = h - 78f
            val plotW = plotR - plotL
            val plotH = plotB - plotT
            val maxV = (items.maxOfOrNull { it.value } ?: 1f).coerceAtLeast(1f) * 1.16f

            if (chart.chartType == ChartKind.DONUT) {
                val cx = w * 0.30f
                val cy = plotT + plotH * 0.50f
                val rad = min(w * 0.19f, plotH * 0.40f)
                val oval = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
                val total = items.sumOf { max(0.0, it.value.toDouble()) }.toFloat().coerceAtLeast(0.001f)
                var start = -90f
                val arcP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = rad * 0.42f
                }
                items.forEachIndexed { idx, d ->
                    val sweep = (max(0f, d.value) / total) * 360f
                    arcP.color = palette[idx % palette.size]
                    canvas.drawArc(oval, start, max(2f, sweep - 2f), false, arcP)
                    start += sweep
                }
                var ly = plotT + 44f
                val lp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = textPri; textSize = 24f }
                items.forEachIndexed { idx, d ->
                    canvas.drawCircle(w * 0.56f, ly - 8f, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette[idx % palette.size] })
                    val pct = (max(0f, d.value) / total) * 100f
                    canvas.drawText("${d.label}  ·  ${d.value} (${String.format(Locale.US, "%.0f%%", pct)})", w * 0.56f + 24f, ly, lp)
                    ly += 56f
                }
            } else {
                val gridP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = borderCol
                    strokeWidth = 1.6f
                    style = Paint.Style.STROKE
                    pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
                }
                val axisP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = textSec
                    textSize = 20f
                    textAlign = Paint.Align.RIGHT
                }
                for (g in 0..3) {
                    val ratio = g / 3f
                    val gy = plotB - ratio * plotH
                    canvas.drawLine(plotL, gy, plotR, gy, gridP)
                    canvas.drawText(String.format(Locale.US, "%.0f", maxV * ratio), plotL - 14f, gy + 7f, axisP)
                }

                val slotW = plotW / items.size
                val lblP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = textSec; textSize = 22f; textAlign = Paint.Align.CENTER
                }
                val valP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = textPri; textSize = 22f; textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                }

                if (chart.chartType == ChartKind.LINE) {
                    val linePath = Path()
                    val pts = items.mapIndexed { idx, d ->
                        val px = plotL + slotW * (idx + 0.5f)
                        val py = plotB - (max(0f, d.value) / maxV) * plotH
                        px to py
                    }
                    pts.forEachIndexed { idx, (px, py) ->
                        if (idx == 0) linePath.moveTo(px, py) else linePath.lineTo(px, py)
                    }
                    canvas.drawPath(linePath, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = palette[0]; strokeWidth = 6f; style = Paint.Style.STROKE
                    })
                    pts.forEachIndexed { idx, (px, py) ->
                        canvas.drawCircle(px, py, 9f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette[0] })
                        canvas.drawText(items[idx].value.toString(), px, py - 16f, valP)
                        canvas.drawText(items[idx].label.take(8), px, plotB + 38f, lblP)
                    }
                } else {
                    val barW = min(84f, slotW * 0.52f)
                    items.forEachIndexed { idx, d ->
                        val cx = plotL + slotW * (idx + 0.5f)
                        val bh = (max(0f, d.value) / maxV) * plotH
                        val top = plotB - bh
                        canvas.drawRoundRect(
                            RectF(cx - barW / 2f, top, cx + barW / 2f, plotB),
                            12f, 12f,
                            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette[idx % palette.size] }
                        )
                        val vStr = if (d.value % 1f == 0f) d.value.toInt().toString() else d.value.toString()
                        canvas.drawText(vStr, cx, top - 12f, valP)
                        canvas.drawText(d.label.take(8), cx, plotB + 38f, lblP)
                    }
                }
            }
        }

        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bmp.recycle()
        baos.toByteArray()
    }.getOrNull()

    private fun resolveAndReadImagePng(rawPath: String, baseDir: File?): ByteArray? = runCatching {
        val clean = rawPath.removePrefix("file://").trim()
        val candidates = listOfNotNull(
            File(clean),
            baseDir?.let { File(it, clean) },
            baseDir?.let { File(File(it, "media_out"), File(clean).name) }
        )
        val f = candidates.firstOrNull { it.exists() && it.isFile } ?: return null
        f.readBytes()
    }.getOrNull()

    // =========================================================================================
    // OOXML Shape / Table / Pic / Master / Theme XML Helpers
    // =========================================================================================

    private fun shapeXml(
        id: Int,
        name: String,
        xPt: Float,
        yPt: Float,
        wPt: Float,
        hPt: Float,
        geom: String = "rect",
        fillHex: String? = null,
        strokeHex: String? = null,
        padPt: Float = 6f,
        paragraphs: List<SlideParagraph> = emptyList()
    ): String {
        val fillXml = if (fillHex != null) """<a:solidFill><a:srgbClr val="$fillHex"/></a:solidFill>""" else "<a:noFill/>"
        val lnXml = if (strokeHex != null) {
            """<a:ln w="12700"><a:solidFill><a:srgbClr val="$strokeHex"/></a:solidFill></a:ln>"""
        } else "<a:ln><a:noFill/></a:ln>"

        val padEmu = pt(padPt)
        val parasXml = if (paragraphs.isEmpty()) {
            "<a:p><a:endParaRPr lang=\"zh-CN\"/></a:p>"
        } else {
            paragraphs.joinToString("") { p ->
                val spcAft = (p.spaceAfterPt * 100).toInt()
                val runsXml = p.runs.joinToString("") { r ->
                    val sz = (r.fontSizePt * 100).toInt()
                    val bAttr = if (r.bold) """ b="1"""" else ""
                    val fontFace = if (r.mono) "Consolas" else "Microsoft YaHei"
                    """<a:r>
                        <a:rPr lang="zh-CN" sz="$sz"$bAttr dirty="0">
                          <a:solidFill><a:srgbClr val="${r.colorHex}"/></a:solidFill>
                          <a:latin typeface="$fontFace"/>
                          <a:ea typeface="Microsoft YaHei"/>
                        </a:rPr>
                        <a:t>${escapeXml(r.text)}</a:t>
                      </a:r>"""
                }
                """<a:p>
                    <a:pPr algn="${p.align}"><a:spcAft><a:spcPts val="$spcAft"/></a:spcAft></a:pPr>
                    $runsXml
                  </a:p>"""
            }
        }

        return """
        <p:sp>
          <p:nvSpPr>
            <p:cNvPr id="$id" name="${escapeXml(name)}"/>
            <p:cNvSpPr/>
            <p:nvPr/>
          </p:nvSpPr>
          <p:spPr>
            <a:xfrm>
              <a:off x="${pt(xPt)}" y="${pt(yPt)}"/>
              <a:ext cx="${pt(wPt)}" cy="${pt(hPt)}"/>
            </a:xfrm>
            <a:prstGeom prst="$geom"><a:avLst/></a:prstGeom>
            $fillXml
            $lnXml
          </p:spPr>
          <p:txBody>
            <a:bodyPr wrap="square" lIns="$padEmu" tIns="$padEmu" rIns="$padEmu" bIns="$padEmu"/>
            <a:lstStyle/>
            $parasXml
          </p:txBody>
        </p:sp>
        """.trimIndent()
    }

    private fun picXml(id: Int, name: String, rId: String, xPt: Float, yPt: Float, wPt: Float, hPt: Float): String = """
        <p:pic>
          <p:nvPicPr>
            <p:cNvPr id="$id" name="${escapeXml(name)}"/>
            <p:cNvPicPr><a:picLocks noChangeAspect="1"/></p:cNvPicPr>
            <p:nvPr/>
          </p:nvPicPr>
          <p:blipFill>
            <a:blip r:embed="$rId"/>
            <a:stretch><a:fillRect/></a:stretch>
          </p:blipFill>
          <p:spPr>
            <a:xfrm>
              <a:off x="${pt(xPt)}" y="${pt(yPt)}"/>
              <a:ext cx="${pt(wPt)}" cy="${pt(hPt)}"/>
            </a:xfrm>
            <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
          </p:spPr>
        </p:pic>
    """.trimIndent()

    private fun tableXml(
        id: Int,
        xPt: Float,
        yPt: Float,
        wPt: Float,
        hPt: Float,
        headers: List<String>,
        rows: List<List<String>>,
        theme: PptxThemePreset
    ): String {
        val colCount = max(1, headers.size)
        val colWEmu = pt(wPt / colCount)
        val totalRows = rows.size + 1
        val rowHEmu = pt((hPt / max(1, totalRows)).coerceIn(30f, 52f))
        val gridCols = (0 until colCount).joinToString("") { """<a:gridCol w="$colWEmu"/>""" }

        fun rowCellsXml(cells: List<String>, isHeader: Boolean, rowIdx: Int): String {
            val fill = when {
                isHeader -> theme.tableHeaderHex
                rowIdx % 2 == 1 -> theme.cardAltHex
                else -> theme.cardHex
            }
            val txtCol = if (isHeader) "FFFFFF" else theme.textPrimaryHex
            val bAttr = if (isHeader) """ b="1"""" else ""
            return (0 until colCount).joinToString("") { cIdx ->
                val raw = RichDocumentAst.stripInlineMarkup(cells.getOrElse(cIdx) { "" })
                """<a:tc>
                    <a:txBody>
                      <a:bodyPr lIns="${pt(8f)}" rIns="${pt(8f)}" tIns="${pt(5f)}" bIns="${pt(5f)}"/>
                      <a:lstStyle/>
                      <a:p>
                        <a:r>
                          <a:rPr lang="zh-CN" sz="1200"$bAttr><a:solidFill><a:srgbClr val="$txtCol"/></a:solidFill></a:rPr>
                          <a:t>${escapeXml(raw)}</a:t>
                        </a:r>
                      </a:p>
                    </a:txBody>
                    <a:tcPr marL="${pt(8f)}" marR="${pt(8f)}">
                      <a:solidFill><a:srgbClr val="$fill"/></a:solidFill>
                    </a:tcPr>
                  </a:tc>"""
            }
        }

        val trs = buildString {
            append("""<a:tr h="$rowHEmu">${rowCellsXml(headers, true, 0)}</a:tr>""")
            rows.forEachIndexed { rIdx, r ->
                append("""<a:tr h="$rowHEmu">${rowCellsXml(r, false, rIdx)}</a:tr>""")
            }
        }

        return """
        <p:graphicFrame>
          <p:nvGraphicFramePr>
            <p:cNvPr id="$id" name="DataTable$id"/>
            <p:cNvGraphicFramePr><a:graphicFrameLocks noGrp="1"/></p:cNvGraphicFramePr>
            <p:nvPr/>
          </p:nvGraphicFramePr>
          <p:xfrm>
            <a:off x="${pt(xPt)}" y="${pt(yPt)}"/>
            <a:ext cx="${pt(wPt)}" cy="${pt(hPt)}"/>
          </p:xfrm>
          <a:graphic>
            <a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table">
              <a:tbl>
                <a:tblPr firstRow="1" bandRow="1"/>
                <a:tblGrid>$gridCols</a:tblGrid>
                $trs
              </a:tbl>
            </a:graphicData>
          </a:graphic>
        </p:graphicFrame>
        """.trimIndent()
    }

    private fun buildNotesSlideXml(notes: String, slideNum: Int): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <p:notes xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                 xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
          <p:cSld>
            <p:spTree>
              <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
              <p:grpSpPr/>
              <p:sp>
                <p:nvSpPr>
                  <p:cNvPr id="2" name="NotesBox$slideNum"/>
                  <p:cNvSpPr/>
                  <p:nvPr><p:ph type="body" idx="1"/></p:nvPr>
                </p:nvSpPr>
                <p:spPr/>
                <p:txBody>
                  <a:bodyPr/>
                  <a:lstStyle/>
                  <a:p><a:r><a:rPr lang="zh-CN" sz="1200"/><a:t>${escapeXml(notes)}</a:t></a:r></a:p>
                </p:txBody>
              </p:sp>
            </p:spTree>
          </p:cSld>
        </p:notes>
    """.trimIndent()

    private fun buildSlideMasterXml(theme: PptxThemePreset): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                     xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                     xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
          <p:cSld>
            <p:bg><p:bgPr><a:solidFill><a:srgbClr val="${theme.bgHex}"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>
            <p:spTree>
              <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
              <p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
            </p:spTree>
          </p:cSld>
          <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
          <p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rIdLayout1"/></p:sldLayoutIdLst>
        </p:sldMaster>
    """.trimIndent()

    private fun buildSlideLayoutXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                     xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                     xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank" preserve="1">
          <p:cSld name="Blank">
            <p:spTree>
              <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
              <p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
            </p:spTree>
          </p:cSld>
          <p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>
        </p:sldLayout>
    """.trimIndent()

    private fun buildThemeXml(theme: PptxThemePreset): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="PocketForgeTheme">
          <a:themeElements>
            <a:clrScheme name="PocketForge">
              <a:dk1><a:srgbClr val="${theme.textPrimaryHex}"/></a:dk1>
              <a:lt1><a:srgbClr val="${theme.bgHex}"/></a:lt1>
              <a:dk2><a:srgbClr val="${theme.textSecondaryHex}"/></a:dk2>
              <a:lt2><a:srgbClr val="${theme.cardHex}"/></a:lt2>
              <a:accent1><a:srgbClr val="${theme.accentHex}"/></a:accent1>
              <a:accent2><a:srgbClr val="${theme.secondaryHex}"/></a:accent2>
              <a:accent3><a:srgbClr val="38BDF8"/></a:accent3>
              <a:accent4><a:srgbClr val="F59E0B"/></a:accent4>
              <a:accent5><a:srgbClr val="EC4899"/></a:accent5>
              <a:accent6><a:srgbClr val="8B5CF6"/></a:accent6>
              <a:hlink><a:srgbClr val="38BDF8"/></a:hlink>
              <a:folHlink><a:srgbClr val="8B5CF6"/></a:folHlink>
            </a:clrScheme>
            <a:fontScheme name="PocketForgeFonts">
              <a:majorFont><a:latin typeface="Microsoft YaHei"/><a:ea typeface="Microsoft YaHei"/><a:cs typeface="Microsoft YaHei"/></a:majorFont>
              <a:minorFont><a:latin typeface="Microsoft YaHei"/><a:ea typeface="Microsoft YaHei"/><a:cs typeface="Microsoft YaHei"/></a:minorFont>
            </a:fontScheme>
            <a:fmtScheme name="PocketForgeFmt">
              <a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst>
              <a:lnStyleLst><a:ln w="12700"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="12700"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="12700"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst>
              <a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>
              <a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst>
            </a:fmtScheme>
          </a:themeElements>
        </a:theme>
    """.trimIndent()

    // =========================================================================================
    // Parsing & Utility Helpers
    // =========================================================================================

    private fun splitIntoSlideChunks(md: String): List<String> {
        if (md.isBlank()) return emptyList()
        val byHr = md.split(Regex("""(?m)^\s*---\s*$""")).map { it.trim() }.filter { it.isNotBlank() }
        if (byHr.size >= 2) return byHr

        // Fallback: split at top-level `# ` headings (outside code fences)
        val chunks = mutableListOf<StringBuilder>()
        var inFence = false
        for (ln in md.lines()) {
            val t = ln.trim()
            if (t.startsWith("```")) inFence = !inFence
            if (!inFence && t.startsWith("# ") && chunks.isNotEmpty()) {
                chunks += StringBuilder()
            }
            if (chunks.isEmpty()) chunks += StringBuilder()
            chunks.last().appendLine(ln)
        }
        return chunks.map { it.toString().trim() }.filter { it.isNotBlank() }
    }

    private fun extractFlatBulletPoints(blocks: List<DocBlock>): List<String> {
        val out = mutableListOf<String>()
        for (b in blocks) {
            when (b) {
                is DocBlock.BulletList -> b.items.forEach { out += RichDocumentAst.stripInlineMarkup(it.text) }
                is DocBlock.Paragraph -> b.text.lines()
                    .map { RichDocumentAst.stripInlineMarkup(it).trim() }
                    .filter { it.isNotBlank() }
                    .forEach { out += it }
                else -> {}
            }
        }
        return out
    }

    private fun extractTwoColumnIfPresent(
        blocks: List<DocBlock>
    ): Pair<Pair<String, List<String>>, Pair<String, List<String>>>? {
        val sections = mutableListOf<Pair<String, MutableList<String>>>()
        for (b in blocks) {
            when (b) {
                is DocBlock.Heading -> sections += (RichDocumentAst.stripInlineMarkup(b.text) to mutableListOf())
                is DocBlock.BulletList -> if (sections.isNotEmpty()) {
                    b.items.forEach { sections.last().second += RichDocumentAst.stripInlineMarkup(it.text) }
                }
                is DocBlock.Paragraph -> if (sections.isNotEmpty()) {
                    sections.last().second += RichDocumentAst.stripInlineMarkup(b.text)
                }
                is DocBlock.Callout, is DocBlock.Divider -> {}
                else -> return null
            }
        }
        return if (sections.size == 2 && sections[0].second.isNotEmpty() && sections[1].second.isNotEmpty()) {
            (sections[0].first to sections[0].second) to (sections[1].first to sections[1].second)
        } else null
    }

    private fun parseRelationshipMap(xmlBytes: ByteArray): Map<String, String> = runCatching {
        val map = mutableMapOf<String, String>()
        val factory = XmlPullParserFactory.newInstance()
        val p = factory.newPullParser()
        p.setInput(xmlBytes.inputStream(), "UTF-8")
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && p.name.endsWith("Relationship")) {
                val id = p.getAttributeValue(null, "Id")
                val target = p.getAttributeValue(null, "Target")
                if (id != null && target != null) map[id] = target
            }
            ev = p.next()
        }
        map
    }.getOrDefault(emptyMap())

    private fun extractPlainNotes(xmlBytes: ByteArray): String = runCatching {
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
        val p = factory.newPullParser()
        p.setInput(xmlBytes.inputStream(), "UTF-8")
        val sb = StringBuilder()
        var inT = false
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> if (p.name == "t") inT = true
                XmlPullParser.TEXT -> if (inT) sb.append(p.text)
                XmlPullParser.END_TAG -> {
                    if (p.name == "t") inT = false
                    if (p.name == "p") sb.append('\n')
                }
            }
            ev = p.next()
        }
        sb.toString().trim()
    }.getOrDefault("")

    private fun parseHexSafe(hex: String?): Int? {
        if (hex.isNullOrBlank()) return null
        val clean = hex.trim().removePrefix("#")
        if (clean.length != 6) return null
        return runCatching { Color.parseColor("#$clean") }.getOrNull()
    }

    private fun putZipUtf8(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
