package com.pocketforge.agent.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.MediaExportShareHelper
import com.pocketforge.agent.ui.PreviewMediaCategory
import com.pocketforge.agent.ui.components.RichMarkdownView
import com.pocketforge.agent.ui.design.V5Button
import com.pocketforge.agent.ui.design.V5IconButton
import com.pocketforge.agent.ui.design.V5Motion
import com.pocketforge.agent.ui.design.V5ShimmerBar
import com.pocketforge.agent.ui.design.V5SurfaceCard
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.agent.ui.design.v5Pressable
import com.pocketforge.capabilities.docresearch.RenderedPptxSlide
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.aspectRatio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * V5 Universal File & Media Viewer Modal
 * - Spring container scale + fade transition (`scaleIn(0.92f)` + `fadeIn()`)
 * - Pure vector icons (zero emojis), Shimmer loading skeletons, and full PDF/Excel/Word/Image/Video rendering
 */
@Composable
fun UniversalFileViewerModal(vm: MainViewModel) {
    val filePath by vm.previewingFilePath.collectAsState()
    val isVisible = !filePath.isNullOrBlank()
    var lastValidPath by remember { mutableStateOf("") }
    if (isVisible) lastValidPath = filePath!!

    AnimatedVisibility(
        visible = isVisible,
        enter = scaleIn(initialScale = 0.92f, animationSpec = V5Motion.standardSpring()) + fadeIn(),
        exit = scaleOut(targetScale = 0.94f, animationSpec = V5Motion.standardSpring()) + fadeOut()
    ) {
        if (lastValidPath.isNotBlank()) {
            ViewerContentBody(vm = vm, rawPath = lastValidPath)
        }
    }
}

@Composable
private fun ViewerContentBody(vm: MainViewModel, rawPath: String) {
    val context = LocalContext.current
    val file = remember(rawPath) { File(rawPath) }
    val category = remember(rawPath) { MediaExportShareHelper.classifyFile(file) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = V5Tokens.Colors.Bg
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Minimal Clean Viewer Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .padding(horizontal = V5Tokens.Space.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                V5IconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    tint = V5Tokens.Colors.TextPrimary,
                    containerColor = V5Tokens.Colors.S1,
                    onClick = { vm.closeFilePreview() }
                )

                Column(
                    modifier = Modifier.weight(1f).padding(horizontal = V5Tokens.Space.md),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        file.name,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = V5Tokens.TypeSize.body,
                        color = V5Tokens.Colors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${category.badge} · ${formatSizeReadable(file.length())}",
                        fontSize = V5Tokens.TypeSize.micro,
                        fontFamily = FontFamily.Monospace,
                        color = V5Tokens.Colors.TextSecondary
                    )
                }

                V5IconButton(
                    icon = Icons.Rounded.OpenInNew,
                    tint = V5Tokens.Colors.TextPrimary,
                    containerColor = V5Tokens.Colors.S1,
                    onClick = {
                        vm.showToastMessage(MediaExportShareHelper.openWithExternalApp(context, file))
                    }
                )
            }

            // Main Viewport
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = V5Tokens.Space.md, vertical = V5Tokens.Space.sm),
                contentAlignment = Alignment.Center
            ) {
                if (!file.exists()) {
                    Text("文件不存在: ${file.name}", color = V5Tokens.Colors.Danger)
                } else {
                    when (category) {
                        PreviewMediaCategory.PDF -> V5PdfViewer(file)
                        PreviewMediaCategory.PPT -> V5PptxSlideViewer(vm, file)
                        PreviewMediaCategory.EXCEL -> V5ExcelViewer(vm, file)
                        PreviewMediaCategory.WORD, PreviewMediaCategory.TEXT_CODE -> V5DocumentViewer(vm, file)
                        PreviewMediaCategory.IMAGE -> V5ImageLightbox(vm, file)
                        PreviewMediaCategory.VIDEO -> V5VideoPlayer(file)
                        PreviewMediaCategory.APK -> V5ApkInspector(vm, file)
                        PreviewMediaCategory.OTHER -> V5DocumentViewer(vm, file)
                    }
                }
            }

            // Floating Bottom Action Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = V5Tokens.Space.lg, vertical = V5Tokens.Space.md),
                horizontalArrangement = Arrangement.spacedBy(V5Tokens.Space.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                V5Button(
                    text = "系统分享",
                    icon = Icons.Rounded.Share,
                    primary = false,
                    onClick = {
                        vm.showToastMessage(MediaExportShareHelper.shareFileViaSystemSheet(context, file))
                    },
                    modifier = Modifier.weight(1f)
                )

                val exportLabel = when (category) {
                    PreviewMediaCategory.IMAGE, PreviewMediaCategory.VIDEO -> "存至系统相册"
                    else -> "存至下载目录"
                }
                V5Button(
                    text = exportLabel,
                    icon = Icons.Rounded.Download,
                    onClick = {
                        vm.showToastMessage(MediaExportShareHelper.exportToPublicGalleryOrDownloads(context, file))
                    },
                    modifier = Modifier.weight(1.2f)
                )
            }
        }
    }
}

