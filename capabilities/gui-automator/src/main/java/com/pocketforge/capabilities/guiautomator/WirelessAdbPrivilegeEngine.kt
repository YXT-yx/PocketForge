package com.pocketforge.capabilities.guiautomator

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit

enum class WirelessAdbPhase {
    IDLE,
    WATCHING_MDNS,
    PAIRING_NEEDED,
    CONNECTING,
    ELEVATED
}

data class WirelessAdbState(
    val phase: WirelessAdbPhase = WirelessAdbPhase.IDLE,
    val hasPairedBefore: Boolean = false,
    val connectHost: String = "127.0.0.1",
    val connectPort: Int = -1,
    val pairingHost: String = "127.0.0.1",
    val pairingPort: Int = -1,
    val statusDetail: String = "开启无线调试后可自动握手提权（首次需配对一次）"
)

/**
 * Built-in Android 11+ Wireless Debugging Auto-Elevation Engine:
 * 1. Continuously watches Android `NsdManager` (`_adb-tls-connect._tcp`) and `adb_wifi_enabled` toggle.
 * 2. Once paired a single time, EVERY future time the user turns ON Wireless Debugging,
 *    it automatically discovers the random port, completes TLSv1.3 ADB handshake in <1s,
 *    grants PocketForge UID 2000 (`shell`) privileges, AND auto-starts Shizuku if installed!
 * 3. Provides a Shizuku-style Notification `RemoteInput` pairing bar so the user can enter the 6-digit
 *    pairing code right from the notification shade without closing System Settings' pairing dialog.
 */
object WirelessAdbPrivilegeEngine {

    const val ACTION_PAIRING_CODE_REPLY = "com.pocketforge.agent.ACTION_WIRELESS_ADB_PAIR"
    const val KEY_PAIRING_CODE_TEXT = "wireless_adb_pairing_code"
    private const val PAIRING_CHANNEL_ID = "pocketforge_wireless_adb_pair"
    private const val PAIRING_NOTIF_ID = 2088

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var appCtx: Context? = null
    private var connManager: PocketForgeAdbManager? = null
    private var tlsConnectMdns: AdbMdns? = null
    private var tlsPairingMdns: AdbMdns? = null
    private var wifiAdbObserverRegistered = false

    @Volatile
    var autoElevateEnabled: Boolean = true

    private val _stateFlow = MutableStateFlow(WirelessAdbState())
    val stateFlow: StateFlow<WirelessAdbState> = _stateFlow.asStateFlow()

    fun initializeAndWatch(context: Context, autoEnabled: Boolean = true) {
        val ctx = context.applicationContext
        appCtx = ctx
        autoElevateEnabled = autoEnabled
        val pairedFile = File(ctx.noBackupFilesDir, "wireless_adb_paired.flag")
        _stateFlow.update {
            it.copy(
                hasPairedBefore = pairedFile.exists(),
                phase = if (autoEnabled) WirelessAdbPhase.WATCHING_MDNS else WirelessAdbPhase.IDLE,
                statusDetail = if (pairedFile.exists()) {
                    "已完成证书绑定 · 打开系统「无线调试」即自动无感提权"
                } else {
                    "首次使用请点「通知栏配对」完成一次 6 位码绑定，此后开启无线调试即自动提权"
                }
            )
        }
        registerWirelessAdbSettingObserver(ctx)
        if (autoEnabled) {
            startMdnsConnectWatcher(ctx)
            scope.launch {
                delay(1_800)
                if (!isConnected()) {
                    tryAutoElevateSilently()
                }
            }
        }
    }

    fun isConnected(): Boolean = runCatching {
        connManager?.isConnected == true
    }.getOrDefault(false)

    private fun getOrCreateManager(ctx: Context): PocketForgeAdbManager {
        connManager?.let { return it }
        return synchronized(this) {
            connManager ?: PocketForgeAdbManager(ctx).also { connManager = it }
        }
    }

