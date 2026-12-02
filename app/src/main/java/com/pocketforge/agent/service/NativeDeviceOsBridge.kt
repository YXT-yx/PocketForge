package com.pocketforge.agent.service

import android.app.Notification
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.pocketforge.agent.MainActivity
import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.runtime.AgentTool
import com.pocketforge.core.runtime.NotificationInboxStore
import com.pocketforge.core.runtime.ToolExecutionContext
import com.pocketforge.core.runtime.ToolOutput
import com.pocketforge.core.runtime.buildToolSchema
import com.pocketforge.core.runtime.optInt
import com.pocketforge.core.runtime.optString
import com.pocketforge.core.runtime.reqString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Android System Notification Listener Service.
 * Captures incoming notifications into [NotificationInboxStore] so PocketForge Agent can
 * summarize unread notifications, extract OTP codes, or react to alerts on demand.
 */
class PocketNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationInboxStore.isListenerConnected = true
        runCatching {
            activeNotifications?.forEach { ingestSbn(it) }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationInboxStore.isListenerConnected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn != null) ingestSbn(sbn)
    }

    private fun ingestSbn(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = bigText.ifBlank { extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty() }
        val appLabel = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg)

        NotificationInboxStore.record(
            packageName = pkg,
            appLabel = appLabel,
            title = title,
            text = text,
            postedAtMs = sbn.postTime,
            selfPackageName = packageName
        )
    }
}

/**
 * Android Quick Settings Tile ("PocketForge AI") in the system notification shade.
 * Lets the user launch PocketForge from any app in 1 tap.
 */
class PocketForgeQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            label = "PocketForge"
            updateTile()
        }
    }

    @Suppress("DEPRECATION")
    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = android.app.PendingIntent.getActivity(
                this,
                8801,
                intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            startActivityAndCollapse(intent)
        }
    }
}

/**
 * First-class Native Android OS Agent Tools:
 * - device_read_notifications (read/filter captured system notifications)
 * - device_clipboard_read / device_clipboard_write (read/write system clipboard)
 * - device_calendar_create_event (insert event into Android Calendar)
 * - device_alarm_set (set Android system alarm or countdown timer)
 */
object NativeDeviceOsTools {

    private val mainHandler = Handler(Looper.getMainLooper())

