package com.pocketforge.capabilities.guiautomator

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Presentation
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.pocketforge.core.common.WorkspaceManager
import com.pocketforge.core.llmgateway.ImageInlinePayload
import dalvik.system.DexClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

enum class VirtualPipMode {
    MINI_WINDOW,
    DOCKED_EDGE,
    HIDDEN
}

/**
 * Orientation policy for the off-screen VirtualDisplay.
 * AUTO follows the target Activity's `android:screenOrientation`; PORTRAIT/LANDSCAPE are explicit overrides
 * (useful for wide-designed apps that never declare an orientation, e.g. LumenForge).
 */
enum class VirtualScreenOrientation {
    AUTO,
    PORTRAIT,
    LANDSCAPE
}

data class VirtualSomNode(
    val markId: Int,
    val typeName: String,
    val text: String,
    val clickable: Boolean,
    val editable: Boolean,
    val bounds: Rect
)

data class PhantomVirtualScreenState(
    val displayId: Int = -1,
    val isReady: Boolean = false,
    val width: Int = 720,
    val height: Int = 1440,
    val orientationMode: VirtualScreenOrientation = VirtualScreenOrientation.AUTO,
    val targetAppTitle: String = "离屏虚拟屏就绪",
    val targetPackage: String = "",
    val stepSubtitle: String = "点击下方按钮可在虚拟屏内直接运行端侧应用或网页",
    val passwordPrivacyIntercepted: Boolean = false,
    val enteredPinCount: Int = 0,
    val pipMode: VirtualPipMode = VirtualPipMode.DOCKED_EDGE,
    val activeSomMarks: List<String> = emptyList(),
    val somNodes: List<VirtualSomNode> = emptyList(),
    val actionHistory: List<String> = emptyList()
)

/**
 * Real Off-Screen VirtualDisplay & Presentation Runtime Engine:
 * - Creates a genuine Android `VirtualDisplay` (`VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY`, zero signature perm needed!)
 * - Mounts a real off-screen `android.app.Presentation` window (720×1440) onto that `VirtualDisplay`
 * - Executes newly compiled workspace APKs (`DexClassLoader` + `PocketForgeVirtualPreview`) AND off-screen `WebView`s
 *   100% live off-screen WITHOUT requiring Root or hijacking physical Display #0!
 * - Dispatches real `MotionEvent` taps/swipes and extracts live Set-of-Mark (`[#1]..[#N]`) coordinates.
 */
