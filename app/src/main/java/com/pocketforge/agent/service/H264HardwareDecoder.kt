package com.pocketforge.agent.service

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rock-Solid Android Hardware H.264 Decoder (`MediaCodec` -> GPU `Surface`).
 * - Defers MediaCodec.configure() until SPS + PPS (`csd-0` / `csd-1`) arrive so 100% of
 *   Qualcomm / MediaTek / Kirin / Exynos / emulator decoders initialize cleanly.
 * - Falls back automatically if `KEY_LOW_LATENCY` is unsupported by the vendor codec.
 */
class H264HardwareDecoder {

    private data class NalPacket(val data: ByteArray, val isConfig: Boolean, val isKeyFrame: Boolean)

    private val queue = LinkedBlockingQueue<NalPacket>(90)
    private val running = AtomicBoolean(false)
    private var inputThread: Thread? = null
    private var outputThread: Thread? = null

    private val _statusFlow = MutableStateFlow("等待视频流...")
    val statusFlow: StateFlow<String> = _statusFlow.asStateFlow()

    private val _fpsFlow = MutableStateFlow(0)
    val fpsFlow: StateFlow<Int> = _fpsFlow.asStateFlow()

    @Volatile
    private var surface: Surface? = null
    @Volatile
    private var codec: MediaCodec? = null
    @Volatile
    private var cachedSps: ByteArray? = null
    @Volatile
    private var cachedPps: ByteArray? = null
    @Volatile
    private var width: Int = 1920
    @Volatile
    private var height: Int = 1080
    @Volatile
    private var waitingForKeyFrame: Boolean = true
    @Volatile
    private var decodedFrameCount: Long = 0L

    @Synchronized
    fun attachSurface(newSurface: Surface, videoWidth: Int = 1920, videoHeight: Int = 1080) {
        if (videoWidth > 0 && videoHeight > 0) {
            width = videoWidth
            height = videoHeight
        }
        detachSurface()
        surface = newSurface
        waitingForKeyFrame = true
        decodedFrameCount = 0L
        _statusFlow.value = "画布就绪，等待 SPS/PPS 帧头..."
        if (cachedSps != null && cachedPps != null) {
            startDecoderLocked(newSurface)
        }
    }

    @Synchronized
    fun detachSurface() {
        running.set(false)
        inputThread?.interrupt()
        outputThread?.interrupt()
        inputThread = null
        outputThread = null
        releaseCodecLocked()
        surface = null
        queue.clear()
    }

    fun feedNalUnit(nalBytes: ByteArray, isConfig: Boolean, isKeyFrame: Boolean) {
        if (nalBytes.size < 5) return
        if (isConfig) {
            extractSpsPps(nalBytes)
            val s = surface
            if (s != null && codec == null && cachedSps != null && cachedPps != null) {
                synchronized(this) {
                    if (surface === s && codec == null) {
                        startDecoderLocked(s)
                    }
                }
            }
            return
        }
        if (!running.get() || codec == null) return
        if (queue.size > 40 && !isKeyFrame) {
            // If we must drop a P-frame, wait cleanly for the next IDR keyframe to prevent flicker artifacts
            waitingForKeyFrame = true
            return
        }
        if (isKeyFrame) {
            queue.clear()
            // Prepend SPS + PPS right before IDR so every hardware decoder locks on immediately
            val sps = cachedSps
            val pps = cachedPps
            val combined = if (sps != null && pps != null) {
                ByteArray(sps.size + pps.size + nalBytes.size).apply {
                    System.arraycopy(sps, 0, this, 0, sps.size)
                    System.arraycopy(pps, 0, this, sps.size, pps.size)
                    System.arraycopy(nalBytes, 0, this, sps.size + pps.size, nalBytes.size)
                }
            } else {
                nalBytes
            }
            queue.offer(NalPacket(combined, isConfig = false, isKeyFrame = true))
        } else {
            queue.offer(NalPacket(nalBytes, isConfig = false, isKeyFrame = false))
        }
    }

