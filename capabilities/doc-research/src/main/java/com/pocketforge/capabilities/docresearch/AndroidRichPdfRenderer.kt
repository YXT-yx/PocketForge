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
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Commercial A4 Vector PDF Typesetting Engine (Android Native Canvas + StaticLayout).
 *
 * Features:
 * - Two-pass Measure/Paginate -> Vector Draw architecture for exact `Page X / N` running footers
 *   and orphan-heading prevention.
 * - Executive Cover Header Banner with accent rule, subtitle & date metadata.
 * - True CJK + Latin rich inline spans (`**bold**`, `*italic*`, `` `code` ``, `[link](url)`).
 * - Bordered GFM Data Tables with deep slate headers, zebra striping, multi-line cells, and
 *   automatic header repetition across page breaks.
 * - Native Vector Charts (`BAR`, `LINE`, `DONUT`) and Executive KPI Metric Cards.
 * - Semantic Callout Alerts (`NOTE`, `TIP`, `IMPORTANT`, `WARNING`, `CAUTION`, `QUOTE`).
 * - Shaded Monospace Code Blocks with language header & line numbers.
 * - Embedded Proportional Images (`![caption](path)`) with rounded framing & captions.
 */
object AndroidRichPdfRenderer {

    private const val PAGE_W = 595f
    private const val PAGE_H = 842f
    private const val MARGIN_X = 44f
    private const val TOP_Y_FIRST = 42f
    private const val TOP_Y_NEXT = 54f
    private const val BOTTOM_LIMIT = PAGE_H - 54f
    private const val CONTENT_W = PAGE_W - MARGIN_X * 2 // 507f

    // Palette (Crisp Print & Screen Editorial Theme)
    private val ColBrand = Color.rgb(79, 70, 229)       // #4F46E5 Indigo
    private val ColBrandSoft = Color.rgb(238, 242, 255) // #EEF2FF
    private val ColInk = Color.rgb(15, 23, 42)          // #0F172A Slate 900
    private val ColInkSub = Color.rgb(51, 65, 85)       // #334155 Slate 700
    private val ColMuted = Color.rgb(100, 116, 139)     // #64748B Slate 500
    private val ColBorder = Color.rgb(203, 213, 225)    // #CBD5E1 Slate 300
    private val ColSurface = Color.rgb(248, 250, 252)   // #F8FAFC Slate 50
    private val ColCodeBg = Color.rgb(241, 245, 249)    // #F1F5F9 Slate 100
    private val ColTableHead = Color.rgb(30, 41, 59)    // #1E293B Slate 800

    private val ChartPalette = intArrayOf(
        Color.rgb(79, 70, 229),   // Indigo
        Color.rgb(14, 165, 233),  // Sky
        Color.rgb(16, 185, 129),  // Emerald
        Color.rgb(245, 158, 11),  // Amber
        Color.rgb(236, 72, 153),  // Pink
        Color.rgb(139, 92, 246)   // Violet
    )

    private fun interface PageDrawOp {
        fun draw(canvas: Canvas)
    }

    fun render(
        outputFile: File,
        title: String,
        subtitle: String,
        blocks: List<DocBlock>,
        baseDir: File?
    ): Boolean {
        val pages = mutableListOf<MutableList<PageDrawOp>>()
        var currentOps = mutableListOf<PageDrawOp>()
        pages += currentOps
        var cursorY = TOP_Y_FIRST

        fun newPage() {
            currentOps = mutableListOf()
            pages += currentOps
            cursorY = TOP_Y_NEXT
        }

        fun ensureSpace(needed: Float) {
            if (cursorY + needed > BOTTOM_LIMIT && currentOps.isNotEmpty()) {
                newPage()
            }
        }

        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date())

        // --- 1. Executive Cover Banner on Page 1 ---
        val titlePaint = newTextPaint(20f, ColInk, bold = true)
        val titleLayout = buildStaticLayout(title, titlePaint, (CONTENT_W - 16f).toInt())
        val subPaint = newTextPaint(10.5f, ColMuted, bold = false)
        val effectiveSub = subtitle.ifBlank { "PocketForge 智能体结构化正式报告 · 生成时间 $dateStr" }
        val subLayout = buildStaticLayout(effectiveSub, subPaint, (CONTENT_W - 16f).toInt())
        val bannerHeight = 20f + titleLayout.height + 6f + subLayout.height + 16f
        val bannerStartY = cursorY