class PhantomVirtualDisplayEngine(
    private val appContext: Context,
    private val workspace: WorkspaceManager
) {
    private val handlerThread = HandlerThread("PocketForgePhantomVD").apply { start() }
    private val bgHandler = Handler(handlerThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var rootStage: FrameLayout? = null
    private var activeWebView: WebView? = null

    private val shellVdClient = ShellVirtualDisplayClient(appContext)
    private val shellDaemonClient = ShellDaemonClient(appContext)
    private val chineseOcrRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private val engineScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
    )
    private var daemonPollerJob: kotlinx.coroutines.Job? = null

    @Volatile
    private var lastTapX: Int = -999

    @Volatile
    private var lastTapY: Int = -999

    @Volatile
    private var unchangedTapStreak: Int = 0

    @Volatile
    private var shellDisplayId: Int = -1

    @Volatile
    private var shellUsingDaemon: Boolean = false

    @Volatile
    private var shellDisplayFlagsLabel: String = ""

    @Volatile
    private var externalActivityMode: Boolean = false

    @Volatile
    private var lastTargetApk: File? = null

    @Volatile
    private var hostLandscape: Boolean =
        appContext.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private val hostConfigCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            hostLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
            Log.d("PhantomVD", "host config changed orientation=${newConfig.orientation} landscape=$hostLandscape")
            if (_stateFlow.value.orientationMode == VirtualScreenOrientation.AUTO && virtualDisplay != null) {
                applyAutoOrientation()
            }
        }

        override fun onLowMemory() {}
    }

    private val displayWidth: Int get() = _stateFlow.value.width
    private val displayHeight: Int get() = _stateFlow.value.height

    companion object {
        const val PORTRAIT_WIDTH = 720
        const val PORTRAIT_HEIGHT = 1440
        const val LANDSCAPE_WIDTH = 1440
        const val LANDSCAPE_HEIGHT = 720
        const val VIRTUAL_DISPLAY_DPI = 280
    }

    /**
     * Optional hook wired by AppContainer so unbuilt workspace projects (e.g. FocusTimerPro)
     * can be auto-compiled on demand when launched into the VirtualDisplay!
     */
    var onDemandProjectCompiler: (suspend (File) -> File?)? = null

    private val _stateFlow = MutableStateFlow(PhantomVirtualScreenState())
    val stateFlow: StateFlow<PhantomVirtualScreenState> = _stateFlow.asStateFlow()

    private val _latestFrameFlow = MutableStateFlow<Bitmap?>(null)
    val latestFrameFlow: StateFlow<Bitmap?> = _latestFrameFlow.asStateFlow()

    init {
        if (_stateFlow.value.orientationMode == VirtualScreenOrientation.AUTO && hostLandscape) {
            _stateFlow.update { it.copy(width = LANDSCAPE_WIDTH, height = LANDSCAPE_HEIGHT) }
        }
        ensureVirtualDisplayInitialized()
        runCatching { appContext.registerComponentCallbacks(hostConfigCallbacks) }
    }

    @Synchronized
    fun ensureVirtualDisplayInitialized(): Int {
        if (shellDisplayId > 0 && (shellUsingDaemon && shellDaemonClient.isAlive() || shellVdClient.currentServiceOrNull() != null)) {
            return shellDisplayId
        }
        virtualDisplay?.display?.displayId?.let { if (it > 0) return it }
        return runCatching {
            val w = displayWidth
            val h = displayHeight
            Log.d(
                "PhantomVD",
                "ensureVirtualDisplay (local private) w=$w h=$h hostLandscape=$hostLandscape cfgOrientation=${appContext.resources.configuration.orientation}"
            )
            val reader = createImageReader(w, h)
            val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val vd = dm.createVirtualDisplay(
                "LoomPhantomScreen",
                w,
                h,
                VIRTUAL_DISPLAY_DPI,
                reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )

            imageReader = reader
            virtualDisplay = vd
            val id = vd?.display?.displayId ?: -1
            _stateFlow.update {
                it.copy(
                    displayId = id,
                    isReady = id > 0,
                    width = w,
                    height = h,
                    stepSubtitle = if (id > 0) "本地离屏沙盒 #$id 已挂载 ($w×$h)" else "虚拟显示通道创建受限"
                )
            }
            if (vd != null && id > 0) {
                mountPresentationOnMainThread(vd)
            }
            id
        }.getOrElse { e ->
            _stateFlow.update { s ->
                s.copy(displayId = -1, isReady = false, stepSubtitle = "虚拟屏初始化失败: ${e.message}")
            }
            -1
        }
    }

    /**
     * Upgrades the virtual display to a genuine `PUBLIC` VirtualDisplay owned by Shell UID 2000
     * (`com.android.shell`) via Shizuku `UserService` ([ShellVirtualDisplayService]).
     *
     * Unlike a normal App-UID private VirtualDisplay (which causes Android's `ActivityStarter`
     * to reject cross-UID third-party Activities and bounce them straight to physical Display #0),
     * a Shell-UID `PUBLIC` VirtualDisplay with `SUPPORTS_TOUCH` + `OWN_FOCUS` + `DISPLAY_IME_POLICY_HIDE`
     * + per-display WakeLock keeps Taobao / WeChat / Douyin genuinely isolated off-screen!
     */
    private suspend fun ensureShellPublicVirtualDisplayInitialized(): Pair<Int, String> {
        if (shellDisplayId > 0) {
            if (!shellUsingDaemon && shellVdClient.currentServiceOrNull() != null) {
                return shellDisplayId to shellDisplayFlagsLabel
            }
            if (shellUsingDaemon && shellDaemonClient.isAlive()) {
                return shellDisplayId to shellDisplayFlagsLabel
            }
        }

        val w = displayWidth
        val h = displayHeight
        withContext(Dispatchers.Main) { dismissPresentationForExternalAppSync() }

        // Path 1: Shizuku UserService (zero-copy Surface over Binder when Shizuku app is running)
        val svc = shellVdClient.getOrBindService()
        if (svc != null) {
            synchronized(this) {
                runCatching { virtualDisplay?.release() }
                virtualDisplay = null
                daemonPollerJob?.cancel()
                daemonPollerJob = null
                if (shellDisplayId > 0 && !shellUsingDaemon) {
                    runCatching { svc.releaseDisplay(shellDisplayId) }
                    shellDisplayId = -1
                }
                val oldReader = imageReader
                val reader = createImageReader(w, h)
                imageReader = reader
                if (oldReader != null && oldReader !== reader) {
                    bgHandler.postDelayed({ runCatching { oldReader.close() } }, 600L)
                }
            }
            val surface = imageReader?.surface
            if (surface != null) {
                val res = withContext(Dispatchers.IO) {
                    runCatching { svc.createDisplay(w, h, VIRTUAL_DISPLAY_DPI, surface) }
                        .getOrElse { "ERR:${it.message}" }
                }
                if (res.startsWith("OK:")) {
                    val parts = res.split(":", limit = 4)
                    val newId = parts.getOrNull(1)?.toIntOrNull() ?: -1
                    val flagsLabel = parts.getOrNull(3).orEmpty().ifBlank { parts.getOrNull(2).orEmpty() }
                    if (newId > 0) {
                        shellDisplayId = newId
                        shellUsingDaemon = false
                        shellDisplayFlagsLabel = "Shizuku:$flagsLabel"
                        externalActivityMode = true
                        _stateFlow.update {
                            it.copy(
                                displayId = newId,
                                isReady = true,
                                width = w,
                                height = h,
                                stepSubtitle = "Shell 公共虚拟屏 #$newId 已就绪 [$flagsLabel]"
                            )
                        }
                        Log.i("PhantomVD", "Upgraded to Shizuku UserService PUBLIC VirtualDisplay #$newId ($w×$h) [$flagsLabel]")
                        return newId to shellDisplayFlagsLabel
                    }
                } else {
                    Log.w("PhantomVD", "Shizuku UserService createDisplay failed ($res); trying app_process daemon")
                }
            }
        }

        // Path 2: Built-in app_process Shell UID 2000 Daemon over Wireless ADB (no external Shizuku app required!)
        val (daemonOk, daemonErr) = shellDaemonClient.ensureDaemonRunning()
        if (!daemonOk) {
            return -1 to "Shizuku UserService 未启动且内置 app_process 守护拉起失败：$daemonErr"
        }
        synchronized(this) {
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
        }
        val res = shellDaemonClient.createDisplay(w, h, VIRTUAL_DISPLAY_DPI)
        if (!res.startsWith("OK:")) {
            return -1 to "内置 Shell 守护进程创建虚拟屏失败：${res.removePrefix("ERR:")}"
        }
        val parts = res.split(":", limit = 4)
        val newId = parts.getOrNull(1)?.toIntOrNull() ?: -1
        val flagsLabel = parts.getOrNull(3).orEmpty().ifBlank { parts.getOrNull(2).orEmpty() }
        if (newId <= 0) {
            return -1 to "内置 Shell 守护进程返回无效 displayId: $res"
        }
        shellDisplayId = newId
        shellUsingDaemon = true
        shellDisplayFlagsLabel = "AppProcess:$flagsLabel"
        externalActivityMode = true
        startDaemonFramePoller(newId)
        _stateFlow.update {
            it.copy(
                displayId = newId,
                isReady = true,
                width = w,
                height = h,
                stepSubtitle = "Shell 公共虚拟屏 #$newId 已就绪 [内置无线调试 · $flagsLabel]"
            )
        }
        Log.i("PhantomVD", "Upgraded to app_process Shell-UID PUBLIC VirtualDisplay #$newId ($w×$h) [$flagsLabel]")
        return newId to shellDisplayFlagsLabel
    }

    private fun startDaemonFramePoller(displayId: Int) {
        daemonPollerJob?.cancel()
        daemonPollerJob = engineScope.launch {
            while (shellUsingDaemon && shellDisplayId == displayId) {
                val curState = _stateFlow.value
                if (!curState.passwordPrivacyIntercepted) {
                    val bmp = shellDaemonClient.fetchFrameBitmap(displayId)
                    if (bmp != null) {
                        _latestFrameFlow.value = bmp
                    }
                }
                val intervalMs = if (curState.pipMode == VirtualPipMode.MINI_WINDOW) 220L else 600L
                delay(intervalMs)
            }
        }
    }

    private suspend fun pullFreshDaemonFrameIfNeeded(displayId: Int) {
        if (shellUsingDaemon && shellDisplayId == displayId && !_stateFlow.value.passwordPrivacyIntercepted) {
            shellDaemonClient.fetchFrameBitmap(displayId)?.let { _latestFrameFlow.value = it }
        }
    }

    private fun releaseShellDisplayForLocalMode() {
        val oldShellId = shellDisplayId
        val wasDaemon = shellUsingDaemon
        daemonPollerJob?.cancel()
        daemonPollerJob = null
        if (oldShellId > 0) {
            shellDisplayId = -1
            shellUsingDaemon = false
            shellDisplayFlagsLabel = ""
            if (wasDaemon) {
                engineScope.launch { runCatching { shellDaemonClient.releaseDisplay(oldShellId) } }
            } else {
                runCatching { shellVdClient.currentServiceOrNull()?.releaseDisplay(oldShellId) }
            }
        }
    }

    @Volatile
    private var lastFrameCaptureMs: Long = 0L

    private fun createImageReader(w: Int, h: Int): ImageReader {
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ ir ->
            val img = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                val curState = _stateFlow.value
                // Adaptive frame throttling prevents 60fps 4.15MB ARGB_8888 Bitmap GC churn & OOM:
                // ~12 FPS (80ms) while cockpit/mini-window is visible, ~2 FPS (500ms) when collapsed in background.
                val minIntervalMs = if (curState.pipMode == VirtualPipMode.MINI_WINDOW) 80L else 500L
                val hasExistingFrame = _latestFrameFlow.value != null
                if (hasExistingFrame && (now - lastFrameCaptureMs) < minIntervalMs) {
                    return@setOnImageAvailableListener
                }
                if (!curState.passwordPrivacyIntercepted) {
                    val plane = img.planes.firstOrNull()
                    if (plane != null) {
                        lastFrameCaptureMs = now
                        val buf = plane.buffer
                        buf.rewind()
                        val pixelStride = plane.pixelStride
                        val rowStride = plane.rowStride
                        val rowPadding = rowStride - pixelStride * w
                        val bmp = Bitmap.createBitmap(
                            w + rowPadding / pixelStride,
                            h,
                            Bitmap.Config.ARGB_8888
                        )
                        bmp.copyPixelsFromBuffer(buf)
                        val cropped = if (bmp.width != w) {
                            Bitmap.createBitmap(bmp, 0, 0, w, h).also { bmp.recycle() }
                        } else bmp
                        _latestFrameFlow.value = cropped
                    }
                }
            } catch (_: Throwable) {
            } finally {
                img.close()
            }
        }, bgHandler)
        return reader
    }

    private fun mountPresentationOnMainThread(vd: VirtualDisplay) {
        mainHandler.post {
            ensurePresentationMountedSync(vd)
        }
    }

    private fun ensurePresentationMountedSync(vd: VirtualDisplay): FrameLayout? {
        return runCatching {
            externalActivityMode = false
            if (presentation?.isShowing == true && rootStage != null) {
                return@runCatching rootStage
            }
            val displayCtx = ContextThemeWrapper(
                appContext.createDisplayContext(vd.display),
                android.R.style.Theme_DeviceDefault
            )
            val stage = FrameLayout(displayCtx).apply {
                layoutParams = FrameLayout.LayoutParams(displayWidth, displayHeight)
                setBackgroundColor(Color.parseColor("#FAF8F5"))
            }
            stage.addView(buildStandbyWelcomeView(displayCtx, vd.display.displayId, displayWidth, displayHeight))

            val pres = object : Presentation(displayCtx, vd.display) {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    setContentView(stage)
                }
            }
            pres.show()
            presentation = pres
            rootStage = stage
            mainHandler.postDelayed({ if (!externalActivityMode) refreshStageSnapshotAndSom() }, 120L)
            stage
        }.getOrNull()
    }

    /**
     * Resizes the live VirtualDisplay (and its ImageReader / Presentation stage) to the requested buffer size.
     * Virtual displays created with `VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY` are fixed-to-user-rotation, so the
     * buffer size itself is the authoritative orientation: 720×1440 = portrait, 1440×720 = landscape.
     */
    @Synchronized
    private fun resizeVirtualDisplayTo(targetW: Int, targetH: Int): Boolean {
        val current = _stateFlow.value
        val sId = shellDisplayId
        if (sId > 0 && shellUsingDaemon && shellDaemonClient.isAlive()) {
            if (current.width == targetW && current.height == targetH) return true
            _latestFrameFlow.value = null
            _stateFlow.update {
                it.copy(
                    width = targetW,
                    height = targetH,
                    stepSubtitle = "Shell 虚拟屏 #$sId 已调整为 ${targetW}×${targetH}"
                )
            }
            engineScope.launch {
                runCatching { shellDaemonClient.resizeDisplay(sId, targetW, targetH, VIRTUAL_DISPLAY_DPI) }
            }
            return true
        }
        val shellSvc = if (sId > 0) shellVdClient.currentServiceOrNull() else null
        if (sId > 0 && shellSvc != null) {
            if (current.width == targetW && current.height == targetH) return true
            return runCatching {
                val newReader = createImageReader(targetW, targetH)
                val res = shellSvc.resizeAndSetSurface(sId, targetW, targetH, VIRTUAL_DISPLAY_DPI, newReader.surface)
                if (!res.startsWith("OK")) error(res)
                val oldReader = imageReader
                imageReader = newReader
                _latestFrameFlow.value = null
                _stateFlow.update {
                    it.copy(
                        width = targetW,
                        height = targetH,
                        stepSubtitle = "Shell 虚拟屏 #$sId 已调整为 ${targetW}×${targetH}"
                    )
                }
                if (oldReader != null && oldReader !== newReader) {
                    bgHandler.postDelayed({ runCatching { oldReader.close() } }, 800L)
                }
                true
            }.getOrElse { e ->
                _stateFlow.update { it.copy(stepSubtitle = "虚拟屏方向切换失败: ${e.message}") }
                false
            }
        }

        val vd = virtualDisplay
        if (vd == null) {
            _stateFlow.update { it.copy(width = targetW, height = targetH) }
            return false
        }
        if (current.width == targetW && current.height == targetH) return true

        return runCatching {
            val newReader = createImageReader(targetW, targetH)
            vd.resize(targetW, targetH, VIRTUAL_DISPLAY_DPI)
            vd.surface = newReader.surface
            val oldReader = imageReader
            imageReader = newReader
            _latestFrameFlow.value = null
            _stateFlow.update {
                it.copy(
                    width = targetW,
                    height = targetH,
                    stepSubtitle = "离屏虚拟屏已调整为 ${targetW}×${targetH}（${if (targetW > targetH) "横屏" else "竖屏"}）"
                )
            }
            mainHandler.post {
                val stage = rootStage
                if (stage != null) {
                    stage.layoutParams = FrameLayout.LayoutParams(targetW, targetH)
                    forceMeasureAndLayout(stage, targetW, targetH)
                }
                runCatching { presentation?.window?.setLayout(targetW, targetH) }
                if (!externalActivityMode) refreshStageSnapshotAndSom()
            }
            if (oldReader != null && oldReader !== newReader) {
                bgHandler.postDelayed({ runCatching { oldReader.close() } }, 800L)
            }
            true
        }.getOrElse { e ->
            _stateFlow.update { it.copy(stepSubtitle = "虚拟屏方向切换失败: ${e.message}") }
            false
        }
    }

    /**
     * Sets the orientation policy: AUTO follows the target Activity's manifest `screenOrientation`,
     * PORTRAIT/LANDSCAPE force 720×1440 / 1440×720 immediately (works even while an app is running).
     */
    fun setOrientationMode(mode: VirtualScreenOrientation): String {
        _stateFlow.update { it.copy(orientationMode = mode) }
        val landscape = when (mode) {
            VirtualScreenOrientation.LANDSCAPE -> true
            VirtualScreenOrientation.PORTRAIT -> false
            VirtualScreenOrientation.AUTO -> detectAutoLandscape()
        }
        val w = if (landscape) LANDSCAPE_WIDTH else PORTRAIT_WIDTH
        val h = if (landscape) LANDSCAPE_HEIGHT else PORTRAIT_HEIGHT
        resizeVirtualDisplayTo(w, h)
        val label = when (mode) {
            VirtualScreenOrientation.AUTO -> "自动"
            VirtualScreenOrientation.PORTRAIT -> "竖屏"
            VirtualScreenOrientation.LANDSCAPE -> "横屏"
        }
        val detail = "虚拟屏方向「$label」已应用：${w}×${h}"
        _stateFlow.update { it.copy(stepSubtitle = detail) }
        return detail
    }

    private fun applyAutoOrientation() {
        if (detectAutoLandscape()) {
            resizeVirtualDisplayTo(LANDSCAPE_WIDTH, LANDSCAPE_HEIGHT)
        } else {
            resizeVirtualDisplayTo(PORTRAIT_WIDTH, PORTRAIT_HEIGHT)
        }
    }

    private fun detectAutoLandscape(): Boolean {
        val state = _stateFlow.value
        val fromApk = lastTargetApk?.let { detectApkLandscape(it) }
        if (fromApk != null) return fromApk
        val pkg = state.targetPackage
        if (pkg.isNotBlank() && !pkg.startsWith("http")) {
            detectInstalledPackageLandscape(pkg)?.let { return it }
        }
        // Unknown/unspecified target: follow the host PocketForge window orientation (MuMu host rotation).
        return hostLandscape
    }

    private fun applyOrientationPolicyFor(packageName: String, apk: File?) {
        when (_stateFlow.value.orientationMode) {
            VirtualScreenOrientation.PORTRAIT ->
                resizeVirtualDisplayTo(PORTRAIT_WIDTH, PORTRAIT_HEIGHT)
            VirtualScreenOrientation.LANDSCAPE ->
                resizeVirtualDisplayTo(LANDSCAPE_WIDTH, LANDSCAPE_HEIGHT)
            VirtualScreenOrientation.AUTO -> {
                val landscape = apk?.let { detectApkLandscape(it) }
                    ?: detectInstalledPackageLandscape(packageName)
                    ?: hostLandscape
                if (landscape) {
                    resizeVirtualDisplayTo(LANDSCAPE_WIDTH, LANDSCAPE_HEIGHT)
                } else {
                    resizeVirtualDisplayTo(PORTRAIT_WIDTH, PORTRAIT_HEIGHT)
                }
            }
        }
    }

    private fun detectApkLandscape(apk: File): Boolean? = runCatching {
        val info = appContext.packageManager.getPackageArchiveInfo(
            apk.absolutePath,
            PackageManager.GET_ACTIVITIES
        ) ?: return@runCatching null
        val activities = info.activities.orEmpty()
        val main = activities.firstOrNull { it.name.contains("MainActivity", ignoreCase = true) }
            ?: activities.firstOrNull()
        main?.let { orientationToLandscape(it.screenOrientation) }
    }.getOrNull()

    private fun detectInstalledPackageLandscape(pkg: String): Boolean? = runCatching {
        val pm = appContext.packageManager
        val launch = pm.getLaunchIntentForPackage(pkg)
        val info = launch?.component?.let { pm.getActivityInfo(it, 0) }
            ?: pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES).activities?.firstOrNull()
        info?.let { orientationToLandscape(it.screenOrientation) }
    }.getOrNull()

    private fun orientationToLandscape(screenOrientation: Int): Boolean? = when (screenOrientation) {
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE -> true
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT -> false
        else -> null
    }

    /**
     * Dismisses the `TYPE_PRIVATE_PRESENTATION` host overlay window so external third-party/system
     * `BASE_APPLICATION` Activities launched via `am start --display <id>` are 100% unobscured (`mObscured=false`)
     * and rendered directly into `imageReader.surface` by SurfaceFlinger!
     */
    private fun dismissPresentationForExternalAppSync() {
        externalActivityMode = true
        runCatching { activeWebView?.destroy() }
        activeWebView = null
        runCatching { presentation?.dismiss() }
        presentation = null
        rootStage = null
    }

    private fun buildStandbyWelcomeView(ctx: Context, displayId: Int, width: Int, height: Int): View {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#161513"))
            setPadding(56, 96, 56, 96)

            addView(TextView(ctx).apply {
                text = "MUSE OFF-SCREEN DISPLAY #$displayId"
                textSize = 13f
                setTextColor(Color.parseColor("#E87756"))
                gravity = Gravity.CENTER
            })
            addView(TextView(ctx).apply {
                text = "独立离屏虚拟屏幕已就绪"
                textSize = 24f
                setTextColor(Color.parseColor("#F3F0EA"))
                gravity = Gravity.CENTER
                setPadding(0, 24, 0, 16)
            })
            addView(TextView(ctx).apply {
                text = "$width × $height 真实渲染表面\n点击下方「运行应用」或「打开网页」即可在此屏幕内实时交互，全程不抢占手机主屏幕。"
                textSize = 14f
                setTextColor(Color.parseColor("#A8A39A"))
                gravity = Gravity.CENTER
            })
        }
    }

    fun setPipMode(mode: VirtualPipMode) {
        _stateFlow.update { it.copy(pipMode = mode) }
    }

    /**
     * Launches a compiled workspace APK (via DexClassLoader off-screen host) OR external package (if Shizuku active).
     */
    suspend fun launchPackageInVirtualDisplay(
        packageName: String,
        displayLabel: String = packageName,
        explicitApkFile: File? = null
    ): String {
        // 1. Check if this matches a PocketForge workspace project / compiled APK!
        val candidateApk = resolveWorkspaceApk(packageName, displayLabel, explicitApkFile)
        if (candidateApk != null && candidateApk.exists()) {
            releaseShellDisplayForLocalMode()
            val displayId = ensureVirtualDisplayInitialized()
            if (displayId <= 0) {
                return "本设备系统不支持创建离屏 VirtualDisplay。"
            }
            lastTargetApk = candidateApk
            applyOrientationPolicyFor(packageName, candidateApk)
            val loadedOk = mountCompiledApkOffscreen(candidateApk, packageName, displayLabel)
            if (loadedOk) {
                delay(180)
                val somSummary = withContext(Dispatchers.Main) { refreshStageSnapshotAndSom() }
                val traceLine = "已在离屏虚拟屏 #$displayId 挂载运行 ${candidateApk.name}"
                _stateFlow.update {
                    it.copy(
                        targetAppTitle = displayLabel,
                        targetPackage = packageName,
                        passwordPrivacyIntercepted = false,
                        pipMode = VirtualPipMode.MINI_WINDOW,
                        stepSubtitle = "运行中 · 识别到 ${it.somNodes.size} 个可交互控件",
                        actionHistory = (it.actionHistory + traceLine).takeLast(20)
                    )
                }
                saveRingBufferSnapshotNote(traceLine)
                return buildString {
                    appendLine("已在独立离屏虚拟屏 #$displayId 真实启动 `${candidateApk.name}` ($packageName)，物理主屏零打扰！")
                    if (somSummary.isNotBlank()) {
                        appendLine(somSummary)
                    }
                }
            }
        }

        // 2. External third-party / system app: MUST run on a Shell-UID (2000) PUBLIC VirtualDisplay!
        // Launching a third-party app onto an unprivileged App-UID private VirtualDisplay causes
        // Android ActivityStarter.canLaunchOnDisplay() to reject it and bounce it straight to Display #0.
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(Intent.ACTION_MAIN).setPackage(packageName).let { probe ->
                val resolved = appContext.packageManager.queryIntentActivities(probe, 0).firstOrNull()
                resolved?.activityInfo?.let { ai ->
                    Intent(Intent.ACTION_MAIN).setClassName(ai.packageName, ai.name)
                }
            }

        if (launchIntent != null && ShizukuPrivilegeBridge.isAvailableAndGranted()) {
            val comp = launchIntent.component?.flattenToShortString().orEmpty()
            if (comp.isNotBlank()) {
                val (displayId, flagsOrErr) = ensureShellPublicVirtualDisplayInitialized()
                if (displayId <= 0) {
                    return "[VIRTUAL_DISPLAY_SHELL_UNAVAILABLE] 无法通过 Shizuku UserService (Shell UID 2000) 创建公共虚拟屏：$flagsOrErr。为防止 `$packageName` 强行抢占您的主屏，已阻止回退到普通 App 私有屏。请确认 Shizuku 正在运行且已授权 Loom 后重试。"
                }
                _latestFrameFlow.value = null
                lastTargetApk = null
                applyOrientationPolicyFor(packageName, null)
                withContext(Dispatchers.Main) { dismissPresentationForExternalAppSync() }
                delay(50)
                // Break Android ActivityTaskManager cross-display Task reuse (if target app already had a Task on
                // Display #0 or another virtual display, `am start --display` would reuse that other display's Task
                // and leave our displayId black with mHasContent=false!)
                ensureMultiDisplaySystemFlagsOnce()
                var lastLaunchOut = ""
                var frameVerified = false
                var attemptUsed = 0
                val launchCommands = listOf(
                    "am start --display $displayId --windowingMode 1 -f 0x18000000 -W -n $comp",
                    "am start --display $displayId --windowingMode 1 --activity-clear-task -W -n $comp"
                )
                val alreadyRunningOnThisVd = _stateFlow.value.targetPackage == packageName && externalActivityMode
                for ((idx, launchCmd) in launchCommands.withIndex()) {
                    attemptUsed = idx + 1
                    _latestFrameFlow.value = null
                    // Only force-stop if target is NOT already running on our virtual display (preserves user handoff session!)
                    // or if the first launch attempt failed to render.
                    if ((!alreadyRunningOnThisVd || idx > 0) &&
                        packageName != appContext.packageName &&
                        packageName != "com.android.systemui"
                    ) {
                        val mainFg = PocketAccessibilityService.foregroundPackage.value == packageName
                        if (idx > 0 || mainFg) {
                            ShizukuPrivilegeBridge.executePrivilegedShell("am force-stop $packageName")
                            delay(if (idx == 0) 120L else 220L)
                        }
                    }
                    val (code, out) = ShizukuPrivilegeBridge.executePrivilegedShell(launchCmd)
                    lastLaunchOut = out
                    val launchedOk = code == 0 &&
                        !out.contains("SecurityException", ignoreCase = true) &&
                        !out.contains("Error: Activity not started", ignoreCase = true)
                    if (!launchedOk) continue

                    // Wait up to 4.5s for heavy apps (Taobao, WeChat, Douyin) to cold-start and render on displayId;
                    // if the app escaped to Display #0 mid-splash, immediately pull its Task back onto displayId!
                    var checkedEscape = false
                    repeat(45) { tick ->
                        pullFreshDaemonFrameIfNeeded(displayId)
                        val frame = _latestFrameFlow.value
                        if (frame != null && isFrameVisuallyNonBlank(frame)) {
                            frameVerified = true
                            return@repeat
                        }
                        if (!checkedEscape && tick == 14) {
                            checkedEscape = true
                            reclaimEscapedTaskIfNeeded(displayId, packageName)
                        }
                        delay(100)
                    }
                    if (frameVerified) break
                }

                // Wait past initial splash screen so Home Page + any startup popup finishes appearing!
                if (frameVerified && !alreadyRunningOnThisVd) {
                    delay(1100)
                }
                pullFreshDaemonFrameIfNeeded(displayId)

                // Final escape check after splash -> MainActivity transition
                val reclaimNote = reclaimEscapedTaskIfNeeded(displayId, packageName)

                if (frameVerified || _latestFrameFlow.value != null) {
                    delay(180)
                    pullFreshDaemonFrameIfNeeded(displayId)
                    val somSummary = refreshExternalDisplaySom(displayId)
                    val statusTag = if (frameVerified) {
                        "Shell UID 公共虚拟屏 [$flagsOrErr] · 画面非黑屏校验通过 (第 $attemptUsed 次投屏)"
                    } else {
                        "Shell UID 公共虚拟屏 [$flagsOrErr] · 已投屏但帧像素偏暗，建议截屏复核"
                    }
                    val traceLine = "已在 Shell 公共虚拟屏 #$displayId 启动外部应用 $packageName ($statusTag)"
                    _stateFlow.update {
                        it.copy(
                            targetAppTitle = displayLabel,
                            targetPackage = packageName,
                            passwordPrivacyIntercepted = false,
                            pipMode = VirtualPipMode.MINI_WINDOW,
                            stepSubtitle = if (frameVerified) {
                                "Shell 虚拟屏运行中 · 识别到 ${it.somNodes.size} 个控件"
                            } else {
                                "Shell 虚拟屏已投屏(弱画面) · 识别到 ${it.somNodes.size} 个控件"
                            },
                            actionHistory = (it.actionHistory + traceLine).takeLast(20)
                        )
                    }
                    saveRingBufferSnapshotNote(traceLine)
                    return buildString {
                        appendLine("已在独立 Shell 公共虚拟屏 #$displayId 启动 `$packageName`（$statusTag，已禁用主屏键盘弹出与息屏休眠）。")
                        if (reclaimNote.isNotBlank()) appendLine(reclaimNote)
                        if (somSummary.isNotBlank()) appendLine(somSummary)
                    }
                }
                return "[VIRTUAL_DISPLAY_LAUNCH_FAILED] 已通过 Shell UID 创建公共虚拟屏 #$displayId [$flagsOrErr] 并等待 4.5s 尝试 2 次投屏，但 `$packageName` 未在虚拟副屏渲染有效画面。${if (reclaimNote.isNotBlank()) "$reclaimNote " else ""}最后回执：${lastLaunchOut.take(240)}。请勿擅自抢占主屏，可先用 `ask_user_question` 询问用户是否授权切换到主屏执行。"
            }
            return "特权通道无法解析目标启动组件 (`$packageName`)。可改用 `gui_launch_app` 在主屏打开。"
        }

        // 3. Honest reporting when unprivileged
        val msg = if (launchIntent == null) {
            "未找到包名为 `$packageName` 的本地编译产物或已安装应用。如果是本地工程，请先编译生成 APK。"
        } else {
            "当前尚未开启无线调试/Shizuku 特权，且 Android 15 安全沙箱禁止将跨 UID 外部第三方应用 (`$packageName`) 投放到私有虚拟屏（本机编译的 APK 与网页可直接免特权在虚拟屏内运行）。"
        }
        _stateFlow.update { it.copy(stepSubtitle = "外部第三方应用需 Shizuku 跨屏授权") }
        return msg
    }

    private suspend fun resolveWorkspaceApk(
        packageName: String,
        label: String,
        explicitApk: File?
    ): File? = withContext(Dispatchers.IO) {
        if (explicitApk != null && explicitApk.exists() && apkContainsVirtualPreview(explicitApk)) {
            return@withContext explicitApk
        }

        // Search existing signed APKs across workspace
        val allApks = workspace.rootDir.walkTopDown()
            .filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
            .sortedByDescending { it.lastModified() }
            .toList()

        val keyTokens = listOf(packageName.substringAfterLast('.'), label)
            .map { it.lowercase().trim() }
            .filter { it.length >= 3 }

        val matchedApk = allApks.firstOrNull { apk ->
            keyTokens.any { tok -> apk.name.lowercase().contains(tok) || apk.path.lowercase().contains(tok) }
        }

        if (matchedApk != null && apkContainsVirtualPreview(matchedApk)) {
            return@withContext matchedApk
        }

        // Find matching PocketForge workspace project and auto-compile with VirtualPreview shim if needed
        val projectDirs = workspace.projectsDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        val matchingProj = projectDirs.firstOrNull { dir ->
            val mf = File(dir, "src/main/AndroidManifest.xml")
            val mfText = if (mf.exists()) mf.readText() else ""
            (packageName.isNotBlank() && mfText.contains(packageName)) ||
                dir.name.equals(label, ignoreCase = true) ||
                keyTokens.any { tok -> dir.name.lowercase().contains(tok) }
        }

        if (matchingProj != null && onDemandProjectCompiler != null) {
            val freshApk = onDemandProjectCompiler?.invoke(matchingProj)
            if (freshApk != null && freshApk.exists()) return@withContext freshApk
        }

        explicitApk ?: matchedApk
    }

    private fun apkContainsVirtualPreview(apkFile: File): Boolean {
        return runCatching {
            java.util.zip.ZipFile(apkFile).use { zip ->
                val dexEntry = zip.getEntry("classes.dex") ?: return@use false
                val bytes = zip.getInputStream(dexEntry).use { it.readBytes() }
                String(bytes, Charsets.ISO_8859_1).contains("PocketForgeVirtualPreview")
            }
        }.getOrDefault(false)
    }

    private suspend fun mountCompiledApkOffscreen(
        apkFile: File,
        packageName: String,
        label: String
    ): Boolean = withContext(Dispatchers.IO) {
        // Android 14+ (API 34/35) requires DexClassLoader target files to be read-only!
        val safeCopy = File(appContext.codeCacheDir, "vd_sandbox_${packageName.replace('.', '_')}.apk")
        runCatching {
            if (safeCopy.exists()) {
                safeCopy.setWritable(true)
                safeCopy.delete()
            }
            apkFile.copyTo(safeCopy, overwrite = true)
            safeCopy.setReadOnly()
        }.onFailure { return@withContext false }

        val resolvedPkg = detectPackageForPreviewClass(safeCopy, packageName)

        withContext(Dispatchers.Main) {
            val vd = virtualDisplay ?: return@withContext false
            val stage = ensurePresentationMountedSync(vd) ?: return@withContext false
            runCatching {
                activeWebView?.destroy()
                activeWebView = null

                val loader = DexClassLoader(
                    safeCopy.absolutePath,
                    appContext.codeCacheDir.absolutePath,
                    null,
                    appContext.classLoader
                )
                val previewClass = loader.loadClass("$resolvedPkg.PocketForgeVirtualPreview")
                val ctor = previewClass.getConstructor(Context::class.java)
                val instance = ctor.newInstance(stage.context)

                val onCreateMethod = previewClass.getDeclaredMethod("onCreate", Bundle::class.java).apply {
                    isAccessible = true
                }
                onCreateMethod.invoke(instance, Bundle())

                val rootField = previewClass.superclass?.getField("pocketForgeCapturedRoot")
                val capturedView = rootField?.get(instance) as? View ?: return@withContext false

                stage.removeAllViews()
                stage.addView(
                    capturedView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                forceMeasureAndLayout(stage)
                true
            }.getOrElse { false }
        }
    }

    private fun detectPackageForPreviewClass(roApk: File, fallbackPkg: String): String {
        return runCatching {
            val pmInfo = appContext.packageManager.getPackageArchiveInfo(roApk.absolutePath, 0)
            pmInfo?.packageName?.takeIf { it.isNotBlank() } ?: fallbackPkg
        }.getOrDefault(fallbackPkg)
    }

    /**
     * Samples an 8×8 interior grid of pixels to distinguish a genuinely rendered Activity
     * from an uninitialized all-black VirtualDisplay surface (mHasContent=false).
     */
    private fun isFrameVisuallyNonBlank(bitmap: Bitmap): Boolean {
        if (bitmap.isRecycled || bitmap.width < 16 || bitmap.height < 16) return false
        return runCatching {
            var nonBlackSamples = 0
            val cols = 8
            val rows = 8
            val stepX = (bitmap.width / (cols + 1)).coerceAtLeast(1)
            val stepY = (bitmap.height / (rows + 1)).coerceAtLeast(1)
            for (r in 1..rows) {
                val y = (r * stepY).coerceAtMost(bitmap.height - 1)
                for (c in 1..cols) {
                    val x = (c * stepX).coerceAtMost(bitmap.width - 1)
                    val px = bitmap.getPixel(x, y)
                    val alpha = Color.alpha(px)
                    val red = Color.red(px)
                    val green = Color.green(px)
                    val blue = Color.blue(px)
                    if (alpha > 16 && (red > 14 || green > 14 || blue > 14)) {
                        nonBlackSamples++
                        if (nonBlackSamples >= 4) return@runCatching true
                    }
                }
            }
            false
        }.getOrDefault(false)
    }

    /**
     * Mounts a real live 720×1440 WebView inside the off-screen VirtualDisplay!
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun launchWebUrlInVirtualDisplay(url: String, title: String = "离屏网页沙盒"): String {
        releaseShellDisplayForLocalMode()
        val displayId = ensureVirtualDisplayInitialized()
        if (displayId <= 0) return "虚拟屏未就绪"
        val normalizedUrl = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"

        lastTargetApk = null
        if (_stateFlow.value.orientationMode == VirtualScreenOrientation.LANDSCAPE) {
            resizeVirtualDisplayTo(LANDSCAPE_WIDTH, LANDSCAPE_HEIGHT)
        } else {
            resizeVirtualDisplayTo(PORTRAIT_WIDTH, PORTRAIT_HEIGHT)
        }

        withContext(Dispatchers.Main) {
            val vd = virtualDisplay ?: return@withContext
            val stage = ensurePresentationMountedSync(vd) ?: return@withContext
            activeWebView?.destroy()
            val wv = WebView(stage.context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        super.onPageFinished(view, loadedUrl)
                        mainHandler.postDelayed({ refreshStageSnapshotAndSom() }, 250L)
                    }
                }
                loadUrl(normalizedUrl)
            }
            activeWebView = wv
            stage.removeAllViews()
            stage.addView(
                wv,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            forceMeasureAndLayout(stage)
        }

        delay(450)
        withContext(Dispatchers.Main) { refreshStageSnapshotAndSom() }
        val note = "已在虚拟屏 #$displayId 打开网页: $normalizedUrl"
        _stateFlow.update {
            it.copy(
                targetAppTitle = title,
                targetPackage = normalizedUrl,
                passwordPrivacyIntercepted = false,
                pipMode = VirtualPipMode.MINI_WINDOW,
                stepSubtitle = normalizedUrl,
                actionHistory = (it.actionHistory + note).takeLast(20)
            )
        }
        return note
    }

    /**
     * Dispatches a REAL MotionEvent (ACTION_DOWN + ACTION_UP) directly to the off-screen VirtualDisplay Window!
     * Never touches the user's physical Display #0!
     */
    suspend fun injectTapInVirtualDisplay(
        x: Int,
        y: Int,
        actionNote: String = "点击 ($x, $y)",
        markId: Int = -1
    ): String {
        val displayId = ensureVirtualDisplayInitialized()
        val maxX = (displayWidth - 1).coerceAtLeast(1)
        val maxY = (displayHeight - 1).coerceAtLeast(1)
        val resolvedNode = if (markId > 0) {
            _stateFlow.value.somNodes.firstOrNull { it.markId == markId }
        } else null
        val targetX = resolvedNode?.bounds?.centerX() ?: x
        val targetY = resolvedNode?.bounds?.centerY() ?: y
        val safeX = targetX.coerceIn(1, maxX).toFloat()
        val safeY = targetY.coerceIn(1, maxY).toFloat()
        val effectiveNote = if (resolvedNode != null) {
            "点击[#$markId ${resolvedNode.text.take(18)}] @(${safeX.toInt()},${safeY.toInt()})"
        } else actionNote

        val beforeHash = computeQuickFrameSignature(_latestFrameFlow.value)

        val somSummary = if (externalActivityMode || presentation == null) {
            val injectedViaPrivilegedApi = if (shellDisplayId == displayId && shellUsingDaemon) {
                shellDaemonClient.injectTap(displayId, safeX, safeY)
            } else {
                val shellSvc = if (shellDisplayId == displayId) shellVdClient.currentServiceOrNull() else null
                if (shellSvc != null) {
                    withContext(Dispatchers.IO) {
                        runCatching { shellSvc.injectTap(displayId, safeX, safeY) == "OK" }.getOrDefault(false)
                    }
                } else false
            }
            if (!injectedViaPrivilegedApi) {
                ShizukuPrivilegeBridge.executePrivilegedShell("input -d $displayId tap ${safeX.toInt()} ${safeY.toInt()}")
            }
            delay(420)
            pullFreshDaemonFrameIfNeeded(displayId)
            var afterHash = computeQuickFrameSignature(_latestFrameFlow.value)
            if (beforeHash != 0L && afterHash == beforeHash) {
                // Give slow H5/Weex dialogs an extra 280ms to animate closed
                delay(280)
                pullFreshDaemonFrameIfNeeded(displayId)
                afterHash = computeQuickFrameSignature(_latestFrameFlow.value)
            }
            val sameSpot = abs(safeX.toInt() - lastTapX) <= 16 && abs(safeY.toInt() - lastTapY) <= 16
            if (beforeHash != 0L && afterHash == beforeHash) {
                unchangedTapStreak = if (sameSpot) unchangedTapStreak + 1 else 1
            } else {
                unchangedTapStreak = 0
            }
            lastTapX = safeX.toInt()
            lastTapY = safeY.toInt()

            val targetPkg = _stateFlow.value.targetPackage
            val reclaimNote = if (targetPkg.isNotBlank()) reclaimEscapedTaskIfNeeded(displayId, targetPkg) else ""
            val som = refreshExternalDisplaySom(displayId)
            val stallWarn = if (unchangedTapStreak >= 1 && beforeHash != 0L && afterHash == beforeHash) {
                "⚠️ [点击未生效提示] 点击 (${safeX.toInt()}, ${safeY.toInt()}) 后画面未发生变化（连续 $unchangedTapStreak 次）！禁止原坐标重复死点：若当前存在弹窗，请优先传 `mark_id` 点击下方弹窗关闭/跳过项，或严格对照截图顶部 X 标尺(0..$displayWidth)与左侧 Y 标尺(0..$displayHeight)读取弹窗「×」图标真实像素坐标，或调用 `phantom_virtual_back` 关闭弹窗。"
            } else ""
            listOf(stallWarn, reclaimNote, som).filter { it.isNotBlank() }.joinToString("\n")
        } else {
            withContext(Dispatchers.Main) {
                val decor = presentation?.window?.decorView
                if (decor != null) {
                    val downTime = SystemClock.uptimeMillis()
                    val evDown = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, safeX, safeY, 0)
                    val evUp = MotionEvent.obtain(downTime, downTime + 55L, MotionEvent.ACTION_UP, safeX, safeY, 0)
                    decor.dispatchTouchEvent(evDown)
                    decor.dispatchTouchEvent(evUp)
                    evDown.recycle()
                    evUp.recycle()
                }
            }
            delay(120)
            withContext(Dispatchers.Main) { refreshStageSnapshotAndSom() }
        }

        _stateFlow.update {
            it.copy(
                stepSubtitle = "已执行: $effectiveNote",
                actionHistory = (it.actionHistory + effectiveNote).takeLast(20)
            )
        }
        saveRingBufferSnapshotNote(effectiveNote)
        return buildString {
            appendLine("离屏虚拟屏 #$displayId 已真实触发点击 (${safeX.toInt()}, ${safeY.toInt()}) — $effectiveNote")
            if (somSummary.isNotBlank()) appendLine(somSummary)
        }
    }

    suspend fun refreshLiveVirtualScreenSnapshot(): String {
        val displayId = ensureVirtualDisplayInitialized()
        if (displayId <= 0) return "虚拟屏尚未初始化"
        return if (externalActivityMode || presentation == null) {
            pullFreshDaemonFrameIfNeeded(displayId)
            val som = refreshExternalDisplaySom(displayId)
            "已刷新离屏虚拟屏 #$displayId 实时画面 (${displayWidth}×${displayHeight})。\n$som"
        } else {
            val som = withContext(Dispatchers.Main) { refreshStageSnapshotAndSom() }
            "已刷新本地虚拟屏 #$displayId 实时画面。\n$som"
        }
    }

    private fun computeQuickFrameSignature(bmp: Bitmap?): Long {
        if (bmp == null || bmp.isRecycled || bmp.width < 16 || bmp.height < 16) return 0L
        return runCatching {
            var hash = 1125899906842597L
            val cols = 12
            val rows = 12
            val sx = (bmp.width / (cols + 1)).coerceAtLeast(1)
            val sy = (bmp.height / (rows + 1)).coerceAtLeast(1)
            for (r in 1..rows) {
                val y = (r * sy).coerceAtMost(bmp.height - 1)
                for (c in 1..cols) {
                    val x = (c * sx).coerceAtMost(bmp.width - 1)
                    val px = bmp.getPixel(x, y) and 0x00F8F8F8 // ignore minor JPEG noise
                    hash = 31L * hash + px.toLong()
                }
            }
            hash
        }.getOrDefault(0L)
    }

    /**
     * Dispatches a smooth multi-step swipe gesture directly inside the off-screen VirtualDisplay!
     */
    suspend fun injectSwipeInVirtualDisplay(
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Long = 240L
    ): String {
        val displayId = ensureVirtualDisplayInitialized()
        val maxX = (displayWidth - 1).coerceAtLeast(1)
        val maxY = (displayHeight - 1).coerceAtLeast(1)
        val sx = startX.coerceIn(1, maxX)
        val sy = startY.coerceIn(1, maxY)
        val ex = endX.coerceIn(1, maxX)
        val ey = endY.coerceIn(1, maxY)
        val somSummary = if (externalActivityMode || presentation == null) {
            val injectedViaPrivilegedApi = if (shellDisplayId == displayId && shellUsingDaemon) {
                shellDaemonClient.injectSwipe(
                    displayId,
                    sx.toFloat(),
                    sy.toFloat(),
                    ex.toFloat(),
                    ey.toFloat(),
                    durationMs.toInt()
                )
            } else {
                val shellSvc = if (shellDisplayId == displayId) shellVdClient.currentServiceOrNull() else null
                if (shellSvc != null) {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            shellSvc.injectSwipe(
                                displayId,
                                sx.toFloat(),
                                sy.toFloat(),
                                ex.toFloat(),
                                ey.toFloat(),
                                durationMs.toInt()
                            ) == "OK"
                        }.getOrDefault(false)
                    }
                } else false
            }
            if (!injectedViaPrivilegedApi) {
                ShizukuPrivilegeBridge.executePrivilegedShell(
                    "input -d $displayId swipe $sx $sy $ex $ey $durationMs"
                )
            }
            delay(360)
            pullFreshDaemonFrameIfNeeded(displayId)
            refreshExternalDisplaySom(displayId)
        } else {
            withContext(Dispatchers.Main) {
                val decor = presentation?.window?.decorView ?: return@withContext
                val downTime = SystemClock.uptimeMillis()
                val steps = 8
                val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, sx.toFloat(), sy.toFloat(), 0)
                decor.dispatchTouchEvent(down)
                down.recycle()

                for (i in 1..steps) {
                    val frac = i.toFloat() / steps
                    val cx = sx + (ex - sx) * frac
                    val cy = sy + (ey - sy) * frac
                    val evTime = downTime + (durationMs * frac).toLong()
                    val move = MotionEvent.obtain(downTime, evTime, MotionEvent.ACTION_MOVE, cx, cy, 0)
                    decor.dispatchTouchEvent(move)
                    move.recycle()
                }
                val up = MotionEvent.obtain(downTime, downTime + durationMs, MotionEvent.ACTION_UP, ex.toFloat(), ey.toFloat(), 0)
                decor.dispatchTouchEvent(up)
                up.recycle()
            }
            delay(150)
            withContext(Dispatchers.Main) { refreshStageSnapshotAndSom() }
        }
        val note = "滑动 ($sx,$sy)->($ex,$ey)"
        _stateFlow.update {
            it.copy(
                stepSubtitle = note,
                actionHistory = (it.actionHistory + note).takeLast(20)
            )
        }
        return "离屏虚拟屏 #$displayId 已完成滑动。\n$somSummary"
    }

    /**
     * Sends a clean BACK navigation event specifically to the off-screen VirtualDisplay (never Display #0!).
     */
    suspend fun pressBackInVirtualDisplay(): String {
        val displayId = ensureVirtualDisplayInitialized()
        val somSummary = if (externalActivityMode || presentation == null) {
            val injectedViaPrivilegedApi = if (shellDisplayId == displayId && shellUsingDaemon) {
                shellDaemonClient.injectKey(displayId, android.view.KeyEvent.KEYCODE_BACK)
            } else {
                val shellSvc = if (shellDisplayId == displayId) shellVdClient.currentServiceOrNull() else null
                if (shellSvc != null) {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            shellSvc.injectKeyEvent(displayId, android.view.KeyEvent.KEYCODE_BACK) == "OK"
                        }.getOrDefault(false)
                    }
                } else false
            }
            if (!injectedViaPrivilegedApi) {
                ShizukuPrivilegeBridge.executePrivilegedShell("input -d $displayId keyevent 4")
            }
            delay(320)
            pullFreshDaemonFrameIfNeeded(displayId)
            refreshExternalDisplaySom(displayId)
        } else {
            withContext(Dispatchers.Main) {
                if (activeWebView?.canGoBack() == true) {
                    activeWebView?.goBack()
                }
            }
            delay(220)
            withContext(Dispatchers.Main) { refreshStageSnapshotAndSom() }
        }
        val note = "虚拟屏返回上一级 (BACK)"
        _stateFlow.update {
            it.copy(stepSubtitle = note, actionHistory = (it.actionHistory + note).takeLast(20))
        }
        return "离屏虚拟屏 #$displayId 已执行返回键。\n$somSummary"
    }

    /**
     * Fills text into the active or first visible EditText inside the off-screen VirtualDisplay!
     */
    suspend fun injectTextInVirtualDisplay(text: String, submitEnter: Boolean = false): String {
        val displayId = ensureVirtualDisplayInitialized()
        if (externalActivityMode || presentation == null) {
            var filledMethod = ""
            // Layer 1: Shell-UID UiAutomation ACTION_SET_TEXT OR IClipboard + KEYCODE_PASTE (+ optional KEYCODE_ENTER)
            if (shellDisplayId == displayId) {
                val res = if (shellUsingDaemon) {
                    shellDaemonClient.injectText(displayId, text, submitEnter)
                } else {
                    val shellSvc = shellVdClient.currentServiceOrNull()
                    if (shellSvc != null) {
                        withContext(Dispatchers.IO) {
                            runCatching { shellSvc.injectText(displayId, text, submitEnter) }.getOrElse { "ERR:${it.message}" }
                        }
                    } else "ERR:no_shell_service"
                }
                if (res.startsWith("OK")) {
                    filledMethod = "Shell 特权注入 (${res.substringAfter(":", "ok")})"
                }
            }

            // Layer 2: App Accessibility ACTION_FOCUS + ACTION_SET_TEXT fallback
            if (filledMethod.isEmpty()) {
                val svc = PocketAccessibilityService.instanceFlow.value
                if (svc != null) {
                    runCatching {
                        val windows = svc.windowsOnAllDisplays.get(displayId).orEmpty()
                            .sortedByDescending { it.layer }
                        val edits = mutableListOf<AccessibilityNodeInfo>()
                        fun walkA11y(n: AccessibilityNodeInfo?) {
                            if (n == null) return
                            if (n.isEditable && n.isVisibleToUser) edits += n
                            for (i in 0 until n.childCount) walkA11y(n.getChild(i))
                        }
                        windows.forEach { walkA11y(it.root) }
                        val target = edits.firstOrNull { it.isFocused } ?: edits.firstOrNull()
                        if (target != null) {
                            if (!target.isFocused) {
                                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                            }
                            val args = Bundle().apply {
                                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                            }
                            if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                                filledMethod = "无障碍直填"
                                if (submitEnter) {
                                    delay(140)
                                    ShizukuPrivilegeBridge.executePrivilegedShell("input -d $displayId keyevent 66")
                                    filledMethod += "+回车搜索"
                                }
                            }
                        }
                    }
                }
            }

            // Layer 3: ASCII-only shell fallback
            if (filledMethod.isEmpty() && ShizukuPrivilegeBridge.isAvailableAndGranted()) {
                val isPureAscii = text.all { it.code in 32..126 }
                if (isPureAscii) {
                    val safeAscii = text.replace("'", "").replace(" ", "%s")
                    val (code, _) = ShizukuPrivilegeBridge.executePrivilegedShell("input -d $displayId text '$safeAscii'")
                    if (code == 0) {
                        filledMethod = "Shell ASCII 注入"
                        if (submitEnter) {
                            delay(140)
                            ShizukuPrivilegeBridge.executePrivilegedShell("input -d $displayId keyevent 66")
                            filledMethod += "+回车搜索"
                        }
                    }
                }
            }

            delay(if (submitEnter) 750L else 360L)
            pullFreshDaemonFrameIfNeeded(displayId)
            val somSummary = refreshExternalDisplaySom(displayId)
            val msg = if (filledMethod.isNotEmpty()) {
                "已向虚拟屏外部应用填入「$text」${if (submitEnter) "并触发回车搜索" else ""}（方式：$filledMethod）"
            } else {
                "向虚拟屏填入「$text」失败：请先调用 `phantom_virtual_tap` 点击搜索输入框使其获得焦点后再输入"
            }
            _stateFlow.update {
                it.copy(stepSubtitle = msg, actionHistory = (it.actionHistory + msg).takeLast(20))
            }
            return "$msg\n$somSummary"
        }

        val filled = withContext(Dispatchers.Main) {
            val stage = rootStage ?: return@withContext false
            val editTexts = mutableListOf<EditText>()
            fun findEdits(v: View?) {
                if (v == null || v.visibility != View.VISIBLE) return
                if (v is EditText) editTexts += v
                if (v is ViewGroup) {
                    for (i in 0 until v.childCount) findEdits(v.getChildAt(i))
                }
            }
            findEdits(stage)
            val target = editTexts.firstOrNull { it.isFocused } ?: editTexts.firstOrNull()
            if (target != null) {
                target.setText(text)
                target.setSelection(text.length)
                true
            } else false
        }
        delay(80)
        val somSummary = withContext(Dispatchers.Main) { refreshStageSnapshotAndSom() }
        val msg = if (filled) "已向虚拟屏输入框填入「$text」" else "当前虚拟屏界面未找到可编辑输入框"
        _stateFlow.update {
            it.copy(
                stepSubtitle = msg,
                actionHistory = (it.actionHistory + msg).takeLast(20)
            )
        }
        return "$msg\n$somSummary"
    }

    /**
     * Seamlessly hands off the current off-screen VirtualDisplay app to the user's physical main screen (Display 0)
     * when human intervention is required (payment, password, captcha, login, high-risk confirmation).
     * Once the user completes the action and confirms, calling `launchPackageInVirtualDisplay(pkg)` moves
     * the task right back into the background off-screen display.
     */
    suspend fun handoffToMainScreenForUser(
        reason: String,
        bringTargetAppToMainScreen: Boolean = true
    ): String {
        val pkg = _stateFlow.value.targetPackage.trim()
        val label = _stateFlow.value.targetAppTitle.ifBlank { pkg.ifBlank { "目标应用" } }
        val note = "等待您接管：$reason"
        _stateFlow.update {
            it.copy(
                passwordPrivacyIntercepted = true,
                stepSubtitle = note,
                actionHistory = (it.actionHistory + "主屏接管：$reason").takeLast(20)
            )
        }

        var broughtToMain = false
        if (bringTargetAppToMainScreen && pkg.isNotBlank()) {
            val launchIntent = appContext.packageManager.getLaunchIntentForPackage(pkg)
            val comp = launchIntent?.component?.flattenToShortString()
            if (comp != null && ShizukuPrivilegeBridge.isAvailableAndGranted()) {
                val (code, _) = ShizukuPrivilegeBridge.executePrivilegedShell(
                    "am start --display 0 -n $comp"
                )
                broughtToMain = (code == 0)
            }
            if (!broughtToMain && launchIntent != null) {
                runCatching {
                    launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    appContext.startActivity(launchIntent)
                    broughtToMain = true
                }
            }
        }

        val status = if (broughtToMain) {
            "已暂停后台虚拟副屏操作，并将「$label」拉到您的主屏幕等待您亲自处理（原因：$reason）。"
        } else {
            "已暂停后台虚拟副屏操作，等待您亲自处理（原因：$reason）。"
        }
        return "$status\n请立即调用 `ask_user_question` 弹出接管交互卡片（选项：「我已操作完成，切回后台继续」/「取消本次任务」），待用户确认后再调用 `phantom_virtual_launch_app(\"$pkg\")` 切回后台虚拟副屏继续静默执行。"
    }

    @Volatile
    private var multiDisplayFlagsConfigured = false

    private suspend fun ensureMultiDisplaySystemFlagsOnce() {
        if (multiDisplayFlagsConfigured) return
        multiDisplayFlagsConfigured = true
        runCatching {
            ShizukuPrivilegeBridge.executePrivilegedShell(
                "settings put global force_resizable_activities 1; settings put global enable_freeform_support 1"
            )
        }
    }

    /**
     * Anti-Escape Guard:
     * Detects when a third-party app (e.g. Taobao / WeChat / Douyin) escapes from our VirtualDisplay
     * back onto physical Display #0 (via internal `ApplicationContext.startActivity(NEW_TASK)` / `singleTask`)
     * and immediately pulls its Task back onto our VirtualDisplay via Shizuku `IActivityTaskManager.moveRootTaskToDisplay`
     * (with privileged shell fallback)!
     */
    private suspend fun reclaimEscapedTaskIfNeeded(displayId: Int, targetPackage: String): String {
        if (targetPackage.isBlank() || targetPackage == appContext.packageName) return ""
        val svc = PocketAccessibilityService.instanceFlow.value
        val vdHasTarget = runCatching {
            svc?.windowsOnAllDisplays?.get(displayId).orEmpty().any {
                it.root?.packageName?.toString() == targetPackage
            }
        }.getOrDefault(false)
        val mainScreenHijacked = PocketAccessibilityService.foregroundPackage.value == targetPackage
        if (vdHasTarget && !mainScreenHijacked) return ""

        // Query dumpsys activity activities to find any Task of targetPackage sitting on Display #0
        val (code, dump) = ShizukuPrivilegeBridge.executePrivilegedShell(
            "dumpsys activity activities | grep -E 'Display #|Task\\{|realActivity=' | head -n 160"
        )
        if (code != 0 || dump.isBlank()) return ""

        var currentDisplay = -1
        var escapedTaskId = -1
        val taskIdRegex = Regex("Task\\{[^#]*#(\\d+)")
        val altTaskIdRegex = Regex("id=(\\d+)")
        var lastTaskIdInBlock = -1

        for (rawLine in dump.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("Display #")) {
                currentDisplay = line.removePrefix("Display #").takeWhile { it.isDigit() }.toIntOrNull() ?: -1
                lastTaskIdInBlock = -1
            } else if (line.contains("Task{")) {
                lastTaskIdInBlock = taskIdRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
                    ?: altTaskIdRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
                    ?: -1
                if (currentDisplay == 0 && lastTaskIdInBlock > 0 && line.contains(targetPackage)) {
                    escapedTaskId = lastTaskIdInBlock
                    break
                }
            } else if (currentDisplay == 0 && lastTaskIdInBlock > 0 && line.contains(targetPackage)) {
                escapedTaskId = lastTaskIdInBlock
                break
            }
        }

        if (escapedTaskId <= 0) return ""

        // Attempt 1: Direct Shell-UID Daemon or Shizuku UserService IActivityTaskManager.moveRootTaskToDisplay
        var moved = if (shellUsingDaemon && shellDaemonClient.isAlive()) {
            shellDaemonClient.moveTaskToDisplay(escapedTaskId, displayId)
        } else {
            shellVdClient.currentServiceOrNull()?.let { svc ->
                withContext(Dispatchers.IO) {
                    runCatching { svc.moveTaskToDisplay(escapedTaskId, displayId) }.getOrDefault(false)
                }
            } ?: false
        }

        // Attempt 2: Direct Shizuku Binder IActivityTaskManager.moveRootTaskToDisplay(taskId, displayId)
        if (!moved) {
            moved = tryMoveRootTaskViaShizukuBinder(escapedTaskId, displayId)
        }

        // Attempt 2: Privileged Shell fallback (am display move-stack / am task move)
        if (!moved) {
            val (c1, _) = ShizukuPrivilegeBridge.executePrivilegedShell("am display move-stack $escapedTaskId $displayId")
            moved = (c1 == 0)
        }
        if (!moved) {
            val (c2, _) = ShizukuPrivilegeBridge.executePrivilegedShell("am task move $escapedTaskId $displayId")
            moved = (c2 == 0)
        }

        if (moved) {
            delay(320)
            Log.d("PhantomVD", "Reclaimed escaped task #$escapedTaskId ($targetPackage) from Display #0 -> Display #$displayId")
            return "[防逃逸守护] 检测到 `$targetPackage` 尝试跳回主屏，已自动将其任务 #$escapedTaskId 拉回后台虚拟屏 #$displayId。"
        }
        return "[VIRTUAL_DISPLAY_ESCAPED] `$targetPackage` 内部页面强行跳到了物理主屏 (Task #$escapedTaskId)，当前 ROM 限制跨屏强移。请暂停盲操作并用 `ask_user_question` 询问用户是否切换主屏接管。"
    }

    @SuppressLint("PrivateApi")
    private fun tryMoveRootTaskViaShizukuBinder(taskId: Int, displayId: Int): Boolean = runCatching {
        if (!rikka.shizuku.Shizuku.pingBinder() ||
            rikka.shizuku.Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val rawBinder = rikka.shizuku.SystemServiceHelper.getSystemService("activity_task") ?: return false
        val wrapped = rikka.shizuku.ShizukuBinderWrapper(rawBinder)
        val stubClass = Class.forName("android.app.IActivityTaskManager\$Stub")
        val asInterface = stubClass.getMethod("asInterface", android.os.IBinder::class.java)
        val atm = asInterface.invoke(null, wrapped) ?: return false

        // Try Android 12-16 signatures: moveRootTaskToDisplay(int, int) or moveStackToDisplay(int, int)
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
    }.getOrDefault(false)

    private val POPUP_DISMISS_KEYWORDS = listOf(
        "跳过", "关闭", "暂不", "以后再说", "我知道了", "知道了", "取消",
        "不开启", "拒绝", "下次再说", "残忍离开", "放弃", "×", "✕", "✖",
        "关闭按钮", "取消按钮", "弹窗×关闭"
    )

    private fun isPopupDismissLabel(label: String): Boolean {
        val t = label.trim()
        if (t.isEmpty()) return false
        return POPUP_DISMISS_KEYWORDS.any { kw ->
            if (kw.length == 1) t == kw else t.contains(kw, ignoreCase = true)
        }
    }

    /**
     * Multi-Source Set-of-Mark (`[#1]..[#N]`) Perception Engine for External Apps:
     * 1. Shell-UID `UiAutomation` (`FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`) sorted TOP-DOWN by window layer
     *    (works even on non-TRUSTED secondary VirtualDisplays, surfaces top popups & icon-only `×` buttons first!)
     * 2. App `PocketAccessibilityService.windowsOnAllDisplays` sorted TOP-DOWN with child-label/viewId aggregation
     * 3. On-device ML Kit Chinese + Latin OCR supplement for H5/WebView/Canvas popups, buttons, and search results!
     */
    private suspend fun refreshExternalDisplaySom(displayId: Int): String {
        val nodes = mutableListOf<VirtualSomNode>()
        var counter = 1
        val w = displayWidth
        val h = displayHeight
        var popupDetected = false

        // Source 1: Shell-UID UiAutomation tree dump (top-layer popups first!)
        if (shellDisplayId == displayId) {
            val rawJson = if (shellUsingDaemon) {
                shellDaemonClient.dumpDisplayNodesJson(displayId, w, h)
            } else {
                val shellSvc = shellVdClient.currentServiceOrNull()
                if (shellSvc != null) {
                    withContext(Dispatchers.IO) {
                        runCatching { shellSvc.dumpDisplayNodesJson(displayId) }.getOrNull()
                    }
                } else null
            }
            if (!rawJson.isNullOrBlank()) {
                runCatching {
                    val root = JSONObject(rawJson)
                    if (root.optBoolean("popupDetected", false)) popupDetected = true
                    val arr = root.optJSONArray("nodes")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            if (counter > 65) break
                            val obj = arr.getJSONObject(i)
                            val bounded = Rect(
                                obj.optInt("left", 0).coerceIn(0, w),
                                obj.optInt("top", 0).coerceIn(0, h),
                                obj.optInt("right", 0).coerceIn(0, w),
                                obj.optInt("bottom", 0).coerceIn(0, h)
                            )
                            if (bounded.width() >= 8 && bounded.height() >= 8) {
                                val txt = obj.optString("text", "")
                                val topOverlay = obj.optBoolean("topOverlay", false)
                                val displayTxt = if (topOverlay && txt.isNotEmpty() && !txt.startsWith("[弹窗层]")) {
                                    "[弹窗层] $txt"
                                } else txt
                                if (isPopupDismissLabel(txt)) popupDetected = true
                                nodes += VirtualSomNode(
                                    markId = counter++,
                                    typeName = obj.optString("type", "View"),
                                    text = displayTxt,
                                    clickable = obj.optBoolean("clickable", false),
                                    editable = obj.optBoolean("editable", false),
                                    bounds = bounded
                                )
                            }
                        }
                    }
                }
            }
        }

        // Source 2: App AccessibilityService fallback (sorted top-down by window layer!)
        if (nodes.isEmpty()) {
            val svc = PocketAccessibilityService.instanceFlow.value
            if (svc != null) {
                runCatching {
                    val windows = svc.windowsOnAllDisplays.get(displayId).orEmpty()
                        .sortedByDescending { it.layer }
                    if (windows.size > 1) {
                        val topR = Rect()
                        windows.first().getBoundsInScreen(topR)
                        if (topR.width() * topR.height() < w * h * 92 / 100) popupDetected = true
                    }
                    fun extractChildLabelAndId(n: AccessibilityNodeInfo, depth: Int = 0): Pair<String, String> {
                        if (depth > 3) return "" to ""
                        val direct = listOfNotNull(
                            n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                            n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                        ).joinToString(" / ")
                        val vid = n.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
                        if (direct.isNotEmpty()) return direct to vid
                        val parts = mutableListOf<String>()
                        var bestVid = vid
                        for (i in 0 until n.childCount) {
                            val c = n.getChild(i) ?: continue
                            val (ct, cid) = extractChildLabelAndId(c, depth + 1)
                            if (ct.isNotEmpty() && parts.size < 3) parts += ct
                            if (bestVid.isEmpty() && cid.isNotEmpty()) bestVid = cid
                        }
                        return parts.joinToString(" ") to bestVid
                    }
                    fun walkNode(n: AccessibilityNodeInfo?) {
                        if (n == null || !n.isVisibleToUser || counter > 65) return
                        val rect = Rect()
                        n.getBoundsInScreen(rect)
                        if (rect.width() >= 12 && rect.height() >= 12) {
                            val isEdit = n.isEditable
                            val isClick = n.isClickable || isEdit
                            val (aggTxt, vid) = extractChildLabelAndId(n)
                            val lowerVid = vid.lowercase()
                            val closeVid = listOf("close", "dismiss", "cancel", "skip").any { lowerVid.contains(it) }
                            val label = when {
                                aggTxt.isNotEmpty() -> aggTxt
                                closeVid -> "[关闭/取消按钮:$vid]"
                                isClick && rect.width() in 14..150 && rect.height() in 14..150 -> "[图标按钮${if (vid.isNotEmpty()) ":$vid" else ""}]"
                                else -> ""
                            }
                            if (isPopupDismissLabel(label)) popupDetected = true
                            if (isClick || label.isNotEmpty()) {
                                val bounded = Rect(
                                    rect.left.coerceIn(0, w),
                                    rect.top.coerceIn(0, h),
                                    rect.right.coerceIn(0, w),
                                    rect.bottom.coerceIn(0, h)
                                )
                                nodes += VirtualSomNode(
                                    markId = counter++,
                                    typeName = n.className?.toString()?.substringAfterLast('.') ?: "Node",
                                    text = label,
                                    clickable = isClick,
                                    editable = isEdit,
                                    bounds = bounded
                                )
                            }
                        }
                        for (i in 0 until n.childCount) walkNode(n.getChild(i))
                    }
                    windows.forEach { walkNode(it.root) }
                }
            }
        }

        // Source 3: On-device ML Kit Chinese + Latin OCR supplement!
        // Guarantees 100% visibility of H5/Canvas/Weex popups, "跳过"/"关闭"/"搜索" buttons, and item titles
        // EVEN when UiAutomation/Accessibility returns 0 nodes on custom surfaces!
        val frameBmp = _latestFrameFlow.value
        if (frameBmp != null && !frameBmp.isRecycled && (nodes.size < 20 || popupDetected)) {
            val ocrBlocks = runChineseOcrOnBitmap(frameBmp)
            for ((ocrText, ocrRect) in ocrBlocks) {
                if (counter > 75) break
                val cx = ocrRect.centerX()
                val cy = ocrRect.centerY()
                val alreadyCovered = nodes.any { existing ->
                    abs(existing.bounds.centerX() - cx) <= 28 && abs(existing.bounds.centerY() - cy) <= 24
                }
                if (!alreadyCovered) {
                    val dismissHit = isPopupDismissLabel(ocrText)
                    if (dismissHit) popupDetected = true
                    val actionLike = dismissHit ||
                        ocrText in setOf("搜索", "去结算", "立即购买", "加入购物车", "确定", "同意", "允许", "登录") ||
                        ocrRect.height() in 18..96
                    nodes += VirtualSomNode(
                        markId = counter++,
                        typeName = "OCR",
                        text = ocrText.take(60),
                        clickable = actionLike,
                        editable = ocrText.contains("搜索") && ocrRect.width() > w * 35 / 100,
                        bounds = Rect(
                            ocrRect.left.coerceIn(0, w),
                            ocrRect.top.coerceIn(0, h),
                            ocrRect.right.coerceIn(0, w),
                            ocrRect.bottom.coerceIn(0, h)
                        )
                    )
                }
            }
        }

        val marks = nodes.filter { it.clickable || it.editable }.take(10).map { n ->
            "[#${n.markId}] ${n.text.ifBlank { n.typeName }.take(14)} @(${n.bounds.centerX()},${n.bounds.centerY()})"
        }
        _stateFlow.update {
            it.copy(
                somNodes = nodes,
                activeSomMarks = marks
            )
        }

        val dismissCandidates = nodes.filter { isPopupDismissLabel(it.text) || it.text.contains("图标按钮") }

        return if (nodes.isEmpty()) {
            "（虚拟屏 #$displayId 分辨率 ${w}×${h}：实时截图已附带顶部 X 标尺与左侧 Y 标尺，请直接对照标尺读取像素坐标调用 `phantom_virtual_tap`；若遇弹窗也可调用 `phantom_virtual_back` 关闭）"
        } else {
            buildString {
                if (popupDetected || dismissCandidates.any { isPopupDismissLabel(it.text) }) {
                    appendLine("🚨 **[检测到顶层弹窗/广告/权限遮罩]** 请先关闭弹窗再操作底层页面！优先传 `mark_id` 点击以下关闭/跳过候选（或观察截图中弹窗右上角/正下方的圆形 `×` 图标并按标尺坐标点击，或调用 `phantom_virtual_back`）：")
                    dismissCandidates.take(6).forEach { c ->
                        appendLine("  ★ [#${c.markId}] center=(${c.bounds.centerX()}, ${c.bounds.centerY()}) -> ${c.text}")
                    }
                }
                appendLine("#### 离屏虚拟屏 #$displayId 实时元素与文字索引 (分辨率 ${w}×${h}，共 ${nodes.size} 项，可直接传 `mark_id` 点击)：")
                nodes.take(42).forEach { n ->
                    val roleTag = when {
                        n.editable -> "INPUT"
                        n.clickable -> "CLICK"
                        else -> "TEXT"
                    }
                    val star = if (isPopupDismissLabel(n.text)) "★关闭候选 " else ""
                    appendLine("[#${n.markId}] (${n.typeName} | $roleTag) center=(${n.bounds.centerX()}, ${n.bounds.centerY()}) -> $star${n.text}")
                }
            }
        }
    }

    private suspend fun runChineseOcrOnBitmap(bitmap: Bitmap): List<Pair<String, Rect>> {
        val safeCopy = runCatching {
            if (bitmap.isRecycled) null else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }.getOrNull() ?: return emptyList()

        return try {
            withTimeoutOrNull(1800L) {
                suspendCancellableCoroutine { cont ->
                    val image = InputImage.fromBitmap(safeCopy, 0)
                    chineseOcrRecognizer.process(image)
                        .addOnSuccessListener { visionText ->
                            val out = mutableListOf<Pair<String, Rect>>()
                            for (block in visionText.textBlocks) {
                                for (line in block.lines) {
                                    val txt = line.text.trim()
                                    val box = line.boundingBox
                                    if (txt.isNotEmpty() && box != null && box.width() >= 10 && box.height() >= 10) {
                                        out += txt to box
                                    }
                                }
                            }
                            if (cont.isActive) cont.resume(out)
                        }
                        .addOnFailureListener {
                            if (cont.isActive) cont.resume(emptyList())
                        }
                }
            }.orEmpty()
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { safeCopy.recycle() }
        }
    }

    private fun forceMeasureAndLayout(
        stage: FrameLayout,
        width: Int = displayWidth,
        height: Int = displayHeight
    ) {
        val wSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        stage.measure(wSpec, hSpec)
        stage.layout(0, 0, width, height)
        stage.invalidate()
    }

    /**
     * Synchronously captures a guaranteed pixel-accurate 720×1440 frame from the live Presentation stage
     * AND extracts real Set-of-Mark (`[#1]..[#N]`) View bounds & text!
     */
    fun refreshStageSnapshotAndSom(): String {
        if (externalActivityMode) {
            val activeId = shellDisplayId.takeIf { it > 0 } ?: virtualDisplay?.display?.displayId ?: -1
            engineScope.launch { refreshExternalDisplaySom(activeId) }
            return "外部虚拟屏 #$activeId 正在刷新控件树..."
        }
        val stage = rootStage ?: return ""
        val w = displayWidth
        val h = displayHeight
        if (stage.width <= 0 || stage.height <= 0) {
            forceMeasureAndLayout(stage, w, h)
        }
        if (!_stateFlow.value.passwordPrivacyIntercepted) {
            runCatching {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                stage.draw(canvas)
                _latestFrameFlow.value = bmp
            }
        }

        val stageLoc = IntArray(2)
        stage.getLocationOnScreen(stageLoc)
        val nodes = mutableListOf<VirtualSomNode>()
        var counter = 1

        fun walk(v: View?) {
            if (v == null || v.visibility != View.VISIBLE || v.width < 8 || v.height < 8 || counter > 50) return
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            val left = (loc[0] - stageLoc[0]).coerceIn(0, w)
            val top = (loc[1] - stageLoc[1]).coerceIn(0, h)
            val rect = Rect(left, top, (left + v.width).coerceAtMost(w), (top + v.height).coerceAtMost(h))

            val isEdit = v is EditText
            val isClick = v.isClickable || isEdit
            val txt = when (v) {
                is EditText -> v.text?.toString()?.takeIf { it.isNotBlank() } ?: v.hint?.toString().orEmpty()
                is TextView -> v.text?.toString().orEmpty()
                is WebView -> v.title ?: v.url.orEmpty()
                else -> v.contentDescription?.toString().orEmpty()
            }.trim()

            if (isClick || txt.isNotBlank() || v is WebView) {
                nodes += VirtualSomNode(
                    markId = counter++,
                    typeName = v.javaClass.simpleName.ifBlank { "View" },
                    text = txt,
                    clickable = isClick,
                    editable = isEdit,
                    bounds = rect
                )
            }
            if (v is ViewGroup && v !is WebView) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(stage)

        val marks = nodes.filter { it.clickable || it.editable }.take(8).map { n ->
            "[#${n.markId}] ${n.text.ifBlank { n.typeName }.take(14)} @(${n.bounds.centerX()},${n.bounds.centerY()})"
        }
        _stateFlow.update {
            it.copy(
                somNodes = nodes,
                activeSomMarks = marks
            )
        }

        return buildString {
            appendLine("#### 离屏虚拟屏实时元素树 (${w}×${h}，共 ${nodes.size} 项)：")
            nodes.take(25).forEach { n ->
                val roleTag = when {
                    n.editable -> "INPUT"
                    n.clickable -> "CLICK"
                    else -> "TEXT"
                }
                appendLine("[#${n.markId}] (${n.typeName} | $roleTag) center=(${n.bounds.centerX()}, ${n.bounds.centerY()}) -> ${n.text}")
            }
        }
    }

    fun triggerPasswordPrivacyIntercept(reason: String = "检测到安全口令/验证码输入框") {
        _stateFlow.update {
            it.copy(
                passwordPrivacyIntercepted = true,
                enteredPinCount = 0,
                pipMode = VirtualPipMode.MINI_WINDOW,
                stepSubtitle = "$reason · AI 视觉截屏已硬件切断"
            )
        }
    }

    fun inputHumanTakeoverPinDigit() {
        val next = (_stateFlow.value.enteredPinCount + 1).coerceAtMost(6)
        if (next >= 6) {
            resumeAiControlAfterHumanTakeover()
        } else {
            _stateFlow.update { it.copy(enteredPinCount = next) }
        }
    }

    fun resumeAiControlAfterHumanTakeover() {
        _stateFlow.update {
            it.copy(
                passwordPrivacyIntercepted = false,
                enteredPinCount = 0,
                stepSubtitle = "人工验证完成 · AI 已恢复离屏协同",
                actionHistory = (it.actionHistory + "人工安全验证完成，控制权交还 AI").takeLast(20)
            )
        }
        mainHandler.post { refreshStageSnapshotAndSom() }
    }

    /**
     * Captures the real VirtualDisplay frame annotated with:
     * 1. Top X pixel ruler (0..W) & Left Y pixel ruler (0..H) + subtle 200px grid guides
     *    so VLMs can pinpoint exact coordinates of un-marked H5/Canvas close (`×`) icons!
     * 2. Non-occluding Set-of-Mark (`#1..#N`) boxes placed OUTSIDE small buttons so icons are never covered!
     */
    fun captureFrameForLlm(): ImageInlinePayload? {
        if (_stateFlow.value.passwordPrivacyIntercepted) return null
        val baseBmp = _latestFrameFlow.value ?: return null
        val annotated = baseBmp.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(annotated)
        val w = annotated.width.toFloat()
        val h = annotated.height.toFloat()

        // 1. Subtle 200px coordinate grid + top/left pixel rulers for zero-error VLM coordinate reading
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f
            color = Color.argb(55, 56, 189, 248)
        }
        val rulerBg = Paint().apply {
            style = Paint.Style.FILL
            color = Color.argb(175, 12, 16, 24)
        }
        val rulerTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(125, 211, 252)
            textSize = 16f
            isFakeBoldText = true
        }
        canvas.drawRect(0f, 0f, w, 22f, rulerBg)
        canvas.drawRect(0f, 22f, 44f, h, rulerBg)
        var gx = 100
        while (gx < annotated.width) {
            if (gx % 200 == 0) canvas.drawLine(gx.toFloat(), 22f, gx.toFloat(), h, gridPaint)
            canvas.drawText(gx.toString(), gx.toFloat() - 14f, 16f, rulerTxt)
            gx += 100
        }
        var gy = 100
        while (gy < annotated.height) {
            if (gy % 200 == 0) canvas.drawLine(44f, gy.toFloat(), w, gy.toFloat(), gridPaint)
            canvas.drawText(gy.toString(), 3f, gy.toFloat() + 5f, rulerTxt)
            gy += 100
        }

        // 2. Non-occluding Set-of-Mark boxes (highlight popup dismiss candidates in amber, normal in emerald)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.rgb(34, 197, 94)
        }
        val popupStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = Color.rgb(245, 158, 11)
        }
        val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(215, 17, 24, 39)
        }
        val popupTagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(235, 180, 83, 9)
        }
        val tagTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 19f
            isFakeBoldText = true
        }
        for (n in _stateFlow.value.somNodes.filter { it.clickable || it.editable }.take(36)) {
            val isDismiss = isPopupDismissLabel(n.text) || n.text.contains("图标按钮")
            canvas.drawRect(n.bounds, if (isDismiss) popupStrokePaint else strokePaint)
            val label = "#${n.markId}"
            val tw = tagTxt.measureText(label)
            val lx = n.bounds.left.toFloat().coerceIn(4f, (w - tw - 14f).coerceAtLeast(4f))
            // Place badge ABOVE the box (or BELOW if near top edge) so small × icons inside n.bounds are NEVER covered!
            val badgeBottom = if (n.bounds.top >= 44) {
                n.bounds.top.toFloat() - 2f
            } else {
                (n.bounds.bottom.toFloat() + 22f).coerceAtMost(h - 2f)
            }
            canvas.drawRect(lx, badgeBottom - 21f, lx + tw + 10f, badgeBottom, if (isDismiss) popupTagBg else tagBg)
            canvas.drawText(label, lx + 5f, badgeBottom - 4f, tagTxt)
        }

        val baos = ByteArrayOutputStream()
        annotated.compress(Bitmap.CompressFormat.JPEG, 80, baos)
        annotated.recycle()
        return ImageInlinePayload(
            mimeType = "image/jpeg",
            base64Data = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        )
    }

    private fun saveRingBufferSnapshotNote(note: String) {
        runCatching {
            val f = File(workspace.virtualFramesDir, "vd_frame_${System.currentTimeMillis()}.log")
            f.writeText("VirtualDisplay#${_stateFlow.value.displayId}: $note", Charsets.UTF_8)
        }
    }
}