    fun createAll(appContext: Context): List<AgentTool> = listOf(
        object : AgentTool {
            override val name = "device_read_notifications"
            override val category = "Native OS"
            override val description = "读取本机最近收到的系统通知（支持按应用名/包名或关键词过滤），用于汇总消息、提取验证码、查看告警或快递/日程通知。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.DEEP_RESEARCHER, SubAgentRole.GUI_NAVIGATOR)
            override val parametersSchema = buildToolSchema {
                intParam("limit", "最多返回条数，默认 15")
                stringParam("app_filter", "可选：按应用名或包名过滤，如 微信 或 com.tencent.mm")
                stringParam("keyword", "可选：按标题或正文关键词过滤，如 验证码 或 会议")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                if (!NotificationInboxStore.isListenerConnected && NotificationInboxStore.count() == 0) {
                    return ToolOutput(
                        false,
                        "系统「通知使用权」尚未开启。请引导用户在系统设置中开启 PocketForge 的通知访问权限（可在「设置 -> 权限与安全审计」一键跳转）。"
                    )
                }
                val limit = args.optInt("limit", 15)
                val appFilter = args.optString("app_filter")
                val keyword = args.optString("keyword")
                val items = NotificationInboxStore.query(limit = limit, packageFilter = appFilter, keyword = keyword)
                if (items.isEmpty()) {
                    return ToolOutput(true, "当前通知箱中暂无匹配通知（总缓存 ${NotificationInboxStore.count()} 条）。")
                }
                val report = buildString {
                    appendLine("### 本机最近通知 (${items.size} 条)")
                    items.forEachIndexed { idx, r ->
                        appendLine("${idx + 1}. [${r.appLabel}] (${NotificationInboxStore.formatTimestamp(r.postedAtMs)})")
                        if (r.title.isNotBlank()) appendLine("   标题：${r.title}")
                        if (r.text.isNotBlank()) appendLine("   内容：${r.text.take(280)}")
                    }
                }
                return ToolOutput(true, report)
            }
        },
        object : AgentTool {
            override val name = "device_clipboard_read"
            override val category = "Native OS"
            override val description = "读取手机当前系统剪贴板中的文本内容，方便直接分析、翻译或整理用户刚复制的信息。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.DEEP_RESEARCHER, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {}

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val deferred = CompletableDeferred<String?>()
                mainHandler.post {
                    runCatching {
                        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip
                        val text = if (clip != null && clip.itemCount > 0) {
                            clip.getItemAt(0).coerceToText(appContext)?.toString()
                        } else null
                        deferred.complete(text)
                    }.onFailure { deferred.complete(null) }
                }
                val text = deferred.await().orEmpty().trim()
                return if (text.isEmpty()) {
                    ToolOutput(true, "当前系统剪贴板为空（或 Android 后台隐私策略限制仅在前台读取剪贴板）。")
                } else {
                    ToolOutput(true, "当前剪贴板内容：\n${text.take(6000)}")
                }
            }
        },
        object : AgentTool {
            override val name = "device_clipboard_write"
            override val category = "Native OS"
            override val description = "将整理好的文案、回复草稿、代码或摘要写入手机系统剪贴板，方便用户直接粘贴到微信等其他 App。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.DEEP_RESEARCHER, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("text", "要写入系统剪贴板的文本内容", required = true)
                stringParam("label", "可选：剪贴板标签")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val text = args.reqString("text")
                if (text.isBlank()) return ToolOutput(false, "text 不能为空")
                val label = args.optString("label", "PocketForge")
                val deferred = CompletableDeferred<Boolean>()
                mainHandler.post {
                    runCatching {
                        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(label, text))
                        deferred.complete(true)
                    }.onFailure { deferred.complete(false) }
                }
                return if (deferred.await()) {
                    ToolOutput(true, "已将 ${text.length} 字符写入系统剪贴板。")
                } else {
                    ToolOutput(false, "写入系统剪贴板失败。")
                }
            }
        },
        object : AgentTool {
            override val name = "device_calendar_create_event"
            override val category = "Native OS"
            override val description = "在手机系统日历中创建一条日程/会议提醒（自动填好标题、时间、地点与备注并拉起系统日历确认，无需敏感写入权限）。"
            override val riskLevel = RiskLevel.MODERATE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.DEEP_RESEARCHER)
            override val parametersSchema = buildToolSchema {
                stringParam("title", "日程标题", required = true)
                stringParam("start_time", "开始时间，格式 yyyy-MM-dd HH:mm，例如 2026-12-03 14:30", required = true)
                intParam("duration_minutes", "持续时长（分钟），默认 60")
                stringParam("location", "可选：地点或线上会议链接")
                stringParam("description", "可选：日程备注详情")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val title = args.reqString("title")
                val startStr = args.reqString("start_time")
                val durationMin = args.optInt("duration_minutes", 60).coerceIn(5, 1440)
                val location = args.optString("location")
                val desc = args.optString("description")

                val startMs = parseLocalDateTimeMs(startStr)
                    ?: return ToolOutput(false, "无法解析开始时间 `$startStr`，请使用 `yyyy-MM-dd HH:mm` 格式。")
                val endMs = startMs + durationMin * 60_000L

                val intent = Intent(Intent.ACTION_INSERT).apply {
                    data = CalendarContract.Events.CONTENT_URI
                    putExtra(CalendarContract.Events.TITLE, title)
                    putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                    putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
                    if (location.isNotBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, location)
                    if (desc.isNotBlank()) putExtra(CalendarContract.Events.DESCRIPTION, desc)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                return runCatching {
                    appContext.startActivity(intent)
                    ToolOutput(true, "已拉起系统日历创建日程「$title」（$startStr，时长 ${durationMin} 分钟）。")
                }.getOrElse { e ->
                    ToolOutput(false, "拉起系统日历失败（本机可能未安装日历应用）：${e.message}")
                }
            }
        },
        object : AgentTool {
            override val name = "device_alarm_set"
            override val category = "Native OS"
            override val description = "为手机设置系统闹钟（指定 hour/minute）或倒计时器（指定 timer_seconds）。"
            override val riskLevel = RiskLevel.MODERATE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)
            override val parametersSchema = buildToolSchema {
                stringParam("mode", "alarm（闹钟）或 timer（倒计时），默认 alarm", enumValues = listOf("alarm", "timer"))
                stringParam("label", "闹钟/计时器备注名称")
                intParam("hour", "闹钟小时 (0-23)，mode=alarm 时使用")
                intParam("minute", "闹钟分钟 (0-59)，mode=alarm 时使用")
                intParam("timer_seconds", "倒计时秒数，mode=timer 时使用")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val mode = args.optString("mode", "alarm").lowercase()
                val label = args.optString("label", "PocketForge 提醒")
                val intent = if (mode == "timer") {
                    val secs = args.optInt("timer_seconds", 300).coerceIn(1, 86400)
                    Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, secs)
                        putExtra(AlarmClock.EXTRA_MESSAGE, label)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                } else {
                    val hour = args.optInt("hour", 8).coerceIn(0, 23)
                    val minute = args.optInt("minute", 0).coerceIn(0, 59)
                    Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, hour)
                        putExtra(AlarmClock.EXTRA_MINUTES, minute)
                        putExtra(AlarmClock.EXTRA_MESSAGE, label)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                return runCatching {
                    appContext.startActivity(intent)
                    if (mode == "timer") {
                        ToolOutput(true, "已拉起系统时钟设置倒计时「$label」。")
                    } else {
                        ToolOutput(true, "已拉起系统时钟设置闹钟「$label」。")
                    }
                }.getOrElse { e ->
                    ToolOutput(false, "设置系统闹钟/倒计时失败：${e.message}")
                }
            }
        }
    )

    internal fun parseLocalDateTimeMs(raw: String): Long? {
        val patterns = listOf("yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm", "yyyy-MM-dd'T'HH:mm")
        for (p in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(p, Locale.getDefault()).apply { isLenient = false }.parse(raw.trim())?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }
}
