package com.pocketforge.capabilities.guiautomator

import java.io.File
import java.time.Instant

enum class ShellCommandRisk {
    READ_ONLY,
    MODERATE,
    BLOCKED
}

data class ShellGuardVerdict(
    val risk: ShellCommandRisk,
    val allowed: Boolean,
    val reason: String
)

/**
 * Deterministic safety guardrail and JSONL audit logger for UID 2000 privileged shell commands.
 * Pure Kotlin (no Android framework dependency) so every rule is covered by JVM unit tests.
 */
object PrivilegedShellGuard {

    private const val MAX_AUDIT_FILE_BYTES = 512L * 1024L

    private val blockedRegexes: List<Pair<Regex, String>> = listOf(
        Regex("""\brm\s+-[a-z]*r[a-z]*f[a-z]*\s+(/($|\s)|/system\b|/data\b|/sdcard\b|/storage\b)""") to "禁止递归删除系统或用户存储根目录",
        Regex("""\brm\s+-[a-z]*f[a-z]*r[a-z]*\s+(/($|\s)|/system\b|/data\b|/sdcard\b|/storage\b)""") to "禁止递归删除系统或用户存储根目录",
        Regex("""\b(reboot|shutdown|fastboot|bootloader)\b""") to "禁止执行重启或关机指令",
        Regex("""\bsvc\s+power\s+shutdown\b""") to "禁止执行电源关闭指令",
        Regex("""\b(mkfs(\.[a-z0-9]+)?|mke2fs|newfs)\b|\bdd\s+if=""") to "禁止执行底层块设备写入/格式化指令",
        Regex("""\b(recovery|master_clear|wipe_data)\b""") to "禁止触发恢复模式或擦除设备数据",
        Regex("""\bsettings\s+delete\b""") to "禁止删除系统 Settings 配置项",
        Regex("""\bcmd\s+lock_settings\s+clear\b""") to "禁止清除设备锁屏安全凭证"
    )

    private val readOnlyPrefixes = listOf(
        "id",
        "whoami",
        "uname",
        "pwd",
        "getprop",
        "dumpsys",
        "pm list",
        "pm path",
        "pm dump",
        "logcat -d",
        "wm size",
        "wm density",
        "settings get",
        "settings list",
        "ps",
        "ls",
        "cat ",
        "stat ",
        "df",
        "ip addr",
        "ip route"
    )

    fun evaluate(
        command: String,
        selfPackageName: String = "com.pocketforge.agent"
    ): ShellGuardVerdict {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) {
            return ShellGuardVerdict(
                risk = ShellCommandRisk.BLOCKED,
                allowed = false,
                reason = "空命令无法执行"
            )
        }

        val normalized = trimmed.lowercase().replace(Regex("""\s+"""), " ")

        for ((regex, reason) in blockedRegexes) {
            if (regex.containsMatchIn(normalized)) {
                return ShellGuardVerdict(
                    risk = ShellCommandRisk.BLOCKED,
                    allowed = false,
                    reason = reason
                )
            }
        }

        val selfPkgEscaped = Regex.escape(selfPackageName.lowercase())
        val selfSabotageRegex = Regex(
            """\bpm\s+(uninstall|clear|disable|disable-user|suspend)\b.*$selfPkgEscaped\b"""
        )
        if (selfSabotageRegex.containsMatchIn(normalized)) {
            return ShellGuardVerdict(
                risk = ShellCommandRisk.BLOCKED,
                allowed = false,
                reason = "禁止卸载、清空或禁用 PocketForge 宿主自身"
            )
        }

        // Split chained commands to check if every segment is read-only
        val segments = normalized
            .split(Regex("""\s*(?:&&|\|\||;|\|)\s*"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val hasOutputRedirection = normalized.contains(">")
        val allReadOnly = !hasOutputRedirection && segments.isNotEmpty() && segments.all { seg ->
            readOnlyPrefixes.any { prefix ->
                seg == prefix || seg.startsWith("$prefix ") || (prefix.endsWith(" ") && seg.startsWith(prefix))
            }
        }

        return if (allReadOnly) {
            ShellGuardVerdict(
                risk = ShellCommandRisk.READ_ONLY,
                allowed = true,
                reason = "只读系统诊断指令"
            )
        } else {
            ShellGuardVerdict(
                risk = ShellCommandRisk.MODERATE,
                allowed = true,
                reason = "受控特权操作指令（已记录审计日志）"
            )
        }
    }

    fun recordAudit(
        auditFile: File,
        sessionId: String,
        command: String,
        verdict: ShellGuardVerdict,
        exitCode: Int,
        durationMs: Long
    ) {
        runCatching {
            auditFile.parentFile?.mkdirs()
            if (auditFile.exists() && auditFile.length() > MAX_AUDIT_FILE_BYTES) {
                val backup = File(auditFile.parentFile, "${auditFile.name}.prev")
                if (backup.exists()) backup.delete()
                auditFile.renameTo(backup)
            }
            val line = buildString {
                append('{')
                append("\"ts\":\"").append(Instant.now().toString()).append("\",")
                append("\"sessionId\":\"").append(escapeJson(sessionId)).append("\",")
                append("\"risk\":\"").append(verdict.risk.name).append("\",")
                append("\"allowed\":").append(verdict.allowed).append(',')
                append("\"exitCode\":").append(exitCode).append(',')
                append("\"durationMs\":").append(durationMs).append(',')
                append("\"reason\":\"").append(escapeJson(verdict.reason)).append("\",")
                append("\"command\":\"").append(escapeJson(command.take(500))).append("\"")
                append("}\n")
            }
            auditFile.appendText(line)
        }
    }

    private fun escapeJson(raw: String): String = buildString(raw.length + 8) {
        for (ch in raw) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }
}
