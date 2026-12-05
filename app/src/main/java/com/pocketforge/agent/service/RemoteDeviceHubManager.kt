package com.pocketforge.agent.service

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.llmgateway.ImageInlinePayload
import com.pocketforge.core.runtime.AgentTool
import com.pocketforge.core.runtime.ToolExecutionContext
import com.pocketforge.core.runtime.ToolOutput
import com.pocketforge.core.runtime.optInt
import com.pocketforge.core.runtime.optString
import kotlinx.serialization.json.doubleOrNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class RemoteNodeInfo(
    val nodeId: String,
    val name: String,
    val os: String,
    val hasScreen: Boolean,
    val width: Int,
    val height: Int,
    val capabilities: List<String>,
    val lanUrls: List<String> = emptyList(),
    val online: Boolean = true
)

data class RemoteHubUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val relayUrl: String = "",
    val statusText: String = "未连接中枢",
    val nodes: List<RemoteNodeInfo> = emptyList(),
    val activeScreenNodeId: String? = null, // null = 本机离屏虚拟副屏
    val frameWidth: Int = 1920,
    val frameHeight: Int = 1080,
    val h264Active: Boolean = false,
    val p2pActive: Boolean = false,
    val linkMode: String = "connecting", // "lan" | "p2p" | "connecting"
    val streamQuality: String = "hd"
)

/**
 * WebSocket Client Bridge connecting PocketForge Android to your Linux Cloud Relay Hub
 * and Home Windows Desktop Node(s). Powers both AI remote tools and live Virtual Screen streaming
 * with WebRTC UDP P2P direct transport (+ automatic Cloud Relay fallback).
 */