    private fun registerWirelessAdbSettingObserver(ctx: Context) {
        if (wifiAdbObserverRegistered) return
        runCatching {
            val uri = Settings.Global.getUriFor("adb_wifi_enabled")
            ctx.contentResolver.registerContentObserver(
                uri,
                false,
                object : ContentObserver(mainHandler) {
                    override fun onChange(selfChange: Boolean) {
                        super.onChange(selfChange)
                        if (!autoElevateEnabled) return
                        val enabled = runCatching {
                            Settings.Global.getInt(ctx.contentResolver, "adb_wifi_enabled", 0) == 1
                        }.getOrDefault(false)
                        if (enabled) {
                            _stateFlow.update {
                                it.copy(
                                    phase = WirelessAdbPhase.CONNECTING,
                                    statusDetail = "检测到「无线调试」已打开，正在自动连接提权..."
                                )
                            }
                            startMdnsConnectWatcher(ctx)
                            scope.launch {
                                delay(450)
                                tryAutoElevateSilently()
                            }
                        } else {
                            scope.launch {
                                runCatching { connManager?.disconnect() }
                                _stateFlow.update {
                                    it.copy(
                                        phase = WirelessAdbPhase.WATCHING_MDNS,
                                        connectPort = -1,
                                        statusDetail = "无线调试已关闭 · 重新打开无线调试时将自动恢复提权"
                                    )
                                }
                                ShizukuPrivilegeBridge.refreshStatus(false)
                            }
                        }
                    }
                }
            )
            wifiAdbObserverRegistered = true
        }
    }

    @Synchronized
    fun startMdnsConnectWatcher(ctx: Context) {
        runCatching { tlsConnectMdns?.stop() }
        val mdns = AdbMdns(ctx, AdbMdns.SERVICE_TYPE_TLS_CONNECT) { hostAddr, port ->
            if (port > 0) {
                val host = hostAddr?.hostAddress?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
                _stateFlow.update { it.copy(connectHost = host, connectPort = port) }
                if (autoElevateEnabled) {
                    scope.launch { connectToDiscoveredTls(host, port) }
                }
            }
        }
        runCatching { mdns.start() }
        tlsConnectMdns = mdns
    }

