package com.pocketforge.core.common

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class ModelProviderType(val displayName: String, val defaultBaseUrl: String) {
    OPENAI_COMPATIBLE("OpenAI / DeepSeek / 兼容接口", "https://api.openai.com/v1"),
    ANTHROPIC_CLAUDE("Anthropic Claude", "https://api.anthropic.com/v1"),
    GOOGLE_GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta")
}

@Serializable
enum class ReasoningEffort(val label: String) {
    LOW("LOW"),
    HIGH("HIGH"),
    MAX("MAX")
}

@Serializable
data class CustomProviderConfig(
    val id: String = "prov_${UUID.randomUUID().toString().take(8)}",
    val name: String,
    val protocol: ModelProviderType = ModelProviderType.OPENAI_COMPATIBLE,
    val baseUrl: String,
    val apiKeyAlias: String,
    val isOpenCodeGo: Boolean = false,
    val lastLatencyMs: Long = -1L,
    val syncedModelCount: Int = 0
)

@Serializable
data class ModelProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val shortBadge: String = name,
    val provider: ModelProviderType,
    val providerDisplayName: String = provider.displayName,
    val baseUrl: String = provider.defaultBaseUrl,
    val modelId: String,
    val apiKeyAlias: String,
    val isOpenCodeGo: Boolean = false,
    val supportsVision: Boolean = true,
    val supportsReasoning: Boolean = true,
    val supportsTools: Boolean = true,
    val maxContextTokens: Int = 128_000,
    val rateLabel: String = "1x",
    val enabled: Boolean = true,
    val starred: Boolean = false,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.HIGH,
    val inputPricePerMillionUsd: Double = 0.0,
    val outputPricePerMillionUsd: Double = 0.0
) {
    companion object {
        const val OPENCODE_GO_OPENAI_BASE = "https://opencode.ai/inference/go/openai/v1"
        const val OPENCODE_GO_ANTHROPIC_BASE = "https://opencode.ai/inference/go/anthropic/v1"

        fun defaultProfiles(): List<ModelProfile> = listOf(
            ModelProfile(
                id = "opencode-deepseek-v4-1-flash",
                name = "DeepSeek V4.1 Flash",
                shortBadge = "Go · DeepSeek V4.1",
                provider = ModelProviderType.OPENAI_COMPATIBLE,
                providerDisplayName = "OpenCode Go",
                baseUrl = OPENCODE_GO_OPENAI_BASE,
                modelId = "deepseek-v4.1-flash",
                apiKeyAlias = SecureVault.KEY_OPENCODE_GO_API,
                isOpenCodeGo = true,
                supportsVision = true,
                supportsReasoning = true,
                supportsTools = true,
                maxContextTokens = 1_000_000,
                rateLabel = "1x",
                enabled = true,
                starred = true
            ),
            ModelProfile(
                id = "opencode-kimi-k3-1-pro",
                name = "Kimi K3.1 Pro",
                shortBadge = "Go · Kimi K3.1 Pro",
                provider = ModelProviderType.OPENAI_COMPATIBLE,
                providerDisplayName = "OpenCode Go",
                baseUrl = OPENCODE_GO_OPENAI_BASE,
                modelId = "kimi-k3.1-pro",
                apiKeyAlias = SecureVault.KEY_OPENCODE_GO_API,
                isOpenCodeGo = true,
                supportsVision = true,
                supportsReasoning = true,
                supportsTools = true,
                maxContextTokens = 256_000,
                rateLabel = "1.5x",
                enabled = true,
                starred = true
            ),
            ModelProfile(
                id = "opencode-glm-5-3",
                name = "GLM-5.3 长程旗舰",
                shortBadge = "Go · GLM-5.3",
                provider = ModelProviderType.OPENAI_COMPATIBLE,
                providerDisplayName = "OpenCode Go",
                baseUrl = OPENCODE_GO_OPENAI_BASE,
                modelId = "glm-5.3",
                apiKeyAlias = SecureVault.KEY_OPENCODE_GO_API,
                isOpenCodeGo = true,
                supportsVision = false,
                supportsReasoning = true,
                supportsTools = true,
                maxContextTokens = 1_000_000,
                rateLabel = "1x",
                enabled = true,
                starred = true,
                reasoningEffort = ReasoningEffort.MAX
            ),
            ModelProfile(
                id = "opencode-glm-5-3-flash",
                name = "GLM-5.3 Flash (极速压缩专员)",
                shortBadge = "Go · GLM-5.3 Flash",
                provider = ModelProviderType.OPENAI_COMPATIBLE,
                providerDisplayName = "OpenCode Go",
                baseUrl = OPENCODE_GO_OPENAI_BASE,
                modelId = "glm-5.3-flash",
                apiKeyAlias = SecureVault.KEY_OPENCODE_GO_API,
                isOpenCodeGo = true,
                supportsVision = false,
                supportsReasoning = false,
                supportsTools = true,
                maxContextTokens = 256_000,
                rateLabel = "0.2x",
                enabled = true,
                starred = false,
                reasoningEffort = ReasoningEffort.LOW
            ),
            ModelProfile(
                id = "opencode-deepseek-v4-pro",
                name = "DeepSeek V4 Pro",
                shortBadge = "Go · DeepSeek V4 Pro",
                provider = ModelProviderType.OPENAI_COMPATIBLE,
                providerDisplayName = "OpenCode Go",
                baseUrl = OPENCODE_GO_OPENAI_BASE,
                modelId = "deepseek-v4-pro",
                apiKeyAlias = SecureVault.KEY_OPENCODE_GO_API,
                isOpenCodeGo = true,
                supportsVision = false,
                supportsReasoning = true,
                supportsTools = true,
                maxContextTokens = 1_000_000,
                rateLabel = "2x",
                enabled = true,
                starred = false,
                reasoningEffort = ReasoningEffort.MAX
            ),
            ModelProfile(
                id = "opencode-qwen4-max",
                name = "Qwen4 Max 千问多模态",
                shortBadge = "Go · Qwen4 Max",
                provider = ModelProviderType.ANTHROPIC_CLAUDE,
                providerDisplayName = "OpenCode Go",
                baseUrl = OPENCODE_GO_ANTHROPIC_BASE,
                modelId = "qwen4-max",
                apiKeyAlias = SecureVault.KEY_OPENCODE_GO_API,
                isOpenCodeGo = true,
                supportsVision = true,
                supportsReasoning = true,
                supportsTools = true,
                maxContextTokens = 256_000,
                rateLabel = "1.2x",
                enabled = true,
                starred = false
            ),
            ModelProfile(
                id = "opencode-claude-haiku-5-5",
                name = "Claude Haiku 5.5 (极速视觉操控)",
                shortBadge = "Go · Haiku 5.5",
                provider = ModelProviderType.ANTHROPIC_CLAUDE,
                providerDisplayName = "OpenCode Go",
                baseUrl = OPENCODE_GO_ANTHROPIC_BASE,
                modelId = "claude-haiku-5-5",
                apiKeyAlias = SecureVault.KEY_OPENCODE_GO_API,
                isOpenCodeGo = true,
                supportsVision = true,
                supportsReasoning = false,
                supportsTools = true,
                maxContextTokens = 200_000,
                rateLabel = "0.5x",
                enabled = true,
                starred = true,
                reasoningEffort = ReasoningEffort.LOW
            ),
            ModelProfile(
                id = "gemini-pro-default",
                name = "Google Gemini 2.5 Pro",
                shortBadge = "Gemini 2.5 Pro",
                provider = ModelProviderType.GOOGLE_GEMINI,
                providerDisplayName = "Google Gemini",
                modelId = "gemini-2.5-pro",
                apiKeyAlias = SecureVault.KEY_GEMINI_API,
                maxContextTokens = 1_000_000,
                rateLabel = "$1.25/M",
                enabled = false,
                inputPricePerMillionUsd = 1.25,
                outputPricePerMillionUsd = 10.0
            ),
            ModelProfile(
                id = "claude-sonnet-default",
                name = "Anthropic Claude Sonnet 4",
                shortBadge = "Claude Sonnet 4",
                provider = ModelProviderType.ANTHROPIC_CLAUDE,
                providerDisplayName = "Anthropic",
                modelId = "claude-sonnet-4-20250514",
                apiKeyAlias = SecureVault.KEY_ANTHROPIC_API,
                maxContextTokens = 200_000,
                rateLabel = "$3.0/M",
                enabled = false,
                inputPricePerMillionUsd = 3.0,
                outputPricePerMillionUsd = 15.0
            ),
            ModelProfile(
                id = "openai-gpt-default",
                name = "自定义 OpenAI 兼容模型",
                shortBadge = "Custom OpenAI",
                provider = ModelProviderType.OPENAI_COMPATIBLE,
                providerDisplayName = "Custom OpenAI",
                baseUrl = "https://api.openai.com/v1",
                modelId = "gpt-4.1",
                apiKeyAlias = SecureVault.KEY_OPENAI_API,
                maxContextTokens = 128_000,
                rateLabel = "Custom",
                enabled = false,
                inputPricePerMillionUsd = 2.0,
                outputPricePerMillionUsd = 8.0
            )
        )
    }
}

