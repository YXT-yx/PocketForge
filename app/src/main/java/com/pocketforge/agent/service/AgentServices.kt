package com.pocketforge.agent.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.IBinder
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.pocketforge.agent.MainActivity
import com.pocketforge.capabilities.apkbuilder.TargetCrashRegistry

/**
 * Keeps long-running Agentic Loops, On-Device APK Compilations, and Media3 Video Exports alive
 * while the user switches to other apps.
 */
class AgentForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "pocketforge_agent_exec_channel"
        private const val NOTIF_ID = 2026

        fun start(context: Context, statusText: String = "掌上智造后台自主任务运行中") {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                putExtra("status_text", statusText)
            }
            runCatching { context.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, AgentForegroundService::class.java)) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val mgr = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "掌上智造自主执行引擎",
            NotificationManager.IMPORTANCE_LOW
        )
        mgr.createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val status = intent?.getStringExtra("status_text") ?: "掌上智造引擎就绪"
        val openPi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("掌上智造 PocketForge")
            .setContentText(status)
            .setContentIntent(openPi)
            .setOngoing(true)
            .build()

        startForeground(NOTIF_ID, notification)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

/**
 * Receives real-time crash stack traces from auto-injected `PocketForgeCrashProbe` inside
 * newly compiled APKs AND PackageInstaller session status callbacks!
 */
class TargetTelemetryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            "com.pocketforge.agent.ACTION_TARGET_CRASH" -> {
                val pkg = intent.getStringExtra("target_package") ?: "unknown"
                val trace = intent.getStringExtra("stack_trace") ?: ""
                TargetCrashRegistry.recordCrash(pkg, trace)
                Toast.makeText(context, "捕获到目标APK崩溃 [$pkg]，已同步至自愈工作台", Toast.LENGTH_LONG).show()
            }
            "com.pocketforge.agent.ACTION_INSTALL_STATUS" -> {
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    @Suppress("DEPRECATION")
                    val confirmIntent = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    confirmIntent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (confirmIntent != null) {
                        runCatching { context.startActivity(confirmIntent) }
                    }
                } else if (status == PackageInstaller.STATUS_SUCCESS) {
                    val pkg = intent.getStringExtra("target_package").orEmpty()
                    Toast.makeText(context, "APK 安装成功: $pkg", Toast.LENGTH_SHORT).show()
                } else {
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                    Toast.makeText(context, "安装未完成: $msg", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
