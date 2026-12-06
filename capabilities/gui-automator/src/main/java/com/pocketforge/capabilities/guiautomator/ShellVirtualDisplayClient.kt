package com.pocketforge.capabilities.guiautomator

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/**
 * Manages the Shizuku `UserService` binder connection to [ShellVirtualDisplayService]
 * (running under Shell UID 2000 `com.android.shell`).
 */
class ShellVirtualDisplayClient(private val appContext: Context) {

    companion object {
        private const val TAG = "ShellVDClient"
    }

    private val bindMutex = Mutex()

    @Volatile
    private var service: IShellVirtualDisplayService? = null

    @Volatile
    private var pendingBind: CompletableDeferred<IShellVirtualDisplayService?>? = null

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(appContext.packageName, ShellVirtualDisplayService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("vscreen")
            .debuggable(false)
            .version(3)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val iface = if (binder != null && binder.pingBinder()) {
                IShellVirtualDisplayService.Stub.asInterface(binder)
            } else null
            service = iface
            Log.i(TAG, "ShellVirtualDisplayService connected: ${iface?.let { runCatching { it.diagnostics }.getOrNull() }}")
            pendingBind?.complete(iface)
            pendingBind = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "ShellVirtualDisplayService disconnected")
            service = null
            pendingBind?.complete(null)
            pendingBind = null
        }
    }

    fun isShizukuReady(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun currentServiceOrNull(): IShellVirtualDisplayService? {
        val cur = service
        if (cur != null && cur.asBinder().pingBinder()) return cur
        service = null
        return null
    }

    suspend fun getOrBindService(timeoutMs: Long = 4500L): IShellVirtualDisplayService? {
        currentServiceOrNull()?.let { return it }
        if (!isShizukuReady()) return null

        return bindMutex.withLock {
            currentServiceOrNull()?.let { return@withLock it }
            val deferred = CompletableDeferred<IShellVirtualDisplayService?>()
            pendingBind = deferred
            val bindInitiated = runCatching {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
                true
            }.getOrElse { e ->
                Log.e(TAG, "Shizuku.bindUserService failed: ${e.message}")
                pendingBind = null
                false
            }
            if (!bindInitiated) return@withLock null
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        }
    }

    fun unbindSafely() {
        runCatching {
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
        }
        service = null
    }
}
