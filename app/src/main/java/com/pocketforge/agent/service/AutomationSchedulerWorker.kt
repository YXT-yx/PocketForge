package com.pocketforge.agent.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pocketforge.agent.MainActivity
import com.pocketforge.agent.PocketForgeApplication
import com.pocketforge.core.common.AppResult
import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.llmgateway.ChatMessagePayload
import com.pocketforge.core.llmgateway.ChatRole
import com.pocketforge.core.runtime.AutomationRule
import com.pocketforge.core.runtime.AutomationRuleStore
import com.pocketforge.core.runtime.optBoolean
import com.pocketforge.core.runtime.optInt
import com.pocketforge.core.runtime.reqString
import java.util.concurrent.TimeUnit

/**
 * WorkManager background worker that executes scheduled PocketForge Automations,
 * persists results into L2 Hybrid Memory, and delivers a system notification.
 */
class AutomationSchedulerWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ruleId = inputData.getString(KEY_RULE_ID)?.trim().orEmpty()
        if (ruleId.isEmpty()) return Result.failure()

        val app = applicationContext as? PocketForgeApplication ?: return Result.failure()
        val container = app.container
        val rule = container.automationStore.getRule(ruleId) ?: return Result.success()
        val isManualTrigger = inputData.getBoolean(KEY_MANUAL_TRIGGER, false)
        if (!rule.enabled && !isManualTrigger) return Result.success()

        // Pick active configured profile or fallback to first configured enabled profile
        val activeId = container.vault.getSecret(SecureVault.KEY_ACTIVE_PROFILE_ID)
        val catalog = container.catalogService.catalogFlow.value
        val activeProfile = catalog.find { it.id == activeId }
            ?.takeIf { !container.vault.getSecret(it.apiKeyAlias).isNullOrBlank() }
            ?: catalog.firstOrNull { it.enabled && !container.vault.getSecret(it.apiKeyAlias).isNullOrBlank() }
            ?: catalog.firstOrNull()

        if (activeProfile == null || container.vault.getSecret(activeProfile.apiKeyAlias).isNullOrBlank()) {
            val msg = "未配置可用大模型 API Key，请先在设置中配置密钥后再运行定时任务。"
            container.automationStore.recordRunResult(ruleId, "未配置密钥", msg)
            if (rule.notifyOnComplete) postResultNotification(rule.name, msg)
            return Result.success()
        }

        return try {
            val coreBlocks = runCatching { container.memoryEngine.getCoreBlocks() }.getOrDefault(emptyList())
            val memorySummary = if (coreBlocks.isNotEmpty()) {
                coreBlocks.take(4).joinToString("\n") { "- ${it.title}: ${it.content.take(200)}" }
            } else {
                "暂无常驻记忆摘要"
            }

            val sysMsg = ChatMessagePayload(
                role = ChatRole.SYSTEM,
                content = "你是 PocketForge 后台定时自动化助手。你可以调用联网检索、网页提取、本机通知读取、记忆检索以及已挂载的外部 MCP 工具来获取真实最新信息，然后用简洁清晰的简体中文输出可直接阅读的结果摘要。\n\n[用户核心记忆上下文]\n$memorySummary"
            )
            val userMsg = ChatMessagePayload(
                role = ChatRole.USER,
                content = "【定时任务：${rule.name}】\n${rule.prompt}"
            )

            // Expose safe read-only + MCP tools so scheduled tasks can fetch live data
            val allowedNames = setOf(
                "web_multi_search",
                "web_extract_clean_markdown",
                "device_read_notifications",
                "memory_hybrid_search",
                "github_search_repos"
            )
            val availableTools = container.toolRegistry.listAll().filter { tool ->
                tool.name in allowedNames || tool.name.startsWith(com.pocketforge.core.runtime.McpClientManager.MCP_TOOL_PREFIX)
            }
            val toolSchemas = availableTools.map { t ->
                com.pocketforge.core.llmgateway.ToolSchemaSpec(t.name, t.description, t.parametersSchema)
            }
            val toolMap = availableTools.associateBy { it.name }
            val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            val messages = mutableListOf(sysMsg, userMsg)
            var finalReply = ""
            var lastErrorMsg: String? = null

            for (step in 1..4) {
                val res = container.llmClient.streamChatCompletion(
                    profile = activeProfile,
                    messages = messages,
                    tools = if (step < 4) toolSchemas else emptyList(),
                    sessionId = "auto_run_$ruleId",
                    temperature = 0.3
                ) {}
                when (res) {
                    is AppResult.Error -> {
                        lastErrorMsg = res.message
                        break
                    }
                    is AppResult.Success -> {
                        val turn = res.data
                        if (turn.toolCalls.isEmpty()) {
                            finalReply = turn.assistantText.trim()
                            break
                        }
                        messages += ChatMessagePayload(
                            role = ChatRole.ASSISTANT,
                            content = turn.assistantText,
                            toolCalls = turn.toolCalls
                        )
                        val execCtx = com.pocketforge.core.runtime.ToolExecutionContext(
                            sessionId = "auto_run_$ruleId",
                            currentRole = com.pocketforge.core.common.SubAgentRole.DEEP_RESEARCHER,
                            workspace = container.workspace,
                            artifactStore = container.artifactStore,
                            memoryEngine = container.memoryEngine
                        )
                        for (tc in turn.toolCalls.take(4)) {
                            val tool = toolMap[tc.name]
                            val toolOutText = if (tool == null) {
                                "工具 `${tc.name}` 在后台定时任务模式下不可用。"
                            } else {
                                runCatching {
                                    val argsObj = json.parseToJsonElement(tc.argumentsJson) as? kotlinx.serialization.json.JsonObject
                                        ?: kotlinx.serialization.json.buildJsonObject {}
                                    tool.execute(argsObj, execCtx).text.take(4000)
                                }.getOrElse { e -> "工具执行异常: ${e.message}" }
                            }
                            messages += ChatMessagePayload(
                                role = ChatRole.TOOL,
                                content = toolOutText,
                                toolCallId = tc.id,
                                toolName = tc.name
                            )
                        }
                    }
                }
            }

            if (lastErrorMsg != null && finalReply.isBlank()) {
                val errText = "执行失败：$lastErrorMsg"
                container.automationStore.recordRunResult(ruleId, "⚠️ 执行失败", errText)
                if (rule.notifyOnComplete) {
                    postResultNotification("定时任务异常 · ${rule.name}", errText)
                }
                Result.success()
            } else {
                val reply = finalReply.ifBlank { "任务已完成（无文本输出）" }
                container.automationStore.recordRunResult(ruleId, "✅ 执行成功", reply)
                runCatching {
                    container.memoryEngine.storeSemanticChunk(
                        category = "automation_report",
                        title = "定时任务回执: ${rule.name}",
                        content = reply.take(2000)
                    )
                }
                if (rule.notifyOnComplete) {
                    postResultNotification("定时任务完成 · ${rule.name}", reply.take(500))
                }
                Result.success()
            }
        } catch (e: Throwable) {
            val errText = "运行异常：${e.message?.take(200) ?: e::class.java.simpleName}"
            container.automationStore.recordRunResult(ruleId, "⚠️ 异常", errText)
            Result.success()
        }
    }

    private fun postResultNotification(title: String, body: String) {
        runCatching {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "定时自动化任务",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "PocketForge 定时自动化任务执行结果推送"
                }
                nm.createNotificationChannel(ch)
            }
            val launchIntent = Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pi = PendingIntent.getActivity(
                applicationContext,
                title.hashCode(),
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(title)
                .setContentText(body.lines().firstOrNull().orEmpty().take(90))
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(title.hashCode(), notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "pocketforge_automations"
        private const val KEY_RULE_ID = "rule_id"
        private const val KEY_MANUAL_TRIGGER = "manual_trigger"

        private fun uniqueWorkName(ruleId: String): String = "pf_auto_$ruleId"

        fun scheduleRule(context: Context, rule: AutomationRule) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!rule.enabled) {
                wm.cancelUniqueWork(uniqueWorkName(rule.id))
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val repeatMinutes = if (rule.useDailyTime) 1440L else rule.intervalMinutes.coerceAtLeast(15L)
            val builder = PeriodicWorkRequestBuilder<AutomationSchedulerWorker>(repeatMinutes, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setInputData(
                    Data.Builder()
                        .putString(KEY_RULE_ID, rule.id)
                        .putBoolean(KEY_MANUAL_TRIGGER, false)
                        .build()
                )
            if (rule.useDailyTime) {
                val delayMin = AutomationRuleStore.computeInitialDelayMinutes(
                    nowMillis = System.currentTimeMillis(),
                    dailyHour = rule.dailyHour,
                    dailyMinute = rule.dailyMinute
                )
                builder.setInitialDelay(delayMin, TimeUnit.MINUTES)
            }
            wm.enqueueUniquePeriodicWork(
                uniqueWorkName(rule.id),
                ExistingPeriodicWorkPolicy.UPDATE,
                builder.build()
            )
        }

        fun cancelRule(context: Context, ruleId: String) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(uniqueWorkName(ruleId))
        }

        fun runRuleNow(context: Context, ruleId: String) {
            val req = OneTimeWorkRequestBuilder<AutomationSchedulerWorker>()
                .setInputData(
                    Data.Builder()
                        .putString(KEY_RULE_ID, ruleId)
                        .putBoolean(KEY_MANUAL_TRIGGER, true)
                        .build()
                )
                .build()
            WorkManager.getInstance(context.applicationContext).enqueue(req)
        }

        fun syncAllEnabledRules(context: Context, rules: List<AutomationRule>) {
            rules.forEach { rule ->
                if (rule.enabled) scheduleRule(context, rule) else cancelRule(context, rule.id)
            }
        }
    }
}

