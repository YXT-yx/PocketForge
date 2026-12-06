package com.pocketforge.capabilities.guiautomator

import android.annotation.SuppressLint
import android.content.ClipData
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.Keep
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Standalone Shell-UID (2000) VirtualDisplay daemon launched via `app_process`
 * over Loom's built-in Wireless Debugging ADB shell (no external Shizuku app required!).
 *
 * Mirrors the exact `scrcpy` / `ShadowAuto` `app_process` architecture:
 * - Runs as `com.android.shell` (UID 2000)
 * - Creates genuine `PUBLIC` VirtualDisplay via `IDisplayManager`
 * - Captures RGBA frames directly inside the daemon's `ImageReader` and serves JPEG on `/frame`
 * - Hides Display #0 IME (`setDisplayImePolicy(id, 2)`) & holds per-display WakeLock
 * - Injects touch/swipe/key directly via `IInputManager.injectInputEvent` + `setDisplayId`
 */
@Keep
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
object ShellVirtualDisplayDaemon {

    private const val CALLING_PKG = "com.android.shell"

    private const val FLAG_PUBLIC = 1 shl 0
    private const val FLAG_PRESENTATION = 1 shl 1
    private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
    private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
    private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
    private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
    private const val FLAG_TRUSTED = 1 shl 10
    private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
    private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
    private const val FLAG_OWN_FOCUS = 1 shl 14
    private const val FLAG_DEVICE_DISPLAY_GROUP = 1 shl 15

    private const val FLAGS_BASE =
        FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or FLAG_ROTATES_WITH_CONTENT or FLAG_DESTROY_CONTENT_ON_REMOVAL
    private const val FLAGS_PUBLIC_FOCUS =
        FLAGS_BASE or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_FOCUS
    private const val FLAGS_MID =
        FLAGS_BASE or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED
    private const val FLAGS_FULL =
        FLAGS_MID or FLAG_OWN_FOCUS or FLAG_DEVICE_DISPLAY_GROUP
    private const val FLAGS_MIN_PUBLIC =
        FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH

    private class DaemonDisplay(
        val id: Int,
        @Volatile var width: Int,
        @Volatile var height: Int,
        @Volatile var dpi: Int,
        val flags: Int,
        val flagsLabel: String,
        val dm: Any,
        val cb: Any,
        @Volatile var reader: ImageReader,
        val readerThread: HandlerThread
    ) {
        @Volatile var wakeToken: IBinder? = null
        @Volatile var latestJpeg: ByteArray? = null
        @Volatile var lastFrameMs: Long = 0L
        val frameLock = Any()
    }

    private val displays = ConcurrentHashMap<Int, DaemonDisplay>()
    private val workerPool = Executors.newCachedThreadPool()

    @Volatile private var authToken: String = ""
    @Volatile private var inputIface: Any? = null
    @Volatile private var injectMethod: Method? = null
    @Volatile private var setDisplayIdMethod: Method? = null

    @JvmStatic
    fun main(args: Array<String>) {
        var port = 43118
        var token = "loom"
        for (a in args) {
            if (a.startsWith("--port=")) port = a.removePrefix("--port=").toIntOrNull() ?: port
            if (a.startsWith("--token=")) token = a.removePrefix("--token=").ifBlank { token }
        }
        authToken = token

        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()

        Thread({
            runHttpServer(port)
        }, "LoomVdHttp").apply {
            isDaemon = true
            start()
        }

        Looper.loop()
    }