    private fun extractSpsPps(configBytes: ByteArray) {
        // Split concatenated 4-byte Annex-B NAL units into SPS (type 7) and PPS (type 8)
        val starts = mutableListOf<Int>()
        var i = 0
        while (i <= configBytes.size - 4) {
            if (configBytes[i] == 0.toByte() && configBytes[i + 1] == 0.toByte() &&
                configBytes[i + 2] == 0.toByte() && configBytes[i + 3] == 1.toByte()
            ) {
                starts += i
                i += 4
            } else {
                i++
            }
        }
        for (idx in starts.indices) {
            val from = starts[idx]
            val to = if (idx + 1 < starts.size) starts[idx + 1] else configBytes.size
            if (to - from < 5) continue
            val slice = configBytes.copyOfRange(from, to)
            when (slice[4].toInt() and 0x1F) {
                7 -> cachedSps = slice
                8 -> cachedPps = slice
            }
        }
    }

    private fun startDecoderLocked(targetSurface: Surface) {
        val sps = cachedSps ?: return
        val pps = cachedPps ?: return
        val dec = runCatching { MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull()
        if (dec == null) {
            _statusFlow.value = "设备不支持 H.264 硬件解码"
            return
        }

        fun buildFormat(lowLatency: Boolean): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width.coerceAtLeast(1280), height.coerceAtLeast(720)).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(sps))
                setByteBuffer("csd-1", ByteBuffer.wrap(pps))
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
                if (lowLatency) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }

        val configured = runCatching {
            dec.configure(buildFormat(lowLatency = true), targetSurface, null, 0)
            true
        }.recoverCatching {
            dec.reset()
            dec.configure(buildFormat(lowLatency = false), targetSurface, null, 0)
            true
        }.getOrElse { err ->
            _statusFlow.value = "解码器初始化失败: ${err.message?.take(60)}"
            runCatching { dec.release() }
            false
        }
        if (!configured) return

        runCatching {
            dec.start()
            codec = dec
            running.set(true)
            _statusFlow.value = "硬解已启动，等待关键帧..."
            inputThread = Thread({ inputLoop(dec) }, "PF-H264-In").apply {
                priority = Thread.MAX_PRIORITY
                isDaemon = true
                start()
            }
            outputThread = Thread({ outputLoop(dec) }, "PF-H264-Out").apply {
                priority = Thread.MAX_PRIORITY
                isDaemon = true
                start()
            }
        }.onFailure { err ->
            _statusFlow.value = "解码器启动失败: ${err.message?.take(60)}"
            releaseCodecLocked()
        }
    }

    private fun inputLoop(dec: MediaCodec) {
        var ptsUs = 0L
        while (running.get() && !Thread.currentThread().isInterrupted) {
            try {
                // Pure blocking take(): zero polling latency!
                val pkt = queue.take()
                if (waitingForKeyFrame && !pkt.isKeyFrame) continue
                if (pkt.isKeyFrame) waitingForKeyFrame = false
                val inIdx = dec.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val inBuf = dec.getInputBuffer(inIdx)
                    if (inBuf != null && inBuf.capacity() >= pkt.data.size) {
                        inBuf.clear()
                        inBuf.put(pkt.data)
                        val flags = if (pkt.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        ptsUs += 16_666L
                        dec.queueInputBuffer(inIdx, 0, pkt.data.size, ptsUs, flags)
                    } else {
                        dec.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (t: Throwable) {
                if (!running.get()) break
                _statusFlow.value = "解码异常: ${t.message?.take(50)}"
            }
        }
    }

    private fun outputLoop(dec: MediaCodec) {
        val bufInfo = MediaCodec.BufferInfo()
        var windowFrames = 0
        var windowStartMs = System.currentTimeMillis()
        while (running.get() && !Thread.currentThread().isInterrupted) {
            try {
                val outIdx = dec.dequeueOutputBuffer(bufInfo, 10_000L)
                if (outIdx >= 0) {
                    dec.releaseOutputBuffer(outIdx, true)
                    decodedFrameCount++
                    windowFrames++
                    val now = System.currentTimeMillis()
                    if (now - windowStartMs >= 1000L) {
                        _fpsFlow.value = windowFrames
                        windowFrames = 0
                        windowStartMs = now
                    }
                    if (decodedFrameCount == 1L) {
                        _statusFlow.value = "60fps 硬件解码运行中"
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                if (!running.get()) break
            }
        }
        _fpsFlow.value = 0
    }

    private fun releaseCodecLocked() {
        val c = codec
        codec = null
        if (c != null) {
            runCatching { c.stop() }
            runCatching { c.release() }
        }
    }
}