@Composable
private fun V5PptxSlideViewer(vm: MainViewModel, file: File) {
    var slides by remember(file.absolutePath) { mutableStateOf<List<RenderedPptxSlide>?>(null) }
    var currentIdx by remember(file.absolutePath) { mutableIntStateOf(0) }
    var scale by remember(currentIdx) { mutableFloatStateOf(1f) }
    var offset by remember(currentIdx) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(file.absolutePath) {
        slides = runCatching { vm.container.docEngine.renderPptxSlides(file, renderWidthPx = 1920) }
            .getOrDefault(emptyList())
    }

    val deck = slides
    if (deck == null) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            V5ShimmerBar(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            V5ShimmerBar(modifier = Modifier.fillMaxWidth(0.6f).height(16.dp))
        }
        return
    }

    if (deck.isEmpty()) {
        V5DocumentViewer(vm, file)
        return
    }

    val safeIdx = currentIdx.coerceIn(0, deck.lastIndex)
    val activeSlide = deck[safeIdx]

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Slide Navigation Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            V5IconButton(
                icon = Icons.Rounded.ChevronLeft,
                containerColor = V5Tokens.Colors.S1,
                onClick = { if (safeIdx > 0) currentIdx = safeIdx - 1 }
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(
                    text = activeSlide.title,
                    fontSize = V5Tokens.TypeSize.caption,
                    fontWeight = FontWeight.SemiBold,
                    color = V5Tokens.Colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${safeIdx + 1} / ${deck.size} 页 · 16:9 宽屏幻灯片",
                    fontFamily = FontFamily.Monospace,
                    fontSize = V5Tokens.TypeSize.micro,
                    color = V5Tokens.Colors.TextSecondary
                )
            }
            V5IconButton(
                icon = Icons.Rounded.ChevronRight,
                containerColor = V5Tokens.Colors.S1,
                onClick = { if (safeIdx < deck.lastIndex) currentIdx = safeIdx + 1 }
            )
        }

        // 2. Main 16:9 Widescreen Slide Stage (Pinch-to-Zoomable)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(V5Tokens.Radius.lg))
                .background(V5Tokens.Colors.S1)
                .pointerInput(safeIdx) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 3.5f)
                        offset = if (scale > 1f) offset + pan else Offset.Zero
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Image(
                bitmap = activeSlide.bitmap.asImageBitmap(),
                contentDescription = activeSlide.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
            )
        }

        // 3. Horizontal Slide Thumbnail Filmstrip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            deck.forEachIndexed { idx, slide ->
                val selected = idx == safeIdx
                Surface(
                    shape = RoundedCornerShape(V5Tokens.Radius.sm),
                    color = V5Tokens.Colors.S1,
                    border = if (selected) BorderStroke(1.5.dp, V5Tokens.Colors.Brand) else null,
                    modifier = Modifier
                        .width(104.dp)
                        .aspectRatio(16f / 9f)
                        .v5Pressable { currentIdx = idx }
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Image(
                            bitmap = slide.bitmap.asImageBitmap(),
                            contentDescription = "Slide ${idx + 1}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(4.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.Black.copy(alpha = 0.65f))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = String.format("%02d", idx + 1),
                                fontSize = V5Tokens.TypeSize.micro,
                                fontFamily = FontFamily.Monospace,
                                color = if (selected) V5Tokens.Colors.Brand else Color.White
                            )
                        }
                    }
                }
            }
        }

        // 4. Speaker Notes Card (if present)
        if (activeSlide.speakerNotes.isNotBlank()) {
            V5SurfaceCard(
                color = V5Tokens.Colors.S1,
                radius = V5Tokens.Radius.md,
                padding = PaddingValues(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "演讲者备注",
                    fontSize = V5Tokens.TypeSize.micro,
                    fontWeight = FontWeight.SemiBold,
                    color = V5Tokens.Colors.Brand
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = activeSlide.speakerNotes,
                    fontSize = V5Tokens.TypeSize.caption,
                    color = V5Tokens.Colors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun V5PdfViewer(file: File) {
    var pageCount by remember(file.absolutePath) { mutableIntStateOf(0) }
    var currentPage by remember(file.absolutePath) { mutableIntStateOf(0) }
    var pageBitmap by remember(file.absolutePath) { mutableStateOf<Bitmap?>(null) }
    var scale by remember(currentPage) { mutableFloatStateOf(1f) }
    var offset by remember(currentPage) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(file.absolutePath, currentPage) {
        withContext(Dispatchers.IO) {
            runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        pageCount = renderer.pageCount
                        val safeIdx = currentPage.coerceIn(0, maxOf(0, renderer.pageCount - 1))
                        if (renderer.pageCount > 0) {
                            renderer.openPage(safeIdx).use { page ->
                                val bmp = Bitmap.createBitmap(
                                    (page.width * 3).coerceAtMost(2400),
                                    (page.height * 3).coerceAtMost(3390),
                                    Bitmap.Config.ARGB_8888
                                )
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                pageBitmap = bmp
                            }
                        }
                    }
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            V5IconButton(
                icon = Icons.Rounded.ChevronLeft,
                containerColor = V5Tokens.Colors.S1,
                onClick = { if (currentPage > 0) currentPage-- }
            )
            Text(
                "${if (pageCount == 0) 0 else currentPage + 1} / $pageCount 页",
                fontFamily = FontFamily.Monospace,
                fontSize = V5Tokens.TypeSize.caption,
                color = V5Tokens.Colors.TextSecondary
            )
            V5IconButton(
                icon = Icons.Rounded.ChevronRight,
                containerColor = V5Tokens.Colors.S1,
                onClick = { if (currentPage < pageCount - 1) currentPage++ }
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(V5Tokens.Radius.lg))
                .background(V5Tokens.Colors.S1)
                .pointerInput(currentPage) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 4f)
                        offset = if (scale > 1f) offset + pan else Offset.Zero
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val bmp = pageBitmap
            if (bmp == null) {
                V5ShimmerBar()
            } else {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(8.dp)
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
                )
            }
        }
    }
}

