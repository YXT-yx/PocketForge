package com.pocketforge.capabilities.guiautomator

import android.annotation.SuppressLint
import android.content.ClipData
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.Keep
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess

/**
 * Shizuku UserService running under Shell UID 2000 (`com.android.shell`) or Root UID 0.
 *
 * Implements the proven architecture used by leading open-source virtual-display projects
 * (`AlreadyNoob/pocketscreen`, `Genymobile/scrcpy --new-display`, `HakaI963/headless-android`):
 * 1. Creates a genuine `PUBLIC` VirtualDisplay owned by `com.android.shell` via `IDisplayManager`,
 *    so third-party apps (Taobao, WeChat, Douyin) pass `ActivityStarter.canLaunchOnDisplay`
 *    and stay inside the virtual display instead of bouncing to physical Display #0.
 * 2. Renders directly into the caller app's `ImageReader.surface` passed over Binder.
 * 3. Sets `IWindowManager.setDisplayImePolicy(id, DISPLAY_IME_POLICY_HIDE)` so focused inputs
 *    never pop the soft keyboard on Display #0.
 * 4. Acquires a per-display WakeLock via `IPowerManager` so the virtual display's power group
 *    never sleeps or goes black.
 * 5. Injects display-scoped touch/swipe/key events directly via `IInputManager.injectInputEvent`
 *    with `InputEvent.setDisplayId(displayId)` (zero shell fork latency, zero Display #0 focus leak).
 */
@Keep
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
class ShellVirtualDisplayService : IShellVirtualDisplayService.Stub() {

    private class ManagedDisplay(
        val id: Int,
        var width: Int,
        var height: Int,
        var dpi: Int,
        val flags: Int,
        val dm: Any,
        val cb: Any,
        var surface: Surface?
    ) {
        var wakeToken: IBinder? = null
    }

    private val displays = ConcurrentHashMap<Int, ManagedDisplay>()
    @Volatile private var inputIface: Any? = null
    @Volatile private var injectMethod: Method? = null
    @Volatile private var setDisplayIdMethod: Method? = null

    companion object {
        private const val TAG = "ShellVDService"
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
    }

    override fun destroy() {
        displays.values.forEach { cleanup(it) }
        displays.clear()
        exitProcess(0)
    }