    private fun runHttpServer(port: Int) {
        try {
            val server = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
            while (true) {
                val client = server.accept()
                workerPool.execute { handleClient(client) }
            }
        } catch (t: Throwable) {
            System.err.println("LoomVdDaemon server exit: ${t.message}")
            kotlin.system.exitProcess(1)
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 8000
            val input = BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()
            val reqLine = readLine(input) ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val rawTarget = parts[1]

            var headerToken = ""
            while (true) {
                val h = readLine(input) ?: break
                if (h.isEmpty()) break
                if (h.startsWith("X-Loom-Token:", ignoreCase = true)) {
                    headerToken = h.substringAfter(":").trim()
                }
            }

            if (authToken.isNotEmpty() && headerToken != authToken) {
                writeText(out, 403, "ERR:unauthorized")
                return
            }

            val path = rawTarget.substringBefore("?")
            val query = parseQuery(rawTarget.substringAfter("?", ""))

            when (path) {
                "/ping" -> writeText(out, 200, "OK:uid=${Process.myUid()}:displays=${displays.keys.joinToString(",")}")
                "/create" -> {
                    val w = query["w"]?.toIntOrNull() ?: 720
                    val h = query["h"]?.toIntOrNull() ?: 1440
                    val dpi = query["dpi"]?.toIntOrNull() ?: 280
                    writeText(out, 200, createDisplay(w, h, dpi))
                }
                "/resize" -> {
                    val id = query["id"]?.toIntOrNull() ?: -1
                    val w = query["w"]?.toIntOrNull() ?: 720
                    val h = query["h"]?.toIntOrNull() ?: 1440
                    val dpi = query["dpi"]?.toIntOrNull() ?: 280
                    writeText(out, 200, resizeDisplay(id, w, h, dpi))
                }
                "/frame" -> {
                    val id = query["id"]?.toIntOrNull() ?: displays.keys.firstOrNull() ?: -1
                    val vd = displays[id]
                    val bytes = vd?.latestJpeg
                    if (bytes != null && bytes.isNotEmpty()) {
                        writeBytes(out, 200, "image/jpeg", bytes)
                    } else {
                        writeText(out, 204, "")
                    }
                }
                "/tap" -> {
                    val id = query["id"]?.toIntOrNull() ?: -1
                    val x = query["x"]?.toFloatOrNull() ?: 0f
                    val y = query["y"]?.toFloatOrNull() ?: 0f
                    writeText(out, 200, injectTap(id, x, y))
                }
                "/swipe" -> {
                    val id = query["id"]?.toIntOrNull() ?: -1
                    val sx = query["sx"]?.toFloatOrNull() ?: 0f
                    val sy = query["sy"]?.toFloatOrNull() ?: 0f
                    val ex = query["ex"]?.toFloatOrNull() ?: 0f
                    val ey = query["ey"]?.toFloatOrNull() ?: 0f
                    val dur = query["dur"]?.toIntOrNull() ?: 240
                    writeText(out, 200, injectSwipe(id, sx, sy, ex, ey, dur))
                }
                "/key" -> {
                    val id = query["id"]?.toIntOrNull() ?: -1
                    val code = query["code"]?.toIntOrNull() ?: KeyEvent.KEYCODE_BACK
                    writeText(out, 200, injectKey(id, code))
                }
                "/text" -> {
                    val id = query["id"]?.toIntOrNull() ?: -1
                    val text = query["text"].orEmpty()
                    val enter = query["enter"] == "1" || query["enter"] == "true"
                    writeText(out, 200, injectText(id, text, enter))
                }
                "/nodes" -> {
                    val id = query["id"]?.toIntOrNull() ?: displays.keys.firstOrNull() ?: -1
                    val dd = displays[id]
                    val w = query["w"]?.toIntOrNull() ?: dd?.width ?: 720
                    val h = query["h"]?.toIntOrNull() ?: dd?.height ?: 1440
                    writeBytes(
                        out,
                        200,
                        "application/json; charset=utf-8",
                        ShellUiTreeInspector.dumpDisplayNodesJson(id, w, h).toByteArray(Charsets.UTF_8)
                    )
                }
                "/move_task" -> {
                    val taskId = query["taskId"]?.toIntOrNull() ?: -1
                    val displayId = query["displayId"]?.toIntOrNull() ?: -1
                    val ok = moveTaskToDisplay(taskId, displayId)
                    writeText(out, 200, if (ok) "OK" else "ERR:move_failed")
                }
                "/release" -> {
                    val id = query["id"]?.toIntOrNull() ?: -1
                    displays.remove(id)?.let { cleanup(it) }
                    writeText(out, 200, "OK")
                }
                "/shutdown" -> {
                    displays.values.forEach { cleanup(it) }
                    displays.clear()
                    writeText(out, 200, "OK")
                    kotlin.system.exitProcess(0)
                }
                else -> writeText(out, 404, "ERR:unknown_path")
            }
        }
    }

