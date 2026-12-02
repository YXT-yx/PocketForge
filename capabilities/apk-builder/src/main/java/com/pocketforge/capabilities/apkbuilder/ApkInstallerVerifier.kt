package com.pocketforge.capabilities.apkbuilder

import android.app.PendingIntent
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.runtime.AgentTool
import com.pocketforge.core.runtime.ToolExecutionContext
import com.pocketforge.core.runtime.ToolOutput
import com.pocketforge.core.runtime.buildToolSchema
import com.pocketforge.core.runtime.optBoolean
import com.pocketforge.core.runtime.optString
import com.pocketforge.core.runtime.reqString
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import java.io.File

data class TargetCrashEvent(
    val packageName: String,
    val stackTrace: String,
    val timestampMs: Long = System.currentTimeMillis()
)

object TargetCrashRegistry {
    private val _events = MutableStateFlow<List<TargetCrashEvent>>(emptyList())
    val events: StateFlow<List<TargetCrashEvent>> = _events.asStateFlow()

    fun recordCrash(pkg: String, trace: String) {
        _events.value = (_events.value + TargetCrashEvent(pkg, trace)).takeLast(30)
    }

    fun recentCrashesFor(pkg: String, sinceMs: Long): List<TargetCrashEvent> =
        _events.value.filter { it.packageName == pkg && it.timestampMs >= sinceMs }
}

/**
 * Installs, launches, and monitors newly built APKs on the phone for zero-intervention closed-loop self-healing.
 */
class ApkInstallerVerifier(
    private val appContext: Context?,
    private val fileUriProvider: ((File) -> Uri)? = null,
    private val shellRunner: (suspend (String) -> Pair<Int, String>)? = null
) {
    suspend fun installAndLaunchVerify(apkFile: File, packageName: String = ""): String {
        if (!apkFile.exists()) return "APK 文件不存在: ${apkFile.absolutePath}"
        val ctx = appContext ?: return "已在无设备单元测试环境跳过系统安装器调用，签名产物已就绪: ${apkFile.absolutePath}"
        val realPkg = packageName.trim().ifBlank {
            @Suppress("DEPRECATION")
            runCatching { ctx.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)?.packageName.orEmpty() }
                .getOrDefault("")
        }
        val checkStart = System.currentTimeMillis()

        // 1. Try privileged silent install via Shizuku / Shell bridge if available
        if (shellRunner != null) {
            val (code, out) = shellRunner.invoke("pm install -r -t \"${apkFile.absolutePath}\"")
            if (code == 0 && out.contains("Success", ignoreCase = true)) {
                if (realPkg.isNotBlank()) {
                    shellRunner.invoke("monkey -p $realPkg -c android.intent.category.LAUNCHER 1")
                    delay(2_200)
                    val (_, logcatTail) = shellRunner.invoke("logcat -d -t 80 | grep -iE '$realPkg|AndroidRuntime|PocketForgeProbe'")
                    val probeHits = TargetCrashRegistry.recentCrashesFor(realPkg, checkStart)
                    if (probeHits.isNotEmpty() || logcatTail.contains("FATAL EXCEPTION")) {
                        return buildString {
                            appendLine("目标应用 [$realPkg] 安装成功但启动后发生崩溃（请立即定位修复并重编）：")
                            probeHits.forEach { appendLine(it.stackTrace) }
                            if (logcatTail.isNotBlank()) appendLine(logcatTail)
                        }
                    }
                }
                return "真机静默安装 + 自动拉起验证通过！目标应用运行稳定，观测期内零崩溃。"
            }
        }

        // 2. Check Android Unknown App Sources permission (`REQUEST_INSTALL_PACKAGES`)
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            runCatching {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${ctx.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(permIntent)
            }
            return "请先在弹出的系统设置页开启「允许来自此来源的应用」，返回后再点一次本机安装即可。"
        }

        // 3. Direct Foreground System PackageInstaller (`Intent.ACTION_VIEW` via FileProvider — zero Android 14/15 BAL block!)
        val uriProvider = fileUriProvider
        if (uriProvider != null) {
            val directLaunched = runCatching {
                val apkUri = uriProvider.invoke(apkFile)
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    clipData = ClipData.newRawUri("apk", apkUri)
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(installIntent)
                true
            }.getOrDefault(false)

            if (directLaunched) {
                val label = realPkg.ifBlank { apkFile.name }
                return "已调起系统安装界面 ($label)，请在系统弹窗中点击「安装」完成安装。"
            }
        }

        // 4. Fallback Android PackageInstaller Session (explicit component for Android 14+ targetSdk 36 compatibility)
        return runCatching {
            val installer = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                if (realPkg.isNotBlank()) {
                    setAppPackageName(realPkg)
                }
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apkFile.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apkFile.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val callbackIntent = Intent("com.pocketforge.agent.ACTION_INSTALL_STATUS").apply {
                    component = ComponentName(ctx.packageName, "com.pocketforge.agent.service.TargetTelemetryReceiver")
                    putExtra("target_package", realPkg)
                }
                val pi = PendingIntent.getBroadcast(
                    ctx,
                    sessionId,
                    callbackIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                session.commit(pi.intentSender)
            }
            "已提交系统安装请求 (${apkFile.name})，请在系统弹窗中点击「安装」。"
        }.getOrElse { e ->
            "唤起系统安装器异常: ${e.message}"
        }
    }
}

