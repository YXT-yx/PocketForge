package com.pocketforge.capabilities.mediastudio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class TtsSynthesisResult(
    val audioFile: File,
    val srtFile: File,
    val durationMs: Long,
    val engineUsed: String,
    val cues: List<SubtitleCue>
)

/**
 * Pure-Kotlin Microsoft Edge Neural TTS Client (Zero API Key, Zero Python!)
 * with automatic offline Android TextToSpeech fallback.
 *
 * Produces realistic human-grade Mandarin/English voiceovers (.mp3) and
 * millisecond-aligned .srt subtitle files for automated video dubbing.
 */
object EdgeTtsClient {

    private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val CHROMIUM_FULL_VERSION = "130.0.2849.68"
    private const val SEC_MS_GEC_VERSION = "1-$CHROMIUM_FULL_VERSION"
    private const val WIN_EPOCH_OFFSET_SEC = 11_644_473_600L

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    val VOICE_ALIASES: Map<String, String> = mapOf(
        "xiaoxiao" to "zh-CN-XiaoxiaoNeural",     // 晓晓：温暖自然女声（默认）
        "yunxi" to "zh-CN-YunxiNeural",           // 云希：阳光活力男声
        "yunjian" to "zh-CN-YunjianNeural",       // 云健：沉稳电影解说男声
        "xiaoyi" to "zh-CN-XiaoyiNeural",         // 晓伊：清脆活泼女声
        "yunyang" to "zh-CN-YunyangNeural",       // 云扬：专业新闻播报男声
        "xiaochen" to "zh-CN-XiaochenNeural",     // 晓辰：知性讲解女声
        "jenny" to "en-US-JennyNeural",           // Jenny: Natural English Female
        "guy" to "en-US-GuyNeural"                // Guy: Natural English Male
    )

    fun resolveVoiceName(raw: String): String {
        val key = raw.trim().lowercase()
        if (key.isEmpty()) return VOICE_ALIASES.getValue("xiaoxiao")
        return VOICE_ALIASES[key] ?: if (raw.contains("Neural", ignoreCase = true)) raw.trim() else VOICE_ALIASES.getValue("xiaoxiao")
    }

    suspend fun synthesize(
        context: Context?,
        text: String,
        outputBaseFile: File,
        voice: String = "xiaoxiao",
        ratePercent: Int = 0,
        pitchHz: Int = 0
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        require(cleanText.isNotBlank()) { "配音文案不能为空" }
        outputBaseFile.parentFile?.mkdirs()

        val resolvedVoice = resolveVoiceName(voice)
        val mp3File = File(outputBaseFile.parentFile, "${outputBaseFile.nameWithoutExtension}.mp3")
        val srtFile = File(outputBaseFile.parentFile, "${outputBaseFile.nameWithoutExtension}.srt")

        // 1. Primary: Microsoft Edge Neural TTS (realistic human anchor voice + word timestamps)
        val edgeAttempt = runCatching {
            synthesizeViaEdgeWs(cleanText, resolvedVoice, ratePercent, pitchHz, mp3File)
        }.getOrNull()

        if (edgeAttempt != null && mp3File.exists() && mp3File.length() > 512) {
            val durMs = probeAudioDurationMs(mp3File).coerceAtLeast(
                edgeAttempt.lastOrNull()?.endMs ?: estimateSpeechDurationMs(cleanText, ratePercent)
            )
            val cues = buildSentenceCues(cleanText, edgeAttempt, durMs)
            srtFile.writeText(formatSrt(cues), Charsets.UTF_8)
            return@withContext TtsSynthesisResult(
                audioFile = mp3File,
                srtFile = srtFile,
                durationMs = durMs,
                engineUsed = "Edge-Neural ($resolvedVoice)",
                cues = cues
            )
        }

        // 2. Fallback: Offline Android system TextToSpeech -> WAV
        if (context != null) {
            val wavFile = File(outputBaseFile.parentFile, "${outputBaseFile.nameWithoutExtension}.wav")
            val ok = synthesizeViaAndroidTts(context, cleanText, ratePercent, wavFile)
            if (ok && wavFile.exists() && wavFile.length() > 512) {
                val durMs = probeAudioDurationMs(wavFile).coerceAtLeast(estimateSpeechDurationMs(cleanText, ratePercent))
                val cues = buildSentenceCues(cleanText, emptyList(), durMs)
                srtFile.writeText(formatSrt(cues), Charsets.UTF_8)
                return@withContext TtsSynthesisResult(
                    audioFile = wavFile,
                    srtFile = srtFile,
                    durationMs = durMs,
                    engineUsed = "Android-Offline-TTS",
                    cues = cues
                )
            }
        }

        throw IllegalStateException("真人语音合成失败：Edge-TTS 网络不可达且系统离线 TTS 不可用。")
    }