    private fun createDisplay(w: Int, h: Int, dpi: Int): String {
        val candidates = listOf(
            FLAGS_FULL to "FULL(PUBLIC+TRUSTED+OWN_FOCUS+GROUP)",
            FLAGS_MID to "MID(PUBLIC+TRUSTED+GROUP)",
            FLAGS_PUBLIC_FOCUS to "PUBLIC_FOCUS(PUBLIC+OWN_FOCUS+GROUP)",
            FLAGS_BASE to "BASE(PUBLIC+TOUCH+ROTATE)",
            FLAGS_MIN_PUBLIC to "MIN_PUBLIC(PUBLIC+TOUCH)"
        )
        val errors = StringBuilder()
        for ((flags, label) in candidates) {
            try {
                val vd = createInternal(w, h, dpi, flags, label)
                displays[vd.id] = vd
                applyImeHidePolicy(vd.id)
                acquirePerDisplayWakeLock(vd)
                runShell("settings put global force_resizable_activities 1; settings put global enable_non_resizable_multi_window 1; settings put global enable_freeform_support 1")
                return "OK:${vd.id}:0x${flags.toString(16)}:$label"
            } catch (t: Throwable) {
                val root = unwrap(t)
                errors.append(label).append("->").append(root.javaClass.simpleName)
                    .append(':').append(root.message?.take(120)).append("; ")
            }
        }
        return "ERR:$errors"
    }

    private fun createInternal(w: Int, h: Int, dpi: Int, flags: Int, label: String): DaemonDisplay {
        val thread = HandlerThread("LoomDaemonReader").apply { start() }
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        try {
            val binder = getSystemService("display") ?: error("display service null")
            val dmClass = Class.forName("android.hardware.display.IDisplayManager")
            val dmI = Class.forName("android.hardware.display.IDisplayManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder) ?: error("IDisplayManager null")

            val intT = Int::class.javaPrimitiveType
            val bClass = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
            val builder = bClass.getConstructor(String::class.java, intT, intT, intT)
                .newInstance("LoomShellScreen", w, h, dpi)
            bClass.getMethod("setFlags", intT).invoke(builder, flags)
            bClass.getMethod("setSurface", Surface::class.java).invoke(builder, reader.surface)
            val config = bClass.getMethod("build").invoke(builder)

            val cbIface = Class.forName("android.hardware.display.IVirtualDisplayCallback")
            val binderObj = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = true
            }
            val cbProxy = Proxy.newProxyInstance(
                cbIface.classLoader,
                arrayOf(cbIface),
                InvocationHandler { _, m, _ ->
                    when (m.name) {
                        "asBinder" -> binderObj
                        "hashCode" -> 1
                        "equals" -> false
                        "toString" -> "LoomDaemonCb"
                        else -> null
                    }
                }
            )

            val createMethod = dmClass.methods.firstOrNull {
                it.name == "createVirtualDisplay" &&
                    it.parameterTypes.isNotEmpty() &&
                    it.parameterTypes[0].name.endsWith("VirtualDisplayConfig")
            } ?: error("createVirtualDisplay not found")

            val args = arrayOfNulls<Any>(createMethod.parameterTypes.size)
            for (i in createMethod.parameterTypes.indices) {
                val pt = createMethod.parameterTypes[i]
                args[i] = when {
                    pt.name.endsWith("VirtualDisplayConfig") -> config
                    pt.name.endsWith("IVirtualDisplayCallback") -> cbProxy
                    pt == String::class.java -> CALLING_PKG
                    pt == Int::class.javaPrimitiveType -> 0
                    pt == Boolean::class.javaPrimitiveType -> false
                    else -> null
                }
            }
            val id = (createMethod.invoke(dmI, *args) as? Int) ?: -1
            if (id <= 0) error("createVirtualDisplay returned $id")

            val dd = DaemonDisplay(id, w, h, dpi, flags, label, dmI, cbProxy, reader, thread)
            attachFrameListener(dd, reader, w, h, Handler(thread.looper))
            return dd
        } catch (t: Throwable) {
            runCatching { reader.close() }
            thread.quitSafely()
            throw t
        }
    }