@Composable
private fun V5ExcelViewer(vm: MainViewModel, file: File) {
    var rows by remember(file.absolutePath) { mutableStateOf<List<List<String>>?>(null) }

    LaunchedEffect(file.absolutePath) {
        val parsed = vm.container.docEngine.parseDocument(file)
        rows = parsed.lines()
            .filter { it.isNotBlank() }
            .map { line ->
                if (line.trim().startsWith("|")) line.trim().trim('|').split("|").map { it.trim() }
                else line.split(",", "\t").map { it.trim() }
            }
            .filter { it.isNotEmpty() }
    }

    val table = rows
    if (table == null) {
        V5ShimmerBar()
        return
    }

    V5SurfaceCard(
        color = V5Tokens.Colors.S1,
        radius = V5Tokens.Radius.lg,
        padding = PaddingValues(0.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())
        ) {
            table.forEachIndexed { rIdx, cols ->
                val isHeader = rIdx == 0
                Row(
                    modifier = Modifier
                        .background(if (isHeader) V5Tokens.Colors.S2 else Color.Transparent)
                        .padding(vertical = 10.dp, horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isHeader) "#" else rIdx.toString(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = V5Tokens.TypeSize.micro,
                        color = V5Tokens.Colors.TextMuted,
                        modifier = Modifier.width(34.dp)
                    )
                    cols.forEach { cell ->
                        Text(
                            text = cell,
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = if (isHeader) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isHeader) V5Tokens.Colors.Brand else V5Tokens.Colors.TextPrimary,
                            modifier = Modifier.width(148.dp).padding(end = 10.dp)
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = V5Tokens.Colors.Divider)
            }
        }
    }
}

@Composable
private fun V5DocumentViewer(vm: MainViewModel, file: File) {
    var content by remember(file.absolutePath) { mutableStateOf<String?>(null) }
    LaunchedEffect(file.absolutePath) {
        content = vm.container.docEngine.parseDocument(file)
    }

    val text = content
    if (text == null) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            V5ShimmerBar(modifier = Modifier.fillMaxWidth(0.85f).height(14.dp))
            V5ShimmerBar(modifier = Modifier.fillMaxWidth(0.65f).height(14.dp))
        }
        return
    }

    V5SurfaceCard(
        color = V5Tokens.Colors.S1,
        radius = V5Tokens.Radius.lg,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            RichMarkdownView(text)
        }
    }
}

