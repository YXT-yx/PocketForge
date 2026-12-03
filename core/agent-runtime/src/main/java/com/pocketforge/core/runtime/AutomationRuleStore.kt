package com.pocketforge.core.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

@Serializable
data class AutomationRule(
    val id: String = "auto_${UUID.randomUUID().toString().take(8)}",
    val name: String,
    val prompt: String,
    val intervalMinutes: Long = 360L,
    val useDailyTime: Boolean = false,
    val dailyHour: Int = 8,
    val dailyMinute: Int = 30,
    val enabled: Boolean = true,
    val notifyOnComplete: Boolean = true,
    val lastRunAtMs: Long = 0L,
    val lastStatus: String = "待执行",
    val lastResultPreview: String = "",
    val runCount: Int = 0
)

data class AutomationTemplate(
    val id: String,
    val name: String,
    val summary: String,
    val prompt: String,
    val intervalMinutes: Long,
    val useDailyTime: Boolean = false,
    val dailyHour: Int = 8,
    val dailyMinute: Int = 30
)

object AutomationTemplates {
    val presets: List<AutomationTemplate> = listOf(
        AutomationTemplate(
            id = "tpl_daily_brief",
            name = "每日 AI 与开源早报",
            summary = "每天 08:30 自动梳理 AI/Android 热点并推送中文简报",
            prompt = "请整理今日最值得关注的 5 条 AI、大模型与 Android 开源生态动态，每条给出：标题、一句话核心结论与对开发者的实际影响。",
            intervalMinutes = 1440L,
            useDailyTime = true,
            dailyHour = 8,
            dailyMinute = 30
        ),
        AutomationTemplate(
            id = "tpl_github_watch",
            name = "GitHub 研发进度巡检",
            summary = "每 6 小时检查活跃项目目标与待办风险并给出推进建议",
            prompt = "请结合当前记忆库中的活跃项目上下文，梳理当前最高优先级的 3 项研发待办、潜在风险点以及下一步最小可交付动作。",
            intervalMinutes = 360L,
            useDailyTime = false
        ),
        AutomationTemplate(
            id = "tpl_evening_review",
            name = "每日晚间复盘总结",
            summary = "每天 21:30 总结当日进展并生成明日行动清单",
            prompt = "请帮我做一次简明的今日工作复盘：提炼关键成果、未闭环事项以及明天早上最优先开始的 3 件事。",
            intervalMinutes = 1440L,
            useDailyTime = true,
            dailyHour = 21,
            dailyMinute = 30
        ),
        AutomationTemplate(
            id = "tpl_hourly_pulse",
            name = "定时灵感与架构备忘",
            summary = "每 12 小时推送一条端侧 AI Agent 优化建议",
            prompt = "请针对纯端侧 Android AI Agent 的稳定性、响应速度与交互体验，给出 1 条具体可落地的工程优化建议。",
            intervalMinutes = 720L,
            useDailyTime = false
        )
    )
}

/**
 * Pure-Kotlin persistent store & schedule calculator for background Scheduled Automations.
 */
class AutomationRuleStore(private val storageFile: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val _rulesFlow = MutableStateFlow<List<AutomationRule>>(loadFromDisk())
    val rulesFlow: StateFlow<List<AutomationRule>> = _rulesFlow.asStateFlow()

    private fun loadFromDisk(): List<AutomationRule> {
        if (!storageFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<AutomationRule>>(storageFile.readText(Charsets.UTF_8))
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<AutomationRule>) {
        _rulesFlow.value = list
        runCatching {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(list), Charsets.UTF_8)
        }
    }

    fun getRule(ruleId: String): AutomationRule? = _rulesFlow.value.firstOrNull { it.id == ruleId }

    fun upsertRule(rule: AutomationRule): AutomationRule {
        val safeRule = rule.copy(
            name = rule.name.trim().ifEmpty { "定时自动化任务" },
            prompt = rule.prompt.trim(),
            intervalMinutes = rule.intervalMinutes.coerceAtLeast(15L),
            dailyHour = rule.dailyHour.coerceIn(0, 23),
            dailyMinute = rule.dailyMinute.coerceIn(0, 59)
        )
        val list = _rulesFlow.value.toMutableList()
        val idx = list.indexOfFirst { it.id == safeRule.id }
        if (idx >= 0) list[idx] = safeRule else list.add(0, safeRule)
        persist(list)
        return safeRule
    }

    fun setRuleEnabled(ruleId: String, enabled: Boolean): AutomationRule? {
        var updatedRule: AutomationRule? = null
        val list = _rulesFlow.value.map { r ->
            if (r.id == ruleId) {
                r.copy(enabled = enabled, lastStatus = if (enabled) "已排程" else "已暂停").also { updatedRule = it }
            } else r
        }
        persist(list)
        return updatedRule
    }

    fun recordRunResult(
        ruleId: String,
        status: String,
        resultPreview: String,
        ranAtMs: Long = System.currentTimeMillis()
    ) {
        val list = _rulesFlow.value.map { r ->
            if (r.id == ruleId) {
                r.copy(
                    lastRunAtMs = ranAtMs,
                    lastStatus = status,
                    lastResultPreview = resultPreview.take(16000),
                    runCount = r.runCount + 1
                )
            } else r
        }
        persist(list)
    }

    fun deleteRule(ruleId: String) {
        persist(_rulesFlow.value.filterNot { it.id == ruleId })
    }

    companion object {
        /**
         * Computes initial delay in minutes from [nowMillis] until the next occurrence
         * of [dailyHour]:[dailyMinute] in [zoneId]. Always returns >= 1 minute.
         */
        fun computeInitialDelayMinutes(
            nowMillis: Long,
            dailyHour: Int,
            dailyMinute: Int,
            zoneId: ZoneId = ZoneId.systemDefault()
        ): Long {
            val nowZdt = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
            var nextZdt = nowZdt
                .withHour(dailyHour.coerceIn(0, 23))
                .withMinute(dailyMinute.coerceIn(0, 59))
                .withSecond(0)
                .withNano(0)
            if (!nextZdt.isAfter(nowZdt)) {
                nextZdt = nextZdt.plusDays(1)
            }
            return Duration.between(nowZdt, nextZdt).toMinutes().coerceAtLeast(1L)
        }

        fun formatScheduleLabel(rule: AutomationRule): String {
            return if (rule.useDailyTime) {
                "每天 %02d:%02d".format(rule.dailyHour, rule.dailyMinute)
            } else {
                when {
                    rule.intervalMinutes >= 1440L -> "每 ${rule.intervalMinutes / 1440L} 天"
                    rule.intervalMinutes >= 60L -> "每 ${rule.intervalMinutes / 60L} 小时"
                    else -> "每 ${rule.intervalMinutes} 分钟"
                }
            }
        }
    }
}