@Serializable
enum class RiskLevel {
    SAFE,
    MODERATE,
    HIGH_RISK,
    CRITICAL
}

@Serializable
enum class SubAgentRole(val title: String, val badge: String) {
    LEAD_ORCHESTRATOR("主控编排大脑", "ORCHESTRATOR"),
    APK_BUILDER("端侧 APK 编译闭环专家", "APK-BUILDER"),
    GUI_NAVIGATOR("虚拟副屏视觉领航员", "VIRTUAL-GUI"),
    DEEP_RESEARCHER("多标签浏览器深研官", "RESEARCHER"),
    CONTEXT_COMPACTOR("上下文无损压缩专员", "COMPACTOR"),
    MEDIA_PRODUCER("硬件加速音视频工作站", "MEDIA-STUDIO"),
    GITHUB_ENGINEER("GitHub 研发协同专家", "GITHUB-VCS")
}

@Serializable
enum class SessionDeleteMode {
    SMART_CLEAN,     // Delete chat + purge residuals, preserve signed deliverables
    SHRED_ALL,       // Irreversibly wipe chat + entire session sandbox directory
    KEEP_ALL_FILES   // Delete chat record only, leave files untouched on disk
}

@Serializable
enum class SandboxFileKind {
    DELIVERABLE,
    RESIDUAL,
    ORPHAN
}