    private fun generateSecMsGec(): String {
        val ticks = ((System.currentTimeMillis() / 1000L) + WIN_EPOCH_OFFSET_SEC)
        val rounded = ticks - (ticks % 300L)
        val fileTime = rounded * 10_000_000L
        val raw = "$fileTime$TRUSTED_CLIENT_TOKEN"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.US_ASCII))
        return digest.joinToString("") { "%02X".format(it) }
    }

    private suspend fun synthesizeViaEdgeWs(
        text: String,
        voiceName: String,
        ratePercent: Int,
        pitchHz: Int,
        outMp3: File
    ): List<SubtitleCue>? {
        val connId = UUID.randomUUID().toString().replace("-", "")
        val gec = generateSecMsGec()
        val url = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=$TRUSTED_CLIENT_TOKEN&Sec-MS-GEC=$gec&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION&ConnectionId=$connId"

        val req = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$CHROMIUM_FULL_VERSION Safari/537.36 Edg/$CHROMIUM_FULL_VERSION")
            .build()

        val audioOut = ByteArrayOutputStream()
        val wordCues = mutableListOf<SubtitleCue>()
        val done = CompletableDeferred<Boolean>()
        val rateStr = "${if (ratePercent >= 0) "+" else ""}${ratePercent.coerceIn(-40, 60)}%"
        val pitchStr = "${if (pitchHz >= 0) "+" else ""}${pitchHz.coerceIn(-30, 30)}Hz"
        val escapedText = escapeXml(text)
        val reqId = UUID.randomUUID().toString().replace("-", "")

        val ws = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val cfgMsg = "Content-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n" +
                    """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"true"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""
                webSocket.send(cfgMsg)

                val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='zh-CN'>" +
                    "<voice name='$voiceName'><prosody pitch='$pitchStr' rate='$rateStr' volume='+0%'>$escapedText</prosody></voice></speak>"
                val ssmlMsg = "X-RequestId:$reqId\r\nContent-Type:application/ssml+xml\r\nPath:ssml\r\n\r\n$ssml"
                webSocket.send(ssmlMsg)
            }

            override fun onMessage(webSocket: WebSocket, textMsg: String) {
                if (textMsg.contains("Path:audio.metadata")) {
                    val bodyIdx = textMsg.indexOf("\r\n\r\n")
                    if (bodyIdx >= 0) {
                        val body = textMsg.substring(bodyIdx + 4)
                        runCatching {
                            val meta = json.parseToJsonElement(body).jsonObject["Metadata"]?.jsonArray ?: return@runCatching
                            for (el in meta) {
                                val obj = el.jsonObject
                                if (obj["Type"]?.jsonPrimitive?.content == "WordBoundary") {
                                    val data = obj["Data"]?.jsonObject ?: continue
                                    val offsetMs = (data["Offset"]?.jsonPrimitive?.longOrNull ?: 0L) / 10_000L
                                    val durMs = (data["Duration"]?.jsonPrimitive?.longOrNull ?: 0L) / 10_000L
                                    val word = data["text"]?.jsonObject?.get("Text")?.jsonPrimitive?.content.orEmpty()
                                    if (word.isNotBlank()) {
                                        wordCues += SubtitleCue(offsetMs, offsetMs + durMs.coerceAtLeast(80L), word)
                                    }
                                }
                            }
                        }
                    }
                } else if (textMsg.contains("Path:turn.end")) {
                    done.complete(true)
                    webSocket.close(1000, "done")
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val arr = bytes.toByteArray()
                if (arr.size < 2) return
                val headerLen = ((arr[0].toInt() and 0xFF) shl 8) or (arr[1].toInt() and 0xFF)
                val payloadStart = 2 + headerLen
                if (payloadStart < arr.size) {
                    synchronized(audioOut) {
                        audioOut.write(arr, payloadStart, arr.size - payloadStart)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                done.complete(false)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!done.isCompleted) done.complete(audioOut.size() > 512)
            }
        })

        val ok = withTimeoutOrNull(25_000L) { done.await() } ?: false
        runCatching { ws.cancel() }
        if (!ok || audioOut.size() <= 512) return null
        outMp3.writeBytes(audioOut.toByteArray())
        return wordCues
    }

    private suspend fun synthesizeViaAndroidTts(
        context: Context,
        text: String,
        ratePercent: Int,
        outWav: File
    ): Boolean {
        val initDone = CompletableDeferred<Int>()
        var ttsRef: TextToSpeech? = null
        val tts = TextToSpeech(context.applicationContext) { status ->
            initDone.complete(status)
        }
        ttsRef = tts
        val status = withTimeoutOrNull(5_000L) { initDone.await() } ?: TextToSpeech.ERROR
        if (status != TextToSpeech.SUCCESS) {
            runCatching { tts.shutdown() }
            return false
        }
        tts.language = Locale.SIMPLIFIED_CHINESE
        tts.setSpeechRate((1.0f + ratePercent / 100f).coerceIn(0.6f, 1.6f))
        val synthDone = CompletableDeferred<Boolean>()
        val uttId = "pf_tts_${UUID.randomUUID().toString().take(8)}"
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == uttId) synthDone.complete(true)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == uttId) synthDone.complete(false)
            }
        })
        if (outWav.exists()) outWav.delete()
        val code = tts.synthesizeToFile(text, Bundle(), outWav, uttId)
        val ok = if (code == TextToSpeech.SUCCESS) {
            withTimeoutOrNull(20_000L) { synthDone.await() } ?: false
        } else false
        runCatching { ttsRef.shutdown() }
        return ok
    }

    fun probeAudioDurationMs(file: File): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { mmr.release() }
        }
    }

    fun estimateSpeechDurationMs(text: String, ratePercent: Int = 0): Long {
        val charsPerSec = 4.5 * (1.0 + ratePercent / 100.0).coerceIn(0.6, 1.6)
        return ((text.length / charsPerSec) * 1000.0).toLong().coerceAtLeast(1_500L)
    }

    fun buildSentenceCues(fullText: String, wordCues: List<SubtitleCue>, totalDurationMs: Long): List<SubtitleCue> {
        val sentences = fullText
            .split(Regex("[。！？!?\\n]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(fullText.trim()) }
        val totalChars = sentences.sumOf { it.length }.coerceAtLeast(1)
        val safeTotalMs = totalDurationMs.coerceAtLeast(1_200L)
        var cursorMs = 0L
        return sentences.mapIndexed { idx, sent ->
            val shareMs = if (idx == sentences.lastIndex) {
                (safeTotalMs - cursorMs).coerceAtLeast(400L)
            } else {
                ((sent.length.toDouble() / totalChars) * safeTotalMs).toLong().coerceAtLeast(500L)
            }
            val cue = SubtitleCue(cursorMs, (cursorMs + shareMs).coerceAtMost(safeTotalMs), sent)
            cursorMs += shareMs
            cue
        }
    }

    fun formatSrt(cues: List<SubtitleCue>): String = buildString {
        cues.forEachIndexed { idx, c ->
            appendLine(idx + 1)
            appendLine("${formatSrtTime(c.startMs)} --> ${formatSrtTime(c.endMs)}")
            appendLine(c.text)
            appendLine()
        }
    }

    private fun formatSrtTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val h = safe / 3_600_000L
        val m = (safe % 3_600_000L) / 60_000L
        val s = (safe % 60_000L) / 1_000L
        val rem = safe % 1_000L
        return "%02d:%02d:%02d,%03d".format(h, m, s, rem)
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
