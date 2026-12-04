package com.pocketforge.core.runtime

import com.pocketforge.core.common.ApprovalRequest
import com.pocketforge.core.common.AttachmentItem
import com.pocketforge.core.common.ModelProfile
import com.pocketforge.core.common.SubAgentRole
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class LoopPhase(val label: String) {
    IDLE("空闲待命"),
    MEMORY_RECALL("记忆唤醒"),
    PLANNING("规划与推理"),
    ACTING("并行执行工具"),
    AWAITING_APPROVAL("等待高危授权"),
    AWAITING_USER_INPUT("等待用户决策"),
    VERIFYING("结果自检闭环"),
    REFLECTING("反思与策略转向"),
    COMPACTING("长程上下文自动压缩"),
    COMPLETED("任务已完成"),
    FAILED("执行中断"),
    PAUSED("已人工暂停")
}

@Serializable
enum class PlanStepStatus {
    PENDING,
    IN_PROGRESS,
    BLOCKED,
    DONE,
    FAILED
}

@Serializable
enum class CompactionStrategy(val title: String, val subtitle: String) {
    MILESTONE_L2_ARCHIVE("里程碑无损摘要 + L2归档", "提炼核心架构与进度摘要，原始细节自动写入 L2 混合记忆库"),
    PRUNE_TOOL_OUTPUTS("仅裁剪历史工具原始返回", "保留全部用户对话原话，仅折叠早期已消费的工具大段日志"),
    SLIDING_WINDOW("成对滑动窗口极速截断", "按成对工具调用边界保留最近活跃轮次")
}

@Serializable
data class ContextCompactionConfig(
    val maxWindowTokens: Int = 128_000,
    val autoCompactThresholdPct: Int = 75, // 0 = Manual only
    val strategy: CompactionStrategy = CompactionStrategy.MILESTONE_L2_ARCHIVE,
    val keepRecentTurns: Int = 6,
    val offloadLargeToolBytes: Int = 8_192
)

@Serializable
data class ContextBreakdownSnapshot(
    val systemTokens: Int = 2_400,
    val memoryTokens: Int = 3_200,
    val toolSchemaTokens: Int = 4_600,
    val conversationTokens: Int = 0,
    val toolRawOutputTokens: Int = 0,
    val maxWindowTokens: Int = 128_000,
    val compactedSummary: String = "",
    val savedTokensK: Double = 0.0
) {
    val totalTokens: Int
        get() = systemTokens + memoryTokens + toolSchemaTokens + conversationTokens + toolRawOutputTokens
    val fillPercent: Int
        get() = ((totalTokens.toDouble() / maxWindowTokens.coerceAtLeast(1)) * 100.0).toInt().coerceIn(0, 100)
    val totalK: Double get() = totalTokens / 1000.0
    val maxK: Int get() = maxWindowTokens / 1000
}

@Serializable
data class LoopGuardrailConfig(
    val maxTaskTokenBudget: Int = 300_000,
    val maxIdenticalErrorStreak: Int = 4,
    val thermalThrottleEnabled: Boolean = true
)

@Serializable
data class TaskPlanStep(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String,
    val assignedRole: SubAgentRole = SubAgentRole.LEAD_ORCHESTRATOR,
    val status: PlanStepStatus = PlanStepStatus.PENDING,
    val verificationCriteria: String = "",
    val outputNote: String = ""
)

@Serializable
data class ToolExecutionTrace(
    val id: String = UUID.randomUUID().toString().take(8),
    val stepIndex: Int,
    val role: SubAgentRole,
    val toolName: String,
    val argsSummary: String,
    val outputPreview: String,
    val success: Boolean,
    val durationMs: Long,
    val wasArtifactFolded: Boolean = false,
    val generatedFilePath: String? = null
)

@Serializable
data class FileEditRecord(
    val snapshotId: String,
    val displayPath: String,
    val deltaSummary: String,
    val rolledBack: Boolean = false
)