@Serializable
data class SandboxFileEntry(
    val id: String,
    val sessionId: String,
    val name: String,
    val absolutePath: String,
    val relativePath: String,
    val kind: SandboxFileKind,
    val description: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
) {
    val sizeMb: Double get() = (sizeBytes.toDouble() / (1024.0 * 1024.0))
}

@Serializable
data class SessionStorageSummary(
    val sessionId: String,
    val deliverableCount: Int = 0,
    val residualCount: Int = 0,
    val deliverableBytes: Long = 0L,
    val residualBytes: Long = 0L
) {
    val deliverableMb: Double get() = deliverableBytes / (1024.0 * 1024.0)
    val residualMb: Double get() = residualBytes / (1024.0 * 1024.0)
    val totalMb: Double get() = (deliverableBytes + residualBytes) / (1024.0 * 1024.0)
}

@Serializable
data class GlobalStorageSummary(
    val deliverableBytes: Long = 0L,
    val sessionResidualBytes: Long = 0L,
    val orphanBytes: Long = 0L,
    val databaseBytes: Long = 0L,
    val files: List<SandboxFileEntry> = emptyList()
) {
    val deliverableMb: Double get() = deliverableBytes / (1024.0 * 1024.0)
    val sessionResidualMb: Double get() = sessionResidualBytes / (1024.0 * 1024.0)
    val orphanMb: Double get() = orphanBytes / (1024.0 * 1024.0)
    val databaseMb: Double get() = databaseBytes / (1024.0 * 1024.0)
    val reclaimableMb: Double get() = (sessionResidualBytes + orphanBytes) / (1024.0 * 1024.0)
    val totalMb: Double get() = (deliverableBytes + sessionResidualBytes + orphanBytes + databaseBytes) / (1024.0 * 1024.0)
}

@Serializable
data class GcLifecycleRules(
    val autoCleanDexAfterSign: Boolean = true,
    val cleanResidualOnSessionDelete: Boolean = true,
    val ringBufferVirtualFrames50M: Boolean = true,
    val archivePurgeAfter7Days: Boolean = true
)