    private fun attachFrameListener(dd: DaemonDisplay, reader: ImageReader, w: Int, h: Int, handler: Handler) {
        reader.setOnImageAvailableListener({ ir ->
            val img = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.uptimeMillis()
                if (dd.latestJpeg != null && now - dd.lastFrameMs < 120L) {
                    return@setOnImageAvailableListener
                }
                val plane = img.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buf = plane.buffer
                buf.rewind()
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * w
                val bmp = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(buf)
                val cropped = if (bmp.width != w) {
                    Bitmap.createBitmap(bmp, 0, 0, w, h).also { bmp.recycle() }
                } else bmp
                val baos = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                cropped.recycle()
                synchronized(dd.frameLock) {
                    dd.latestJpeg = baos.toByteArray()
                    dd.lastFrameMs = now
                }
            } catch (_: Throwable) {
            } finally {
                img.close()
            }
        }, handler)
    }

    private fun resizeDisplay(id: Int, w: Int, h: Int, dpi: Int): String {
        val dd = displays[id] ?: return "ERR:no_display"
        return try {
            val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
            attachFrameListener(dd, newReader, w, h, Handler(dd.readerThread.looper))
            val dmClass = Class.forName("android.hardware.display.IDisplayManager")
            dmClass.methods.firstOrNull { it.name == "resizeVirtualDisplay" }
                ?.invoke(dd.dm, dd.cb, w, h, dpi)
            dmClass.methods.firstOrNull { it.name == "setVirtualDisplaySurface" }
                ?.invoke(dd.dm, dd.cb, newReader.surface)
            val oldReader = dd.reader
            dd.reader = newReader
            dd.width = w
            dd.height = h
            dd.dpi = dpi
            dd.latestJpeg = null
            runCatching { oldReader.close() }
            "OK"
        } catch (t: Throwable) {
            "ERR:${unwrap(t).message}"
        }
    }

    private fun injectTap(displayId: Int, x: Float, y: Float): String = try {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        injectInputEvent(down, displayId)
        down.recycle()
        SystemClock.sleep(45L)
        val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        injectInputEvent(up, displayId)
        up.recycle()
        "OK"
    } catch (t: Throwable) {
        "ERR:${unwrap(t).message}"
    }

    private fun injectSwipe(displayId: Int, sx: Float, sy: Float, ex: Float, ey: Float, durationMs: Int): String = try {
        val safeDur = durationMs.coerceIn(80, 2000)
        val steps = (safeDur / 16).coerceIn(6, 30)
        val stepSleep = (safeDur / steps).toLong().coerceAtLeast(8L)
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, sx, sy, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        injectInputEvent(down, displayId)
        down.recycle()
        for (i in 1..steps) {
            SystemClock.sleep(stepSleep)
            val frac = i.toFloat() / steps.toFloat()
            val move = MotionEvent.obtain(
                downTime,
                SystemClock.uptimeMillis(),
                MotionEvent.ACTION_MOVE,
                sx + (ex - sx) * frac,
                sy + (ey - sy) * frac,
                0
            ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            injectInputEvent(move, displayId)
            move.recycle()
        }
        val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, ex, ey, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        injectInputEvent(up, displayId)
        up.recycle()
        "OK"
    } catch (t: Throwable) {
        "ERR:${unwrap(t).message}"
    }

    private fun injectKey(displayId: Int, keyCode: Int): String = try {
        val now = SystemClock.uptimeMillis()
        injectInputEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), displayId)
        SystemClock.sleep(25L)
        injectInputEvent(KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), displayId)
        "OK"
    } catch (t: Throwable) {
        "ERR:${unwrap(t).message}"
    }

    private fun injectText(displayId: Int, text: String, pressEnter: Boolean = false): String {
        if (text.isEmpty()) return "ERR:empty_text"
        return try {
            var mode = ""
            if (ShellUiTreeInspector.trySetTextOnDisplay(displayId, text)) {
                mode = "uiautomation_set_text"
            }
            if (mode.isEmpty()) {
                val clipOk = setClipboardAsShell(text)
                if (clipOk) {
                    SystemClock.sleep(60L)
                    val pasteRes = injectKey(displayId, KeyEvent.KEYCODE_PASTE)
                    if (pasteRes == "OK") mode = "clipboard_paste"
                }
            }
            if (mode.isEmpty()) {
                val kcm = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
                var injectedAny = false
                for (ch in text) {
                    val evs = kcm.getEvents(charArrayOf(ch)) ?: continue
                    for (e in evs) {
                        val now = SystemClock.uptimeMillis()
                        injectInputEvent(
                            KeyEvent(now, now, e.action, e.keyCode, 0, e.metaState, -1, 0, 0, InputDevice.SOURCE_KEYBOARD),
                            displayId
                        )
                        injectedAny = true
                    }
                }
                if (injectedAny) mode = "kcm"
            }
            if (mode.isEmpty()) return "ERR:all_text_methods_failed"
            if (pressEnter) {
                SystemClock.sleep(140L)
                injectKey(displayId, KeyEvent.KEYCODE_ENTER)
                mode += "+enter"
            }
            "OK:$mode"
        } catch (t: Throwable) {
            "ERR:${unwrap(t).message}"
        }
    }

    private fun setClipboardAsShell(text: String): Boolean = try {
        val binder = getSystemService("clipboard") ?: return false
        val cb = Class.forName("android.content.IClipboard\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder) ?: return false
        val clip = ClipData.newPlainText("loom", text)
        val method = cb.javaClass.methods.firstOrNull {
            it.name == "setPrimaryClip" &&
                it.parameterTypes.isNotEmpty() &&
                it.parameterTypes[0] == ClipData::class.java
        } ?: return false
        val args = arrayOfNulls<Any>(method.parameterTypes.size)
        var stringIdx = 0
        for (i in method.parameterTypes.indices) {
            val pt = method.parameterTypes[i]
            args[i] = when {
                pt == ClipData::class.java -> clip
                pt == String::class.java -> if (stringIdx++ == 0) CALLING_PKG else null
                pt == Int::class.javaPrimitiveType -> 0
                pt == Boolean::class.javaPrimitiveType -> false
                else -> null
            }
        }
        method.invoke(cb, *args)
        true
    } catch (_: Throwable) {
        false
    }

    private fun moveTaskToDisplay(taskId: Int, displayId: Int): Boolean = try {
        val binder = getSystemService("activity_task") ?: return false
        val atm = Class.forName("android.app.IActivityTaskManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder) ?: return false
        val m2 = atm.javaClass.methods.firstOrNull {
            (it.name == "moveRootTaskToDisplay" || it.name == "moveStackToDisplay") &&
                it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType
        }
        if (m2 != null) {
            m2.invoke(atm, taskId, displayId)
            true
        } else {
            val m3 = atm.javaClass.methods.firstOrNull {
                it.name == "moveRootTaskToDisplay" && it.parameterTypes.size == 3
            }
            if (m3 != null) {
                m3.invoke(atm, taskId, displayId, true)
                true
            } else false
        }
    } catch (_: Throwable) {
        false
    }

    private fun injectInputEvent(ev: InputEvent, displayId: Int) {
        if (injectMethod == null) {
            val binder = getSystemService("input") ?: error("input service null")
            val iface = Class.forName("android.hardware.input.IInputManager")
            inputIface = Class.forName("android.hardware.input.IInputManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)
            injectMethod = iface.methods.firstOrNull { it.name == "injectInputEvent" && it.parameterTypes.size in 2..3 }
                ?: error("injectInputEvent not found")
            setDisplayIdMethod = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
        }
        setDisplayIdMethod?.invoke(ev, displayId)
        val m = injectMethod ?: error("injectMethod null")
        if (m.parameterTypes.size == 2) m.invoke(inputIface, ev, 0) else m.invoke(inputIface, ev, 0, -1)
    }

    private fun applyImeHidePolicy(displayId: Int) {
        runCatching {
            val binder = getSystemService("window") ?: return
            val wm = Class.forName("android.view.IWindowManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder) ?: return
            wm.javaClass.methods.firstOrNull { it.name == "setDisplayImePolicy" && it.parameterTypes.size == 2 }
                ?.invoke(wm, displayId, 2)
        }
    }

    private fun acquirePerDisplayWakeLock(dd: DaemonDisplay) {
        runCatching {
            val binder = getSystemService("power") ?: return
            val pm = Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder) ?: return
            val m = pm.javaClass.methods.firstOrNull { it.name == "acquireWakeLock" } ?: return
            val token = Binder()
            val lockFlags = 0x0000000a or 0x10000000
            val types = m.parameterTypes
            val args = arrayOfNulls<Any>(types.size)
            var intIdx = 0
            for (i in types.indices) {
                args[i] = when {
                    types[i] == IBinder::class.java -> token
                    types[i] == Int::class.javaPrimitiveType -> if (intIdx++ == 0) lockFlags else dd.id
                    types[i] == String::class.java -> if (i == 2) "LoomDaemonVD:${dd.id}" else CALLING_PKG
                    else -> null
                }
            }
            m.invoke(pm, *args)
            dd.wakeToken = token
        }
    }

    private fun cleanup(dd: DaemonDisplay) {
        dd.wakeToken?.let { tok ->
            dd.wakeToken = null
            runCatching {
                val binder = getSystemService("power") ?: return@let
                val pm = Class.forName("android.os.IPowerManager\$Stub")
                    .getMethod("asInterface", IBinder::class.java)
                    .invoke(null, binder) ?: return@let
                pm.javaClass.methods.firstOrNull { it.name == "releaseWakeLock" }?.invoke(pm, tok, 0)
            }
        }
        runCatching {
            Class.forName("android.hardware.display.IDisplayManager")
                .getMethod("releaseVirtualDisplay", Class.forName("android.hardware.display.IVirtualDisplayCallback"))
                .invoke(dd.dm, dd.cb)
        }
        runCatching { dd.reader.close() }
        runCatching { dd.readerThread.quitSafely() }
    }

    private fun getSystemService(name: String): IBinder? =
        Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, name) as? IBinder

    private fun runShell(cmd: String) {
        runCatching {
            val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            p.waitFor()
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun parseQuery(qs: String): Map<String, String> {
        if (qs.isBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in qs.split("&")) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun writeText(out: OutputStream, status: Int, body: String) {
        writeBytes(out, status, "text/plain; charset=utf-8", body.toByteArray(Charsets.UTF_8))
    }

    private fun writeBytes(out: OutputStream, status: Int, contentType: String, bytes: ByteArray) {
        val statusText = when (status) {
            200 -> "OK"
            204 -> "No Content"
            403 -> "Forbidden"
            else -> "Error"
        }
        val header = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.US_ASCII))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }

    private fun unwrap(t: Throwable): Throwable = (t as? InvocationTargetException)?.targetException ?: t
}