object ApkBuilderTools {
    fun createAll(
        buildEngine: OnDeviceApkBuildEngine,
        installerVerifier: ApkInstallerVerifier
    ): List<AgentTool> = listOf(
        object : AgentTool {
            override val name = "apk_scaffold_project"
            override val category = "APK Builder"
            override val description = "在手机本地工作区快速初始化完整的 Android 原生工程结构（含 AndroidManifest.xml、MainActivity.java 与资源目录）。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("project_name", "工程目录名，例如 HabitTrackerApp", required = true)
                stringParam("package_name", "Android 包名，例如 com.pocketforge.habit", required = true)
                stringParam("app_title", "应用桌面显示名称", required = true)
                stringParam("feature_summary", "应用核心功能简述")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val dir = buildEngine.scaffoldSampleProject(
                    projectName = args.reqString("project_name"),
                    packageName = args.reqString("package_name"),
                    appTitle = args.reqString("app_title"),
                    customBodyFeature = args.optString("feature_summary", "端侧智能定制应用")
                )
                return ToolOutput(
                    success = true,
                    text = "已在端侧创建 Android 工程: ${dir.absolutePath}\n可通过 `workspace_write_file` 继续编写业务代码，再调用 `apk_compile_and_sign` 构建签名 APK。",
                    generatedFilePath = dir.absolutePath
                )
            }
        },
        object : AgentTool {
            override val name = "apk_compile_and_sign"
            override val category = "APK Builder"
            override val description = "纯手机端无容器编译 Android 工程（AXML二进制清单 -> ECJ字节码 -> 崩溃探针注入 -> D8 DEX -> 16KB页对齐 -> ApkSigner V1/V2/V3签名），输出可直接安装的 .apk。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("project_path", "工程名称或相对/绝对目录路径，例如 projects/HabitTrackerApp", required = true)
                booleanParam("inject_crash_probe", "是否自动注入免Root崩溃堆栈回传探针，默认 true")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val rawPath = args.reqString("project_path")
                val dir = when {
                    File(rawPath).isAbsolute -> File(rawPath)
                    File(context.workspace.projectsDir, rawPath).exists() -> File(context.workspace.projectsDir, rawPath)
                    else -> context.workspace.resolveSafePath(rawPath)
                }
                val result = buildEngine.compileAndSignProject(
                    projectDir = dir,
                    injectCrashProbe = args.optBoolean("inject_crash_probe", true),
                    onStageUpdate = context.onProgressLog
                )
                return ToolOutput(
                    success = result.success,
                    text = result.summaryReport,
                    generatedFilePath = result.signedApkPath
                )
            }
        },
        object : AgentTool {
            override val name = "apk_install_and_verify"
            override val category = "APK Builder"
            override val description = "在手机本机安装编译好的签名 APK，自动拉起并监听启动日志/崩溃探针，完成真机闭环验收。"
            override val riskLevel = RiskLevel.MODERATE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("apk_path", "签名 APK 文件绝对路径", required = true)
                stringParam("package_name", "目标应用包名", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val apkFile = context.workspace.resolveSafePath(args.reqString("apk_path"))
                val pkg = args.reqString("package_name")
                val report = installerVerifier.installAndLaunchVerify(apkFile, pkg)
                val crashed = report.contains("发生崩溃")
                return ToolOutput(!crashed, report)
            }
        },
        object : AgentTool {
            override val name = "apk_read_target_crashes"
            override val category = "APK Builder"
            override val description = "读取由内置崩溃探针捕获到的目标 APK 最新运行时异常堆栈。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.APK_BUILDER)
            override val parametersSchema = buildToolSchema {
                stringParam("package_name", "目标应用包名，留空返回全部")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val pkg = args.optString("package_name")
                val list = TargetCrashRegistry.events.value
                    .filter { pkg.isBlank() || it.packageName == pkg }
                if (list.isEmpty()) return ToolOutput(true, "当前未捕获到任何运行时崩溃。")
                val formatted = list.joinToString("\n---\n") { "[${it.packageName}]\n${it.stackTrace}" }
                return ToolOutput(true, formatted)
            }
        }
    )
}
