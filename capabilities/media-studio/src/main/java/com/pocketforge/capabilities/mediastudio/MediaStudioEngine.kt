package com.pocketforge.capabilities.mediastudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.SpannableString
import android.util.Base64
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.pocketforge.core.common.WorkspaceManager
import com.pocketforge.core.llmgateway.ImageInlinePayload
import com.pocketforge.core.runtime.AgentTool
import com.pocketforge.core.runtime.ToolExecutionContext
import com.pocketforge.core.runtime.ToolOutput
import com.pocketforge.core.runtime.buildToolSchema
import com.pocketforge.core.runtime.optBoolean
import com.pocketforge.core.runtime.optInt
import com.pocketforge.core.runtime.optString
import com.pocketforge.core.runtime.reqString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Hardware-Accelerated Image & Video Studio Engine.
 * - Video: AndroidX Media3 `Transformer` GPU/SoC hardware trimming, multi-clip stitching, scaling,
 *   burned-in caption overlays, and keyframe sampling for VLM multimodal video comprehension.
 * - Image: ML Kit Offline Chinese/English OCR, resize/compress, ColorMatrix grading, watermark, & long-image stitching.
 */
@OptIn(UnstableApi::class)
class MediaStudioEngine(
    private val appContext: Context?,
    private val workspace: WorkspaceManager
) {
    val director: VideoDirectorEngine = VideoDirectorEngine(appContext, workspace)

    suspend fun synthesizeSpeech(
        text: String,
        outputBaseName: String,
        voice: String = "xiaoxiao",
        ratePercent: Int = 0
    ): TtsSynthesisResult {
        val baseFile = File(workspace.mediaOutputDir, outputBaseName)
        return EdgeTtsClient.synthesize(
            context = appContext,
            text = text,
            outputBaseFile = baseFile,
            voice = voice,
            ratePercent = ratePercent
        )
    }

    suspend fun inspectVideoAndExtractKeyframes(
        videoFile: File,
        keyframeCount: Int = 4
    ): Pair<String, List<ImageInlinePayload>> = withContext(Dispatchers.IO) {
        if (!videoFile.exists()) return@withContext ("视频文件不存在: ${videoFile.absolutePath}" to emptyList())

        val retriever = MediaMetadataRetriever()
        val frames = mutableListOf<ImageInlinePayload>()
        val summary = try {
            retriever.setDataSource(videoFile.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "?"
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "?"
            val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
            val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: "video/mp4"

            val count = keyframeCount.coerceIn(1, 6)
            if (durationMs > 0) {
                for (i in 0 until count) {
                    val posUs = ((durationMs * 1000L) * (i + 1)) / (count + 1)
                    val bmp = retriever.getFrameAtTime(posUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                    val scaled = scaleBitmapMaxEdge(bmp, 720)
                    val baos = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 80, baos)
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                    frames += ImageInlinePayload(
                        mimeType = "image/jpeg",
                        base64Data = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    )
                }
            }
            buildString {
                appendLine("### 视频元数据与关键帧抽样报告")
                appendLine("- 文件: `${videoFile.name}` (${videoFile.length() / 1024} KB)")
                appendLine("- 格式: `$mime` | 分辨率: `${width}x${height}`")
                appendLine("- 时长: `${durationMs} ms` (${"%.1f".format(durationMs / 1000.0)} 秒) | 码率: `${bitrate / 1000} kbps`")
                appendLine("- 已抽取关键帧: ${frames.size} 帧（已附带至多模态视觉输入）")
            }
        } finally {
            runCatching { retriever.release() }
        }
        summary to frames
    }

    suspend fun trimScaleAndCaptionVideo(
        inputFile: File,
        outputFileName: String,
        startMs: Long = 0L,
        endMs: Long = -1L,
        targetHeightPx: Int = 0,
        muteAudio: Boolean = false,
        captionOverlayText: String = ""
    ): File {
        val ctx = appContext ?: throw IllegalStateException("Media3 硬件编解码需要 Android Context")
        if (!inputFile.exists()) throw IllegalArgumentException("输入视频不存在: ${inputFile.absolutePath}")
        val outFile = File(workspace.mediaOutputDir, outputFileName).apply {
            parentFile?.mkdirs()
            if (exists()) delete()
        }

        val clippingBuilder = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(maxOf(0L, startMs))
        if (endMs > startMs) clippingBuilder.setEndPositionMs(endMs)

        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(inputFile))
            .setClippingConfiguration(clippingBuilder.build())
            .build()

        val videoEffects = mutableListOf<Effect>()
        if (targetHeightPx in 240..2160) {
            videoEffects += Presentation.createForHeight(targetHeightPx)
        }
        if (captionOverlayText.isNotBlank()) {
            val textOverlay = TextOverlay.createStaticTextOverlay(SpannableString(captionOverlayText))
            videoEffects += OverlayEffect(listOf(textOverlay))
        }

        val editedItem = EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(muteAudio)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        runTransformerOnMain(ctx, Composition.Builder(EditedMediaItemSequence(editedItem)).build(), outFile)
        return outFile
    }

    suspend fun concatenateVideos(inputFiles: List<File>, outputFileName: String): File {
        val ctx = appContext ?: throw IllegalStateException("Media3 拼接需要 Android Context")
        val valid = inputFiles.filter { it.exists() }
        require(valid.size >= 2) { "至少需要 2 个有效视频文件才能执行硬件拼接" }

        val outFile = File(workspace.mediaOutputDir, outputFileName).apply {
            parentFile?.mkdirs()
            if (exists()) delete()
        }
        val editedItems = valid.map { f ->
            EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(f))).build()
        }
        val sequence = EditedMediaItemSequence(editedItems)
        val composition = Composition.Builder(sequence).build()
        runTransformerOnMain(ctx, composition, outFile)
        return outFile
    }

    suspend fun runOfflineChineseOcr(imageFile: File): String = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext "离线 OCR 需要 Android 运行环境"
        if (!imageFile.exists()) return@withContext "图片不存在: ${imageFile.absolutePath}"

        val inputImage = InputImage.fromFilePath(ctx, Uri.fromFile(imageFile))
        val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

        suspendCancellableCoroutine { cont ->
            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    recognizer.close()
                    val report = buildString {
                        appendLine("### 端侧离线中英混合 OCR 识别结果 (`${imageFile.name}`)")
                        if (visionText.textBlocks.isEmpty()) {
                            appendLine("(未检测到文字区块)")
                        } else {
                            visionText.textBlocks.forEachIndexed { idx, block ->
                                val b = block.boundingBox
                                val coords = if (b != null) "[${b.left},${b.top},${b.right},${b.bottom}]" else ""
                                appendLine("${idx + 1}. $coords ${block.text.replace("\n", " ")}")
                            }
                        }
                    }
                    if (cont.isActive) cont.resume(report)
                }
                .addOnFailureListener { e ->
                    recognizer.close()
                    if (cont.isActive) cont.resume("OCR 识别异常: ${e.message}")
                }
        }
    }

    suspend fun processImage(
        inputFile: File,
        outputFileName: String,
        maxEdgePx: Int = 1920,
        filterMode: String = "none",
        watermarkText: String = "",
        quality: Int = 88
    ): File = withContext(Dispatchers.IO) {
        require(inputFile.exists()) { "输入图片不存在: ${inputFile.absolutePath}" }
        val src = BitmapFactory.decodeFile(inputFile.absolutePath)
            ?: throw IllegalArgumentException("无法解码图像: ${inputFile.name}")
        val scaled = scaleBitmapMaxEdge(src, maxEdgePx.coerceIn(128, 4096))
        val outBmp = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(outBmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        when (filterMode.lowercase()) {
            "grayscale" -> {
                val cm = ColorMatrix().apply { setSaturation(0f) }
                paint.colorFilter = ColorMatrixColorFilter(cm)
            }
            "high_contrast" -> {
                val cm = ColorMatrix(
                    floatArrayOf(
                        1.35f, 0f, 0f, 0f, -30f,
                        0f, 1.35f, 0f, 0f, -30f,
                        0f, 0f, 1.35f, 0f, -30f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                paint.colorFilter = ColorMatrixColorFilter(cm)
            }
        }
        canvas.drawBitmap(scaled, 0f, 0f, paint)

        if (watermarkText.isNotBlank()) {
            val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(210, 255, 255, 255)
                textSize = maxOf(24f, outBmp.width * 0.032f)
                setShadowLayer(6f, 2f, 2f, Color.BLACK)
            }
            canvas.drawText(watermarkText, 32f, outBmp.height - 36f, wmPaint)
        }

        val outFile = File(workspace.mediaOutputDir, outputFileName).apply { parentFile?.mkdirs() }
        val fmt = when (outFile.extension.lowercase()) {
            "png" -> Bitmap.CompressFormat.PNG
            "webp" -> Bitmap.CompressFormat.WEBP_LOSSY
            else -> Bitmap.CompressFormat.JPEG
        }
        FileOutputStream(outFile).use { fos ->
            outBmp.compress(fmt, quality.coerceIn(10, 100), fos)
        }
        if (scaled !== src) scaled.recycle()
        src.recycle()
        outBmp.recycle()
        outFile
    }

    suspend fun stitchImagesVertically(inputFiles: List<File>, outputFileName: String): File =
        withContext(Dispatchers.IO) {
            val bitmaps = inputFiles.filter { it.exists() }.mapNotNull { BitmapFactory.decodeFile(it.absolutePath) }
            require(bitmaps.size >= 2) { "至少需要 2 张有效图片才能拼接长图" }
            val targetWidth = bitmaps.minOf { it.width }.coerceAtMost(1440)
            val normalized = bitmaps.map { bmp ->
                val targetHeight = (bmp.height.toFloat() * targetWidth / bmp.width).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bmp, targetWidth, targetHeight, true)
            }
            val totalHeight = normalized.sumOf { it.height }
            val result = Bitmap.createBitmap(targetWidth, totalHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(result)
            var curY = 0f
            for (b in normalized) {
                canvas.drawBitmap(b, 0f, curY, null)
                curY += b.height
                b.recycle()
            }
            bitmaps.forEach { if (!it.isRecycled) it.recycle() }

            val outFile = File(workspace.mediaOutputDir, outputFileName).apply { parentFile?.mkdirs() }
            FileOutputStream(outFile).use { result.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            result.recycle()
            outFile
        }

    private suspend fun runTransformerOnMain(
        context: Context,
        composition: Composition,
        outputFile: File
    ) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Unit> { cont ->
            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    if (cont.isActive) cont.resumeWithException(exportException)
                }
            }
            val transformer = Transformer.Builder(context.applicationContext)
                .addListener(listener)
                .build()
            cont.invokeOnCancellation { transformer.cancel() }
            transformer.start(composition, outputFile.absolutePath)
        }
    }

    private fun scaleBitmapMaxEdge(src: Bitmap, maxEdge: Int): Bitmap {
        val w = src.width
        val h = src.height
        val longest = maxOf(w, h)
        if (longest <= maxEdge) return src
        val ratio = maxEdge.toFloat() / longest
        return Bitmap.createScaledBitmap(
            src,
            maxOf(1, (w * ratio).toInt()),
            maxOf(1, (h * ratio).toInt()),
            true
        )
    }
}