@Composable
private fun V5ImageLightbox(vm: MainViewModel, file: File) {
    var bitmap by remember(file.absolutePath) { mutableStateOf<Bitmap?>(null) }
    var scale by remember(file.absolutePath) { mutableFloatStateOf(1f) }
    var offset by remember(file.absolutePath) { mutableStateOf(Offset.Zero) }
    var ocrResult by remember(file.absolutePath) { mutableStateOf("") }
    var runningOcr by remember(file.absolutePath) { mutableStateOf(false) }

    LaunchedEffect(file.absolutePath) {
        withContext(Dispatchers.IO) {
            bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val bmp = bitmap
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (bmp != null) "${bmp.width} × ${bmp.height} · ${String.format("%.1f", scale)}x" else "",
                fontSize = V5Tokens.TypeSize.caption,
                fontFamily = FontFamily.Monospace,
                color = V5Tokens.Colors.TextSecondary
            )
            V5Button(
                text = if (runningOcr) "识别中" else "提取文字",
                icon = Icons.Rounded.DocumentScanner,
                primary = false,
                enabled = !runningOcr,
                onClick = {
                    runningOcr = true
                    vm.runDirectFileOcr(file) { txt ->
                        ocrResult = txt
                        runningOcr = false
                    }
                }
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(V5Tokens.Radius.lg))
                .background(V5Tokens.Colors.S1)
                .pointerInput(file.absolutePath) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 5f)
                        offset = if (scale > 1f) offset + pan else Offset.Zero
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (bmp == null) {
                V5ShimmerBar()
            } else {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = file.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)
                )
            }
        }

        if (ocrResult.isNotBlank()) {
            V5SurfaceCard(color = V5Tokens.Colors.S2, padding = PaddingValues(V5Tokens.Space.md)) {
                Text(ocrResult.take(360), fontSize = V5Tokens.TypeSize.caption, color = V5Tokens.Colors.TextPrimary)
            }
        }
    }
}

@Composable
private fun V5VideoPlayer(file: File) {
    var metaSummary by remember(file.absolutePath) { mutableStateOf("") }
    var videoRef by remember { mutableStateOf<VideoView?>(null) }

    LaunchedEffect(file.absolutePath) {
        withContext(Dispatchers.IO) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(file.absolutePath)
                val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "?"
                val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "?"
                retriever.release()
                metaSummary = "${w}×${h} · ${String.format("%.1f", durMs / 1000.0)}s"
            }
        }
    }

    DisposableEffect(file.absolutePath) {
        onDispose { runCatching { videoRef?.stopPlayback() } }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(metaSummary, fontSize = V5Tokens.TypeSize.caption, fontFamily = FontFamily.Monospace, color = V5Tokens.Colors.TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V5IconButton(Icons.Rounded.PlayArrow, containerColor = V5Tokens.Colors.S1, onClick = { videoRef?.start() })
                V5IconButton(Icons.Rounded.Pause, containerColor = V5Tokens.Colors.S1, onClick = { videoRef?.pause() })
                V5IconButton(Icons.Rounded.Replay, containerColor = V5Tokens.Colors.S1, onClick = { videoRef?.seekTo(0); videoRef?.start() })
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(V5Tokens.Radius.lg))
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        val controller = MediaController(ctx)
                        controller.setAnchorView(this)
                        setMediaController(controller)
                        setVideoURI(Uri.fromFile(file))
                        setOnPreparedListener { start() }
                        videoRef = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun V5ApkInspector(vm: MainViewModel, file: File) {
    V5SurfaceCard(color = V5Tokens.Colors.S1, radius = V5Tokens.Radius.lg, modifier = Modifier.fillMaxWidth()) {
        Text("Android 签名安装包", fontWeight = FontWeight.Bold, fontSize = V5Tokens.TypeSize.title)
        Spacer(Modifier.height(6.dp))
        Text(file.name, fontFamily = FontFamily.Monospace, fontSize = V5Tokens.TypeSize.body)
        Text("${formatSizeReadable(file.length())} · V1/V2/V3 签名就绪", color = V5Tokens.Colors.Success, fontSize = V5Tokens.TypeSize.caption)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            V5Button(
                text = "安装至本机",
                primary = false,
                onClick = {
                    vm.installBuiltApk(file.absolutePath, "")
                    vm.closeFilePreview()
                },
                modifier = Modifier.weight(1f)
            )
            V5Button(
                text = "送虚拟副屏实测",
                icon = Icons.Rounded.Smartphone,
                onClick = {
                    vm.closeFilePreview()
                    val cleanLabel = file.nameWithoutExtension.removeSuffix("-signed")
                    vm.launchBuiltApkInVirtualScreen("", cleanLabel, file.absolutePath)
                },
                modifier = Modifier.weight(1.2f)
            )
        }
    }
}

fun formatSizeReadable(bytes: Long): String = when {
    bytes >= 1_048_576L -> String.format("%.2f MB", bytes / 1_048_576.0)
    bytes >= 1_024L -> "${bytes / 1_024L} KB"
    else -> "$bytes B"
}