class RemoteDeviceHubManager(
    private val appContext: android.content.Context,
    private val vault: SecureVault
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val _stateFlow = MutableStateFlow(
        RemoteHubUiState(relayUrl = vault.getSecret(SecureVault.KEY_REMOTE_HUB_URL).orEmpty())
    )
    val stateFlow: StateFlow<RemoteHubUiState> = _stateFlow.asStateFlow()

    private val _remoteFrameFlow = MutableStateFlow<Bitmap?>(null)
    val remoteFrameFlow: StateFlow<Bitmap?> = _remoteFrameFlow.asStateFlow()

    val h264Decoder = H264HardwareDecoder()

    private val pendingRpc = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()

    @Volatile
    private var webSocket: WebSocket? = null
    @Volatile
    private var appInForeground: Boolean = true
    @Volatile
    private var screenSurfaceVisible: Boolean = true
    @Volatile
    private var activeSubscribedTarget: String = ""
    @Volatile
    private var requestedStreamFps: Int = 60
    @Volatile
    private var userManuallyDisconnected: Boolean = false
    @Volatile
    private var reconnectJob: Job? = null
    @Volatile
    private var reconnectAttempts: Int = 0

    fun savedRelayUrl(): String = vault.getSecret(SecureVault.KEY_REMOTE_HUB_URL).orEmpty()
    fun savedToken(): String = vault.getSecret(SecureVault.KEY_REMOTE_HUB_TOKEN).orEmpty()

    fun autoConnectIfConfigured() {
        if (userManuallyDisconnected) return
        val st = _stateFlow.value
        if (st.connected || st.connecting) return
        val url = savedRelayUrl().trim()
        val token = savedToken().trim()
        if (url.isNotEmpty() && token.isNotEmpty()) {
            connect(url, token)
        }
    }

    private fun scheduleReconnectIfEligible() {
        if (userManuallyDisconnected || !appInForeground) return
        if (savedRelayUrl().isBlank() || savedToken().isBlank()) return
        if (reconnectJob?.isActive == true) return
        val delayMs = when (reconnectAttempts) {
            0 -> 3_000L
            1 -> 6_000L
            2 -> 12_000L
            else -> 20_000L
        }
        reconnectAttempts = (reconnectAttempts + 1).coerceAtMost(5)
        reconnectJob = scope.launch {
            delay(delayMs)
            if (!userManuallyDisconnected && appInForeground && !_stateFlow.value.connected && !_stateFlow.value.connecting) {
                autoConnectIfConfigured()
            }
        }
    }

    fun connect(rawUrl: String, rawToken: String) {
        val normalizedUrl = normalizeWsUrl(rawUrl)
        val token = rawToken.trim()
        if (normalizedUrl.isEmpty() || token.isEmpty()) {
            _stateFlow.update { it.copy(statusText = "请填写中枢地址和鉴权密钥") }
            return
        }
        userManuallyDisconnected = false
        reconnectJob?.cancel()
        reconnectJob = null
        vault.putSecret(SecureVault.KEY_REMOTE_HUB_URL, normalizedUrl)
        vault.putSecret(SecureVault.KEY_REMOTE_HUB_TOKEN, token)

        disconnectInternal(keepStatus = true)
        _stateFlow.update {
            it.copy(
                connecting = true,
                connected = false,
                relayUrl = normalizedUrl,
                statusText = "正在连接 $normalizedUrl ..."
            )
        }

        val req = Request.Builder().url(normalizedUrl).build()
        webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val authPayload = buildJsonObject {
                    put("type", "auth")
                    put("role", "controller")
                    put("token", token)
                }
                webSocket.send(authPayload.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleIncomingMessage(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                handleIncomingBinaryH264(bytes.toByteArray())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (this@RemoteDeviceHubManager.webSocket === webSocket) this@RemoteDeviceHubManager.webSocket = null
                failAllPending("连接中断: ${t.message ?: "network error"}")
                _stateFlow.update {
                    it.copy(
                        connecting = false,
                        connected = false,
                        nodes = emptyList(),
                        statusText = "连接中断，将自动重连（${t.message?.take(60) ?: "网络波动"}）"
                    )
                }
                scheduleReconnectIfEligible()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (this@RemoteDeviceHubManager.webSocket === webSocket) this@RemoteDeviceHubManager.webSocket = null
                failAllPending("连接已关闭 ($code)")
                _stateFlow.update {
                    it.copy(
                        connecting = false,
                        connected = false,
                        nodes = emptyList(),
                        statusText = if (code == 4001) "密钥鉴权失败，请检查 Token" else "已断开连接"
                    )
                }
                if (code != 4001 && code != 1000) {
                    scheduleReconnectIfEligible()
                }
            }
        })
    }

    fun disconnect() {
        userManuallyDisconnected = true
        reconnectJob?.cancel()
        reconnectJob = null
        disconnectInternal(keepStatus = false)
    }

    private fun disconnectInternal(keepStatus: Boolean) {
        val ws = webSocket
        webSocket = null
        runCatching { ws?.close(1000, "user_disconnect") }
        failAllPending("已主动断开连接")
        _remoteFrameFlow.value = null
        if (!keepStatus) {
            _stateFlow.update {
                it.copy(
                    connecting = false,
                    connected = false,
                    nodes = emptyList(),
                    activeScreenNodeId = null,
                    statusText = "已断开中枢连接"
                )
            }
        }
    }

    fun selectScreenSource(nodeId: String?, fps: Int = 60) {
        val current = _stateFlow.value
        val validTarget = nodeId?.takeIf { id -> current.nodes.any { it.nodeId == id && it.hasScreen } }
        requestedStreamFps = fps
        _stateFlow.update { it.copy(activeScreenNodeId = validTarget, h264Active = false) }
        if (validTarget == null) {
            _remoteFrameFlow.value = null
            h264Decoder.detachSurface()
        }
        syncStreamSubscription(force = true)
    }

    fun attachH264Surface(surface: android.view.Surface, width: Int, height: Int) {
        h264Decoder.attachSurface(surface, width, height)
        if (_stateFlow.value.activeScreenNodeId != null) {
            syncStreamSubscription(force = true)
        }
    }

    fun detachH264Surface() {
        h264Decoder.detachSurface()
    }

    private fun handleIncomingBinaryH264(raw: ByteArray) {
        if (raw.size < 6 || raw[0] != 0x48.toByte()) return
        val flags = raw[1].toInt() and 0xFF
        val idLen = ((raw[2].toInt() and 0xFF) shl 8) or (raw[3].toInt() and 0xFF)
        if (4 + idLen >= raw.size) return
        val nodeId = String(raw, 4, idLen, Charsets.UTF_8)
        if (_stateFlow.value.activeScreenNodeId != nodeId) return
        val nal = raw.copyOfRange(4 + idLen, raw.size)
        if (!_stateFlow.value.h264Active) {
            _stateFlow.update { it.copy(h264Active = true) }
        }
        h264Decoder.feedNalUnit(
            nalBytes = nal,
            isConfig = (flags and 0x01) != 0,
            isKeyFrame = (flags and 0x02) != 0
        )
    }

    fun setAppForeground(inForeground: Boolean) {
        if (appInForeground == inForeground) return
        appInForeground = inForeground
        if (inForeground) {
            reconnectAttempts = 0
            autoConnectIfConfigured()
        } else {
            reconnectJob?.cancel()
            reconnectJob = null
        }
        syncStreamSubscription(force = false)
    }

    fun setScreenSurfaceVisible(visible: Boolean) {
        if (screenSurfaceVisible == visible) return
        screenSurfaceVisible = visible
        syncStreamSubscription(force = false)
    }

    fun setStreamQuality(quality: String) {
        val q = quality.lowercase()
        _stateFlow.update { it.copy(streamQuality = q) }
        syncStreamSubscription(force = true, forceRestart = true)
    }

    private var p2pClient: WebRtcP2pClient? = null
    private var p2pTargetNodeId: String? = null
    private var p2pFallbackJob: Job? = null
    private var lanWs: WebSocket? = null
    private var lanTargetNodeId: String? = null
    @Volatile
    private var lanOpen: Boolean = false

    private fun closeLanDirect() {
        lanOpen = false
        lanTargetNodeId = null
        runCatching { lanWs?.close(1000, "closed") }
        lanWs = null
    }

    private fun startLanDirect(targetNodeId: String) {
        closeLanDirect()
        val node = _stateFlow.value.nodes.firstOrNull { it.nodeId == targetNodeId } ?: return
        val lanUrl = node.lanUrls.firstOrNull() ?: return
        val token = vault.getSecret(SecureVault.KEY_REMOTE_HUB_TOKEN).orEmpty()
        if (token.isBlank()) return
        lanTargetNodeId = targetNodeId
        val lanHttp = OkHttpClient.Builder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        val req = Request.Builder().url(lanUrl).build()
        lanWs = lanHttp.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (lanWs !== webSocket) { webSocket.close(1000, "stale"); return }
                val auth = buildJsonObject {
                    put("type", "auth")
                    put("token", token)
                    put("quality", _stateFlow.value.streamQuality)
                }
                webSocket.send(auth.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (lanWs !== webSocket) return
                val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                if (obj["type"]?.jsonPrimitive?.content == "lan_ok") {
                    lanOpen = true
                    // Direct LAN won! Close any parallel P2P attempt and stay 100% direct on LAN!
                    closeWebRtcP2p(sendSignal = true)
                    _stateFlow.update { it.copy(p2pActive = true, linkMode = "lan") }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                if (lanWs !== webSocket || !lanOpen) return
                handleIncomingBinaryH264(bytes.toByteArray())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (lanWs === webSocket) {
                    lanOpen = false
                    lanWs = null
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (lanWs === webSocket) {
                    lanOpen = false
                    lanWs = null
                }
            }
        })
    }

    private fun closeWebRtcP2p(sendSignal: Boolean = true) {
        p2pFallbackJob?.cancel()
        p2pFallbackJob = null
        val target = p2pTargetNodeId
        p2pTargetNodeId = null
        p2pClient?.close()
        p2pClient = null
        if (!lanOpen) {
            _stateFlow.update { it.copy(p2pActive = false, linkMode = "connecting") }
        }
        if (sendSignal && !target.isNullOrBlank()) {
            val payload = buildJsonObject {
                put("type", "rtc_close")
                put("node_id", target)
            }
            webSocket?.send(payload.toString())
        }
    }

    private fun startWebRtcP2p(targetNodeId: String) {
        closeWebRtcP2p(sendSignal = true)
        p2pTargetNodeId = targetNodeId
        val client = WebRtcP2pClient(
            appContext = appContext,
            onSendOffer = { sdp ->
                val payload = buildJsonObject {
                    put("type", "rtc_offer")
                    put("node_id", targetNodeId)
                    put("sdp", sdp)
                    put("quality", _stateFlow.value.streamQuality)
                }
                webSocket?.send(payload.toString())
            },
            onSendIce = { cand, sdpMid, sdpMLineIndex ->
                val payload = buildJsonObject {
                    put("type", "rtc_ice")
                    put("node_id", targetNodeId)
                    put("candidate", cand)
                    put("sdpMid", sdpMid)
                    put("sdpMLineIndex", sdpMLineIndex)
                }
                webSocket?.send(payload.toString())
            },
            onH264Nal = { flags, nal ->
                if (lanOpen || _stateFlow.value.activeScreenNodeId != targetNodeId) return@WebRtcP2pClient
                if (!_stateFlow.value.h264Active) {
                    _stateFlow.update { it.copy(h264Active = true) }
                }
                h264Decoder.feedNalUnit(
                    nalBytes = nal,
                    isConfig = (flags and 0x01) != 0,
                    isKeyFrame = (flags and 0x02) != 0
                )
            },
            onP2pStateChanged = { connected ->
                if (lanOpen) return@WebRtcP2pClient
                _stateFlow.update {
                    it.copy(
                        p2pActive = connected,
                        linkMode = if (connected) "p2p" else "connecting"
                    )
                }
                if (connected) {
                    closeLanDirect()
                    // Silence any relay video stream — 0 video bytes cross the cloud server!
                    sendRelayStreamSubscribe("", forceRestart = false)
                }
            }
        )
        p2pClient = client
        client.startOffer()
    }

    private fun sendRelayStreamSubscribe(targetNodeId: String, forceRestart: Boolean) {
        val payload = buildJsonObject {
            put("type", "stream_subscribe")
            put("node_id", targetNodeId)
            put("fps", requestedStreamFps)
            put("codec", "h264")
            put("quality", _stateFlow.value.streamQuality)
            if (forceRestart) put("force_restart", true)
        }
        webSocket?.send(payload.toString())
    }

    private fun syncStreamSubscription(force: Boolean, forceRestart: Boolean = false) {
        val desiredTarget = if (appInForeground && screenSurfaceVisible) {
            _stateFlow.value.activeScreenNodeId.orEmpty()
        } else {
            ""
        }
        if (!force && !forceRestart && desiredTarget == activeSubscribedTarget) return
        activeSubscribedTarget = desiredTarget

        if (desiredTarget.isBlank()) {
            closeLanDirect()
            closeWebRtcP2p(sendSignal = true)
            sendRelayStreamSubscribe("", forceRestart = false)
            return
        }

        // 1. Already on Direct LAN!
        if (lanOpen && lanTargetNodeId == desiredTarget) {
            if (forceRestart) {
                val qMsg = buildJsonObject {
                    put("action", "quality")
                    put("quality", _stateFlow.value.streamQuality)
                }
                lanWs?.send(qMsg.toString())
            } else if (force) {
                lanWs?.send(buildJsonObject { put("action", "keyframe") }.toString())
            }
            return
        }

        // 2. Never kill an in-progress or active P2P handshake when TextureView re-attaches!
        val existingP2p = p2pClient
        if (existingP2p != null && p2pTargetNodeId == desiredTarget && existingP2p.isConnectingOrActive()) {
            if (existingP2p.isP2pActive()) {
                if (forceRestart) {
                    val qMsg = buildJsonObject {
                        put("action", "quality")
                        put("quality", _stateFlow.value.streamQuality)
                    }
                    existingP2p.sendControlJson(qMsg.toString())
                } else if (force) {
                    existingP2p.sendControlJson(buildJsonObject { put("action", "keyframe") }.toString())
                }
            } else if (forceRestart) {
                startLanDirect(desiredTarget)
                startWebRtcP2p(desiredTarget)
            }
            return
        }

        // 3. Direct-Only Race: launch LAN Direct (:8766) + WebRTC UDP P2P in parallel!
        // Whichever direct path connects first wins — NEVER downgrades to slow Cloud Relay!
        _stateFlow.update { it.copy(linkMode = "connecting", p2pActive = false) }
        startLanDirect(desiredTarget)
        startWebRtcP2p(desiredTarget)
    }

    private fun sendFastControl(nodeId: String, action: String, params: JsonObject): Boolean {
        val directPayload = buildJsonObject {
            put("action", action)
            put("params", params)
        }
        if (lanOpen && lanTargetNodeId == nodeId) {
            if (lanWs?.send(directPayload.toString()) == true) return true
        }
        val p2p = p2pClient
        if (p2p != null && p2pTargetNodeId == nodeId && p2p.isControlOpen()) {
            if (p2p.sendControlJson(directPayload.toString())) return true
        }
        val ws = webSocket ?: return false
        if (!_stateFlow.value.connected) return false
        val relayPayload = buildJsonObject {
            put("type", "rpc")
            put("req_id", "q_${System.nanoTime()}")
            put("node_id", nodeId)
            put("action", action)
            put("params", params)
        }
        return ws.send(relayPayload.toString())
    }

    fun sendQuickClick(nodeId: String, normX: Float, normY: Float, button: String = "left", clicks: Int = 1) {
        sendFastControl(
            nodeId = nodeId,
            action = "click",
            params = buildJsonObject {
                put("x", normX.coerceIn(0f, 1f).toDouble())
                put("y", normY.coerceIn(0f, 1f).toDouble())
                put("button", button)
                put("clicks", clicks)
            }
        )
    }

    fun sendQuickType(nodeId: String, text: String, pressEnter: Boolean = false) {
        sendFastControl(
            nodeId = nodeId,
            action = "type",
            params = buildJsonObject {
                put("text", text)
                put("press_enter", pressEnter)
            }
        )
    }

    fun sendQuickHotkey(nodeId: String, keys: List<String>) {
        sendFastControl(
            nodeId = nodeId,
            action = "hotkey",
            params = buildJsonObject {
                put("keys", JsonArray(keys.map { JsonPrimitive(it) }))
            }
        )
    }

    fun sendQuickScroll(nodeId: String, amount: Int, normX: Float? = null, normY: Float? = null) {
        val params = buildJsonObject {
            put("amount", amount)
            if (normX != null && normY != null) {
                put("x", normX.coerceIn(0f, 1f).toDouble())
                put("y", normY.coerceIn(0f, 1f).toDouble())
            }
        }
        sendFastControl(nodeId, "scroll", params)
    }

    fun sendQuickMouseEvent(nodeId: String, action: String, normX: Float, normY: Float) {
        sendFastControl(
            nodeId = nodeId,
            action = action,
            params = buildJsonObject {
                put("x", normX.coerceIn(0f, 1f).toDouble())
                put("y", normY.coerceIn(0f, 1f).toDouble())
            }
        )
    }

    fun sendQuickMouseRelative(nodeId: String, dx: Int, dy: Int) {
        sendFastControl(
            nodeId = nodeId,
            action = "mouse_move_rel",
            params = buildJsonObject {
                put("dx", dx)
                put("dy", dy)
            }
        )
    }

    fun sendQuickCurrentClick(nodeId: String, button: String = "left", clicks: Int = 1) {
        sendFastControl(
            nodeId = nodeId,
            action = "mouse_click_cur",
            params = buildJsonObject {
                put("button", button)
                put("clicks", clicks)
            }
        )
    }

    suspend fun requestRpc(
        nodeId: String,
        action: String,
        params: JsonObject = buildJsonObject {},
        timeoutMs: Long = 35_000L
    ): JsonObject? {
        val ws = webSocket ?: return null
        if (!_stateFlow.value.connected) return null
        val reqId = "rpc_${UUID.randomUUID().toString().take(10)}"
        val deferred = CompletableDeferred<JsonObject>()
        pendingRpc[reqId] = deferred
        val payload = buildJsonObject {
            put("type", "rpc")
            put("req_id", reqId)
            put("node_id", nodeId)
            put("action", action)
            put("params", params)
        }
        if (!ws.send(payload.toString())) {
            pendingRpc.remove(reqId)
            return null
        }
        return withTimeoutOrNull(timeoutMs) { deferred.await() }.also {
            pendingRpc.remove(reqId)
        }
    }

    private fun handleIncomingMessage(raw: String) {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        when (obj["type"]?.jsonPrimitive?.content) {
            "auth_ok" -> {
                reconnectAttempts = 0
                val parsedNodes = parseNodes(obj["nodes"])
                _stateFlow.update {
                    it.copy(
                        connecting = false,
                        connected = true,
                        nodes = parsedNodes,
                        statusText = "已连接中枢 · ${parsedNodes.size} 台设备在线"
                    )
                }
            }
            "auth_error" -> {
                _stateFlow.update {
                    it.copy(
                        connecting = false,
                        connected = false,
                        statusText = "鉴权失败：密钥不匹配"
                    )
                }
            }
            "nodes_update" -> {
                val parsedNodes = parseNodes(obj["nodes"])
                _stateFlow.update { st ->
                    val stillOnline = st.activeScreenNodeId?.takeIf { id -> parsedNodes.any { it.nodeId == id } }
                    if (stillOnline == null && st.activeScreenNodeId != null) {
                        _remoteFrameFlow.value = null
                    }
                    st.copy(
                        nodes = parsedNodes,
                        activeScreenNodeId = stillOnline,
                        statusText = "已连接中枢 · ${parsedNodes.size} 台设备在线"
                    )
                }
            }
            "rpc_result" -> {
                val reqId = obj["req_id"]?.jsonPrimitive?.content ?: return
                pendingRpc.remove(reqId)?.complete(obj)
            }
            "rtc_answer" -> {
                val sdp = obj["sdp"]?.jsonPrimitive?.content ?: return
                p2pClient?.handleAnswer(sdp)
            }
            "rtc_ice" -> {
                val cand = obj["candidate"]?.jsonPrimitive?.content ?: return
                val sdpMid = obj["sdpMid"]?.jsonPrimitive?.content ?: "0"
                val mLine = obj["sdpMLineIndex"]?.jsonPrimitive?.intOrNull ?: 0
                p2pClient?.handleIceCandidate(cand, sdpMid, mLine)
            }
            "rtc_close" -> {
                val fromNode = obj["node_id"]?.jsonPrimitive?.content
                if (fromNode == null || fromNode == p2pTargetNodeId) {
                    closeWebRtcP2p(sendSignal = false)
                }
            }
            "frame" -> {
                val nodeId = obj["node_id"]?.jsonPrimitive?.content ?: return
                if (_stateFlow.value.activeScreenNodeId != nodeId) return
                val b64 = obj["image_b64"]?.jsonPrimitive?.content ?: return
                val w = obj["width"]?.jsonPrimitive?.intOrNull ?: 1920
                val h = obj["height"]?.jsonPrimitive?.intOrNull ?: 1080
                runCatching {
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        _remoteFrameFlow.value = bmp
                        if (_stateFlow.value.frameWidth != w || _stateFlow.value.frameHeight != h) {
                            _stateFlow.update { it.copy(frameWidth = w, frameHeight = h) }
                        }
                    }
                }
            }
        }
    }

    private fun parseNodes(el: kotlinx.serialization.json.JsonElement?): List<RemoteNodeInfo> {
        val arr = runCatching { el?.jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { item ->
            runCatching {
                val o = item.jsonObject
                RemoteNodeInfo(
                    nodeId = o["node_id"]?.jsonPrimitive?.content.orEmpty(),
                    name = o["name"]?.jsonPrimitive?.content.orEmpty(),
                    os = o["os"]?.jsonPrimitive?.content.orEmpty(),
                    hasScreen = o["has_screen"]?.jsonPrimitive?.booleanOrNull ?: false,
                    width = o["width"]?.jsonPrimitive?.intOrNull ?: 0,
                    height = o["height"]?.jsonPrimitive?.intOrNull ?: 0,
                    capabilities = o["capabilities"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                    lanUrls = o["lan_urls"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                    online = o["online"]?.jsonPrimitive?.booleanOrNull ?: true
                )
            }.getOrNull()?.takeIf { it.nodeId.isNotBlank() }
        }
    }

    private fun failAllPending(reason: String) {
        val err = buildJsonObject {
            put("success", false)
            put("output", reason)
        }
        pendingRpc.values.forEach { it.complete(err) }
        pendingRpc.clear()
    }

    companion object {
        fun normalizeWsUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return when {
                trimmed.startsWith("ws://", ignoreCase = true) ||
                    trimmed.startsWith("wss://", ignoreCase = true) -> trimmed
                trimmed.startsWith("https://", ignoreCase = true) -> "wss://" + trimmed.removePrefix("https://")
                trimmed.startsWith("http://", ignoreCase = true) -> "ws://" + trimmed.removePrefix("http://")
                else -> "ws://$trimmed"
            }
        }
    }
}

/**
 * 6 AI Tools exposing connected Cloud Linux Server & Home Windows PC to the Agent Loop.
 */
object RemoteDeviceTools {
    fun createAll(hub: RemoteDeviceHubManager): List<AgentTool> = listOf(
        object : AgentTool {
            override val name = "remote_list_nodes"
            override val category = "remote_devices"
            override val description = "列出当前通过云中枢互联在线的远程设备（如家里 Windows 电脑、Linux 云服务器）及其分辨率与支持能力。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {})
            }
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR, SubAgentRole.APK_BUILDER)

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val st = hub.stateFlow.value
                if (!st.connected) {
                    return ToolOutput(false, "未连接到多端设备中枢（状态：${st.statusText}）。请先在「设置 → 多端设备互联」中连接云中枢。")
                }
                if (st.nodes.isEmpty()) {
                    return ToolOutput(true, "已连接中枢，但当前暂无在线节点。")
                }
                val text = buildString {
                    appendLine("当前在线互联设备（${st.nodes.size} 台）：")
                    st.nodes.forEach { n ->
                        appendLine("- node_id=`${n.nodeId}` | 名称=${n.name} | 系统=${n.os} | 桌面画面=${if (n.hasScreen) "${n.width}x${n.height}" else "无(命令行)"} | 能力=${n.capabilities.joinToString(",")}")
                    }
                }
                return ToolOutput(true, text.trim())
            }
        },
        object : AgentTool {
            override val name = "remote_shell_exec"
            override val category = "remote_devices"
            override val description = "在指定的远程设备（Linux 云服务器或家里 Windows 主机 PowerShell）上执行 Shell 命令并返回输出结果。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string"); put("description", "目标设备 node_id，如 home-pc 或 cloud-linux") })
                    put("command", buildJsonObject { put("type", "string"); put("description", "要执行的 Shell / PowerShell 命令") })
                    put("timeout_sec", buildJsonObject { put("type", "integer"); put("description", "超时秒数，默认 30") })
                })
                put("required", buildJsonArray { add(JsonPrimitive("node_id")); add(JsonPrimitive("command")) })
            }
            override val riskLevel = RiskLevel.HIGH_RISK
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.APK_BUILDER)

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val cmd = args.optString("command")
                val timeout = args.optInt("timeout_sec", 30)
                val res = hub.requestRpc(
                    nodeId = nodeId,
                    action = "shell_exec",
                    params = buildJsonObject {
                        put("command", cmd)
                        put("timeout_sec", timeout)
                    },
                    timeoutMs = (timeout + 10) * 1000L
                ) ?: return ToolOutput(false, "远程执行超时或中枢未连接（node=$nodeId）")
                val ok = res["success"]?.jsonPrimitive?.booleanOrNull ?: false
                val out = res["output"]?.jsonPrimitive?.content.orEmpty()
                return ToolOutput(ok, "[node=$nodeId]\n$out".trim())
            }
        },
        object : AgentTool {
            override val name = "remote_desktop_screenshot"
            override val category = "remote_devices"
            override val description = "实时截取家里 Windows 电脑的当前桌面画面并传给多模态视觉模型查看，同时可将手机虚拟屏切到该电脑画面。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string"); put("description", "带桌面的设备 node_id，如 home-pc") })
                })
                put("required", buildJsonArray { add(JsonPrimitive("node_id")) })
            }
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val res = hub.requestRpc(nodeId, "screenshot", timeoutMs = 15_000L)
                    ?: return ToolOutput(false, "截图超时或中枢未连接（node=$nodeId）")
                val ok = res["success"]?.jsonPrimitive?.booleanOrNull ?: false
                val b64 = res["image_b64"]?.jsonPrimitive?.content.orEmpty()
                val out = res["output"]?.jsonPrimitive?.content.orEmpty()
                if (!ok || b64.isBlank()) return ToolOutput(false, "远程截图失败：$out")
                return ToolOutput(
                    success = true,
                    text = "已获取 `$nodeId` 实时桌面画面（$out）。坐标系为归一化 0.0~1.0。",
                    attachedImages = listOf(ImageInlinePayload("image/jpeg", b64))
                )
            }
        },
        object : AgentTool {
            override val name = "remote_desktop_click"
            override val category = "remote_devices"
            override val description = "在远程 Windows 电脑桌面上按归一化坐标 (x, y in 0.0..1.0) 执行鼠标单击、双击或右键点击。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string") })
                    put("x", buildJsonObject { put("type", "number"); put("description", "水平归一化坐标 0.0(左)~1.0(右)") })
                    put("y", buildJsonObject { put("type", "number"); put("description", "垂直归一化坐标 0.0(上)~1.0(下)") })
                    put("button", buildJsonObject { put("type", "string"); put("description", "left 或 right，默认 left") })
                    put("clicks", buildJsonObject { put("type", "integer"); put("description", "1=单击，2=双击") })
                })
                put("required", buildJsonArray { add(JsonPrimitive("node_id")); add(JsonPrimitive("x")); add(JsonPrimitive("y")) })
            }
            override val riskLevel = RiskLevel.MODERATE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val res = hub.requestRpc(
                    nodeId = nodeId,
                    action = "click",
                    params = buildJsonObject {
                        put("x", args["x"]?.jsonPrimitive?.doubleOrNull ?: 0.5)
                        put("y", args["y"]?.jsonPrimitive?.doubleOrNull ?: 0.5)
                        put("button", args.optString("button", "left"))
                        put("clicks", args.optInt("clicks", 1))
                    },
                    timeoutMs = 10_000L
                ) ?: return ToolOutput(false, "远程点击超时或未连接")
                return ToolOutput(
                    res["success"]?.jsonPrimitive?.booleanOrNull ?: false,
                    res["output"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        },
        object : AgentTool {
            override val name = "remote_desktop_type"
            override val category = "remote_devices"
            override val description = "在远程 Windows 电脑当前焦点处输入中英文文本（支持自动回车）或触发快捷键组合（如 ctrl+c、alt+tab）。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string") })
                    put("text", buildJsonObject { put("type", "string"); put("description", "要输入的中英文文本") })
                    put("press_enter", buildJsonObject { put("type", "boolean"); put("description", "输入后是否按回车") })
                    put("hotkey", buildJsonObject { put("type", "string"); put("description", "可选快捷键，如 ctrl+s 或 alt+tab") })
                })
                put("required", buildJsonArray { add(JsonPrimitive("node_id")) })
            }
            override val riskLevel = RiskLevel.MODERATE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val hotkey = args.optString("hotkey")
                val res = if (hotkey.isNotBlank()) {
                    hub.requestRpc(
                        nodeId = nodeId,
                        action = "hotkey",
                        params = buildJsonObject { put("keys", hotkey) },
                        timeoutMs = 10_000L
                    )
                } else {
                    hub.requestRpc(
                        nodeId = nodeId,
                        action = "type",
                        params = buildJsonObject {
                            put("text", args.optString("text"))
                            put("press_enter", args["press_enter"]?.jsonPrimitive?.booleanOrNull ?: false)
                        },
                        timeoutMs = 10_000L
                    )
                } ?: return ToolOutput(false, "远程输入超时或未连接")
                return ToolOutput(
                    res["success"]?.jsonPrimitive?.booleanOrNull ?: false,
                    res["output"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        },
        object : AgentTool {
            override val name = "remote_desktop_scroll"
            override val category = "remote_devices"
            override val description = "在远程 Windows 电脑当前鼠标位置滚动页面（负数向下滚，正数向上滚）。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string") })
                    put("amount", buildJsonObject { put("type", "integer"); put("description", "滚动量，如 -400 向下滚，400 向上滚") })
                })
                put("required", buildJsonArray { add(JsonPrimitive("node_id")) })
            }
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val res = hub.requestRpc(
                    nodeId = nodeId,
                    action = "scroll",
                    params = buildJsonObject { put("amount", args.optInt("amount", -400)) },
                    timeoutMs = 10_000L
                ) ?: return ToolOutput(false, "远程滚动超时或未连接")
                return ToolOutput(
                    res["success"]?.jsonPrimitive?.booleanOrNull ?: false,
                    res["output"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        },
        object : AgentTool {
            override val name = "remote_file_read"
            override val category = "remote_devices"
            override val description = "按行号精准读取远程 Windows 电脑或云服务器上的代码/日志文件（无需拼 Shell 命令）。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string"); put("description", "节点 ID，如 home-pc 或 cloud-linux") })
                    put("path", buildJsonObject { put("type", "string"); put("description", "远程文件绝对路径，如 d:/AI/Mobile Agent/README.md") })
                    put("start_line", buildJsonObject { put("type", "integer"); put("description", "起始行号（从 1 开始），默认 1") })
                    put("end_line", buildJsonObject { put("type", "integer"); put("description", "结束行号，默认读 200 行") })
                })
                put("required", buildJsonArray { add(JsonPrimitive("node_id")); add(JsonPrimitive("path")) })
            }
            override val riskLevel = RiskLevel.SAFE

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val res = hub.requestRpc(
                    nodeId = nodeId,
                    action = "file_read",
                    params = buildJsonObject {
                        put("path", args.optString("path"))
                        put("start_line", args.optInt("start_line", 1))
                        put("end_line", args.optInt("end_line", args.optInt("start_line", 1) + 199))
                    },
                    timeoutMs = 15_000L
                ) ?: return ToolOutput(false, "远程读取文件超时或未连接")
                return ToolOutput(
                    res["success"]?.jsonPrimitive?.booleanOrNull ?: false,
                    res["output"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        },
        object : AgentTool {
            override val name = "remote_file_edit"
            override val category = "remote_devices"
            override val description = "对远程 Windows 电脑上的代码/配置文件执行外科手术式精准局部替换（零 PowerShell 转义问题，无需重写整个文件）。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string"); put("description", "节点 ID，如 home-pc") })
                    put("path", buildJsonObject { put("type", "string"); put("description", "远程文件绝对路径") })
                    put("target", buildJsonObject { put("type", "string"); put("description", "待替换的精确原始文本块") })
                    put("replacement", buildJsonObject { put("type", "string"); put("description", "替换后的新文本块") })
                    put("replace_all", buildJsonObject { put("type", "boolean"); put("description", "是否替换全部匹配项，默认 false") })
                })
                put("required", buildJsonArray {
                    add(JsonPrimitive("node_id"))
                    add(JsonPrimitive("path"))
                    add(JsonPrimitive("target"))
                    add(JsonPrimitive("replacement"))
                })
            }
            override val riskLevel = RiskLevel.MODERATE

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val res = hub.requestRpc(
                    nodeId = nodeId,
                    action = "file_edit",
                    params = buildJsonObject {
                        put("path", args.optString("path"))
                        put("target", args["target"]?.jsonPrimitive?.content.orEmpty())
                        put("replacement", args["replacement"]?.jsonPrimitive?.content.orEmpty())
                        put("replace_all", args["replace_all"]?.jsonPrimitive?.booleanOrNull ?: false)
                    },
                    timeoutMs = 15_000L
                ) ?: return ToolOutput(false, "远程编辑文件超时或未连接")
                return ToolOutput(
                    res["success"]?.jsonPrimitive?.booleanOrNull ?: false,
                    res["output"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        },
        object : AgentTool {
            override val name = "remote_grep_search"
            override val category = "remote_devices"
            override val description = "在远程 Windows 电脑的指定项目目录内跨文件极速搜索代码符号、报错关键词或正则表达式。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string"); put("description", "节点 ID，如 home-pc") })
                    put("path", buildJsonObject { put("type", "string"); put("description", "要搜索的远程目录或文件路径，如 d:/AI/Mobile Agent") })
                    put("query", buildJsonObject { put("type", "string"); put("description", "搜索关键词或正则表达式") })
                    put("regex", buildJsonObject { put("type", "boolean"); put("description", "是否正则匹配，默认 false") })
                    put("max_results", buildJsonObject { put("type", "integer"); put("description", "最大返回条数，默认 40") })
                })
                put("required", buildJsonArray {
                    add(JsonPrimitive("node_id"))
                    add(JsonPrimitive("path"))
                    add(JsonPrimitive("query"))
                })
            }
            override val riskLevel = RiskLevel.SAFE

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val res = hub.requestRpc(
                    nodeId = nodeId,
                    action = "grep_search",
                    params = buildJsonObject {
                        put("path", args.optString("path"))
                        put("query", args.optString("query"))
                        put("regex", args["regex"]?.jsonPrimitive?.booleanOrNull ?: false)
                        put("max_results", args.optInt("max_results", 40))
                    },
                    timeoutMs = 20_000L
                ) ?: return ToolOutput(false, "远程代码搜索超时或未连接")
                return ToolOutput(
                    res["success"]?.jsonPrimitive?.booleanOrNull ?: false,
                    res["output"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        },
        object : AgentTool {
            override val name = "remote_file_write"
            override val category = "remote_devices"
            override val description = "在远程 Windows 电脑上新建或完整覆写文本/代码/配置文件（自动创建父目录，零 PowerShell 转义问题）。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string"); put("description", "节点 ID，如 home-pc") })
                    put("path", buildJsonObject { put("type", "string"); put("description", "远程文件绝对路径，如 d:/AI/project/notes.md") })
                    put("content", buildJsonObject { put("type", "string"); put("description", "完整 UTF-8 文件内容") })
                })
                put("required", buildJsonArray {
                    add(JsonPrimitive("node_id"))
                    add(JsonPrimitive("path"))
                    add(JsonPrimitive("content"))
                })
            }
            override val riskLevel = RiskLevel.MODERATE

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val res = hub.requestRpc(
                    nodeId = nodeId,
                    action = "file_write",
                    params = buildJsonObject {
                        put("path", args.optString("path"))
                        put("content", args["content"]?.jsonPrimitive?.content.orEmpty())
                    },
                    timeoutMs = 15_000L
                ) ?: return ToolOutput(false, "远程写入文件超时或未连接")
                return ToolOutput(
                    res["success"]?.jsonPrimitive?.booleanOrNull ?: false,
                    res["output"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        },
        object : AgentTool {
            override val name = "remote_file_delete"
            override val category = "remote_devices"
            override val description = "删除远程 Windows 电脑上的文件或目录（默认安全移入同级 `_pf_trash/` 回收站；传 permanent=true 彻底删除）。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string"); put("description", "节点 ID，如 home-pc") })
                    put("path", buildJsonObject { put("type", "string"); put("description", "待删除的远程文件或目录绝对路径") })
                    put("permanent", buildJsonObject { put("type", "boolean"); put("description", "是否彻底删除，默认 false（安全移入 _pf_trash）") })
                })
                put("required", buildJsonArray {
                    add(JsonPrimitive("node_id"))
                    add(JsonPrimitive("path"))
                })
            }
            override val riskLevel = RiskLevel.MODERATE

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val res = hub.requestRpc(
                    nodeId = nodeId,
                    action = "file_delete",
                    params = buildJsonObject {
                        put("path", args.optString("path"))
                        put("permanent", args["permanent"]?.jsonPrimitive?.booleanOrNull ?: false)
                    },
                    timeoutMs = 15_000L
                ) ?: return ToolOutput(false, "远程删除文件超时或未连接")
                return ToolOutput(
                    res["success"]?.jsonPrimitive?.booleanOrNull ?: false,
                    res["output"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        },
        object : AgentTool {
            override val name = "remote_desktop_hotkey"
            override val category = "remote_devices"
            override val description = "向远程 Windows 电脑发送系统/应用组合快捷键（如 ctrl+c、ctrl+v、ctrl+s、alt+tab、ctrl+shift+s、enter、esc）。"
            override val parametersSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("node_id", buildJsonObject { put("type", "string"); put("description", "节点 ID，如 home-pc") })
                    put("keys", buildJsonObject { put("type", "string"); put("description", "快捷键组合，用 + 连接，如 ctrl+s、alt+tab、ctrl+w、enter") })
                })
                put("required", buildJsonArray {
                    add(JsonPrimitive("node_id"))
                    add(JsonPrimitive("keys"))
                })
            }
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val nodeId = args.optString("node_id")
                val keys = args.optString("keys")
                if (keys.isBlank()) return ToolOutput(false, "请提供 keys 参数，如 ctrl+s")
                val res = hub.requestRpc(
                    nodeId = nodeId,
                    action = "hotkey",
                    params = buildJsonObject { put("keys", keys) },
                    timeoutMs = 10_000L
                ) ?: return ToolOutput(false, "远程快捷键超时或未连接")
                return ToolOutput(
                    res["success"]?.jsonPrimitive?.booleanOrNull ?: false,
                    res["output"]?.jsonPrimitive?.content.orEmpty()
                )
            }
        }
    )
}
