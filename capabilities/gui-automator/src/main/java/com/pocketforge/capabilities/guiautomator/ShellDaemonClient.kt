package com.pocketforge.capabilities.guiautomator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP client + launcher for [ShellVirtualDisplayDaemon] running as Shell UID 2000 via `app_process`.
 * Works natively with Loom's built-in Wireless Debugging ADB shell — zero external Shizuku app required!
 */
class ShellDaemonClient(private val appContext: Context) {

    companion object {
        private const val TAG = "ShellDaemonClient"
        private const val PORT = 43120
        private const val TOKEN = "loom_vd_2026_v3"
    }

    private val startMutex = Mutex()

    @Volatile
    private var daemonAlive = false

    fun isAlive(): Boolean = daemonAlive

    suspend fun ensureDaemonRunning(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (pingOnce()) {
            daemonAlive = true
            return@withContext true to "OK"
        }
        startMutex.withLock {
            if (pingOnce()) {
                daemonAlive = true
                return@withLock true to "OK"
            }
            val pkg = appContext.packageName
            val launchCmd = buildString {
                append("APK=$(pm path ").append(pkg).append(" | head -n1 | cut -d: -f2 | tr -d '\\r'); ")
                append("if [ -z \"\$APK\" ]; then echo 'ERR:no_apk'; exit 1; fi; ")
                append("setsid env CLASSPATH=\"\$APK\" app_process /system/bin ")
                append(ShellVirtualDisplayDaemon::class.java.name)
                append(" --port=").append(PORT)
                append(" --token=").append(TOKEN)
                append(" </dev/null >/dev/null 2>&1 & ")
                append("echo STARTED")
            }
            val (code, out) = ShizukuPrivilegeBridge.executePrivilegedShell(launchCmd)
            Log.i(TAG, "Launched app_process ShellVirtualDisplayDaemon: code=$code out=${out.take(160)}")
            if (code != 0 && out.contains("ERR:no_apk")) {
                return@withLock false to "无法定位安装包路径 ($pkg)"
            }
            repeat(18) {
                delay(200L)
                if (pingOnce()) {
                    daemonAlive = true
                    return@withLock true to "OK"
                }
            }
            daemonAlive = false
            false to "app_process 守护进程启动超时 (code=$code, out=${out.take(120)})"
        }
    }

    private fun pingOnce(): Boolean {
        val resp = requestText("/ping", timeoutMs = 800)
        return resp != null && resp.startsWith("OK:")
    }

    suspend fun createDisplay(w: Int, h: Int, dpi: Int): String = withContext(Dispatchers.IO) {
        requestText("/create?w=$w&h=$h&dpi=$dpi", timeoutMs = 5000) ?: "ERR:daemon_unreachable"
    }

    suspend fun resizeDisplay(id: Int, w: Int, h: Int, dpi: Int): String = withContext(Dispatchers.IO) {
        requestText("/resize?id=$id&w=$w&h=$h&dpi=$dpi", timeoutMs = 4000) ?: "ERR:daemon_unreachable"
    }

    suspend fun releaseDisplay(id: Int) = withContext(Dispatchers.IO) {
        requestText("/release?id=$id", timeoutMs = 2000)
    }

    suspend fun fetchFrameBitmap(id: Int): Bitmap? = withContext(Dispatchers.IO) {
        val bytes = requestBytes("/frame?id=$id", timeoutMs = 1500) ?: return@withContext null
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
    }

    suspend fun injectTap(id: Int, x: Float, y: Float): Boolean = withContext(Dispatchers.IO) {
        requestText("/tap?id=$id&x=$x&y=$y", timeoutMs = 3000) == "OK"
    }

    suspend fun injectSwipe(id: Int, sx: Float, sy: Float, ex: Float, ey: Float, durMs: Int): Boolean =
        withContext(Dispatchers.IO) {
            requestText("/swipe?id=$id&sx=$sx&sy=$sy&ex=$ex&ey=$ey&dur=$durMs", timeoutMs = 4000) == "OK"
        }

    suspend fun injectKey(id: Int, keyCode: Int): Boolean = withContext(Dispatchers.IO) {
        requestText("/key?id=$id&code=$keyCode", timeoutMs = 3000) == "OK"
    }

    suspend fun injectText(id: Int, text: String, pressEnter: Boolean = false): String = withContext(Dispatchers.IO) {
        val encoded = java.net.URLEncoder.encode(text, "UTF-8")
        val enterFlag = if (pressEnter) "1" else "0"
        requestText("/text?id=$id&text=$encoded&enter=$enterFlag", timeoutMs = 4500) ?: "ERR:daemon_unreachable"
    }

    suspend fun dumpDisplayNodesJson(id: Int, w: Int, h: Int): String? = withContext(Dispatchers.IO) {
        requestText("/nodes?id=$id&w=$w&h=$h", timeoutMs = 3500)
    }

    suspend fun moveTaskToDisplay(taskId: Int, displayId: Int): Boolean = withContext(Dispatchers.IO) {
        requestText("/move_task?taskId=$taskId&displayId=$displayId", timeoutMs = 3000) == "OK"
    }

    private fun requestText(pathAndQuery: String, timeoutMs: Int): String? {
        val bytes = requestBytes(pathAndQuery, timeoutMs) ?: return null
        return String(bytes, Charsets.UTF_8).trim()
    }

    private fun requestBytes(pathAndQuery: String, timeoutMs: Int): ByteArray? = runCatching {
        val conn = (URL("http://127.0.0.1:$PORT$pathAndQuery").openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            requestMethod = "GET"
            setRequestProperty("X-Loom-Token", TOKEN)
        }
        try {
            if (conn.responseCode == 200) {
                conn.inputStream.use { it.readBytes() }
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}