    @Synchronized
    fun startMdnsPairingWatcher(ctx: Context, onUpdateNotification: Boolean = false) {
        runCatching { tlsPairingMdns?.stop() }
        val mdns = AdbMdns(ctx, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { hostAddr, port ->
            if (port > 0) {
                val host = hostAddr?.hostAddress?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
                _stateFlow.update {
                    it.copy(
                        pairingHost = host,
                        pairingPort = port,
                        statusDetail = "已锁定无线配对端口 $port · 请输入 6 位配对码"
                    )
                }
                if (onUpdateNotification) {
                    postPairingInputNotification(ctx, port)
                }
            }
        }
        runCatching { mdns.start() }
        tlsPairingMdns = mdns
    }

    suspend fun tryAutoElevateSilently(): Boolean = connectMutex.withLock {
        val ctx = appCtx ?: return false
        if (isConnected()) return true
        val mgr = getOrCreateManager(ctx)

        val knownPort = _stateFlow.value.connectPort
        val knownHost = _stateFlow.value.connectHost
        return runCatching {
            val ok = if (knownPort > 0) {
                mgr.connect(knownHost, knownPort)
            } else {
                mgr.autoConnect(ctx, 4_500L)
            }
            if (ok && mgr.isConnected) {
                onElevatedSuccessfully(ctx, knownHost, mgrPortLabel(knownPort))
                true
            } else false
        }.onFailure { err ->
            if (err is AdbPairingRequiredException) {
                _stateFlow.update {
                    it.copy(
                        phase = WirelessAdbPhase.PAIRING_NEEDED,
                        statusDetail = "已检测到无线调试开启，请完成首次 6 位配对码绑定（仅需一次）"
                    )
                }
            }
        }.getOrDefault(false)
    }

    private suspend fun connectToDiscoveredTls(host: String, port: Int): Boolean = connectMutex.withLock {
        val ctx = appCtx ?: return false
        val mgr = getOrCreateManager(ctx)
        if (mgr.isConnected) {
            onElevatedSuccessfully(ctx, host, port.toString())
            return true
        }
        _stateFlow.update {
            it.copy(
                phase = WirelessAdbPhase.CONNECTING,
                statusDetail = "发现无线调试 ($host:$port)，正在自动握手提权..."
            )
        }
        return try {
            val ok = mgr.connect(host, port)
            if (ok && mgr.isConnected) {
                onElevatedSuccessfully(ctx, host, port.toString())
                true
            } else {
                false
            }
        } catch (_: AdbPairingRequiredException) {
            _stateFlow.update {
                it.copy(
                    phase = WirelessAdbPhase.PAIRING_NEEDED,
                    statusDetail = "发现无线调试端口 $port · 首次使用请完成一次 6 位码配对"
                )
            }
            false
        } catch (t: Throwable) {
            _stateFlow.update {
                it.copy(
                    phase = WirelessAdbPhase.WATCHING_MDNS,
                    statusDetail = "自动连接等待中: ${t.message ?: "请确认无线调试已开启"}"
                )
            }
            false
        }
    }

    private fun mgrPortLabel(port: Int): String = if (port > 0) port.toString() else "TLS"

    private suspend fun onElevatedSuccessfully(ctx: Context, host: String, portLabel: String) {
        runCatching {
            File(ctx.noBackupFilesDir, "wireless_adb_paired.flag").writeText("paired_ok")
        }
        _stateFlow.update {
            it.copy(
                phase = WirelessAdbPhase.ELEVATED,
                hasPairedBefore = true,
                statusDetail = "无线调试自动提权已生效 ($host:$portLabel · UID 2000)"
            )
        }
        // Also auto-bootstrap external Shizuku server if user has Shizuku installed on device!
        bootstrapExternalShizukuIfInstalled(ctx)
        ShizukuPrivilegeBridge.refreshStatus(allowAutoPrompt = autoElevateEnabled)
    }

    private suspend fun bootstrapExternalShizukuIfInstalled(ctx: Context) {
        if (runCatching { rikka.shizuku.Shizuku.pingBinder() }.getOrDefault(false)) {
            requestShizukuAppPermissionIfNeeded()
            return
        }
        val appInfo = runCatching {
            ctx.packageManager.getApplicationInfo("moe.shizuku.privileged.api", 0)
        }.getOrNull() ?: return

        // Shizuku 13.x bundles `shizuku_starter` at `<nativeLibraryDir>/libshizuku.so` —
        // it daemonizes `shizuku_server` on its own and exits 0 in ~50ms (must NOT background with `&`!)
        val libShizuku = File(appInfo.nativeLibraryDir, "libshizuku.so")
        val cmd = if (libShizuku.exists()) {
            "\"${libShizuku.absolutePath}\""
        } else {
            "if [ -f /sdcard/Android/data/moe.shizuku.privileged.api/start.sh ]; then " +
                "sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh; fi"
        }

        runCatching {
            execShellInternal(cmd, timeoutMs = 4_000L)
            // Poll up to 2 seconds for shizuku_server binder to come online
            repeat(8) {
                delay(250)
                if (runCatching { rikka.shizuku.Shizuku.pingBinder() }.getOrDefault(false)) {
                    requestShizukuAppPermissionIfNeeded()
                    return@runCatching
                }
            }
        }
    }

    private fun requestShizukuAppPermissionIfNeeded() {
        if (!autoElevateEnabled) return
        mainHandler.post {
            runCatching {
                if (rikka.shizuku.Shizuku.pingBinder() &&
                    rikka.shizuku.Shizuku.checkSelfPermission() != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    rikka.shizuku.Shizuku.requestPermission(1001)
                }
            }
        }
    }

    /**
     * Pairs once using the 6-digit Wireless Debugging pairing code, then immediately auto-connects & elevates!
     */
    suspend fun pairWithSixDigitCode(
        context: Context,
        rawCode: String,
        manualPort: Int = -1
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        appCtx = ctx
        val cleanCode = rawCode.trim().filter { it.isDigit() }
        if (cleanCode.length != 6) {
            return@withContext (false to "请输入完整的 6 位数字配对码")
        }

        val host = _stateFlow.value.pairingHost.ifBlank { "127.0.0.1" }
        var port = if (manualPort > 0) manualPort else _stateFlow.value.pairingPort

        if (port <= 0) {
            startMdnsPairingWatcher(ctx, onUpdateNotification = false)
            repeat(12) {
                port = _stateFlow.value.pairingPort
                if (port > 0) return@repeat
                delay(300)
            }
        }
        if (port <= 0) {
            return@withContext (false to "未自动搜索到配对端口：请先在系统「无线调试」页面点开「使用配对码配对设备」弹窗（也可手动填写配对端口）")
        }

        val mgr = getOrCreateManager(ctx)
        val pairedOk = runCatching { mgr.pair(host, port, cleanCode) }.getOrElse { e ->
            return@withContext (false to "配对失败: ${e.message}")
        }
        if (!pairedOk) {
            return@withContext (false to "配对码校验未通过，请确认配对码与端口未过期")
        }

        runCatching { File(ctx.noBackupFilesDir, "wireless_adb_paired.flag").writeText("paired_ok") }
        runCatching { tlsPairingMdns?.stop() }
        startMdnsConnectWatcher(ctx)
        delay(500)
        val connected = tryAutoElevateSilently()
        if (connected) {
            true to "配对并自动提权成功！今后每次打开「无线调试」都会在 1 秒内全自动无感提权。"
        } else {
            true to "配对成功！正在连接无线调试主端口，请保持「无线调试」处于开启状态。"
        }
    }

    /**
     * Executes a shell command directly over the built-in Wireless ADB TLS stream (`UID 2000`).
     * Handles `libadb-android` EOF (`IOException("Stream closed.")`), sentinel early-exit, stdin `/dev/null`,
     * and a strict 12s watchdog timeout so no command can ever hang the Agent loop!
     */
    suspend fun executeShell(command: String, timeoutMs: Long = 12_000L): Pair<Int, String> = withContext(Dispatchers.IO) {
        if (!isConnected()) {
            val reconnected = tryAutoElevateSilently()
            if (!reconnected) return@withContext (-1 to "无线调试特权通道未连接")
        }
        execShellInternal(command, timeoutMs)
    }

    private suspend fun execShellInternal(command: String, timeoutMs: Long = 12_000L): Pair<Int, String> {
        val mgr = connManager ?: return (-1 to "ADB 管理器未初始化")
        val marker = "__PF_EXIT_CODE:"
        val wrapped = "( $command ) </dev/null 2>&1; printf '\\n$marker%d__' $?"

        val stream = runCatching { mgr.openStream("shell:$wrapped") }.getOrElse { e ->
            // Reconnect once if socket went stale
            val retryOk = tryAutoElevateSilently()
            if (!retryOk) return (-1 to "无线调试通道重连失败: ${e.message}")
            runCatching { getOrCreateManager(appCtx!!).openStream("shell:$wrapped") }.getOrElse { e2 ->
                return (-1 to "打开无线调试 Shell 流失败: ${e2.message}")
            }
        }

        val baos = ByteArrayOutputStream()
        val finishedInTime = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.IO) {
                try {
                    val input = stream.openInputStream()
                    val buf = ByteArray(4096)
                    while (!stream.isClosed) {
                        val n = try {
                            input.read(buf)
                        } catch (ioe: IOException) {
                            // IMPORTANT: libadb-android throws IOException("Stream closed.") on normal ADB CLSE EOF!
                            if (ioe.message?.contains("Stream closed", ignoreCase = true) == true) {
                                -1
                            } else {
                                throw ioe
                            }
                        }
                        if (n <= 0) break
                        baos.write(buf, 0, n)

                        // Break immediately as soon as our exit-code sentinel arrives (prevents hanging on background FDs!)
                        val soFar = baos.toString(Charsets.UTF_8.name())
                        val idx = soFar.lastIndexOf(marker)
                        if (idx >= 0 && soFar.indexOf("__", idx + marker.length) > idx) {
                            break
                        }
                    }
                    true
                } catch (_: IOException) {
                    baos.size() > 0
                }
            }
        }