@Serializable
enum class HitlPolicyMode(val label: String) {
    AUTO_ALLOW("静默放行"),
    ASK_EVERY_TIME("弹窗审批"),
    BLOCK_STRICT("严禁调用")
}

@Serializable
data class HitlPolicyRule(
    val id: String,
    val actionTitle: String,
    val mode: HitlPolicyMode = HitlPolicyMode.ASK_EVERY_TIME
)

@Serializable
data class McpServerEndpoint(
    val id: String = "mcp_${UUID.randomUUID().toString().take(6)}",
    val name: String,
    val endpointUrl: String,
    val transport: String = "Streamable HTTP",
    val toolCount: Int = 8,
    val enabled: Boolean = true
)

@Serializable
data class SessionPersonaPreset(
    val id: String,
    val name: String,
    val shortTag: String,
    val systemDirective: String
) {
    companion object {
        fun defaults(): List<SessionPersonaPreset> = listOf(
            SessionPersonaPreset(
                id = "android_arch",
                name = "全栈安卓智造架构师",
                shortTag = "安卓架构师",
                systemDirective = "优先采用零容器纯端侧编译链，强制 16KB 页对齐与 CrashProbe 探针注入，并在后台虚拟副屏完成零崩溃验证。"
            ),
            SessionPersonaPreset(
                id = "deep_analyst",
                name = "多信源溯源深研官",
                shortTag = "深研分析师",
                systemDirective = "并发调度内置多标签浏览器交叉核验权威信源，附带原始 URL 引文并结构化导出 Word/Excel。"
            ),
            SessionPersonaPreset(
                id = "silent_butler",
                name = "零打扰虚拟屏管家",
                shortTag = "虚拟屏管家",
                systemDirective = "所有跨应用操作优先在离屏 VirtualDisplay 执行，绝不抢占物理主屏，遇口令/支付框立即挂起请用户本人接管。"
            )
        )
    }
}

@Serializable
data class AttachmentItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val mimeType: String,
    val localPath: String,
    val sizeBytes: Long = 0L,
    val base64Data: String? = null
)

@Serializable
data class ApprovalRequest(
    val id: String = UUID.randomUUID().toString(),
    val toolName: String,
    val summary: String,
    val argumentsPreview: String,
    val riskLevel: RiskLevel,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Serializable
enum class ApprovalDecision {
    APPROVE_ONCE,
    APPROVE_SESSION,
    DENY
}

@Serializable
enum class MuseSpaceCategory {
    APK_FORGE,
    ARTIFACT_GALLERY,
    MEMORY_GARDEN,
    GIT_HUB,
    MEDIA_DESK,
    CUSTOM_MINI_APP
}

@Serializable
data class SpaceCheckItem(
    val id: String = "chk_${UUID.randomUUID().toString().take(6)}",
    val text: String,
    val done: Boolean = false
)

@Serializable
data class SpaceQuickAction(
    val id: String = "act_${UUID.randomUUID().toString().take(6)}",
    val label: String,
    val prompt: String
)

@Serializable
data class MuseSpaceRecord(
    val id: String,
    val title: String,
    val subtitle: String,
    val category: MuseSpaceCategory,
    val pinned: Boolean = true,
    val isCustom: Boolean = false,
    val boundSessionId: String = "",
    val systemGoal: String = "",
    val checklist: List<SpaceCheckItem> = emptyList(),
    val quickActions: List<SpaceQuickAction> = emptyList(),
    val notes: String = ""
) {
    companion object {
        /**
         * Authentic Muse Spaces: starts completely empty — 100% reserved for user-created Spaces!
         */
        fun builtInDefaults(): List<MuseSpaceRecord> = emptyList()
    }
}

sealed class AppResult<out T> {
    data class Success<T>(val data: T) : AppResult<T>()
    data class Error(val message: String, val cause: Throwable? = null) : AppResult<Nothing>()

    inline fun <R> map(transform: (T) -> R): AppResult<R> = when (this) {
        is Success -> Success(transform(data))
        is Error -> this
    }

    fun getOrNull(): T? = (this as? Success)?.data
}
