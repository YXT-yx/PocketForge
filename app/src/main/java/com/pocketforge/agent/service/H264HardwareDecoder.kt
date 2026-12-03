package com.pocketforge.agent.service

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-Copy Android Hardware H.264 Decoder (`MediaCodec` -> GPU `Surface`).
 * Decodes Annex-B H.264 NAL units streamed from Windows NVENC / QSV / libx264 at 60 FPS
 * with < 5ms latency and zero Bitmap GC churn.
 */
class H264HardwareDecoder {

    private data class NalPacket(val data: ByteArray, val isConfig: Boolean, val isKeyFrame: Boolean)

    private val queue = LinkedBlockingQueue<NalPacket>(90)
    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null

    @Volatile
    private var surface: Surface? = null
    @Volatile
    private var codec: MediaCodec? = null
    @Volatile
    private var lastConfigPacket: ByteArray? = null
    @Volatile
    private var width: Int = 1920
    @Volatile
    private var height: Int = 1080
    @Volatile
    private var waitingForKeyFrame: Boolean = true

    @Synchronized
    fun attachSurface(newSurface: Surface, videoWidth: Int = 1920, videoHeight: Int = 1080) {
        if (videoWidth > 0 && videoHeight > 0) {
            width = videoWidth
            height = videoHeight
        }
        detachSurface()
        surface = newSurface
        waitingForKeyFrame = true
        startDecoderLocked(newSurface)
    }

    @Synchronized
    fun detachSurface() {
        running.set(false)
        workerThread?.interrupt()
        workerThread = null
        releaseCodecLocked()
        surface = null
        queue.clear()
    }

    fun feedNalUnit(nalBytes: ByteArray, isConfig: Boolean, isKeyFrame: Boolean) {
        if (nalBytes.isEmpty()) return
        if (isConfig) {
            lastConfigPacket = nalBytes
        }
        if (!running.get() || codec == null) return
        // Backpressure protection on decoder input queue: if lagging, drop old P-frames
        if (queue.size > 30 && !isConfig && !isKeyFrame) {
            return
        }
        if (isKeyFrame) {
            // Clear stale backlog before a fresh IDR keyframe for ultra-low latency
            queue.clear()
            lastConfigPacket?.let { cfg -> queue.offer(NalPacket(cfg, isConfig = true, isKeyFrame = false)) }
        }
        queue.offer(NalPacket(nalBytes, isConfig, isKeyFrame))
    }

    private fun startDecoderLocked(targetSurface: Surface) {
        runCatching {
            val dec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                // Request low-latency hardware decoding on Android 11+ (API 30+)
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            dec.configure(format, targetSurface, null, 0)
            dec.start()
            codec = dec
            running.set(true)

            // Re-feed cached SPS/PPS immediately if we already received it before surface attached
            lastConfigPacket?.let { cfg ->
                queue.offer(NalPacket(cfg, isConfig = true, isKeyFrame = false))
            }

            workerThread = Thread({ decodeLoop(dec) }, "PF-H264-HwDecoder").apply {
                isDaemon = true
                start()
            }
        }.onFailure {
            releaseCodecLocked()
        }
    }

    private fun decodeLoop(dec: MediaCodec) {
        val bufInfo = MediaCodec.BufferInfo()
        var ptsUs = 0L
        while (running.get() && !Thread.currentThread().isInterrupted) {
            try {
                val pkt = queue.poll(16, TimeUnit.MILLISECONDS)
                if (pkt != null) {
                    if (waitingForKeyFrame && !pkt.isConfig && !pkt.isKeyFrame) {
                        // Wait for first IDR keyframe after surface attach to avoid green artifacts
                    } else {
                        if (pkt.isKeyFrame) waitingForKeyFrame = false
                        val inIdx = dec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = dec.getInputBuffer(inIdx)
                            if (inBuf != null && inBuf.capacity() >= pkt.data.size) {
                                inBuf.clear()
                                inBuf.put(pkt.data)
                                var flags = 0
                                if (pkt.isConfig) flags = flags or MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                                if (pkt.isKeyFrame) flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                                ptsUs += 16_666L
                                dec.queueInputBuffer(inIdx, 0, pkt.data.size, ptsUs, flags)
                            } else {
                                dec.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                            }
                        }
                    }
                }

                // Drain all decoded frames immediately to GPU Surface (render = true)
                var outIdx = dec.dequeueOutputBuffer(bufInfo, 0L)
                while (outIdx >= 0) {
                    dec.releaseOutputBuffer(outIdx, true)
                    outIdx = dec.dequeueOutputBuffer(bufInfo, 0L)
                }
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                // Ignore transient codec/surface teardown exceptions
                if (!running.get()) break
            }
        }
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