    override fun createDisplay(width: Int, height: Int, dpi: Int, surface: Surface?): String {
        if (surface == null) return "ERR:surface is null"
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
                val vd = createInternal(width, height, dpi, surface, flags)
                displays[vd.id] = vd
                applyImeHidePolicy(vd.id)
                acquirePerDisplayWakeLock(vd)
                runShell("settings put global force_resizable_activities 1; settings put global enable_non_resizable_multi_window 1; settings put global enable_freeform_support 1")
                Log.i(TAG, "Created Shell-UID VirtualDisplay #${vd.id} uid=${Process.myUid()} flags=0x${flags.toString(16)} ($label)")
                return "OK:${vd.id}:0x${flags.toString(16)}:$label"
            } catch (t: Throwable) {
                val root = unwrap(t)
                errors.append(label).append("->").append(root.javaClass.simpleName)
                    .append(':').append(root.message?.take(120)).append("; ")
            }
        }
        return "ERR:$errors"
    }

    override fun resizeAndSetSurface(
        displayId: Int,
        width: Int,
        height: Int,
        dpi: Int,
        surface: Surface?
    ): String {
        val vd = displays[displayId] ?: return "ERR:display #$displayId not found"
        if (surface == null) return "ERR:surface is null"
        return try {
            val dmClass = Class.forName("android.hardware.display.IDisplayManager")
            dmClass.methods.firstOrNull { it.name == "resizeVirtualDisplay" }
                ?.invoke(vd.dm, vd.cb, width, height, dpi)
            dmClass.methods.firstOrNull { it.name == "setVirtualDisplaySurface" }
                ?.invoke(vd.dm, vd.cb, surface)
            val old = vd.surface
            vd.surface = surface
            vd.width = width
            vd.height = height
            vd.dpi = dpi
            if (old != null && old !== surface) {
                runCatching { old.release() }
            }
            "OK"
        } catch (t: Throwable) {
            "ERR:${unwrap(t).message}"
        }
    }

    override fun releaseDisplay(displayId: Int): String {
        displays.remove(displayId)?.let { cleanup(it) }
        return "OK"
    }

    override fun injectTap(displayId: Int, x: Float, y: Float): String {
        return try {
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
    }

    override fun injectSwipe(
        displayId: Int,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Int
    ): String {
        return try {
            val safeDuration = durationMs.coerceIn(80, 2000)
            val steps = (safeDuration / 16).coerceIn(6, 30)
            val stepSleep = (safeDuration / steps).toLong().coerceAtLeast(8L)
            val downTime = SystemClock.uptimeMillis()

            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            injectInputEvent(down, displayId)
            down.recycle()

            for (i in 1..steps) {
                SystemClock.sleep(stepSleep)
                val frac = i.toFloat() / steps.toFloat()
                val cx = startX + (endX - startX) * frac
                val cy = startY + (endY - startY) * frac
                val move = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, cx, cy, 0).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN
                }
                injectInputEvent(move, displayId)
                move.recycle()
            }

            val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, endX, endY, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            injectInputEvent(up, displayId)
            up.recycle()
            "OK"
        } catch (t: Throwable) {
            "ERR:${unwrap(t).message}"
        }
    }

    override fun injectKeyEvent(displayId: Int, keyCode: Int): String {
        return try {
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            injectInputEvent(down, displayId)
            SystemClock.sleep(25L)
            val upTime = SystemClock.uptimeMillis()
            val up = KeyEvent(now, upTime, KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            injectInputEvent(up, displayId)
            "OK"
        } catch (t: Throwable) {
            "ERR:${unwrap(t).message}"
        }
    }

    override fun moveTaskToDisplay(taskId: Int, displayId: Int): Boolean {
        return try {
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
                return true
            }
            val m3 = atm.javaClass.methods.firstOrNull {
                it.name == "moveRootTaskToDisplay" && it.parameterTypes.size == 3
            }
            if (m3 != null) {
                m3.invoke(atm, taskId, displayId, true)
                return true
            }
            false
        } catch (t: Throwable) {
            Log.w(TAG, "moveTaskToDisplay($taskId -> $displayId) failed: ${unwrap(t).message}")
            false
        }
    }

    override fun execShell(command: String?): String {
        if (command.isNullOrBlank()) return ""
        return runShell(command)
    }

    override fun getDiagnostics(): String {
        val ids = displays.values.joinToString(",") { "${it.id}(0x${it.flags.toString(16)})" }
        return "uid=${Process.myUid()} displays=[$ids]"
    }

    override fun injectText(displayId: Int, text: String?, pressEnter: Boolean): String {
        if (text.isNullOrEmpty()) return "ERR:empty_text"
        return try {
            var mode = ""
            if (ShellUiTreeInspector.trySetTextOnDisplay(displayId, text)) {
                mode = "uiautomation_set_text"
            }
            if (mode.isEmpty()) {
                val clipOk = setClipboardAsShell(text)
                if (clipOk) {
                    SystemClock.sleep(60L)
                    val pasteRes = injectKeyEvent(displayId, KeyEvent.KEYCODE_PASTE)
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
                injectKeyEvent(displayId, KeyEvent.KEYCODE_ENTER)
                mode += "+enter"
            }
            "OK:$mode"
        } catch (t: Throwable) {
            "ERR:${unwrap(t).message}"
        }
    }

    override fun dumpDisplayNodesJson(displayId: Int): String {
        val vd = displays[displayId]
        return ShellUiTreeInspector.dumpDisplayNodesJson(displayId, vd?.width ?: 720, vd?.height ?: 1440)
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
                pt == Int::class.javaPrimitiveType -> 0 // userId=0 / deviceId=0
                pt == Boolean::class.javaPrimitiveType -> false
                else -> null
            }
        }
        method.invoke(cb, *args)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "setClipboardAsShell failed: ${unwrap(t).message}")
        false
    }

    // ---- internals ----

    private fun createInternal(
        width: Int,
        height: Int,
        dpi: Int,
        surface: Surface,
        flags: Int
    ): ManagedDisplay {
        val binder = getSystemService("display") ?: error("ServiceManager.getService('display') returned null")
        val dmClass = Class.forName("android.hardware.display.IDisplayManager")
        val dmI = Class.forName("android.hardware.display.IDisplayManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder) ?: error("IDisplayManager.asInterface returned null")

        val intT = Int::class.javaPrimitiveType
        val bClass = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
        val builder = bClass.getConstructor(String::class.java, intT, intT, intT)
            .newInstance("LoomVirtualScreen", width, height, dpi)
        bClass.getMethod("setFlags", intT).invoke(builder, flags)
        bClass.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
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
                    "toString" -> "LoomVdCallback"
                    else -> null
                }
            }
        )

        val createMethod = dmClass.methods.firstOrNull {
            it.name == "createVirtualDisplay" &&
                it.parameterTypes.isNotEmpty() &&
                it.parameterTypes[0].name.endsWith("VirtualDisplayConfig")
        } ?: error("IDisplayManager.createVirtualDisplay(VirtualDisplayConfig, ...) not found")

        val args = arrayOfNulls<Any>(createMethod.parameterTypes.size)
        for (i in createMethod.parameterTypes.indices) {
            val pt = createMethod.parameterTypes[i]
            args[i] = when {
                pt.name.endsWith("VirtualDisplayConfig") -> config
                pt.name.endsWith("IVirtualDisplayCallback") -> cbProxy
                pt == String::class.java -> CALLING_PKG
                pt == Int::class.javaPrimitiveType -> 0
                pt == Boolean::class.javaPrimitiveType -> false
                else -> null // IMediaProjection / IVirtualDevice / etc.
            }
        }
        val displayId = (createMethod.invoke(dmI, *args) as? Int) ?: -1
        if (displayId <= 0) error("IDisplayManager.createVirtualDisplay returned $displayId")
        return ManagedDisplay(displayId, width, height, dpi, flags, dmI, cbProxy, surface)
    }

    private fun applyImeHidePolicy(displayId: Int) {
        runCatching {
            val binder = getSystemService("window") ?: return
            val wm = Class.forName("android.view.IWindowManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder) ?: return
            val m = wm.javaClass.methods.firstOrNull { it.name == "setDisplayImePolicy" && it.parameterTypes.size == 2 }
            if (m != null) {
                // DISPLAY_IME_POLICY_HIDE = 2: stops focused EditTexts on the virtual display
                // from popping the soft keyboard onto physical Display #0!
                m.invoke(wm, displayId, 2)
            }
        }.onFailure {
            Log.w(TAG, "setDisplayImePolicy($displayId) skipped: ${unwrap(it).message}")
        }
    }

    private fun acquirePerDisplayWakeLock(vd: ManagedDisplay) {
        runCatching {
            val binder = getSystemService("power") ?: return
            val pm = Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder) ?: return
            val m = pm.javaClass.methods.firstOrNull { it.name == "acquireWakeLock" } ?: return
            val token = Binder()
            val lockFlags = 0x0000000a or 0x10000000 // SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP
            val types = m.parameterTypes
            val args = arrayOfNulls<Any>(types.size)
            var intIdx = 0
            for (i in types.indices) {
                args[i] = when {
                    types[i] == IBinder::class.java -> token
                    types[i] == Int::class.javaPrimitiveType -> if (intIdx++ == 0) lockFlags else vd.id
                    types[i] == String::class.java -> if (i == 2) "LoomVD:${vd.id}" else CALLING_PKG
                    else -> null
                }
            }
            m.invoke(pm, *args)
            vd.wakeToken = token
        }.onFailure {
            Log.w(TAG, "acquirePerDisplayWakeLock(${vd.id}) skipped: ${unwrap(it).message}")
        }
    }

    private fun releasePerDisplayWakeLock(vd: ManagedDisplay) {
        val token = vd.wakeToken ?: return
        vd.wakeToken = null
        runCatching {
            val binder = getSystemService("power") ?: return
            val pm = Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder) ?: return
            pm.javaClass.methods.firstOrNull { it.name == "releaseWakeLock" }?.invoke(pm, token, 0)
        }
    }

    private fun injectInputEvent(ev: InputEvent, displayId: Int) {
        if (injectMethod == null) {
            val binder = getSystemService("input") ?: error("ServiceManager.getService('input') returned null")
            val iface = Class.forName("android.hardware.input.IInputManager")
            inputIface = Class.forName("android.hardware.input.IInputManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)
            injectMethod = iface.methods.firstOrNull { it.name == "injectInputEvent" && it.parameterTypes.size in 2..3 }
                ?: error("IInputManager.injectInputEvent not found")
            setDisplayIdMethod = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
        }
        setDisplayIdMethod?.invoke(ev, displayId)
        val m = injectMethod ?: error("injectMethod not initialized")
        if (m.parameterTypes.size == 2) {
            m.invoke(inputIface, ev, 0)
        } else {
            m.invoke(inputIface, ev, 0, -1)
        }
    }

    private fun getSystemService(name: String): IBinder? {
        return Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, name) as? IBinder
    }

    private fun runShell(cmd: String): String = try {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        out.take(8000)
    } catch (t: Throwable) {
        "ERR:${t.message}"
    }

    private fun cleanup(vd: ManagedDisplay) {
        releasePerDisplayWakeLock(vd)
        runCatching {
            Class.forName("android.hardware.display.IDisplayManager")
                .getMethod("releaseVirtualDisplay", Class.forName("android.hardware.display.IVirtualDisplayCallback"))
                .invoke(vd.dm, vd.cb)
        }
        runCatching { vd.surface?.release() }
        vd.surface = null
    }

    private fun unwrap(t: Throwable): Throwable = (t as? InvocationTargetException)?.targetException ?: t
}
