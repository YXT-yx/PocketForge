package com.pocketforge.agent.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.pocketforge.capabilities.guiautomator.PocketAccessibilityService
import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.runtime.AgentTool
import com.pocketforge.core.runtime.ToolExecutionContext
import com.pocketforge.core.runtime.ToolOutput
import com.pocketforge.core.runtime.buildToolSchema
import com.pocketforge.core.runtime.optBoolean
import com.pocketforge.core.runtime.optInt
import com.pocketforge.core.runtime.optString
import com.pocketforge.core.runtime.reqString
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full Phone Local File Management & Native OS Takeover Tools:
 * - phone_fs_list / phone_fs_search / phone_fs_read / phone_fs_write / phone_fs_move_or_rename / phone_fs_delete
 * - device_list_installed_apps / device_phone_status / device_control_hardware
 * - device_media_search / device_contacts_search / device_calendar_list
 */
object PhoneTakeoverTools {

    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    private fun hasAllFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true

    private fun openAllFilesPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }.onFailure {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
    }

    private fun resolvePhoneFile(rawPath: String): File {
        val sdRoot = Environment.getExternalStorageDirectory()
        val trimmed = rawPath.trim()
        if (trimmed.isBlank() || trimmed == "/" || trimmed == "." || trimmed == "/sdcard" || trimmed == "/sdcard/") {
            return sdRoot
        }
        if (trimmed.startsWith("/sdcard/")) {
            return File(sdRoot, trimmed.removePrefix("/sdcard/"))
        }
        if (trimmed.startsWith("/storage/")) {
            return File(trimmed)
        }
        return File(sdRoot, trimmed.trimStart('/'))
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    fun createAll(appContext: Context): List<AgentTool> = listOf(
        // 1. Phone Real Storage: List
        object : AgentTool {
            override val name = "phone_fs_list"
            override val category = "Phone Storage"
            override val description = "列出手机真实存储目录（如 /sdcard、Download、DCIM、Documents、Pictures、微信下载目录）下的文件与子文件夹。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.DEEP_RESEARCHER, SubAgentRole.GUI_NAVIGATOR)
            override val parametersSchema = buildToolSchema {
                stringParam("path", "相对 /sdcard 的路径或绝对路径，如 Download、DCIM/Camera、Documents，留空列出根目录")
                intParam("limit", "最多返回条目数，默认 50")
                booleanParam("request_permission", "若未授予「所有文件访问权限」，是否直接拉起系统授权页，默认 false")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                if (!hasAllFilesAccess()) {
                    if (args.optBoolean("request_permission", false)) {
                        openAllFilesPermissionSettings(appContext)
                        return ToolOutput(false, "已为你打开系统「所有文件访问权限」设置页，请开启 Loom 的开关后再试。")
                    }
                    return ToolOutput(false, "尚未授予 Loom「所有文件访问权限（MANAGE_EXTERNAL_STORAGE）」，无法读取手机本地存储。可传入 request_permission=true 自动跳转系统授权页，或请用户在系统设置中开启。")
                }
                val dir = resolvePhoneFile(args.optString("path"))
                val limit = args.optInt("limit", 50).coerceIn(1, 200)
                if (!dir.exists()) return ToolOutput(false, "目录不存在：${dir.absolutePath}")
                if (!dir.isDirectory) return ToolOutput(false, "目标不是目录：${dir.absolutePath}（大小 ${formatBytes(dir.length())}）")
                val children = dir.listFiles()?.sortedWith(compareBy<File> { !it.isDirectory }.thenByDescending { it.lastModified() })
                    ?: return ToolOutput(false, "无法读取目录内容（可能受系统保护）：${dir.absolutePath}")
                val shown = children.take(limit)
                val out = buildString {
                    appendLine("### 手机目录：${dir.absolutePath}（共 ${children.size} 项，展示前 ${shown.size} 项）")
                    shown.forEach { f ->
                        val tag = if (f.isDirectory) "[目录]" else "[文件 ${formatBytes(f.length())}]"
                        appendLine("- $tag ${f.name}  (${dateFmt.format(Date(f.lastModified()))})")
                    }
                }
                return ToolOutput(true, out)
            }
        },

        // 2. Phone Real Storage: Search
        object : AgentTool {
            override val name = "phone_fs_search"
            override val category = "Phone Storage"
            override val description = "按文件名关键词或后缀递归搜索手机本地存储文件（如查找下载的 PDF、APK、文档、微信文件等）。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.DEEP_RESEARCHER)
            override val parametersSchema = buildToolSchema {
                stringParam("query", "文件名关键词或后缀（不区分大小写，如 .pdf、简历、合同）", required = true)
                stringParam("root_path", "可选起始目录，默认 /sdcard（推荐填 Download / Documents / DCIM 提速）")
                intParam("max_results", "最多返回条数，默认 30")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                if (!hasAllFilesAccess()) {
                    return ToolOutput(false, "尚未授予 Loom「所有文件访问权限」，请先调用 phone_fs_list(request_permission=true) 引导用户开启。")
                }
                val query = args.reqString("query").lowercase()
                val root = resolvePhoneFile(args.optString("root_path"))
                val maxResults = args.optInt("max_results", 30).coerceIn(1, 100)
                if (!root.exists()) return ToolOutput(false, "搜索目录不存在：${root.absolutePath}")

                val hits = mutableListOf<File>()
                var visited = 0
                fun scan(dir: File, depth: Int) {
                    if (hits.size >= maxResults || depth > 6 || visited > 4000) return
                    val list = dir.listFiles() ?: return
                    for (f in list) {
                        if (hits.size >= maxResults || visited > 4000) return
                        visited++
                        if (f.name.startsWith(".") && f.isDirectory) continue
                        if (f.name.lowercase().contains(query)) {
                            hits += f
                        }
                        if (f.isDirectory && f.name != "Android") {
                            scan(f, depth + 1)
                        }
                    }
                }
                scan(root, 0)
                if (hits.isEmpty()) {
                    return ToolOutput(true, "在 ${root.absolutePath} 中未找到包含「$query」的文件（已扫描 $visited 项）。")
                }
                val out = buildString {
                    appendLine("### 手机文件搜索结果：`$query`（命中 ${hits.size} 项）")
                    hits.sortedByDescending { it.lastModified() }.forEachIndexed { idx, f ->
                        appendLine("${idx + 1}. `${f.absolutePath}` (${if (f.isDirectory) "目录" else formatBytes(f.length())}, ${dateFmt.format(Date(f.lastModified()))})")
                    }
                }
                return ToolOutput(true, out)
            }
        },

        // 3. Phone Real Storage: Read Text File
        object : AgentTool {
            override val name = "phone_fs_read"
            override val category = "Phone Storage"
            override val description = "读取手机本地存储中的文本/代码/配置/日志/CSV/Markdown 文件内容。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.DEEP_RESEARCHER)
            override val parametersSchema = buildToolSchema {
                stringParam("path", "手机文件路径（相对 /sdcard 或绝对路径）", required = true)
                intParam("max_chars", "最大读取字符数，默认 12000")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                if (!hasAllFilesAccess()) return ToolOutput(false, "尚未授予「所有文件访问权限」。")
                val file = resolvePhoneFile(args.reqString("path"))
                val maxChars = args.optInt("max_chars", 12000).coerceIn(200, 50000)
                if (!file.exists() || !file.isFile) return ToolOutput(false, "文件不存在：${file.absolutePath}")
                if (file.length() > 5L * 1024L * 1024L) {
                    return ToolOutput(false, "文件过大（${formatBytes(file.length())}），请用文档解析工具或分段读取。")
                }
                val text = runCatching { file.readText() }.getOrElse { return ToolOutput(false, "读取失败：${it.message}") }
                val body = if (text.length > maxChars) text.take(maxChars) + "\n...（已截断，总长 ${text.length} 字符）" else text
                return ToolOutput(true, "### 文件内容：`${file.absolutePath}`\n$body")
            }
        },

        // 4. Phone Real Storage: Write File
        object : AgentTool {
            override val name = "phone_fs_write"
            override val category = "Phone Storage"
            override val description = "在手机本地存储（如 Download/、Documents/）创建或保存文本/HTML/代码文件，自动创建父目录。"
            override val riskLevel = RiskLevel.MODERATE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("path", "目标路径（如 Download/demo.html 或 Documents/todo.md）", required = true)
                stringParam("content", "要写入的文本内容", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                if (!hasAllFilesAccess()) return ToolOutput(false, "尚未授予「所有文件访问权限」。")
                val file = resolvePhoneFile(args.reqString("path"))
                val content = args.reqString("content")
                return runCatching {
                    file.parentFile?.mkdirs()
                    file.writeText(content)
                    ToolOutput(true, "已保存到手机存储：`${file.absolutePath}`（${formatBytes(file.length())}）", generatedFilePath = file.absolutePath)
                }.getOrElse { ToolOutput(false, "写入失败：${it.message}") }
            }
        },

        // 5. Phone Real Storage: Move / Rename
        object : AgentTool {
            override val name = "phone_fs_move_or_rename"
            override val category = "Phone Storage"
            override val description = "移动或重命名手机本地存储中的文件/文件夹（用于自动整理下载目录、分类归档）。"
            override val riskLevel = RiskLevel.MODERATE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR)
            override val parametersSchema = buildToolSchema {
                stringParam("source_path", "源路径", required = true)
                stringParam("target_path", "目标路径", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                if (!hasAllFilesAccess()) return ToolOutput(false, "尚未授予「所有文件访问权限」。")
                val src = resolvePhoneFile(args.reqString("source_path"))
                val dst = resolvePhoneFile(args.reqString("target_path"))
                if (!src.exists()) return ToolOutput(false, "源路径不存在：${src.absolutePath}")
                return runCatching {
                    dst.parentFile?.mkdirs()
                    val ok = src.renameTo(dst) || run {
                        src.copyRecursively(dst, overwrite = true) && src.deleteRecursively()
                    }
                    if (ok) ToolOutput(true, "已移动：`${src.absolutePath}` -> `${dst.absolutePath}`")
                    else ToolOutput(false, "移动失败，请检查目标路径权限。")
                }.getOrElse { ToolOutput(false, "移动异常：${it.message}") }
            }
        },

        // 6. Phone Real Storage: Delete (HIGH_RISK -> forces interactive user approval card!)
        object : AgentTool {
            override val name = "phone_fs_delete"
            override val category = "Phone Storage"
            override val description = "删除手机本地存储中的指定文件或文件夹（高危操作：执行前必须弹出风险接管确认卡片由用户批准）。"
            override val riskLevel = RiskLevel.HIGH_RISK
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR)
            override val parametersSchema = buildToolSchema {
                stringParam("path", "要删除的手机文件或目录路径", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                if (!hasAllFilesAccess()) return ToolOutput(false, "尚未授予「所有文件访问权限」。")
                val target = resolvePhoneFile(args.reqString("path"))
                if (!target.exists()) return ToolOutput(false, "目标不存在：${target.absolutePath}")
                val sdRoot = Environment.getExternalStorageDirectory().canonicalPath
                if (target.canonicalPath == sdRoot) {
                    return ToolOutput(false, "安全拦截：禁止删除存储根目录。")
                }
                val ok = target.deleteRecursively()
                return if (ok) ToolOutput(true, "已安全删除：`${target.absolutePath}`")
                else ToolOutput(false, "删除失败：${target.absolutePath}")
            }
        },

        // 7. List Installed Apps (instant lookup instead of guessing package names!)
        object : AgentTool {
            override val name = "device_list_installed_apps"
            override val category = "Native OS"
            override val description = "查询手机已安装的应用列表（支持按中文应用名或包名关键词搜索），用于精准获取包名后启动或接管任意 App。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)
            override val parametersSchema = buildToolSchema {
                stringParam("keyword", "可选：按应用名称或包名筛选，如 微信、抖音、美团、时钟")
                booleanParam("include_system", "是否包含系统内置应用（如时钟、设置、相册），默认 true")
                intParam("limit", "最多返回条数，默认 40")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val kw = args.optString("keyword").lowercase()
                val includeSystem = args.optBoolean("include_system", true)
                val limit = args.optInt("limit", 40).coerceIn(1, 150)
                val pm = appContext.packageManager
                val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                    .filter { info ->
                        val hasLauncher = pm.getLaunchIntentForPackage(info.packageName) != null
                        val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        hasLauncher && (includeSystem || !isSys)
                    }
                    .map { info ->
                        val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
                        label to info.packageName
                    }
                    .filter { (label, pkg) ->
                        kw.isBlank() || label.lowercase().contains(kw) || pkg.lowercase().contains(kw)
                    }
                    .sortedBy { it.first }
                    .take(limit)

                if (apps.isEmpty()) return ToolOutput(true, "未找到匹配「$kw」的已安装应用。")
                val out = buildString {
                    appendLine("### 手机已安装应用（共匹配 ${apps.size} 个）")
                    apps.forEachIndexed { i, (label, pkg) ->
                        appendLine("${i + 1}. **$label** — `$pkg`")
                    }
                }
                return ToolOutput(true, out)
            }
        },

        // 8. Phone Hardware & Permission Status Snapshot
        object : AgentTool {
            override val name = "device_phone_status"
            override val category = "Native OS"
            override val description = "一键获取手机实时状态：电量、充电状态、剩余存储空间、网络类型、音量、无障碍与文件权限状态、当前前台应用。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)
            override val parametersSchema = buildToolSchema {}

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                val pct = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
                val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

                val stat = StatFs(Environment.getExternalStorageDirectory().path)
                val freeBytes = stat.availableBytes
                val totalBytes = stat.totalBytes

                val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
                val netStr = when {
                    caps == null -> "无网络"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动蜂窝网络"
                    else -> "已联网"
                }

                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val mediaVol = am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1
                val mediaMax = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
                val fgPkg = PocketAccessibilityService.foregroundPackage.value.ifBlank { "未知" }
                val a11yOn = PocketAccessibilityService.instanceFlow.value != null

                val report = buildString {
                    appendLine("### 手机实时状态快照")
                    appendLine("- **机型与系统**：${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT})")
                    appendLine("- **电量**：${if (pct >= 0) "$pct%" else "未知"} ${if (charging) "⚡充电中" else ""}")
                    appendLine("- **存储空间**：可用 ${formatBytes(freeBytes)} / 总计 ${formatBytes(totalBytes)}")
                    appendLine("- **网络**：$netStr")
                    appendLine("- **媒体音量**：$mediaVol / $mediaMax")
                    appendLine("- **当前前台应用**：`$fgPkg`")
                    appendLine("- **全文件访问权限**：${if (hasAllFilesAccess()) "已授权" else "未授权"}")
                    appendLine("- **无障碍屏幕接管**：${if (a11yOn) "已开启" else "未开启"}")
                }
                return ToolOutput(true, report)
            }
        },

        // 9. Hardware & System Quick Controls
        object : AgentTool {
            override val name = "device_control_hardware"
            override val category = "Native OS"
            override val description = "控制手机硬件与系统快捷操作：调节媒体/铃声/闹钟音量、开关手电筒、或一键打开系统设置子页面（Wi-Fi/蓝牙/显示/电池/存储/所有文件权限/无障碍）。"
            override val riskLevel = RiskLevel.MODERATE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)
            override val parametersSchema = buildToolSchema {
                stringParam("action", "操作类型：set_volume / flashlight / open_settings", required = true)
                stringParam("target", "set_volume 时填 media/ring/alarm；flashlight 时填 on/off；open_settings 时填 wifi/bluetooth/display/battery/storage/all_files/accessibility")
                intParam("percent", "set_volume 时的音量百分比 0~100")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val action = args.reqString("action").lowercase()
                val target = args.optString("target").lowercase()
                return when (action) {
                    "set_volume" -> {
                        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                            ?: return ToolOutput(false, "无法访问 AudioManager")
                        val stream = when (target) {
                            "ring" -> AudioManager.STREAM_RING
                            "alarm" -> AudioManager.STREAM_ALARM
                            else -> AudioManager.STREAM_MUSIC
                        }
                        val pct = args.optInt("percent", 50).coerceIn(0, 100)
                        val max = am.getStreamMaxVolume(stream)
                        val vol = (max * pct / 100f).toInt().coerceIn(0, max)
                        am.setStreamVolume(stream, vol, AudioManager.FLAG_SHOW_UI)
                        ToolOutput(true, "已将 ${target.ifBlank { "media" }} 音量调整为 $pct% ($vol/$max)。")
                    }
                    "flashlight" -> {
                        val turnOn = target == "on" || target == "true" || target == "1"
                        runCatching {
                            val camMgr = appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                            val camId = camMgr.cameraIdList.firstOrNull { id ->
                                camMgr.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                            } ?: return ToolOutput(false, "当前设备未检测到闪光灯硬件。")
                            camMgr.setTorchMode(camId, turnOn)
                            ToolOutput(true, if (turnOn) "已打开手机手电筒。" else "已关闭手机手电筒。")
                        }.getOrElse { ToolOutput(false, "手电筒控制失败：${it.message}") }
                    }
                    "open_settings" -> {
                        if (target == "all_files") {
                            openAllFilesPermissionSettings(appContext)
                            return ToolOutput(true, "已打开「所有文件访问权限」设置页。")
                        }
                        val intentAction = when (target) {
                            "wifi" -> Settings.ACTION_WIFI_SETTINGS
                            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                            "display" -> Settings.ACTION_DISPLAY_SETTINGS
                            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
                            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
                            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
                            else -> Settings.ACTION_SETTINGS
                        }
                        runCatching {
                            appContext.startActivity(Intent(intentAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            ToolOutput(true, "已打开系统设置页面：$target")
                        }.getOrElse { ToolOutput(false, "打开设置失败：${it.message}") }
                    }
                    else -> ToolOutput(false, "不支持的 action：$action（支持 set_volume / flashlight / open_settings）")
                }
            }
        },

        // 10. Search Phone Gallery Media (Photos / Videos / Screenshots)
        object : AgentTool {
            override val name = "device_media_search"
            override val category = "Native OS"
            override val description = "检索手机相册中的最新照片、截图或视频，返回真实路径、大小与拍摄时间。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.DEEP_RESEARCHER, SubAgentRole.MEDIA_PRODUCER)
            override val parametersSchema = buildToolSchema {
                stringParam("media_type", "image 或 video，默认 image")
                stringParam("keyword", "可选文件名关键词，如 Screenshot、IMG")
                intParam("limit", "最多返回条数，默认 15")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val isVideo = args.optString("media_type").lowercase() == "video"
                val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    if (isVideo) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_MEDIA_IMAGES
                } else {
                    Manifest.permission.READ_EXTERNAL_STORAGE
                }
                if (!hasAllFilesAccess() && ContextCompat.checkSelfPermission(appContext, perm) != PackageManager.PERMISSION_GRANTED) {
                    return ToolOutput(false, "尚未授予相册媒体读取权限（或所有文件访问权限），请在系统应用权限中开启。")
                }
                val kw = args.optString("keyword").lowercase()
                val limit = args.optInt("limit", 15).coerceIn(1, 50)
                val uri = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val proj = arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.DATA,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED
                )
                val hits = mutableListOf<String>()
                runCatching {
                    appContext.contentResolver.query(uri, proj, null, null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
                        val iName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                        val iData = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                        val iSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                        val iDate = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                        while (c.moveToNext() && hits.size < limit) {
                            val name = if (iName >= 0) c.getString(iName).orEmpty() else ""
                            val path = if (iData >= 0) c.getString(iData).orEmpty() else ""
                            if (kw.isNotBlank() && !name.lowercase().contains(kw) && !path.lowercase().contains(kw)) continue
                            val size = if (iSize >= 0) c.getLong(iSize) else 0L
                            val dateMs = (if (iDate >= 0) c.getLong(iDate) else 0L) * 1000L
                            hits += "${hits.size + 1}. **$name** (`$path`) · ${formatBytes(size)} · ${dateFmt.format(Date(dateMs))}"
                        }
                    }
                }.onFailure { return ToolOutput(false, "查询相册失败：${it.message}") }
                if (hits.isEmpty()) return ToolOutput(true, "未找到匹配的${if (isVideo) "视频" else "图片"}。")
                return ToolOutput(true, "### 手机相册${if (isVideo) "视频" else "图片"} (${hits.size} 项)\n" + hits.joinToString("\n"))
            }
        },

        // 11. Search Phone Contacts (Read-Only)
        object : AgentTool {
            override val name = "device_contacts_search"
            override val category = "Native OS"
            override val description = "按姓名或手机号查询手机通讯录联系人（只读）。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.GUI_NAVIGATOR)
            override val parametersSchema = buildToolSchema {
                stringParam("query", "联系人姓名或号码关键词", required = true)
                intParam("limit", "最多返回条数，默认 15")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    return ToolOutput(false, "尚未授予通讯录读取权限（READ_CONTACTS），请在手机「设置 -> 应用 -> Loom -> 权限」中开启通讯录权限。")
                }
                val kw = args.reqString("query").lowercase()
                val limit = args.optInt("limit", 15).coerceIn(1, 40)
                val rows = mutableListOf<String>()
                runCatching {
                    val proj = arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    )
                    appContext.contentResolver.query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI, proj, null, null, null
                    )?.use { c ->
                        while (c.moveToNext() && rows.size < limit) {
                            val name = c.getString(0).orEmpty()
                            val num = c.getString(1).orEmpty()
                            if (name.lowercase().contains(kw) || num.contains(kw)) {
                                rows += "- **$name**：`$num`"
                            }
                        }
                    }
                }.onFailure { return ToolOutput(false, "读取通讯录失败：${it.message}") }
                if (rows.isEmpty()) return ToolOutput(true, "通讯录中未找到匹配「$kw」的联系人。")
                return ToolOutput(true, "### 通讯录匹配结果 (${rows.size} 条)\n" + rows.joinToString("\n"))
            }
        },

        // 12. List Calendar Events (Read-Only)
        object : AgentTool {
            override val name = "device_calendar_list"
            override val category = "Native OS"
            override val description = "读取手机系统日历中未来几天的日程安排（只读）。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.DEEP_RESEARCHER)
            override val parametersSchema = buildToolSchema {
                intParam("days_ahead", "向后查询天数，默认 7 天")
                intParam("limit", "最多返回条数，默认 20")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                    return ToolOutput(false, "尚未授予日历读取权限（READ_CALENDAR），请在手机「设置 -> 应用 -> Loom -> 权限」中开启日历权限。")
                }
                val days = args.optInt("days_ahead", 7).coerceIn(1, 60)
                val limit = args.optInt("limit", 20).coerceIn(1, 50)
                val now = System.currentTimeMillis()
                val end = now + days * 24L * 3600_000L
                val rows = mutableListOf<String>()
                runCatching {
                    val proj = arrayOf(
                        CalendarContract.Events.TITLE,
                        CalendarContract.Events.DTSTART,
                        CalendarContract.Events.EVENT_LOCATION
                    )
                    val sel = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
                    appContext.contentResolver.query(
                        CalendarContract.Events.CONTENT_URI,
                        proj,
                        sel,
                        arrayOf(now.toString(), end.toString()),
                        "${CalendarContract.Events.DTSTART} ASC"
                    )?.use { c ->
                        while (c.moveToNext() && rows.size < limit) {
                            val title = c.getString(0).orEmpty().ifBlank { "无标题日程" }
                            val startMs = c.getLong(1)
                            val loc = c.getString(2).orEmpty()
                            rows += "- **${dateFmt.format(Date(startMs))}** · $title" + if (loc.isNotBlank()) "（$loc）" else ""
                        }
                    }
                }.onFailure { return ToolOutput(false, "读取日历失败：${it.message}") }
                if (rows.isEmpty()) return ToolOutput(true, "未来 $days 天内暂无系统日历日程。")
                return ToolOutput(true, "### 未来 $days 天日程 (${rows.size} 条)\n" + rows.joinToString("\n"))
            }
        }
    )
}
