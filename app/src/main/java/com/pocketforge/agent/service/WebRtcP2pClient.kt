package com.pocketforge.agent.service

import android.content.Context
import android.util.Log
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultra-low-latency WebRTC UDP P2P client for PocketForge Remote Desktop.
 *
 * Uses ICE + STUN UDP hole-punching so video & mouse control travel directly
 * between Windows PC and Android (both on LAN and over external 4G/5G),
 * consuming 0 bytes of Cloud Relay video bandwidth!
 *
 * Dual SCTP DataChannels over a single DTLS/UDP tunnel:
 * - "video": chunked raw Annex-B H.264 NALUs -> native MediaCodec H264HardwareDecoder
 * - "control": <5ms independent mouse/keyboard/scroll/hotkey JSON commands
 */
class WebRtcP2pClient(
    private val appContext: Context,
    private val onSendOffer: (sdp: String) -> Unit,
    private val onSendIce: (candidate: String, sdpMid: String, sdpMLineIndex: Int) -> Unit,
    private val onH264Nal: (flags: Int, data: ByteArray) -> Unit,
    private val onP2pStateChanged: (connected: Boolean) -> Unit
) {
    private var peerConnection: PeerConnection? = null
    private var videoChannel: DataChannel? = null
    private var controlChannel: DataChannel? = null

    private val videoOpen = AtomicBoolean(false)
    private val controlOpen = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val remoteDescSet = AtomicBoolean(false)
    private val pendingRemoteIce = java.util.concurrent.ConcurrentLinkedQueue<IceCandidate>()

    // Reassembly buffer for chunked H.264 NALUs:
    // Packet: [0x50 ('P'), flags(1B), msgId(2B BE), chunkIdx(2B BE), totalChunks(2B BE), payload...]
    private var curMsgId = -1
    private var curFlags = 0
    private var curTotal = 0
    private var curReceived = 0
    private var curChunks: Array<ByteArray?> = emptyArray()

    fun isP2pActive(): Boolean = !closed.get() && videoOpen.get()

    fun isConnectingOrActive(): Boolean = !closed.get() && peerConnection != null

    fun isControlOpen(): Boolean = !closed.get() && controlOpen.get()

    fun startOffer() {
        val f = getSharedFactory(appContext)
        closed.set(false)
        videoOpen.set(false)
        controlOpen.set(false)
        remoteDescSet.set(false)
        pendingRemoteIce.clear()

        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.miwifi.com:3478").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun.qq.com:3478").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        )
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        val pc = f.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onIceCandidate(cand: IceCandidate) {
                if (closed.get()) return
                onSendIce(cand.sdp, cand.sdpMid ?: "0", cand.sdpMLineIndex)
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                Log.i(TAG, "PeerConnection state=$newState")
                if (newState == PeerConnection.PeerConnectionState.FAILED ||
                    newState == PeerConnection.PeerConnectionState.DISCONNECTED ||
                    newState == PeerConnection.PeerConnectionState.CLOSED
                ) {
                    if (videoOpen.getAndSet(false)) {
                        onP2pStateChanged(false)
                    }
                    controlOpen.set(false)
                }
            }

            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(p0: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onAddStream(p0: MediaStream?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onDataChannel(p0: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) {}
        }) ?: run {
            Log.e(TAG, "Failed to create PeerConnection")
            onP2pStateChanged(false)
            return
        }
        peerConnection = pc

        // 1. Video DataChannel: standard ordered SCTP (25+ Mbps, zero PR-SCTP chunk stall!)
        // Congestion/backpressure is handled cleanly at the application layer before sending.
        val vInit = DataChannel.Init().apply {
            ordered = true
        }
        val vdc = pc.createDataChannel("video", vInit)
        videoChannel = vdc
        vdc?.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                val st = vdc.state()
                Log.i(TAG, "Video DataChannel state=$st")
                val isOpen = st == DataChannel.State.OPEN
                val changed = videoOpen.getAndSet(isOpen) != isOpen
                if (changed) onP2pStateChanged(isOpen)
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                if (!buffer.binary || closed.get()) return
                val data = ByteArray(buffer.data.remaining())
                buffer.data.get(data)
                handleVideoChunk(data)
            }
        })

        // 2. Control DataChannel: independent SCTP stream for <5ms mouse/keyboard commands
        val cInit = DataChannel.Init().apply {
            ordered = true
        }
        val cdc = pc.createDataChannel("control", cInit)
        controlChannel = cdc
        cdc?.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                val st = cdc.state()
                Log.i(TAG, "Control DataChannel state=$st")
                controlOpen.set(st == DataChannel.State.OPEN)
            }

            override fun onMessage(buffer: DataChannel.Buffer) {}
        })

        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription) {
                if (closed.get()) return
                pc.setLocalDescription(object : SdpObserver {
                    override fun onSetSuccess() {
                        if (!closed.get()) onSendOffer(desc.description)
                    }
                    override fun onSetFailure(err: String?) {
                        Log.e(TAG, "setLocalDescription failed: $err")
                    }
                    override fun onCreateSuccess(p0: SessionDescription?) {}
                    override fun onCreateFailure(p0: String?) {}
                }, desc)
            }

            override fun onCreateFailure(err: String?) {
                Log.e(TAG, "createOffer failed: $err")
            }

            override fun onSetSuccess() {}
            override fun onSetFailure(p0: String?) {}
        }, MediaConstraints())
    }

    fun handleAnswer(sdp: String) {
        if (closed.get()) return
        val desc = SessionDescription(SessionDescription.Type.ANSWER, sdp)
        peerConnection?.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                Log.i(TAG, "Remote SDP Answer set successfully")
                remoteDescSet.set(true)
                while (true) {
                    val queued = pendingRemoteIce.poll() ?: break
                    runCatching { peerConnection?.addIceCandidate(queued) }
                }
            }
            override fun onSetFailure(err: String?) {
                Log.e(TAG, "setRemoteDescription failed: $err")
            }
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onCreateFailure(p0: String?) {}
        }, desc)
    }

    fun handleIceCandidate(candidate: String, sdpMid: String, sdpMLineIndex: Int) {
        if (closed.get()) return
        val ice = IceCandidate(sdpMid, sdpMLineIndex, candidate)
        if (!remoteDescSet.get()) {
            pendingRemoteIce.offer(ice)
            return
        }
        runCatching {
            peerConnection?.addIceCandidate(ice)
        }
    }

    fun sendControlJson(jsonText: String): Boolean {
        val dc = controlChannel ?: return false
        if (closed.get() || !controlOpen.get() || dc.state() != DataChannel.State.OPEN) return false
        return runCatching {
            val bytes = jsonText.toByteArray(Charsets.UTF_8)
            dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
        }.getOrDefault(false)
    }

    private fun handleVideoChunk(pkt: ByteArray) {
        if (pkt.size < 9 || pkt[0] != 0x50.toByte()) return
        val flags = pkt[1].toInt() and 0xFF
        val msgId = ((pkt[2].toInt() and 0xFF) shl 8) or (pkt[3].toInt() and 0xFF)
        val chunkIdx = ((pkt[4].toInt() and 0xFF) shl 8) or (pkt[5].toInt() and 0xFF)
        val total = ((pkt[6].toInt() and 0xFF) shl 8) or (pkt[7].toInt() and 0xFF)
        if (total <= 0 || chunkIdx < 0 || chunkIdx >= total || total > 512) return

        // Fast-path: single-chunk NALU (90%+ of P-frames!)
        if (total == 1) {
            onH264Nal(flags, pkt.copyOfRange(8, pkt.size))
            return
        }

        if (msgId != curMsgId) {
            curMsgId = msgId
            curFlags = flags
            curTotal = total
            curReceived = 0
            curChunks = arrayOfNulls(total)
        }
        if (curChunks[chunkIdx] == null) {
            curChunks[chunkIdx] = pkt.copyOfRange(8, pkt.size)
            curReceived++
        }
        if (curReceived == curTotal) {
            var totalBytes = 0
            for (c in curChunks) totalBytes += c?.size ?: 0
            val assembled = ByteArray(totalBytes)
            var offset = 0
            for (c in curChunks) {
                if (c != null) {
                    System.arraycopy(c, 0, assembled, offset, c.size)
                    offset += c.size
                }
            }
            curMsgId = -1
            curChunks = emptyArray()
            onH264Nal(curFlags, assembled)
        }
    }

    fun close() {
        if (closed.getAndSet(true)) return
        videoOpen.set(false)
        controlOpen.set(false)
        remoteDescSet.set(false)
        pendingRemoteIce.clear()
        runCatching { videoChannel?.unregisterObserver() }
        runCatching { videoChannel?.close() }
        runCatching { controlChannel?.unregisterObserver() }
        runCatching { controlChannel?.close() }
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        videoChannel = null
        controlChannel = null
        peerConnection = null
    }

    companion object {
        private const val TAG = "WebRtcP2pClient"
        @Volatile
        private var sharedFactory: PeerConnectionFactory? = null

        @Synchronized
        private fun getSharedFactory(context: Context): PeerConnectionFactory {
            sharedFactory?.let { return it }
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
            return PeerConnectionFactory.builder()
                .createPeerConnectionFactory()
                .also { sharedFactory = it }
        }
    }
}