object AutomationTools {
    fun createAll(
        appContext: Context,
        store: AutomationRuleStore
    ): List<com.pocketforge.core.runtime.AgentTool> = listOf(
        object : com.pocketforge.core.runtime.AgentTool {
            override val name = "automation_manage"
            override val category = "Automation"
            override val description = "通过自然语言管理 PocketForge 后台定时自动化任务：查看现有任务列表、新建周期/每日定点任务、启停任务、立即触发运行或删除任务。"
            override val riskLevel = com.pocketforge.core.common.RiskLevel.MODERATE
            override val parametersSchema = com.pocketforge.core.runtime.buildToolSchema {
                stringParam(
                    "action",
                    "操作类型：list（查看全部）、create（新建）、toggle（启用/暂停）、delete（删除）、run_now（立即运行一次）",
                    required = true,
                    enumValues = listOf("list", "create", "toggle", "delete", "run_now")
                )
                stringParam("rule_id", "toggle / delete / run_now 必填的规则 ID（可先通过 list 获取）")
                stringParam("name", "create 必填：任务名称，如「每日 AI 早报」")
                stringParam("prompt", "create 必填：到点后自动执行的完整指令")
                booleanParam("use_daily_time", "create 可选：true 表示每天固定时刻执行；false 表示按间隔分钟数循环（默认 false）")
                intParam("daily_hour", "create 可选：每日执行小时 (0-23)，默认 8")
                intParam("daily_minute", "create 可选：每日执行分钟 (0-59)，默认 30")
                intParam("interval_minutes", "create 可选：循环间隔分钟数（>=15），默认 360（每 6 小时）")
                booleanParam("enabled", "toggle 必填 / create 可选：是否启用，默认 true")
            }

            override suspend fun execute(
                args: kotlinx.serialization.json.JsonObject,
                context: com.pocketforge.core.runtime.ToolExecutionContext
            ): com.pocketforge.core.runtime.ToolOutput {
                val action = args.reqString("action").lowercase()
                return when (action) {
                    "list" -> {
                        val rules = store.rulesFlow.value
                        if (rules.isEmpty()) {
                            com.pocketforge.core.runtime.ToolOutput(true, "当前尚未配置任何定时自动化任务。")
                        } else {
                            val text = buildString {
                                appendLine("共 ${rules.size} 个定时自动化任务：")
                                rules.forEach { r ->
                                    val sched = if (r.useDailyTime) {
                                        "每日 %02d:%02d".format(r.dailyHour, r.dailyMinute)
                                    } else {
                                        "每 ${r.intervalMinutes} 分钟"
                                    }
                                    val state = if (r.enabled) "启用" else "暂停"
                                    appendLine("- [${r.id}] **${r.name}** ($state · $sched · 已运行 ${r.runCount} 次 · 状态: ${r.lastStatus})")
                                    appendLine("  指令: ${r.prompt.take(120)}")
                                }
                            }
                            com.pocketforge.core.runtime.ToolOutput(true, text)
                        }
                    }

                    "create" -> {
                        val name = args.reqString("name")
                        val prompt = args.reqString("prompt")
                        if (name.isEmpty() || prompt.isEmpty()) {
                            return com.pocketforge.core.runtime.ToolOutput(false, "创建失败：name 与 prompt 均为必填项。")
                        }
                        val useDaily = args.optBoolean("use_daily_time", false)
                        val hour = args.optInt("daily_hour", 8).coerceIn(0, 23)
                        val minute = args.optInt("daily_minute", 30).coerceIn(0, 59)
                        val intervalMin = args.optInt("interval_minutes", 360).toLong().coerceAtLeast(15L)
                        val enabled = args.optBoolean("enabled", true)
                        val created = store.upsertRule(
                            AutomationRule(
                                name = name,
                                prompt = prompt,
                                intervalMinutes = intervalMin,
                                useDailyTime = useDaily,
                                dailyHour = hour,
                                dailyMinute = minute,
                                enabled = enabled
                            )
                        )
                        if (created.enabled) {
                            AutomationSchedulerWorker.scheduleRule(appContext, created)
                        }
                        val sched = if (created.useDailyTime) "每日 %02d:%02d".format(created.dailyHour, created.dailyMinute) else "每 ${created.intervalMinutes} 分钟"
                        com.pocketforge.core.runtime.ToolOutput(true, "已创建并排程定时任务：`${created.name}` (id=`${created.id}`, 周期=$sched)")
                    }

                    "toggle" -> {
                        val ruleId = args.reqString("rule_id")
                        val enabled = args.optBoolean("enabled", true)
                        val updated = store.setRuleEnabled(ruleId, enabled)
                            ?: return com.pocketforge.core.runtime.ToolOutput(false, "未找到定时任务：$ruleId")
                        if (updated.enabled) {
                            AutomationSchedulerWorker.scheduleRule(appContext, updated)
                        } else {
                            AutomationSchedulerWorker.cancelRule(appContext, updated.id)
                        }
                        com.pocketforge.core.runtime.ToolOutput(true, "已${if (enabled) "启用" else "暂停"}定时任务：`${updated.name}` (`${updated.id}`)")
                    }

                    "delete" -> {
                        val ruleId = args.reqString("rule_id")
                        val existing = store.getRule(ruleId)
                            ?: return com.pocketforge.core.runtime.ToolOutput(false, "未找到定时任务：$ruleId")
                        AutomationSchedulerWorker.cancelRule(appContext, ruleId)
                        store.deleteRule(ruleId)
                        com.pocketforge.core.runtime.ToolOutput(true, "已取消排程并删除定时任务：`${existing.name}` (`$ruleId`)")
                    }

                    "run_now" -> {
                        val ruleId = args.reqString("rule_id")
                        val existing = store.getRule(ruleId)
                            ?: return com.pocketforge.core.runtime.ToolOutput(false, "未找到定时任务：$ruleId")
                        AutomationSchedulerWorker.runRuleNow(appContext, ruleId)
                        com.pocketforge.core.runtime.ToolOutput(true, "已立即触发后台执行定时任务：`${existing.name}` (`$ruleId`)，完成后将在定时任务页与通知栏推送结果。")
                    }

                    else -> com.pocketforge.core.runtime.ToolOutput(false, "不支持的 action：$action")
                }
            }
        }
    )
}