@Serializable
data class SubAgentLiveStatus(
    val id: String,
    val roleBadge: String,
    val taskTitle: String,
    val status: String,
    val running: Boolean = true,
    val failed: Boolean = false,
    val modelBadge: String = "",
    val thinkingText: String = "",
    val toolCalls: List<String> = emptyList(),
    val startedAtMs: Long = System.currentTimeMillis(),
    val durationMs: Long = 0L
)

@Serializable
data class AgentUiMessage(
    val id: String = UUID.randomUUID().toString(),
    val isUser: Boolean,
    val roleBadge: SubAgentRole = SubAgentRole.LEAD_ORCHESTRATOR,
    val modelUsedBadge: String = "",
    val content: String,
    val thinking: String = "",
    val attachments: List<AttachmentItem> = emptyList(),
    val toolTraces: List<ToolExecutionTrace> = emptyList(),
    val modifiedFiles: List<FileEditRecord> = emptyList(),
    val subAgentSnapshots: List<SubAgentLiveStatus> = emptyList(),
    val totalStepsExecuted: Int = 0,
    val elapsedMs: Long = 0L,
    val estimatedTokens: Int = ((content.length + thinking.length) / 3).coerceAtLeast(80),
    val toolRawTokens: Int = 0,
    val pinnedInContext: Boolean = false,
    val excludedFromContext: Boolean = false,
    val offloadedLogNote: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
data class PendingPrompt(
    val id: String = UUID.randomUUID().toString(),
    val prompt: String,
    val attachments: List<AttachmentItem> = emptyList(),
    val profile: ModelProfile
)

@Serializable
data class AskUserOption(
    val label: String,
    val description: String = "",
    val recommended: Boolean = false
)

@Serializable
data class AskUserQuestionItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val question: String,
    val options: List<AskUserOption> = emptyList(),
    val multiSelect: Boolean = false,
    val allowCustomInput: Boolean = true
)

@Serializable
data class AskUserRequest(
    val requestId: String = UUID.randomUUID().toString().take(8),
    val title: String = "需要你确认决策",
    val contextNote: String = "",
    val questions: List<AskUserQuestionItem>
)

@Serializable
data class AskUserAnswerItem(
    val questionId: String,
    val question: String,
    val selectedOptions: List<String> = emptyList(),
    val customText: String = ""
)

@Serializable
data class AskUserResponse(
    val requestId: String,
    val cancelled: Boolean = false,
    val usedRecommendedDefaults: Boolean = false,
    val answers: List<AskUserAnswerItem> = emptyList()
)

@Serializable
data class LiveLoopState(
    val sessionId: String = "sess_default",
    val sessionTitle: String = "新对话",
    val personaId: String = "android_arch",
    val phase: LoopPhase = LoopPhase.IDLE,
    val activeRole: SubAgentRole = SubAgentRole.LEAD_ORCHESTRATOR,
    val statusHeadline: String = "无上限自主闭环引擎就绪",
    val currentIteration: Int = 0,
    val unlimitedAutonomousMode: Boolean = true,
    val safetyMaxSteps: Int = 0,
    val activeToolNames: List<String> = emptyList(),
    val startedAtMs: Long = 0L,
    val compactionCount: Int = 0,
    val streamingThinking: String = "",
    val streamingAnswer: String = "",
    val progressLog: List<String> = emptyList(),
    val activeSubAgents: List<SubAgentLiveStatus> = emptyList(),
    val planSteps: List<TaskPlanStep> = emptyList(),
    val planSeededForRun: Boolean = false,
    val recentTraces: List<ToolExecutionTrace> = emptyList(),
    val pendingApproval: ApprovalRequest? = null,
    val pendingAskUser: AskUserRequest? = null,
    val pendingPrompts: List<PendingPrompt> = emptyList(),
    val queuePaused: Boolean = false
)
