package com.pocketforge.capabilities.mediastudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.SpannableString
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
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
import com.pocketforge.core.common.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * End-to-End Autonomous AI Video Director Engine on Android.
 *
 * Powers:
 * 1. `composeStoryboardVideo`: Multi-scene motion-graphic / chart / code / image / video-clip
 *    director with automatic per-scene Edge-TTS human voiceover, millisecond audio-video sync,
 *    cinematic bottom subtitles, and attenuated BGM multi-track mixing via Media3 Transformer.
 * 2. `dubAndSubtitleVideo`: One-shot realistic voiceover dubbing + optional BGM + subtitle burn-in
 *    for any existing MP4 video clip.
 */
@OptIn(UnstableApi::class)
class VideoDirectorEngine(
    private val appContext: Context?,
    private val workspace: WorkspaceManager
) {

    data class StoryboardOutcome(
        val videoFile: File,
        val srtFile: File,
        val sceneCount: Int,
        val totalDurationMs: Long,
        val voiceEngine: String
    )

    suspend fun composeStoryboardVideo(
        scenes: JsonArray,
        outputFileName: String,
        aspect: String = "16:9", // "16:9" (1280x720) or "9:16" (720x1280)
        voice: String = "xiaoxiao",
        ratePercent: Int = 0,
        bgmFile: File? = null,
        bgmVolume: Float = 0.18f
    ): StoryboardOutcome = withContext(Dispatchers.IO) {
        val ctx = appContext ?: throw IllegalStateException("视频导演引擎需要 Android 运行环境")
        require(scenes.isNotEmpty()) { "分镜列表 scenes 不能为空" }

        val isPortrait = aspect.trim() == "9:16"
        val videoW = if (isPortrait) 720 else 1280
        val videoH = if (isPortrait) 1280 else 720

        val workDir = File(workspace.mediaOutputDir, ".director_${System.currentTimeMillis()}").apply { mkdirs() }
        val videoItems = mutableListOf<EditedMediaItem>()
        val voiceAudioItems = mutableListOf<EditedMediaItem>()
        val allCues = mutableListOf<SubtitleCue>()
        var timelineMs = 0L
        var usedEngine = "Silent"
        var hasAnyNarration = false

        try {
            scenes.forEachIndexed { idx, el ->
                val obj = el as? JsonObject ?: return@forEachIndexed
                val type = obj["type"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty().ifBlank { "title" }
                val heading = obj["heading"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val body = obj["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val accentHex = obj["accent_color"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "#3B82F6" }
                val narration = obj["narration"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val requestedSec = obj["duration_sec"]?.jsonPrimitive?.doubleOrNull ?: 4.0

                // 1. Auto-synthesize realistic human narration for this scene & lock duration to audio!
                var sceneDurMs = (requestedSec * 1000.0).toLong().coerceIn(1_500L, 30_000L)
                var sceneAudioFile: File? = null
                if (narration.isNotBlank()) {
                    val ttsRes = EdgeTtsClient.synthesize(
                        context = ctx,
                        text = narration,
                        outputBaseFile = File(workDir, "voice_${idx + 1}"),
                        voice = voice,
                        ratePercent = ratePercent
                    )
                    usedEngine = ttsRes.engineUsed
                    hasAnyNarration = true
                    sceneAudioFile = ttsRes.audioFile
                    sceneDurMs = maxOf(2_000L, ttsRes.durationMs + 320L)
                    ttsRes.cues.forEach { c ->
                        allCues += SubtitleCue(
                            startMs = timelineMs + c.startMs,
                            endMs = timelineMs + c.endMs,
                            text = c.text
                        )
                    }
                } else {
                    val sub = obj["subtitle"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (sub.isNotBlank()) {
                        allCues += SubtitleCue(timelineMs, timelineMs + sceneDurMs, sub)
                    }
                }

                // 2. Build visual item for this scene
                if (type == "video") {
                    val rawPath = obj["video_path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val vFile = workspace.resolveSafePath(rawPath)
                    require(vFile.exists()) { "第 ${idx + 1} 镜视频素材不存在: $rawPath" }
                    val startMs = (obj["start_ms"]?.jsonPrimitive?.intOrNull ?: 0).toLong().coerceAtLeast(0L)
                    val endMs = (obj["end_ms"]?.jsonPrimitive?.intOrNull ?: -1).toLong()
                    val clipBuilder = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs)
                    if (endMs > startMs) {
                        clipBuilder.setEndPositionMs(endMs)
                    } else if (narration.isNotBlank()) {
                        clipBuilder.setEndPositionMs(startMs + sceneDurMs)
                    }
                    val keepOrigAudio = obj["keep_original_audio"]?.jsonPrimitive?.booleanOrNull ?: (narration.isBlank())
                    val vEffects = mutableListOf<Effect>(
                        Presentation.createForWidthAndHeight(videoW, videoH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
                    )
                    val subText = narration.ifBlank { obj["subtitle"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                    if (subText.isNotBlank()) {
                        vEffects += OverlayEffect(listOf(TextOverlay.createStaticTextOverlay(SpannableString(subText.take(42)))))
                    }
                    val mi = MediaItem.Builder()
                        .setUri(Uri.fromFile(vFile))
                        .setClippingConfiguration(clipBuilder.build())
                        .build()
                    videoItems += EditedMediaItem.Builder(mi)
                        .setRemoveAudio(!keepOrigAudio)
                        .setEffects(Effects(emptyList(), vEffects))
                        .build()
                } else {
                    // Render high-DPI cinematic slide / chart / KPI / code / image card with burned-in subtitle
                    val imagePath = obj["image_path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val imageFile = if (imagePath.isNotBlank()) workspace.resolveSafePath(imagePath).takeIf { it.exists() } else null
                    val subtitleDisplay = narration.ifBlank { obj["subtitle"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                    val pngFile = File(workDir, "scene_${idx + 1}.png")
                    renderSceneCardToPng(
                        outFile = pngFile,
                        width = videoW,
                        height = videoH,
                        type = type,
                        heading = heading,
                        body = body,
                        accentHex = accentHex,
                        subtitle = subtitleDisplay,
                        imageFile = imageFile,
                        sceneIndex = idx + 1,
                        totalScenes = scenes.size
                    )
                    val mi = MediaItem.Builder()
                        .setUri(Uri.fromFile(pngFile))
                        .setImageDurationMs(sceneDurMs)
                        .build()
                    videoItems += EditedMediaItem.Builder(mi)
                        .setFrameRate(30)
                        .build()
                }

                // 3. Keep narration audio sequence 100% timeline-locked with video sequence!
                val audioForSlot = sceneAudioFile ?: createSilentWav(File(workDir, "silence_${idx + 1}.wav"), sceneDurMs)
                val audioClip = MediaItem.Builder()
                    .setUri(Uri.fromFile(audioForSlot))
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(0L)
                            .setEndPositionMs(sceneDurMs)
                            .build()
                    )
                    .build()
                voiceAudioItems += EditedMediaItem.Builder(audioClip)
                    .setRemoveVideo(true)
                    .build()

                timelineMs += sceneDurMs
            }

            require(videoItems.isNotEmpty()) { "没有可渲染的有效分镜" }

            val sequences = mutableListOf<EditedMediaItemSequence>()
            sequences += EditedMediaItemSequence(videoItems)
            if (hasAnyNarration) {
                sequences += EditedMediaItemSequence(voiceAudioItems)
            }
            if (bgmFile != null && bgmFile.exists()) {
                val bgmGain = buildVolumeAudioProcessor(bgmVolume.coerceIn(0.05f, 0.8f))
                val bgmItem = EditedMediaItem.Builder(
                    MediaItem.Builder()
                        .setUri(Uri.fromFile(bgmFile))
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(0L)
                                .setEndPositionMs(timelineMs)
                                .build()
                        )
                        .build()
                )
                    .setRemoveVideo(true)
                    .setEffects(Effects(listOf(bgmGain), emptyList()))
                    .build()
                sequences += EditedMediaItemSequence.Builder(listOf(bgmItem)).setIsLooping(true).build()
            }

            val safeName = if (outputFileName.endsWith(".mp4", ignoreCase = true)) outputFileName else "$outputFileName.mp4"
            val outMp4 = File(workspace.mediaOutputDir, safeName).apply {
                parentFile?.mkdirs()
                if (exists()) delete()
            }
            val outSrt = File(workspace.mediaOutputDir, "${outMp4.nameWithoutExtension}.srt")
            outSrt.writeText(EdgeTtsClient.formatSrt(allCues), Charsets.UTF_8)

            val composition = Composition.Builder(sequences).build()
            runTransformerOnMain(ctx, composition, outMp4)

            StoryboardOutcome(
                videoFile = outMp4,
                srtFile = outSrt,
                sceneCount = videoItems.size,
                totalDurationMs = timelineMs,
                voiceEngine = usedEngine
            )
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    suspend fun dubAndSubtitleVideo(
        inputVideo: File,
        outputFileName: String,
        narrationText: String = "",
        premadeAudioFile: File? = null,
        voice: String = "xiaoxiao",
        ratePercent: Int = 0,
        bgmFile: File? = null,
        bgmVolume: Float = 0.18f,
        keepOriginalAudio: Boolean = false,
        subtitleText: String = ""
    ): StoryboardOutcome = withContext(Dispatchers.IO) {
        val ctx = appContext ?: throw IllegalStateException("视频配音引擎需要 Android 运行环境")
        require(inputVideo.exists()) { "源视频不存在: ${inputVideo.absolutePath}" }

        val workDir = File(workspace.mediaOutputDir, ".dub_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            var engineUsed = "External-Audio"
            val cues = mutableListOf<SubtitleCue>()
            val voiceFile = when {
                premadeAudioFile != null && premadeAudioFile.exists() -> premadeAudioFile
                narrationText.isNotBlank() -> {
                    val tts = EdgeTtsClient.synthesize(
                        context = ctx,
                        text = narrationText,
                        outputBaseFile = File(workDir, "dub_voice"),
                        voice = voice,
                        ratePercent = ratePercent
                    )
                    engineUsed = tts.engineUsed
                    cues += tts.cues
                    tts.audioFile
                }
                else -> throw IllegalArgumentException("请提供 narration_text（配音文案）或 audio_path（已有配音文件）")
            }

            val videoDurMs = EdgeTtsClient.probeAudioDurationMs(inputVideo).coerceAtLeast(1_500L)
            val vEffects = mutableListOf<Effect>()
            val cap = subtitleText.ifBlank { narrationText.take(44) }
            if (cap.isNotBlank()) {
                vEffects += OverlayEffect(listOf(TextOverlay.createStaticTextOverlay(SpannableString(cap))))
            }

            val videoItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(inputVideo)))
                .setRemoveAudio(!keepOriginalAudio)
                .setEffects(Effects(emptyList(), vEffects))
                .build()

            val voiceItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(voiceFile)))
                .setRemoveVideo(true)
                .build()

            val sequences = mutableListOf(
                EditedMediaItemSequence(videoItem),
                EditedMediaItemSequence(voiceItem)
            )

            if (bgmFile != null && bgmFile.exists()) {
                val bgmGain = buildVolumeAudioProcessor(bgmVolume.coerceIn(0.05f, 0.8f))
                val bgmItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(bgmFile)))
                    .setRemoveVideo(true)
                    .setEffects(Effects(listOf(bgmGain), emptyList()))
                    .build()
                sequences += EditedMediaItemSequence.Builder(listOf(bgmItem)).setIsLooping(true).build()
            }

            val safeName = if (outputFileName.endsWith(".mp4", ignoreCase = true)) outputFileName else "$outputFileName.mp4"
            val outMp4 = File(workspace.mediaOutputDir, safeName).apply {
                parentFile?.mkdirs()
                if (exists()) delete()
            }
            val outSrt = File(workspace.mediaOutputDir, "${outMp4.nameWithoutExtension}.srt")
            outSrt.writeText(EdgeTtsClient.formatSrt(cues), Charsets.UTF_8)

            runTransformerOnMain(ctx, Composition.Builder(sequences).build(), outMp4)
            StoryboardOutcome(
                videoFile = outMp4,
                srtFile = outSrt,
                sceneCount = 1,
                totalDurationMs = videoDurMs,
                voiceEngine = engineUsed
            )
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private fun buildVolumeAudioProcessor(gain: Float): AudioProcessor {
        val processor = ChannelMixingAudioProcessor()
        processor.putChannelMixingMatrix(ChannelMixingMatrix.create(1, 1).scaleBy(gain))
        processor.putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2).scaleBy(gain))
        return processor
    }

    private suspend fun runTransformerOnMain(
        context: Context,
        composition: Composition,
        outFile: File
    ) = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine<Unit> { cont ->
            val transformer = Transformer.Builder(context)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(c: Composition, exportResult: ExportResult) {
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onError(c: Composition, exportResult: ExportResult, e: ExportException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                })
                .build()
            transformer.start(composition, outFile.absolutePath)
            cont.invokeOnCancellation { runCatching { transformer.cancel() } }
        }
    }

    private fun createSilentWav(file: File, durationMs: Long): File {
        val sampleRate = 24000
        val numSamples = ((sampleRate * durationMs) / 1000L).toInt().coerceAtLeast(2400)
        val dataSize = numSamples * 2 // 16-bit mono PCM
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        FileOutputStream(file).use { fos ->
            fos.write(header)
            val zeros = ByteArray(8192)
            var rem = dataSize
            while (rem > 0) {
                val chunk = minOf(rem, zeros.size)
                fos.write(zeros, 0, chunk)
                rem -= chunk
            }
        }
        return file
    }

    /**
     * Renders high-DPI cinematic motion-graphic slides (title / bullets / kpi / chart / code / image)
     * with magazine-grade typography, accent glow, and cinematic bottom subtitle pill.
     */
    private fun renderSceneCardToPng(
        outFile: File,
        width: Int,
        height: Int,
        type: String,
        heading: String,
        body: String,
        accentHex: String,
        subtitle: String,
        imageFile: File?,
        sceneIndex: Int,
        totalScenes: Int
    ) {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val accent = runCatching { Color.parseColor(accentHex) }.getOrDefault(Color.parseColor("#3B82F6"))

        // 1. Background (rich dark gradient or full-bleed image)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(Color.parseColor("#0B0F19"), Color.parseColor("#131B2E"), Color.parseColor("#0F172A")),
                null,
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // Subtle ambient accent glow orb
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(38, Color.red(accent), Color.green(accent), Color.blue(accent))
        }
        c.drawCircle(width * 0.85f, height * 0.16f, width * 0.24f, glowPaint)

        if (type == "image" && imageFile != null && imageFile.exists()) {
            val img = BitmapFactory.decodeFile(imageFile.absolutePath)
            if (img != null) {
                val scale = maxOf(width.toFloat() / img.width, height.toFloat() / img.height)
                val dw = img.width * scale
                val dh = img.height * scale
                val dx = (width - dw) / 2f
                val dy = (height - dh) / 2f
                c.drawBitmap(img, null, RectF(dx, dy, dx + dw, dy + dh), Paint(Paint.FILTER_BITMAP_FLAG))
                img.recycle()
                // Cinematic bottom vignette for readable captions
                val vig = Paint().apply {
                    shader = LinearGradient(
                        0f, height * 0.55f, 0f, height.toFloat(),
                        Color.TRANSPARENT, Color.argb(210, 8, 10, 16), Shader.TileMode.CLAMP
                    )
                }
                c.drawRect(0f, height * 0.55f, width.toFloat(), height.toFloat(), vig)
            }
        }

        val padX = width * 0.075f
        val contentW = width - padX * 2f

        // Top scene indicator pill
        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(48, Color.red(accent), Color.green(accent), Color.blue(accent)) }
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            textSize = height * 0.028f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val tagStr = "SCENE $sceneIndex / $totalScenes"
        val tagW = badgeTextPaint.measureText(tagStr) + 34f
        c.drawRoundRect(RectF(padX, height * 0.06f, padX + tagW, height * 0.06f + height * 0.052f), 99f, 99f, badgePaint)
        c.drawText(tagStr, padX + 17f, height * 0.06f + height * 0.036f, badgeTextPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = if (type == "title") height * 0.078f else height * 0.054f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            textSize = height * 0.034f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        when (type) {
            "title" -> {
                var y = height * 0.36f
                wrapText(heading.ifBlank { "PocketForge AI Studio" }, titlePaint, contentW).take(3).forEach { line ->
                    c.drawText(line, padX, y, titlePaint)
                    y += titlePaint.textSize * 1.28f
                }
                y += 14f
                wrapText(body, bodyPaint, contentW).take(3).forEach { line ->
                    c.drawText(line, padX, y, bodyPaint)
                    y += bodyPaint.textSize * 1.4f
                }
            }

            "kpi" -> {
                c.drawText(heading.take(28), padX, height * 0.21f, titlePaint)
                val items = body.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(4)
                val cols = if (items.size <= 2) items.size.coerceAtLeast(1) else 2
                val cardGap = 24f
                val cardW = (contentW - cardGap * (cols - 1)) / cols
                val cardH = height * 0.23f
                val cardBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E293B") }
                val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accent
                    textSize = height * 0.068f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                }
                items.forEachIndexed { i, raw ->
                    val parts = raw.split("|", ":", "：").map { it.trim() }
                    val label = parts.getOrNull(0).orEmpty()
                    val value = parts.getOrNull(1) ?: label
                    val col = i % cols
                    val row = i / cols
                    val left = padX + col * (cardW + cardGap)
                    val top = height * 0.27f + row * (cardH + cardGap)
                    c.drawRoundRect(RectF(left, top, left + cardW, top + cardH), 22f, 22f, cardBg)
                    c.drawText(value.take(14), left + 26f, top + cardH * 0.52f, valPaint)
                    c.drawText(label.take(20), left + 26f, top + cardH * 0.82f, bodyPaint)
                }
            }

            "chart" -> {
                c.drawText(heading.take(28), padX, height * 0.21f, titlePaint)
                val rows = body.lines().mapNotNull { line ->
                    val p = line.split("|", ":", "：").map { it.trim() }
                    val num = p.getOrNull(1)?.replace(Regex("[^0-9.]"), "")?.toFloatOrNull()
                    if (p.isNotEmpty() && num != null) p[0] to num else null
                }.take(5)
                val maxV = (rows.maxOfOrNull { it.second } ?: 100f).coerceAtLeast(1f)
                val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E293B") }
                val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
                var y = height * 0.30f
                val rowStep = (height * 0.48f) / rows.size.coerceAtLeast(1)
                rows.forEach { (lbl, v) ->
                    c.drawText("$lbl  (${if (v % 1f == 0f) v.toInt().toString() else "%.1f".format(v)})", padX, y, bodyPaint)
                    val barTop = y + 14f
                    val barH = (rowStep * 0.36f).coerceIn(18f, 36f)
                    c.drawRoundRect(RectF(padX, barTop, padX + contentW, barTop + barH), 12f, 12f, trackPaint)
                    val fillW = (contentW * (v / maxV)).coerceAtLeast(24f)
                    c.drawRoundRect(RectF(padX, barTop, padX + fillW, barTop + barH), 12f, 12f, barPaint)
                    y += rowStep
                }
            }

            "code" -> {
                c.drawText(heading.take(28), padX, height * 0.20f, titlePaint)
                val winTop = height * 0.25f
                val winBot = height * 0.78f
                c.drawRoundRect(RectF(padX, winTop, padX + contentW, winBot), 20f, 20f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#0D1117")
                })
                // Traffic lights
                listOf("#EF4444", "#F59E0B", "#22C55E").forEachIndexed { i, hex ->
                    c.drawCircle(padX + 28f + i * 24f, winTop + 26f, 7f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(hex) })
                }
                val codePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#E2E8F0")
                    textSize = height * 0.028f
                    typeface = Typeface.MONOSPACE
                }
                var cy = winTop + 68f
                body.lines().take(12).forEach { cl ->
                    c.drawText(cl.take(66), padX + 26f, cy, codePaint)
                    cy += codePaint.textSize * 1.42f
                }
            }

            "image" -> {
                if (heading.isNotBlank()) {
                    c.drawText(heading.take(28), padX, height * 0.20f, titlePaint)
                }
            }

            else -> { // "bullets"
                c.drawText(heading.take(28), padX, height * 0.22f, titlePaint)
                val bullets = body.lines().map { it.trim().removePrefix("-").removePrefix("•").trim() }.filter { it.isNotEmpty() }.take(5)
                var y = height * 0.32f
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
                bullets.forEach { item ->
                    c.drawCircle(padX + 10f, y - bodyPaint.textSize * 0.32f, 8f, dotPaint)
                    wrapText(item, bodyPaint, contentW - 36f).take(2).forEach { wl ->
                        c.drawText(wl, padX + 32f, y, bodyPaint)
                        y += bodyPaint.textSize * 1.38f
                    }
                    y += 14f
                }
            }
        }

        // Cinematic Bottom Subtitle Bar
        if (subtitle.isNotBlank()) {
            val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = height * 0.036f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val subLines = wrapText(subtitle, subPaint, width * 0.84f).take(2)
            val lineH = subPaint.textSize * 1.32f
            val boxH = subLines.size * lineH + 28f
            val boxTop = height - boxH - height * 0.045f
            val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(195, 10, 12, 18) }
            c.drawRoundRect(RectF(width * 0.06f, boxTop, width * 0.94f, boxTop + boxH), 18f, 18f, pillPaint)
            var sy = boxTop + 20f + subPaint.textSize * 0.85f
            subLines.forEach { sl ->
                c.drawText(sl, width / 2f, sy, subPaint)
                sy += lineH
            }
        }

        FileOutputStream(outFile).use { fos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bmp.recycle()
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (text.isBlank()) return emptyList()
        val result = mutableListOf<String>()
        var cur = StringBuilder()
        for (ch in text) {
            if (ch == '\n') {
                if (cur.isNotEmpty()) result += cur.toString()
                cur = StringBuilder()
                continue
            }
            val candidate = cur.toString() + ch
            if (paint.measureText(candidate) > maxWidth && cur.isNotEmpty()) {
                result += cur.toString()
                cur = StringBuilder().append(ch)
            } else {
                cur.append(ch)
            }
        }
        if (cur.isNotEmpty()) result += cur.toString()
        return result
    }
}