        currentOps += PageDrawOp { canvas ->
            val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColBrand }
            // Top accent bar
            canvas.drawRoundRect(
                RectF(MARGIN_X, bannerStartY, MARGIN_X + 48f, bannerStartY + 4f),
                2f, 2f, accentPaint
            )
            val badgePaint = newTextPaint(8.5f, ColBrand, bold = true)
            canvas.drawText("POCKETFORGE DOCUMENT STUDIO", MARGIN_X + 56f, bannerStartY + 4.5f, badgePaint)

            canvas.save()
            canvas.translate(MARGIN_X, bannerStartY + 14f)
            titleLayout.draw(canvas)
            canvas.translate(0f, titleLayout.height + 6f)
            subLayout.draw(canvas)
            canvas.restore()

            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ColBorder
                strokeWidth = 0.8f
            }
            val dividerY = bannerStartY + bannerHeight - 4f
            canvas.drawLine(MARGIN_X, dividerY, MARGIN_X + CONTENT_W, dividerY, linePaint)
        }
        cursorY += bannerHeight + 10f

        // --- 2. Measure & Paginate Rich AST Blocks ---
        val bodyPaint = newTextPaint(10.5f, ColInkSub, bold = false)

        for (idx in blocks.indices) {
            when (val block = blocks[idx]) {
                is DocBlock.Heading -> {
                    val textSize = when (block.level) {
                        1 -> 15f
                        2 -> 12.8f
                        else -> 11.4f
                    }
                    val hPaint = newTextPaint(textSize, ColInk, bold = true)
                    val indent = if (block.level == 1) 10f else 0f
                    val layout = buildRichLayout(block.text, hPaint, (CONTENT_W - indent).toInt())
                    val topGap = if (block.level == 1) 14f else 10f
                    val bottomGap = if (block.level == 1) 10f else 6f
                    val totalH = topGap + layout.height + bottomGap
                    // Orphan protection: reserve extra 42pt so heading isn't stranded at bottom
                    ensureSpace(totalH + 42f)

                    val drawY = cursorY + topGap
                    val level = block.level
                    currentOps += PageDrawOp { canvas ->
                        if (level == 1) {
                            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColBrand }
                            canvas.drawRoundRect(
                                RectF(MARGIN_X, drawY + 2f, MARGIN_X + 3.5f, drawY + layout.height - 2f),
                                2f, 2f, barPaint
                            )
                            val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = Color.rgb(226, 232, 240)
                                strokeWidth = 0.7f
                            }
                            canvas.drawLine(
                                MARGIN_X,
                                drawY + layout.height + 4f,
                                MARGIN_X + CONTENT_W,
                                drawY + layout.height + 4f,
                                rulePaint
                            )
                        }
                        canvas.save()
                        canvas.translate(MARGIN_X + indent, drawY)
                        layout.draw(canvas)
                        canvas.restore()
                    }
                    cursorY += totalH
                }

                is DocBlock.Paragraph -> {
                    val layout = buildRichLayout(block.text, bodyPaint, CONTENT_W.toInt(), lineMult = 1.32f)
                    val totalH = layout.height + 9f
                    ensureSpace(min(totalH, 120f))
                    val drawY = cursorY
                    currentOps += PageDrawOp { canvas ->
                        canvas.save()
                        canvas.translate(MARGIN_X, drawY)
                        layout.draw(canvas)
                        canvas.restore()
                    }
                    cursorY += totalH
                }

                is DocBlock.Divider -> {
                    ensureSpace(16f)
                    val lineY = cursorY + 8f
                    currentOps += PageDrawOp { canvas ->
                        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = ColBorder
                            strokeWidth = 0.75f
                        }
                        canvas.drawLine(MARGIN_X, lineY, MARGIN_X + CONTENT_W, lineY, p)
                    }
                    cursorY += 16f
                }

                is DocBlock.Callout -> {
                    val (bgCol, accentCol) = calloutColors(block.kind)
                    val padX = 12f
                    val padY = 9f
                    val innerW = (CONTENT_W - padX * 2 - 4f).toInt()
                    val headLayout = if (block.title.isNotBlank()) {
                        buildStaticLayout(block.title, newTextPaint(10f, accentCol, bold = true), innerW)
                    } else null
                    val contentLayout = buildRichLayout(block.body, newTextPaint(10f, ColInkSub), innerW, lineMult = 1.28f)
                    val boxH = padY * 2 + (headLayout?.let { it.height + 4f } ?: 0f) + contentLayout.height
                    ensureSpace(boxH + 10f)
                    val boxTop = cursorY
                    currentOps += PageDrawOp { canvas ->
                        val rect = RectF(MARGIN_X, boxTop, MARGIN_X + CONTENT_W, boxTop + boxH)
                        val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgCol }
                        canvas.drawRoundRect(rect, 6f, 6f, fillP)
                        val stripeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentCol }
                        canvas.drawRoundRect(
                            RectF(MARGIN_X, boxTop, MARGIN_X + 4f, boxTop + boxH),
                            3f, 3f, stripeP
                        )
                        var innerY = boxTop + padY
                        if (headLayout != null) {
                            canvas.save()
                            canvas.translate(MARGIN_X + 4f + padX, innerY)
                            headLayout.draw(canvas)
                            canvas.restore()
                            innerY += headLayout.height + 4f
                        }
                        canvas.save()
                        canvas.translate(MARGIN_X + 4f + padX, innerY)
                        contentLayout.draw(canvas)
                        canvas.restore()
                    }
                    cursorY += boxH + 10f
                }

                is DocBlock.BulletList -> {
                    val indent = 18f
                    val itemW = (CONTENT_W - indent).toInt()
                    for (item in block.items) {
                        val itemLayout = buildRichLayout(item.text, bodyPaint, itemW, lineMult = 1.28f)
                        val rowH = itemLayout.height + 5f
                        ensureSpace(rowH)
                        val rowY = cursorY
                        currentOps += PageDrawOp { canvas ->
                            val markerPaint = newTextPaint(10f, ColBrand, bold = true)
                            when (item.checked) {
                                true -> {
                                    val boxRect = RectF(MARGIN_X + 2f, rowY + 3f, MARGIN_X + 11f, rowY + 12f)
                                    val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColBrand }
                                    canvas.drawRoundRect(boxRect, 2f, 2f, bp)
                                    val cp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                        color = Color.WHITE
                                        strokeWidth = 1.4f
                                        style = Paint.Style.STROKE
                                    }
                                    canvas.drawLine(boxRect.left + 2f, boxRect.centerY(), boxRect.centerX() - 0.5f, boxRect.bottom - 2f, cp)
                                    canvas.drawLine(boxRect.centerX() - 0.5f, boxRect.bottom - 2f, boxRect.right - 1.8f, boxRect.top + 2.2f, cp)
                                }
                                false -> {
                                    val boxRect = RectF(MARGIN_X + 2f, rowY + 3f, MARGIN_X + 11f, rowY + 12f)
                                    val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                        color = ColMuted
                                        strokeWidth = 1.1f
                                        style = Paint.Style.STROKE
                                    }
                                    canvas.drawRoundRect(boxRect, 2f, 2f, bp)
                                }
                                null -> {
                                    if (block.ordered) {
                                        canvas.drawText(item.indexLabel, MARGIN_X, rowY + 10.5f, markerPaint)
                                    } else {
                                        val dotP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColBrand }
                                        canvas.drawCircle(MARGIN_X + 5f, rowY + 7.5f, 2.5f, dotP)
                                    }
                                }
                            }
                            canvas.save()
                            canvas.translate(MARGIN_X + indent, rowY)
                            itemLayout.draw(canvas)
                            canvas.restore()
                        }
                        cursorY += rowH
                    }
                    cursorY += 5f
                }

                is DocBlock.KpiRow -> {
                    val cards = block.metrics.take(4)
                    if (cards.isNotEmpty()) {
                        val gap = 8f
                        val cardW = (CONTENT_W - gap * (cards.size - 1)) / cards.size
                        val cardH = 58f
                        ensureSpace(cardH + 12f)
                        val rowTop = cursorY
                        currentOps += PageDrawOp { canvas ->
                            cards.forEachIndexed { cIdx, m ->
                                val left = MARGIN_X + cIdx * (cardW + gap)
                                val rect = RectF(left, rowTop, left + cardW, rowTop + cardH)
                                val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColSurface }
                                val stP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color = ColBorder
                                    strokeWidth = 0.7f
                                    style = Paint.Style.STROKE
                                }
                                canvas.drawRoundRect(rect, 7f, 7f, bgP)
                                canvas.drawRoundRect(rect, 7f, 7f, stP)
                                val topBar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color = ChartPalette[cIdx % ChartPalette.size]
                                }
                                canvas.drawRoundRect(RectF(left + 10f, rowTop, left + 36f, rowTop + 3f), 1.5f, 1.5f, topBar)

                                val lblP = newTextPaint(8.5f, ColMuted, bold = false)
                                val valP = newTextPaint(15f, ColInk, bold = true)
                                canvas.drawText(ellipsize(m.label, lblP, cardW - 18f), left + 10f, rowTop + 19f, lblP)
                                canvas.drawText(ellipsize(m.value, valP, cardW - 18f), left + 10f, rowTop + 39f, valP)
                                if (m.delta.isNotBlank()) {
                                    val isNeg = m.delta.startsWith("-")
                                    val dCol = if (isNeg) Color.rgb(16, 185, 129) else ColBrand
                                    val dP = newTextPaint(8f, dCol, bold = true)
                                    canvas.drawText(ellipsize(m.delta, dP, cardW - 18f), left + 10f, rowTop + 51f, dP)
                                }
                            }
                        }
                        cursorY += cardH + 12f
                    }
                }

                is DocBlock.Table -> {
                    val colCount = max(1, block.headers.size)
                    val colW = CONTENT_W / colCount
                    val cellPadX = 7f
                    val cellPadY = 6f
                    val innerCellW = max(24, (colW - cellPadX * 2).toInt())

                    val headPaint = newTextPaint(9.5f, Color.WHITE, bold = true)
                    val cellPaint = newTextPaint(9.2f, ColInkSub, bold = false)

                    val headLayouts = block.headers.map { buildRichLayout(it, headPaint, innerCellW, clearColorForDarkBg = true) }
                    val headRowH = (headLayouts.maxOfOrNull { it.height } ?: 14) + cellPadY * 2

                    fun drawHeaderAt(topY: Float): PageDrawOp = PageDrawOp { canvas ->
                        val rect = RectF(MARGIN_X, topY, MARGIN_X + CONTENT_W, topY + headRowH)
                        val hp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColTableHead }
                        canvas.drawRect(rect, hp)
                        headLayouts.forEachIndexed { cIdx, hl ->
                            canvas.save()
                            canvas.translate(MARGIN_X + cIdx * colW + cellPadX, topY + cellPadY)
                            hl.draw(canvas)
                            canvas.restore()
                        }
                    }

                    ensureSpace(headRowH + 28f)
                    currentOps += drawHeaderAt(cursorY)
                    cursorY += headRowH

                    block.rows.forEachIndexed { rIdx, row ->
                        val cellLayouts = List(colCount) { cIdx ->
                            buildRichLayout(row.getOrElse(cIdx) { "" }, cellPaint, innerCellW)
                        }
                        val rowH = (cellLayouts.maxOfOrNull { it.height } ?: 13) + cellPadY * 2
                        if (cursorY + rowH > BOTTOM_LIMIT) {
                            newPage()
                            currentOps += drawHeaderAt(cursorY)
                            cursorY += headRowH
                        }
                        val rowTop = cursorY
                        val zebra = rIdx % 2 == 1
                        currentOps += PageDrawOp { canvas ->
                            val rowRect = RectF(MARGIN_X, rowTop, MARGIN_X + CONTENT_W, rowTop + rowH)
                            val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = if (zebra) ColSurface else Color.WHITE
                            }
                            canvas.drawRect(rowRect, bgP)
                            val borderP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = ColBorder
                                strokeWidth = 0.55f
                                style = Paint.Style.STROKE
                            }
                            canvas.drawRect(rowRect, borderP)
                            for (cIdx in 1 until colCount) {
                                val x = MARGIN_X + cIdx * colW
                                canvas.drawLine(x, rowTop, x, rowTop + rowH, borderP)
                            }
                            cellLayouts.forEachIndexed { cIdx, cl ->
                                canvas.save()
                                canvas.translate(MARGIN_X + cIdx * colW + cellPadX, rowTop + cellPadY)
                                cl.draw(canvas)
                                canvas.restore()
                            }
                        }
                        cursorY += rowH
                    }
                    cursorY += 12f
                }

                is DocBlock.CodeFence -> {
                    val codeLines = block.code.lines().let { if (it.size > 48) it.take(48) + "// ... (已截断)" else it }
                    val monoPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = ColInk
                        textSize = 8.8f
                        typeface = Typeface.MONOSPACE
                    }
                    val codeText = codeLines.mapIndexed { idx, ln ->
                        "${(idx + 1).toString().padStart(2, ' ')}  $ln"
                    }.joinToString("\n")
                    val padX = 10f
                    val headerH = 18f
                    val codeLayout = buildStaticLayout(codeText, monoPaint, (CONTENT_W - padX * 2).toInt(), lineMult = 1.22f)
                    val totalH = headerH + codeLayout.height + 14f
                    ensureSpace(min(totalH, BOTTOM_LIMIT - TOP_Y_NEXT - 10f))
                    val boxTop = cursorY
                    val langLabel = block.language.uppercase()

                    currentOps += PageDrawOp { canvas ->
                        val rect = RectF(MARGIN_X, boxTop, MARGIN_X + CONTENT_W, boxTop + totalH)
                        val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColCodeBg }
                        val bdP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = ColBorder
                            strokeWidth = 0.65f
                            style = Paint.Style.STROKE
                        }
                        canvas.drawRoundRect(rect, 6f, 6f, bgP)
                        canvas.drawRoundRect(rect, 6f, 6f, bdP)
                        canvas.drawLine(MARGIN_X, boxTop + headerH, MARGIN_X + CONTENT_W, boxTop + headerH, bdP)
                        val tagP = newTextPaint(8f, ColMuted, bold = true)
                        canvas.drawText("CODE · $langLabel", MARGIN_X + padX, boxTop + 12.5f, tagP)

                        canvas.save()
                        canvas.translate(MARGIN_X + padX, boxTop + headerH + 6f)
                        codeLayout.draw(canvas)
                        canvas.restore()
                    }
                    cursorY += totalH + 10f
                }

                is DocBlock.Chart -> {
                    val chartH = 176f
                    ensureSpace(chartH + 12f)
                    val topY = cursorY
                    currentOps += PageDrawOp { canvas ->
                        drawVectorChart(canvas, block, MARGIN_X, topY, CONTENT_W, chartH)
                    }
                    cursorY += chartH + 12f
                }

                is DocBlock.ImageEmbed -> {
                    val resolved = resolveImageFile(block.path, baseDir)
                    val bmp = resolved?.let { decodeSafeBitmap(it, 1200) }
                    if (bmp != null) {
                        val maxImgW = CONTENT_W - 24f
                        val maxImgH = 220f
                        val scale = min(maxImgW / bmp.width.toFloat(), maxImgH / bmp.height.toFloat()).coerceAtMost(1.5f)
                        val drawW = bmp.width * scale
                        val drawH = bmp.height * scale
                        val capH = if (block.caption.isNotBlank()) 18f else 4f
                        val totalH = drawH + capH + 12f
                        ensureSpace(totalH)
                        val imgTop = cursorY
                        currentOps += PageDrawOp { canvas ->
                            val left = MARGIN_X + (CONTENT_W - drawW) / 2f
                            val dst = RectF(left, imgTop, left + drawW, imgTop + drawH)
                            val frameRect = RectF(dst.left - 3f, dst.top - 3f, dst.right + 3f, dst.bottom + 3f)
                            val bdP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = ColBorder
                                strokeWidth = 0.7f
                                style = Paint.Style.STROKE
                            }
                            canvas.drawRoundRect(frameRect, 6f, 6f, bdP)
                            canvas.save()
                            val clipPath = Path().apply { addRoundRect(dst, 4f, 4f, Path.Direction.CW) }
                            canvas.clipPath(clipPath)
                            canvas.drawBitmap(bmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
                            canvas.restore()

                            if (block.caption.isNotBlank()) {
                                val capP = newTextPaint(8.8f, ColMuted, bold = false).apply { textAlign = Paint.Align.CENTER }
                                canvas.drawText(
                                    ellipsize("图：${block.caption}", capP, CONTENT_W - 20f),
                                    MARGIN_X + CONTENT_W / 2f,
                                    imgTop + drawH + 15f,
                                    capP
                                )
                            }
                        }
                        cursorY += totalH
                    }
                }
            }
        }

        // --- 3. Write Vector Pages with Running Headers & Page X / N Footers ---
        val pdfDoc = PdfDocument()
        val totalPages = pages.size
        try {
            pages.forEachIndexed { pageIdx, ops ->
                val pageInfo = PdfDocument.PageInfo.Builder(PAGE_W.toInt(), PAGE_H.toInt(), pageIdx + 1).create()
                val page = pdfDoc.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                // Running header on Page 2+
                if (pageIdx > 0) {
                    val runPaint = newTextPaint(8.2f, ColMuted, bold = false)
                    canvas.drawText(ellipsize(title, runPaint, CONTENT_W * 0.75f), MARGIN_X, 32f, runPaint)
                    val ruleP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = ColBorder
                        strokeWidth = 0.5f
                    }
                    canvas.drawLine(MARGIN_X, 38f, MARGIN_X + CONTENT_W, 38f, ruleP)
                }

                // Page content operations
                ops.forEach { it.draw(canvas) }

                // Running footer on all pages
                val footerRuleY = PAGE_H - 36f
                val ruleP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ColBorder
                    strokeWidth = 0.55f
                }
                canvas.drawLine(MARGIN_X, footerRuleY, MARGIN_X + CONTENT_W, footerRuleY, ruleP)
                val footLeft = newTextPaint(8f, ColMuted, bold = false)
                canvas.drawText("掌上智造 PocketForge · 端侧富排版文档引擎", MARGIN_X, PAGE_H - 22f, footLeft)
                val footRight = newTextPaint(8f, ColMuted, bold = true).apply { textAlign = Paint.Align.RIGHT }
                canvas.drawText("第 ${pageIdx + 1} / $totalPages 页", MARGIN_X + CONTENT_W, PAGE_H - 22f, footRight)

                pdfDoc.finishPage(page)
            }

            FileOutputStream(outputFile).use { pdfDoc.writeTo(it) }
        } finally {
            pdfDoc.close()
        }

        return outputFile.exists() && outputFile.length() > 0L
    }

    private fun drawVectorChart(
        canvas: Canvas,
        chart: DocBlock.Chart,
        x: Float,
        y: Float,
        w: Float,
        h: Float
    ) {
        val card = RectF(x, y, x + w, y + h)
        val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColSurface }
        val bdP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColBorder
            strokeWidth = 0.7f
            style = Paint.Style.STROKE
        }
        canvas.drawRoundRect(card, 8f, 8f, bgP)
        canvas.drawRoundRect(card, 8f, 8f, bdP)

        val titleStr = if (chart.unit.isNotBlank()) "${chart.title} (${chart.unit})" else chart.title
        val titleP = newTextPaint(10.2f, ColInk, bold = true)
        canvas.drawText(ellipsize(titleStr, titleP, w - 28f), x + 14f, y + 20f, titleP)

        val items = chart.items.take(8)
        if (items.isEmpty()) return

        when (chart.chartType) {
            ChartKind.DONUT -> {
                val cx = x + w * 0.28f
                val cy = y + 32f + (h - 42f) / 2f
                val radius = min(w * 0.18f, (h - 54f) / 2f)
                val oval = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
                val total = items.sumOf { max(0.0, it.value.toDouble()) }.toFloat().coerceAtLeast(0.001f)
                var startAngle = -90f
                val arcP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = radius * 0.42f
                }
                items.forEachIndexed { idx, datum ->
                    val sweep = (max(0f, datum.value) / total) * 360f
                    arcP.color = ChartPalette[idx % ChartPalette.size]
                    canvas.drawArc(oval, startAngle, max(1f, sweep - 1.5f), false, arcP)
                    startAngle += sweep
                }
                // Legend on right
                val legX = x + w * 0.52f
                var legY = y + 46f
                val legP = newTextPaint(8.8f, ColInkSub, bold = false)
                val valP = newTextPaint(8.8f, ColInk, bold = true).apply { textAlign = Paint.Align.RIGHT }
                items.take(6).forEachIndexed { idx, datum ->
                    val dotP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ChartPalette[idx % ChartPalette.size] }
                    canvas.drawCircle(legX, legY - 3f, 4f, dotP)
                    val pct = (max(0f, datum.value) / total) * 100f
                    canvas.drawText(ellipsize(datum.label, legP, w * 0.25f), legX + 10f, legY, legP)
                    canvas.drawText(
                        "${formatNum(datum.value)} (${String.format(Locale.US, "%.0f%%", pct)})",
                        x + w - 16f,
                        legY,
                        valP
                    )
                    legY += 20f
                }
            }

            ChartKind.BAR, ChartKind.LINE -> {
                val plotLeft = x + 46f
                val plotRight = x + w - 18f
                val plotTop = y + 36f
                val plotBottom = y + h - 26f
                val plotW = plotRight - plotLeft
                val plotH = plotBottom - plotTop
                val maxVal = (items.maxOfOrNull { it.value } ?: 1f).coerceAtLeast(1f) * 1.15f

                // Gridlines
                val gridP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = ColBorder
                    strokeWidth = 0.5f
                    style = Paint.Style.STROKE
                    pathEffect = DashPathEffect(floatArrayOf(3f, 3f), 0f)
                }
                val axisLblP = newTextPaint(7.5f, ColMuted, bold = false).apply { textAlign = Paint.Align.RIGHT }
                for (step in 0..3) {
                    val ratio = step / 3f
                    val gy = plotBottom - ratio * plotH
                    canvas.drawLine(plotLeft, gy, plotRight, gy, gridP)
                    canvas.drawText(formatNum(maxVal * ratio), plotLeft - 6f, gy + 2.8f, axisLblP)
                }

                val slotW = plotW / items.size
                val lblP = newTextPaint(8f, ColInkSub, bold = false).apply { textAlign = Paint.Align.CENTER }
                val valP = newTextPaint(8f, ColInk, bold = true).apply { textAlign = Paint.Align.CENTER }

                if (chart.chartType == ChartKind.BAR) {
                    val barW = min(32f, slotW * 0.52f)
                    items.forEachIndexed { idx, datum ->
                        val cx = plotLeft + slotW * (idx + 0.5f)
                        val barH = ((datum.value.coerceAtLeast(0f)) / maxVal) * plotH
                        val top = plotBottom - barH
                        val barP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = ChartPalette[idx % ChartPalette.size]
                        }
                        canvas.drawRoundRect(RectF(cx - barW / 2f, top, cx + barW / 2f, plotBottom), 4f, 4f, barP)
                        canvas.drawText(formatNum(datum.value), cx, top - 4f, valP)
                        canvas.drawText(ellipsize(datum.label, lblP, slotW - 4f), cx, plotBottom + 13f, lblP)
                    }
                } else {
                    val path = Path()
                    val areaPath = Path()
                    val pts = items.mapIndexed { idx, datum ->
                        val cx = plotLeft + slotW * (idx + 0.5f)
                        val cy = plotBottom - ((datum.value.coerceAtLeast(0f)) / maxVal) * plotH
                        cx to cy
                    }
                    pts.forEachIndexed { idx, (px, py) ->
                        if (idx == 0) {
                            path.moveTo(px, py)
                            areaPath.moveTo(px, plotBottom)
                            areaPath.lineTo(px, py)
                        } else {
                            path.lineTo(px, py)
                            areaPath.lineTo(px, py)
                        }
                    }
                    areaPath.lineTo(pts.last().first, plotBottom)
                    areaPath.close()

                    val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(32, 79, 70, 229)
                        style = Paint.Style.FILL
                    }
                    val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = ColBrand
                        strokeWidth = 2f
                        style = Paint.Style.STROKE
                    }
                    canvas.drawPath(areaPath, fillP)
                    canvas.drawPath(path, strokeP)

                    pts.forEachIndexed { idx, (px, py) ->
                        val dotOuter = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
                        val dotInner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColBrand }
                        canvas.drawCircle(px, py, 4f, dotOuter)
                        canvas.drawCircle(px, py, 2.6f, dotInner)
                        canvas.drawText(formatNum(items[idx].value), px, py - 6f, valP)
                        canvas.drawText(ellipsize(items[idx].label, lblP, slotW - 4f), px, plotBottom + 13f, lblP)
                    }
                }
            }
        }
    }

    private fun calloutColors(kind: CalloutKind): Pair<Int, Int> = when (kind) {
        CalloutKind.NOTE -> Color.rgb(239, 246, 255) to Color.rgb(37, 99, 235)
        CalloutKind.TIP -> Color.rgb(236, 253, 245) to Color.rgb(5, 150, 105)
        CalloutKind.IMPORTANT -> ColBrandSoft to ColBrand
        CalloutKind.WARNING -> Color.rgb(255, 251, 235) to Color.rgb(217, 119, 6)
        CalloutKind.CAUTION -> Color.rgb(254, 242, 242) to Color.rgb(220, 38, 38)
        CalloutKind.QUOTE -> ColSurface to ColMuted
    }

    private fun newTextPaint(sizePt: Float, colorInt: Int, bold: Boolean = false): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            textSize = sizePt
            typeface = if (bold) Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) else Typeface.SANS_SERIF
        }

    private fun buildRichLayout(
        rawText: String,
        paint: TextPaint,
        widthPx: Int,
        lineMult: Float = 1.24f,
        clearColorForDarkBg: Boolean = false
    ): StaticLayout {
        val runs = RichDocumentAst.parseInlineRuns(rawText)
        val ssb = SpannableStringBuilder()
        for (run in runs) {
            val start = ssb.length
            when (run) {
                is InlineRun.Plain -> ssb.append(run.text)
                is InlineRun.Bold -> {
                    ssb.append(run.text)
                    ssb.setSpan(StyleSpan(Typeface.BOLD), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (!clearColorForDarkBg) {
                        ssb.setSpan(ForegroundColorSpan(ColInk), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                is InlineRun.Italic -> {
                    ssb.append(run.text)
                    ssb.setSpan(StyleSpan(Typeface.ITALIC), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is InlineRun.Code -> {
                    ssb.append(" ${run.text} ")
                    ssb.setSpan(TypefaceSpan("monospace"), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (!clearColorForDarkBg) {
                        ssb.setSpan(BackgroundColorSpan(ColCodeBg), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        ssb.setSpan(ForegroundColorSpan(ColBrand), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                is InlineRun.Link -> {
                    ssb.append(run.label)
                    ssb.setSpan(UnderlineSpan(), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (!clearColorForDarkBg) {
                        ssb.setSpan(ForegroundColorSpan(Color.rgb(37, 99, 235)), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
        }
        return StaticLayout.Builder
            .obtain(ssb, 0, ssb.length, paint, max(32, widthPx))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, lineMult)
            .setIncludePad(false)
            .build()
    }

    private fun buildStaticLayout(
        text: String,
        paint: TextPaint,
        widthPx: Int,
        lineMult: Float = 1.2f
    ): StaticLayout = StaticLayout.Builder
        .obtain(text, 0, text.length, paint, max(32, widthPx))
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(0f, lineMult)
        .setIncludePad(false)
        .build()

    private fun ellipsize(text: String, paint: Paint, maxW: Float): String {
        if (paint.measureText(text) <= maxW) return text
        var end = text.length
        while (end > 1 && paint.measureText(text, 0, end) + 10f > maxW) {
            end--
        }
        return text.substring(0, end) + "…"
    }

    private fun formatNum(v: Float): String =
        if (v % 1f == 0f) v.toInt().toString() else String.format(Locale.US, "%.1f", v)

    private fun resolveImageFile(rawPath: String, baseDir: File?): File? {
        val clean = rawPath.removePrefix("file://").trim()
        val direct = File(clean)
        if (direct.exists() && direct.isFile) return direct
        if (baseDir != null) {
            val rel = File(baseDir, clean)
            if (rel.exists() && rel.isFile) return rel
            val mediaRel = File(File(baseDir, "media_out"), File(clean).name)
            if (mediaRel.exists() && mediaRel.isFile) return mediaRel
        }
        return null
    }

    private fun decodeSafeBitmap(file: File, maxDim: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}