        runCatching { stream.close() }

        val rawOut = baos.toString(Charsets.UTF_8.name())
        if (finishedInTime == null && rawOut.isBlank()) {
            return (-1 to "命令执行超时 (${timeoutMs / 1000}s，如果是持续输出命令如 logcat 请加上 -d -t 参数)")
        }

        val markerIdx = rawOut.lastIndexOf(marker)
        return if (markerIdx >= 0) {
            val body = rawOut.substring(0, markerIdx).trim()
            val tail = rawOut.substring(markerIdx + marker.length)
            val code = tail.substringBefore("__").trim().toIntOrNull() ?: 0
            code to body
        } else {
            0 to rawOut.trim()
        }
    }

    /**
     * Starts mDNS pairing discovery, posts a high-priority Notification with inline 6-digit `RemoteInput`,
     * and opens Android Developer Options so the user never has to switch apps while pairing!
     */
    fun startNotificationPairingFlow(context: Context): String {
        val ctx = context.applicationContext
        appCtx = ctx
        ensureNotificationChannel(ctx)
        startMdnsPairingWatcher(ctx, onUpdateNotification = true)
        postPairingInputNotification(ctx, _stateFlow.value.pairingPort)
        runCatching {
            val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(devIntent)
        }
        return "已发送配对通知并打开开发者选项：进入「无线调试 -> 使用配对码配对设备」后，直接下拉通知栏输入 6 位配对码即可！"
    }

    private fun ensureNotificationChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            PAIRING_CHANNEL_ID,
            "无线调试免切屏配对与提权",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "用于在系统无线调试界面直接下拉通知栏输入 6 位配对码"
        }
        nm.createNotificationChannel(ch)
    }

    internal fun postPairingInputNotification(ctx: Context, discoveredPort: Int) {
        ensureNotificationChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return

        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE_TEXT)
            .setLabel("输入 6 位无线调试配对码")
            .build()

        val replyIntent = Intent(ACTION_PAIRING_CODE_REPLY).apply {
            setClass(ctx, WirelessAdbPairingReceiver::class.java)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val replyPi = PendingIntent.getBroadcast(ctx, 2089, replyIntent, piFlags)

        val action = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "填入 6 位配对码",
            replyPi
        ).addRemoteInput(remoteInput).build()

        val title = if (discoveredPort > 0) {
            "已自动锁定配对端口 $discoveredPort · 请点下方输入配对码"
        } else {
            "正在搜索配对端口 · 请点开「使用配对码配对设备」"
        }
        val subtitle = "无需切回应用，直接在此通知内输入 6 位数字发送即可完成永久绑定"

        val notif = NotificationCompat.Builder(ctx, PAIRING_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .addAction(action)
            .build()

        runCatching { nm.notify(PAIRING_NOTIF_ID, notif) }
    }

    internal fun postResultNotification(ctx: Context, ok: Boolean, message: String) {
        ensureNotificationChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val notif = NotificationCompat.Builder(ctx, PAIRING_CHANNEL_ID)
            .setSmallIcon(if (ok) android.R.drawable.stat_notify_sync_noanim else android.R.drawable.stat_notify_error)
            .setContentTitle(if (ok) "无线调试自动提权已就绪" else "无线调试配对未完成")
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(PAIRING_NOTIF_ID, notif) }
    }

    /**
     * Persistent RSA-2048 + X.509v3 Certificate Manager backed by `noBackupFilesDir`.
     */
    private class PocketForgeAdbManager(context: Context) : AbsAdbConnectionManager() {
        private val privKey: PrivateKey
        private val cert: Certificate

        init {
            setApi(Build.VERSION.SDK_INT)
            setTimeout(8, TimeUnit.SECONDS)
            val keyFile = File(context.noBackupFilesDir, "pf_wireless_adb_rsa.pk8")
            val certFile = File(context.noBackupFilesDir, "pf_wireless_adb_cert.der")

            if (keyFile.exists() && certFile.exists()) {
                val kf = KeyFactory.getInstance("RSA")
                privKey = kf.generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                val cf = CertificateFactory.getInstance("X.509")
                cert = cf.generateCertificate(ByteArrayInputStream(certFile.readBytes()))
            } else {
                val kpg = KeyPairGenerator.getInstance("RSA")
                kpg.initialize(2048, SecureRandom())
                val kp = kpg.generateKeyPair()
                val bcProvider = BouncyCastleProvider()
                val subject = X500Name("CN=PocketForge-Agent")
                val now = System.currentTimeMillis()
                val certBuilder = JcaX509v3CertificateBuilder(
                    subject,
                    BigInteger.valueOf(now),
                    Date(now - 86_400_000L),
                    Date(now + 10L * 365 * 86_400_000L),
                    subject,
                    kp.public
                )
                val signer = JcaContentSignerBuilder("SHA256WithRSA")
                    .setProvider(bcProvider)
                    .build(kp.private)
                val generatedCert = JcaX509CertificateConverter()
                    .setProvider(bcProvider)
                    .getCertificate(certBuilder.build(signer))

                keyFile.writeBytes(kp.private.encoded)
                certFile.writeBytes(generatedCert.encoded)
                privKey = kp.private
                cert = generatedCert
            }
        }

        override fun getPrivateKey(): PrivateKey = privKey
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "PocketForge-AutoElevate"
    }
}

class WirelessAdbPairingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != WirelessAdbPrivilegeEngine.ACTION_PAIRING_CODE_REPLY) return
        val bundle = RemoteInput.getResultsFromIntent(intent) ?: return
        val code = bundle.getCharSequence(WirelessAdbPrivilegeEngine.KEY_PAIRING_CODE_TEXT)?.toString().orEmpty()
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val (ok, msg) = WirelessAdbPrivilegeEngine.pairWithSixDigitCode(context, code)
                WirelessAdbPrivilegeEngine.postResultNotification(context, ok, msg)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            } finally {
                pending.finish()
            }
        }
    }
}