object MediaStudioTools {
    fun createAll(mediaEngine: MediaStudioEngine): List<AgentTool> = listOf(
        object : AgentTool {
            override val name = "video_inspect_and_keyframes"
            override val category = "Media Studio"
            override val description = "读取本地视频分辨率/时长/码率元数据，并自动抽取关键帧送入多模态视觉上下文理解画面内容。"
            override val parametersSchema = buildToolSchema {
                stringParam("video_path", "视频文件路径", required = true)
                intParam("keyframe_count", "抽帧数量 (1~6)，默认 4")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val file = context.workspace.resolveSafePath(args.reqString("video_path"))
                val (report, frames) = mediaEngine.inspectVideoAndExtractKeyframes(
                    file,
                    args.optInt("keyframe_count", 4)
                )
                return ToolOutput(true, report, attachedImages = frames)
            }
        },
        object : AgentTool {
            override val name = "video_hardware_trim_caption"
            override val category = "Media Studio"
            override val description = "使用 AndroidX Media3 SoC 硬件加速裁剪视频时间段、调整分辨率、静音或烧录动态文字水印字幕。"
            override val parametersSchema = buildToolSchema {
                stringParam("input_path", "源视频路径", required = true)
                stringParam("output_name", "输出文件名，如 highlight_clip.mp4", required = true)
                intParam("start_ms", "裁剪起始毫秒，默认 0")
                intParam("end_ms", "裁剪结束毫秒，默认 -1 表示至片尾")
                intParam("target_height", "可选缩放目标高度，如 720 或 1080")
                booleanParam("mute_audio", "是否移除原声，默认 false")
                stringParam("caption_text", "可选叠加字幕或水印文案")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val input = context.workspace.resolveSafePath(args.reqString("input_path"))
                val out = mediaEngine.trimScaleAndCaptionVideo(
                    inputFile = input,
                    outputFileName = args.reqString("output_name"),
                    startMs = args.optInt("start_ms", 0).toLong(),
                    endMs = args.optInt("end_ms", -1).toLong(),
                    targetHeightPx = args.optInt("target_height", 0),
                    muteAudio = args.optBoolean("mute_audio", false),
                    captionOverlayText = args.optString("caption_text")
                )
                return ToolOutput(
                    true,
                    "硬件视频渲染完成: ${out.absolutePath} (${out.length() / 1024} KB)",
                    generatedFilePath = out.absolutePath
                )
            }
        },
        object : AgentTool {
            override val name = "video_hardware_concat"
            override val category = "Media Studio"
            override val description = "使用 Media3 硬件管线将多个视频片段无缝拼接成完整成片。"
            override val parametersSchema = buildToolSchema {
                stringParam("input_paths_pipe", "以 | 分隔的多个视频文件路径", required = true)
                stringParam("output_name", "输出文件名，如 merged_movie.mp4", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val files = args.reqString("input_paths_pipe").split("|")
                    .map { context.workspace.resolveSafePath(it.trim()) }
                val out = mediaEngine.concatenateVideos(files, args.reqString("output_name"))
                return ToolOutput(true, "多段视频硬件拼接完成: ${out.absolutePath}", generatedFilePath = out.absolutePath)
            }
        },
        object : AgentTool {
            override val name = "image_offline_ocr"
            override val category = "Media Studio"
            override val description = "使用端侧 Google ML Kit 离线识别图片或截图中的中英文文字及坐标框。"
            override val parametersSchema = buildToolSchema {
                stringParam("image_path", "图片文件路径", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val file = context.workspace.resolveSafePath(args.reqString("image_path"))
                return ToolOutput(true, mediaEngine.runOfflineChineseOcr(file))
            }
        },
        object : AgentTool {
            override val name = "image_process_and_stitch"
            override val category = "Media Studio"
            override val description = "执行端侧图像缩放、格式转换(JPEG/PNG/WebP)、滤镜增强(grayscale/high_contrast)、加水印，或多图纵向拼接长图。"
            override val parametersSchema = buildToolSchema {
                stringParam("input_paths_pipe", "单张图片路径，或以 | 分隔的多张待拼接图片路径", required = true)
                stringParam("output_name", "输出文件名，如 processed.jpg", required = true)
                stringParam("filter_mode", "滤镜: none | grayscale | high_contrast")
                stringParam("watermark_text", "可选水印文字")
                intParam("max_edge_px", "单图最大边长像素，默认 1920")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val paths = args.reqString("input_paths_pipe").split("|").map { context.workspace.resolveSafePath(it.trim()) }
                val out = if (paths.size >= 2) {
                    mediaEngine.stitchImagesVertically(paths, args.reqString("output_name"))
                } else {
                    mediaEngine.processImage(
                        inputFile = paths.first(),
                        outputFileName = args.reqString("output_name"),
                        maxEdgePx = args.optInt("max_edge_px", 1920),
                        filterMode = args.optString("filter_mode", "none"),
                        watermarkText = args.optString("watermark_text")
                    )
                }
                return ToolOutput(true, "图像处理完成: ${out.absolutePath} (${out.length() / 1024} KB)", generatedFilePath = out.absolutePath)
            }
        },
        object : AgentTool {
            override val name = "audio_tts_synthesize"
            override val category = "Media Studio"
            override val description = "使用微软 Edge-TTS 神经真人语音（免费免 Key，离线自动兜底系统 TTS）合成高拟真中英文配音 .mp3，并自动生成毫秒级对齐的 .srt 字幕文件。可选音色：xiaoxiao(自然女声)/yunxi(阳光男声)/yunjian(电影解说男声)/xiaoyi(活泼女声)/yunyang(新闻播报)/jenny/guy。"
            override val parametersSchema = buildToolSchema {
                stringParam("text", "需要朗读配音的完整口播文案", required = true)
                stringParam("output_name", "输出文件名（不含后缀或 .mp3），如 voice_intro.mp3", required = true)
                stringParam("voice", "音色别名或完整名：xiaoxiao | yunxi | yunjian | xiaoyi | yunyang | jenny | guy，默认 xiaoxiao")
                intParam("rate_percent", "语速调整百分比 (-30~+40)，默认 0")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val res = mediaEngine.synthesizeSpeech(
                    text = args.reqString("text"),
                    outputBaseName = args.reqString("output_name"),
                    voice = args.optString("voice", "xiaoxiao"),
                    ratePercent = args.optInt("rate_percent", 0)
                )
                return ToolOutput(
                    success = true,
                    text = "真人配音合成完成（引擎: ${res.engineUsed}）\n" +
                        "- 音频: `${res.audioFile.absolutePath}` (${res.audioFile.length() / 1024} KB, ${"%.1f".format(res.durationMs / 1000.0)}秒)\n" +
                        "- 字幕: `${res.srtFile.absolutePath}` (${res.cues.size} 句)",
                    generatedFilePath = res.audioFile.absolutePath
                )
            }
        },
        object : AgentTool {
            override val name = "video_compose_storyboard"
            override val category = "Media Studio"
            override val description = "全自动 AI 视频导演工具：按分镜 JSON 自由混排代码/图表/KPI/要点卡/本地图片/实拍视频片段，自动为每个分镜合成真人神经配音并按真实语速精准卡点对齐画面时长，自动烧录电影感底部字幕并支持混入背景音乐 BGM，一键输出成片 MP4 + SRT。"
            override val parametersSchema = kotlinx.serialization.json.buildJsonObject {
                put("type", kotlinx.serialization.json.JsonPrimitive("object"))
                put("properties", kotlinx.serialization.json.buildJsonObject {
                    put("output_name", kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("string"))
                        put("description", kotlinx.serialization.json.JsonPrimitive("成片文件名，如 product_launch.mp4"))
                    })
                    put("aspect", kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("string"))
                        put("description", kotlinx.serialization.json.JsonPrimitive("画幅比例: 16:9 (横屏1280x720) 或 9:16 (竖屏短视频720x1280)，默认 16:9"))
                    })
                    put("voice", kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("string"))
                        put("description", kotlinx.serialization.json.JsonPrimitive("真人配音音色: xiaoxiao | yunxi | yunjian | xiaoyi | yunyang | jenny | guy"))
                    })
                    put("rate_percent", kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("integer"))
                        put("description", kotlinx.serialization.json.JsonPrimitive("语速微调 (-20~30)，默认 5"))
                    })
                    put("bgm_path", kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("string"))
                        put("description", kotlinx.serialization.json.JsonPrimitive("可选：本地背景音乐文件路径，自动压低音量混音"))
                    })
                    put("scenes", kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("array"))
                        put("description", kotlinx.serialization.json.JsonPrimitive("分镜列表，每项包含 type(title|bullets|kpi|chart|code|image|video), heading, body, narration(本镜真人讲解词), duration_sec(无配音时生效), accent_color(如 #3B82F6), image_path, video_path"))
                        put("items", kotlinx.serialization.json.buildJsonObject {
                            put("type", kotlinx.serialization.json.JsonPrimitive("object"))
                        })
                    })
                })
                put("required", kotlinx.serialization.json.buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive("output_name"))
                    add(kotlinx.serialization.json.JsonPrimitive("scenes"))
                })
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val scenes = args["scenes"] as? kotlinx.serialization.json.JsonArray
                    ?: return ToolOutput(false, "缺少 scenes 分镜数组参数")
                val bgmPath = args.optString("bgm_path")
                val bgmFile = if (bgmPath.isNotBlank()) context.workspace.resolveSafePath(bgmPath).takeIf { it.exists() } else null
                val out = mediaEngine.director.composeStoryboardVideo(
                    scenes = scenes,
                    outputFileName = args.reqString("output_name"),
                    aspect = args.optString("aspect", "16:9"),
                    voice = args.optString("voice", "xiaoxiao"),
                    ratePercent = args.optInt("rate_percent", 5),
                    bgmFile = bgmFile
                )
                return ToolOutput(
                    success = true,
                    text = "AI 导演成片渲染完成！\n" +
                        "- 成片视频: `${out.videoFile.absolutePath}` (${out.videoFile.length() / 1024} KB)\n" +
                        "- 同步字幕: `${out.srtFile.absolutePath}`\n" +
                        "- 分镜数: ${out.sceneCount} 镜 | 总时长: ${"%.1f".format(out.totalDurationMs / 1000.0)} 秒 | 配音引擎: ${out.voiceEngine}",
                    generatedFilePath = out.videoFile.absolutePath
                )
            }
        },
        object : AgentTool {
            override val name = "video_dub_and_subtitle"
            override val category = "Media Studio"
            override val description = "给已有现成视频一键配真人语音讲解（支持直接传文案自动合成或传已有音频）、可选混入背景音乐 BGM、保留/静音原声，并烧录字幕输出成片 MP4。"
            override val parametersSchema = buildToolSchema {
                stringParam("input_video_path", "源视频文件路径", required = true)
                stringParam("output_name", "输出成片文件名，如 dubbed_video.mp4", required = true)
                stringParam("narration_text", "真人解说配音文案（自动调用 Edge-TTS 合成）")
                stringParam("audio_path", "可选：已有配音音频文件路径（如已调用 audio_tts_synthesize）")
                stringParam("voice", "音色：xiaoxiao | yunxi | yunjian | xiaoyi | yunyang，默认 yunjian")
                stringParam("bgm_path", "可选：背景音乐文件路径（自动 18% 音量混音）")
                booleanParam("keep_original_audio", "是否保留原视频声音，默认 false")
                stringParam("subtitle_text", "可选：画面叠加字幕文本")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val inputVideo = context.workspace.resolveSafePath(args.reqString("input_video_path"))
                val audioPath = args.optString("audio_path")
                val audioFile = if (audioPath.isNotBlank()) context.workspace.resolveSafePath(audioPath).takeIf { it.exists() } else null
                val bgmPath = args.optString("bgm_path")
                val bgmFile = if (bgmPath.isNotBlank()) context.workspace.resolveSafePath(bgmPath).takeIf { it.exists() } else null
                val out = mediaEngine.director.dubAndSubtitleVideo(
                    inputVideo = inputVideo,
                    outputFileName = args.reqString("output_name"),
                    narrationText = args.optString("narration_text"),
                    premadeAudioFile = audioFile,
                    voice = args.optString("voice", "yunjian"),
                    bgmFile = bgmFile,
                    keepOriginalAudio = args.optBoolean("keep_original_audio", false),
                    subtitleText = args.optString("subtitle_text")
                )
                return ToolOutput(
                    success = true,
                    text = "视频真人配音成片完成！\n" +
                        "- 成片: `${out.videoFile.absolutePath}` (${out.videoFile.length() / 1024} KB)\n" +
                        "- 字幕: `${out.srtFile.absolutePath}` | 配音引擎: ${out.voiceEngine}",
                    generatedFilePath = out.videoFile.absolutePath
                )
            }
        }
    )
}
