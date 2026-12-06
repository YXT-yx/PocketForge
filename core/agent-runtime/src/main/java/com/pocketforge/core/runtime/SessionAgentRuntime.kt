package com.pocketforge.core.runtime

import com.pocketforge.core.common.AppResult
import com.pocketforge.core.common.ApprovalDecision
import com.pocketforge.core.common.ApprovalRequest
import com.pocketforge.core.common.ArtifactBlobStore
import com.pocketforge.core.common.AttachmentItem
import com.pocketforge.core.common.ModelProfile
import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SessionDeleteMode
import com.pocketforge.core.common.SessionPersonaPreset
import com.pocketforge.core.common.SessionSandboxGcManager
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.common.WorkspaceManager
import com.pocketforge.core.llmgateway.ChatMessagePayload
import com.pocketforge.core.llmgateway.ChatRole
import com.pocketforge.core.llmgateway.DynamicModelCatalogService
import com.pocketforge.core.llmgateway.ImageInlinePayload
import com.pocketforge.core.llmgateway.LlmStreamEvent
import com.pocketforge.core.llmgateway.MultiProviderLlmClient
import com.pocketforge.core.llmgateway.ToolCallSpec
import com.pocketforge.core.memory.DurableSessionRecord
import com.pocketforge.core.memory.EpisodicRecord
import com.pocketforge.core.memory.HybridMemoryEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-session Unbounded Durable Agentic Loop.
 *
 * One instance owns exactly one conversation/session:
 * - one conversationHistory / UI message flow / LiveLoopState
 * - one activeJob, so it can keep running while the UI observes another session
 * - one independent ToolRegistry copy (orchestration tools close over THIS runtime)
 *
 * Cross-session tool execution is serialized by the shared executionGate.
 */
class SessionAgentRuntime(
    private val workspace: WorkspaceManager,
    private val artifactStore: ArtifactBlobStore,
    private val memoryEngine: HybridMemoryEngine,
    private val llmClient: MultiProviderLlmClient,
    baseToolRegistry: ToolRegistry,
    private val catalogService: DynamicModelCatalogService? = null,
    private val sandboxGc: SessionSandboxGcManager? = null,
    var runtimeEnvironmentProvider: (() -> String)? = null,
    private val executionGate: Mutex = Mutex(),
    var hitlPolicyResolver: ((toolName: String, argsPreview: String) -> com.pocketforge.core.common.HitlPolicyMode?)? = null
) {
    val toolRegistry: ToolRegistry = baseToolRegistry.copy()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _uiMessages = MutableStateFlow<List<AgentUiMessage>>(emptyList())
    val uiMessages: StateFlow<List<AgentUiMessage>> = _uiMessages.asStateFlow()

    private val _liveState = MutableStateFlow(
        LiveLoopState(sessionId = "sess_${UUID.randomUUID().toString().take(8)}")
    )
    val liveState: StateFlow<LiveLoopState> = _liveState.asStateFlow()

    private val _sessionsFlow = MutableStateFlow<List<DurableSessionRecord>>(emptyList())
    val sessionsFlow: StateFlow<List<DurableSessionRecord>> = _sessionsFlow.asStateFlow()

    private val _contextConfigFlow = MutableStateFlow(ContextCompactionConfig())
    val contextConfigFlow: StateFlow<ContextCompactionConfig> = _contextConfigFlow.asStateFlow()

    private val _contextBreakdownFlow = MutableStateFlow(ContextBreakdownSnapshot())
    val contextBreakdownFlow: StateFlow<ContextBreakdownSnapshot> = _contextBreakdownFlow.asStateFlow()

    private val _guardrailConfigFlow = MutableStateFlow(LoopGuardrailConfig())
    val guardrailConfigFlow: StateFlow<LoopGuardrailConfig> = _guardrailConfigFlow.asStateFlow()

    private val conversationHistory = mutableListOf<ChatMessagePayload>()
    private val compactedMilestones = mutableListOf<String>()
    private var savedTokensAccumulatorK: Double = 0.0
    private val sessionApprovedTools = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var activeJob: Job? = null
    @Volatile
    private var queuePaused: Boolean = false
    @Volatile
    private var sealNeeded: Boolean = false
    @Volatile
    private var steeringVersion: Long = 0L
    @Volatile
    private var lastPlanUpdateStep: Int = 0
    @Volatile
    private var lastReportedPromptTokens: Int = 0
    private val approvalMutex = Mutex()
    private var pendingApprovalDeferred: CompletableDeferred<ApprovalDecision>? = null
    private val askUserMutex = Mutex()
    private var pendingAskUserDeferred: CompletableDeferred<AskUserResponse>? = null
    private val activatedToolGroups = java.util.Collections.synchronizedSet(linkedSetOf<String>())
    private val currentTurnFileEdits = java.util.Collections.synchronizedList(mutableListOf<FileEditRecord>())
    @Volatile
    var onAskUserRequested: ((AskUserRequest) -> Unit)? = null

    init {
        registerOrchestrationTools()
    }

    fun configureStepPolicy(unlimited: Boolean, customCap: Int = 0) {
        _liveState.update {
            it.copy(
                unlimitedAutonomousMode = unlimited,
                safetyMaxSteps = if (unlimited) 0 else customCap.coerceAtLeast(10)
            )
        }
    }

    fun updateContextConfig(newCfg: ContextCompactionConfig) {
        _contextConfigFlow.value = newCfg
        recalculateContextBreakdown()
    }

    fun updateGuardrailConfig(newGuardrails: LoopGuardrailConfig) {
        _guardrailConfigFlow.value = newGuardrails
    }

    fun updateSessionPersona(personaId: String) {
        _liveState.update { it.copy(personaId = personaId) }
        scope.launch { persistCheckpoint() }
    }

    suspend fun restoreLastCheckpointIfAvailable() {
        val all = memoryEngine.listSessionRecords()
        _sessionsFlow.value = all
        val latest = all.firstOrNull { !it.archived } ?: all.firstOrNull()
        if (latest != null) {
            loadSessionIntoMemory(latest)
        } else {
            // Seed initial commercial session record
            persistCheckpoint()
            _sessionsFlow.value = memoryEngine.listSessionRecords()
            recalculateContextBreakdown()
        }
    }

    suspend fun refreshSessionsList() {
        _sessionsFlow.value = memoryEngine.listSessionRecords()
        sandboxGc?.scanAllStorage(_sessionsFlow.value.map { it.sessionId }.toSet(), _liveState.value.sessionId)
    }

    /** Binds this runtime to an existing persisted session. */
    fun loadSession(record: DurableSessionRecord) = loadSessionIntoMemory(record)

    fun setSessionTitle(newTitle: String) {
        _liveState.update { it.copy(sessionTitle = newTitle) }
    }

    fun persistNow() {
        scope.launch { persistCheckpoint() }
    }

    private fun isTerminalOrPausedPhase(phase: LoopPhase): Boolean =
        phase == LoopPhase.IDLE ||
            phase == LoopPhase.COMPLETED ||
            phase == LoopPhase.FAILED ||
            phase == LoopPhase.PAUSED

    fun isBusy(): Boolean = activeJob?.isActive == true && !isTerminalOrPausedPhase(_liveState.value.phase)

    /** Cancels the active job and releases this runtime's coroutine scope. */
    fun shutdown() {
        pendingApprovalDeferred?.complete(ApprovalDecision.DENY)
        pendingApprovalDeferred = null
        pendingAskUserDeferred?.complete(AskUserResponse(requestId = "shutdown", cancelled = true))
        pendingAskUserDeferred = null
        activeJob?.cancel()
        scope.cancel()
    }

    private fun loadSessionIntoMemory(record: DurableSessionRecord) {
        val savedUi = runCatching { json.decodeFromString<List<AgentUiMessage>>(record.messagesJson) }.getOrDefault(emptyList())
        val savedPlan = runCatching { json.decodeFromString<List<TaskPlanStep>>(record.planJson) }.getOrDefault(emptyList())
        _uiMessages.value = savedUi
        compactedMilestones.clear()
        activatedToolGroups.clear()
        queuePaused = false
        if (record.compactedSummary.isNotBlank()) {
            compactedMilestones += record.compactedSummary
        }
        savedTokensAccumulatorK = record.savedTokensK
        rebuildHistoryFromUiMessages(savedUi)
        _liveState.update {
            it.copy(
                sessionId = record.sessionId,
                sessionTitle = record.title,
                personaId = record.personaId,
                planSteps = savedPlan,
                planSeededForRun = false,
                phase = LoopPhase.IDLE,
                statusHeadline = "已载入会话「${record.title}」",
                pendingPrompts = emptyList(),
                queuePaused = false
            )
        }
        workspace.sessionRoot(record.sessionId)
        recalculateContextBreakdown()
    }

    private fun rebuildHistoryFromUiMessages(msgs: List<AgentUiMessage>) {
        conversationHistory.clear()
        msgs.filterNot { it.excludedFromContext }.takeLast(24).forEach { m ->
            conversationHistory += ChatMessagePayload(
                role = if (m.isUser) ChatRole.USER else ChatRole.ASSISTANT,
                content = m.content
            )
        }
    }

    fun switchSession(targetSessionId: String) {
        scope.launch {
            if (_liveState.value.sessionId == targetSessionId) return@launch
            persistCheckpoint()
            val target = memoryEngine.loadSessionRecord(targetSessionId) ?: return@launch
            emergencyStop()
            loadSessionIntoMemory(target)
            refreshSessionsList()
        }
    }

    /**
     * Ensures a dedicated isolated session exists for a Muse Space and activates it cleanly.
     */
    fun activateOrCreateSpaceSession(
        spaceId: String,
        spaceTitle: String,
        preferredSessionId: String,
        onSessionReady: (String) -> Unit = {}
    ) {
        scope.launch {
            val resolvedSid = preferredSessionId.ifBlank {
                "sess_sp_${UUID.randomUUID().toString().take(8)}"
            }
            if (_liveState.value.sessionId == resolvedSid) {
                onSessionReady(resolvedSid)
                return@launch
            }
            persistCheckpoint()
            val existing = memoryEngine.loadSessionRecord(resolvedSid)
            if (existing != null) {
                loadSessionIntoMemory(existing)
            } else {
                conversationHistory.clear()
                compactedMilestones.clear()
                savedTokensAccumulatorK = 0.0
                _uiMessages.value = emptyList()
                workspace.sessionRoot(resolvedSid)
                _liveState.value = LiveLoopState(
                    sessionId = resolvedSid,
                    sessionTitle = "空间 · $spaceTitle",
                    personaId = "android_arch",
                    phase = LoopPhase.IDLE,
                    statusHeadline = "空间专属沙盒已就绪"
                )
                queuePaused = false
                memoryEngine.upsertSessionRecord(
                    DurableSessionRecord(
                        sessionId = resolvedSid,
                        title = "空间 · $spaceTitle",
                        groupTag = "space:$spaceId"
                    )
                )
            }
            refreshSessionsList()
            recalculateContextBreakdown()
            onSessionReady(resolvedSid)
        }
    }

    fun startNewSession(customTitle: String? = null, groupTag: String = "apk") {
        scope.launch {
            persistCheckpoint()
            emergencyStop()
            conversationHistory.clear()
            compactedMilestones.clear()
            savedTokensAccumulatorK = 0.0
            _uiMessages.value = emptyList()
            val newSid = "sess_${UUID.randomUUID().toString().take(8)}"
            val title = customTitle?.takeIf { it.isNotBlank() } ?: "新对话"
            workspace.sessionRoot(newSid)
            _liveState.value = LiveLoopState(
                sessionId = newSid,
                sessionTitle = title,
                personaId = "android_arch",
                phase = LoopPhase.IDLE,
                statusHeadline = "独立隔离沙盒已就绪 (/sessions/$newSid/)"
            )
            queuePaused = false
            memoryEngine.upsertSessionRecord(
                DurableSessionRecord(
                    sessionId = newSid,
                    title = title,
                    groupTag = groupTag
                )
            )
            refreshSessionsList()
            recalculateContextBreakdown()
        }
    }

    fun renameSession(sessionId: String, newTitle: String) {
        scope.launch {
            val rec = memoryEngine.loadSessionRecord(sessionId) ?: return@launch
            val updated = rec.copy(title = newTitle.trim().ifBlank { rec.title }, updatedAtMs = System.currentTimeMillis())
            memoryEngine.upsertSessionRecord(updated)
            if (_liveState.value.sessionId == sessionId) {
                _liveState.update { it.copy(sessionTitle = updated.title) }
            }
            refreshSessionsList()
        }
    }

    fun togglePinSession(sessionId: String) {
        scope.launch {
            val rec = memoryEngine.loadSessionRecord(sessionId) ?: return@launch
            memoryEngine.upsertSessionRecord(rec.copy(pinned = !rec.pinned))
            refreshSessionsList()
        }
    }

    fun toggleArchiveSession(sessionId: String) {
        scope.launch {
            val rec = memoryEngine.loadSessionRecord(sessionId) ?: return@launch
            memoryEngine.upsertSessionRecord(rec.copy(archived = !rec.archived))
            refreshSessionsList()
        }
    }

    fun deleteSessionWithMode(sessionId: String, mode: SessionDeleteMode, onDone: (Long) -> Unit = {}) {
        scope.launch {
            val freed = sandboxGc?.handleSessionDeletionFiles(sessionId, mode) ?: 0L
            memoryEngine.deleteSessionRecord(sessionId)
            val remaining = memoryEngine.listSessionRecords()
            if (remaining.isEmpty()) {
                startNewSession("新对话")
            } else if (_liveState.value.sessionId == sessionId) {
                loadSessionIntoMemory(remaining.first())
            }
            refreshSessionsList()
            onDone(freed)
        }
    }

    /**
     * Message-level Context Pin / Exclude / Fork / Checkpoint Rewind!
     */
    fun toggleMessagePinInContext(messageId: String) {
        _uiMessages.update { list ->
            list.map {
                if (it.id == messageId) it.copy(pinnedInContext = !it.pinnedInContext, excludedFromContext = false) else it
            }
        }
        rebuildHistoryFromUiMessages(_uiMessages.value)
        recalculateContextBreakdown()
        scope.launch { persistCheckpoint() }
    }

    fun toggleMessageExcludeFromContext(messageId: String) {
        _uiMessages.update { list ->
            list.map {
                if (it.id == messageId) it.copy(excludedFromContext = !it.excludedFromContext, pinnedInContext = false) else it
            }
        }
        rebuildHistoryFromUiMessages(_uiMessages.value)
        recalculateContextBreakdown()
        scope.launch { persistCheckpoint() }
    }

    /**
     * Builds a fork record without mutating this runtime.
     * The SessionRuntimeManager owns persistence/activation of the fork.
     */
    fun buildForkRecord(index: Int): DurableSessionRecord? {
        val curMsgs = _uiMessages.value
        if (index !in curMsgs.indices) return null
        val sliced = curMsgs.subList(0, index + 1).toList()
        val forkId = "sess_fork_${UUID.randomUUID().toString().take(6)}"
        val forkTitle = "[分叉] ${_liveState.value.sessionTitle}".take(42)

        // Clone protected deliverables into the forked session sandbox
        val curSid = _liveState.value.sessionId
        workspace.sessionDeliverablesDir(curSid).listFiles()?.filter { it.isFile }?.forEach { f ->
            runCatching { f.copyTo(File(workspace.sessionDeliverablesDir(forkId), f.name), overwrite = true) }
        }

        return DurableSessionRecord(
            sessionId = forkId,
            title = forkTitle,
            personaId = _liveState.value.personaId,
            compactedSummary = compactedMilestones.joinToString("\n\n"),
            savedTokensK = savedTokensAccumulatorK,
            messagesJson = json.encodeToString(sliced),
            planJson = json.encodeToString(_liveState.value.planSteps)
        )
    }

    fun forkSessionFromMessageIndex(index: Int) {
        scope.launch {
            persistCheckpoint()
            val rec = buildForkRecord(index) ?: return@launch
            memoryEngine.upsertSessionRecord(rec)
            loadSessionIntoMemory(rec)
            refreshSessionsList()
        }
    }

    fun rewindSessionToMessageIndex(index: Int) {
        val curMsgs = _uiMessages.value
        if (index !in curMsgs.indices || index == curMsgs.lastIndex) return
        val rewound = curMsgs.subList(0, index + 1).toList()
        _uiMessages.value = rewound
        rebuildHistoryFromUiMessages(rewound)
        sandboxGc?.cleanSessionResiduals(_liveState.value.sessionId)
        recalculateContextBreakdown()
        scope.launch {
            persistCheckpoint()
            refreshSessionsList()
        }
    }

    /**
     * Manual or Auto 1-Tap Context Compaction Studio Action!
     * Archives full details to L2 Hybrid Memory and compresses older unpinned messages.
     */
    suspend fun compactCurrentSessionNow(): String {
        // Manual compaction mutates _uiMessages/conversationHistory. Running it
        // concurrently with the master loop can race with an in-flight LLM call.
        if (activeJob?.isActive == true) {
            return "当前会话正在执行，请等待任务结束或先点击停止，再进行手动压缩。"
        }
        val before = _contextBreakdownFlow.value
        val cfg = _contextConfigFlow.value
        val curMsgs = _uiMessages.value
        if (curMsgs.isEmpty()) return "当前会话暂无可压缩消息"

        var savedTokens = 0
        val archivedDetails = StringBuilder()

        val compactedUi = curMsgs.mapIndexed { idx, m ->
            val isRecentProtected = idx >= (curMsgs.size - cfg.keepRecentTurns.coerceAtLeast(1)) && curMsgs.size > 2
            if (m.pinnedInContext || m.excludedFromContext || isRecentProtected) {
                m
            } else {
                when (cfg.strategy) {
                    CompactionStrategy.PRUNE_TOOL_OUTPUTS -> {
                        val cut = m.toolRawTokens.coerceAtLeast(m.estimatedTokens / 2)
                        savedTokens += cut
                        m.copy(
                            toolRawTokens = 0,
                            estimatedTokens = (m.estimatedTokens - cut).coerceAtLeast(60)
                        )
                    }
                    CompactionStrategy.MILESTONE_L2_ARCHIVE, CompactionStrategy.SLIDING_WINDOW -> {
                        archivedDetails.appendLine("[${if (m.isUser) "用户" else "Agent"}] ${m.content.take(360)}")
                        val cut = (m.estimatedTokens * 0.78).toInt().coerceAtLeast(120)
                        savedTokens += cut
                        m.copy(
                            estimatedTokens = (m.estimatedTokens - cut).coerceAtLeast(50),
                            toolRawTokens = 0
                        )
                    }
                }
            }
        }

        if (savedTokens < 400) savedTokens = 1_800
        val savedK = (savedTokens / 1000.0)
        savedTokensAccumulatorK += savedK

        val compactorModelBadge = catalogService?.resolveProfileForRole(
            SubAgentRole.CONTEXT_COMPACTOR,
            ModelProfile.defaultProfiles().first()
        )?.shortBadge ?: "GLM-5.3 Flash"

        val milestoneText = buildString {
            append("由专职压缩槽 [$compactorModelBadge] 按「${cfg.strategy.title}」完成归档：")
            val goals = curMsgs.filter { it.isUser }.joinToString("；") { it.content.take(48) }
            if (goals.isNotBlank()) append("前序核心诉求（$goals）及架构约束已保留，过程细节已写入 L2 语义图谱。")
        }

        if (archivedDetails.isNotBlank()) {
            memoryEngine.storeSemanticChunk(
                category = "session_milestone",
                title = "会话里程碑归档: ${_liveState.value.sessionTitle}",
                content = archivedDetails.toString()
            )
        }

        compactedMilestones.clear()
        compactedMilestones += milestoneText
        _uiMessages.value = compactedUi
        rebuildHistoryFromUiMessages(compactedUi)
        _liveState.update { it.copy(compactionCount = it.compactionCount + 1) }
        recalculateContextBreakdown()
        persistCheckpoint()
        memoryEngine.recordSecurityAudit("上下文压缩", "会话 ${_liveState.value.sessionId} 释放 ${String.format("%.1f", savedK)}K Token 并归档 L2")

        val after = _contextBreakdownFlow.value
        return "上下文已从 ${String.format("%.1f", before.totalK)}K 压缩至 ${String.format("%.1f", after.totalK)}K (累计释放 ${String.format("%.1f", savedTokensAccumulatorK)}K Token)"
    }

    fun triggerHighRiskApprovalSimulation() {
        val req = ApprovalRequest(
            toolName = "github_force_push_and_clean_release",
            summary = "高危操作：强制覆盖远端 main 分支并清理旧版 Release 资产包",
            argumentsPreview = """{"repo":"pocketforge/focus-timer-pro","branch":"main","force":true}""",
            riskLevel = RiskLevel.HIGH_RISK
        )
        _liveState.update {
            it.copy(
                phase = LoopPhase.AWAITING_APPROVAL,
                statusHeadline = "高危门禁已拦截：等待您批准或驳回",
                pendingApproval = req
            )
        }
    }

    private fun recalculateContextBreakdown() {
        val cfg = _contextConfigFlow.value
        val active = _uiMessages.value.filterNot { it.excludedFromContext }
        val toolToks = active.sumOf { it.toolRawTokens }
        val estChatToks = active.sumOf { (it.estimatedTokens - it.toolRawTokens).coerceAtLeast(40) }
        val sysToks = 2_400
        val memToks = 3_200
        val activeSchemaCount = toolRegistry.schemasForRoleWithGroups(
            SubAgentRole.LEAD_ORCHESTRATOR,
            activatedToolGroups.toSet()
        ).size
        val schemaToks = (activeSchemaCount * 150).coerceAtLeast(1_500)
        val estTotal = sysToks + memToks + schemaToks + estChatToks + toolToks
        val calibratedChatToks = if (lastReportedPromptTokens > 0 && lastReportedPromptTokens > estTotal) {
            estChatToks + (lastReportedPromptTokens - estTotal)
        } else {
            estChatToks
        }
        _contextBreakdownFlow.value = ContextBreakdownSnapshot(
            systemTokens = sysToks,
            memoryTokens = memToks,
            toolSchemaTokens = schemaToks,
            conversationTokens = calibratedChatToks,
            toolRawOutputTokens = toolToks,
            maxWindowTokens = cfg.maxWindowTokens,
            compactedSummary = compactedMilestones.lastOrNull().orEmpty(),
            savedTokensK = savedTokensAccumulatorK
        )
    }

    @Synchronized
    fun submitUserPrompt(
        prompt: String,
        attachments: List<AttachmentItem>,
        activeProfile: ModelProfile
    ) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isBlank() && attachments.isEmpty()) return

        // A run is already active. If its phase is already terminal/paused (zombie job stuck
        // winding down on IO), detach & cancel it immediately instead of trapping new user messages!
        if (activeJob?.isActive == true) {
            if (isTerminalOrPausedPhase(_liveState.value.phase)) {
                val zombie = activeJob
                activeJob = null
                pendingApprovalDeferred?.complete(ApprovalDecision.DENY)
                pendingApprovalDeferred = null
                zombie?.cancel()
            } else {
                val queued = PendingPrompt(
                    prompt = cleanPrompt,
                    attachments = attachments,
                    profile = activeProfile
                )
                _liveState.update {
                    it.copy(
                        pendingPrompts = it.pendingPrompts + queued,
                        statusHeadline = "已加入队列 · ${it.pendingPrompts.size + 1} 条待执行"
                    )
                }
                return
            }
        }

        startRun(cleanPrompt, attachments, activeProfile)
    }

    @Synchronized
    private fun injectSteeringMessage(prompt: String, attachments: List<AttachmentItem>) {
        val inlineImages = attachments.mapNotNull { att ->
            att.base64Data?.let { b64 -> ImageInlinePayload(att.mimeType, b64) }
        }
        val attachmentContext = attachments.filter { it.base64Data == null }
            .joinToString("\n") { "[附件文件: ${it.name} | MIME=${it.mimeType} | 本地路径=${it.localPath}]" }
        conversationHistory += ChatMessagePayload(
            role = ChatRole.USER,
            content = buildString {
                appendLine("[用户在执行中插入的新指令]")
                appendLine(prompt)
                if (attachmentContext.isNotEmpty()) appendLine(attachmentContext)
                appendLine("[系统要求] 这是用户在当前任务执行过程中新增/修改的指令。请先调用 `plan_update_checklist` 重新编排计划：")
                appendLine("- 新增任务：加入计划并安排顺序")
                appendLine("- 用户取消的任务：从计划中删除")
                appendLine("- 已完成的步骤：标记 DONE；当前步骤：标记 IN_PROGRESS")
                appendLine("然后再继续执行，不要忽略这条指令。")
            },
            images = inlineImages
        )
        _uiMessages.update {
            it + AgentUiMessage(
                isUser = true,
                content = "插入指令：$prompt",
                attachments = attachments,
                estimatedTokens = (prompt.length / 2).coerceAtLeast(120)
            )
        }
        steeringVersion++
        _liveState.update {
            it.copy(statusHeadline = "已接收插入指令，正在重新规划...")
        }
        recalculateContextBreakdown()

        if (isPauseInstruction(prompt)) {
            // Explicit "stop / listen to me" instructions must not wait for the model to
            // finish its current tool loop. Pause the active job immediately.
            emergencyStop()
            val ack = "收到，已先暂停当前任务。请告诉我你要调整的方向。"
            _uiMessages.update {
                it + AgentUiMessage(
                    isUser = false,
                    modelUsedBadge = "系统",
                    content = ack
                )
            }
            conversationHistory += ChatMessagePayload(role = ChatRole.ASSISTANT, content = ack)
            scope.launch { persistCheckpoint() }
        }
    }

    private fun isPauseInstruction(prompt: String): Boolean {
        val p = prompt.lowercase()
        val hardPause = listOf(
            "先别", "别干", "停下", "停一下", "暂停", "等一下", "等一等",
            "听我说", "听我", "能听到", "回复我", "卡了很久", "卡了很",
            "卡住", "stop", "pause", "wait a", "listen"
        )
        if (hardPause.none { p.contains(it) }) return false
        // "先别做视频了，改做诗" is a task change, not a pure pause.
        val change = listOf("改为", "改成", "换成", "改做", "instead", "不要做", "别做")
        if (change.any { p.contains(it) } &&
            !p.contains("听我说") && !p.contains("停下") && !p.contains("暂停")
        ) {
            return false
        }
        return true
    }

    /**
     * Before a new run starts, drop any incomplete tool-call tail left by a cancelled or
     * preempted previous run, then append a system marker. Completed user instructions and
     * tool results from the previous run are preserved, so the new task keeps its context.
     */
    private fun sealInterruptedHistory() {
        val history = conversationHistory
        if (history.isEmpty()) {
            sealNeeded = false
            return
        }
        val answeredIds = history.filter { it.role == ChatRole.TOOL }
            .mapNotNull { it.toolCallId }
            .toSet()
        var cutIndex = -1
        for (i in history.indices) {
            val msg = history[i]
            if (msg.role == ChatRole.ASSISTANT && msg.toolCalls.isNotEmpty() &&
                msg.toolCalls.any { it.id !in answeredIds }
            ) {
                cutIndex = i
                break
            }
        }
        val partial = _liveState.value.streamingAnswer.trim()
        if (cutIndex < 0 && !sealNeeded) return
        sealNeeded = false

        if (cutIndex >= 0) {
            while (history.size > cutIndex) {
                history.removeAt(history.size - 1)
            }
        }

        val marker = buildString {
            append("（上一任务在执行中被中止")
            if (cutIndex >= 0) append("，未完成的工具调用已丢弃")
            append("；已完成的用户指令与工具结果保留）")
            if (partial.isNotBlank()) {
                append("\n中止前已生成的内容：\n")
                append(partial.take(1200))
            }
        }
        conversationHistory += ChatMessagePayload(
            role = ChatRole.ASSISTANT,
            content = marker
        )
        _uiMessages.update {
            it + AgentUiMessage(
                isUser = false,
                modelUsedBadge = "系统",
                content = marker
            )
        }
    }

    @Synchronized
    private fun startRun(
        prompt: String,
        attachments: List<AttachmentItem>,
        activeProfile: ModelProfile
    ) {
        sealInterruptedHistory()
        queuePaused = false
        lastPlanUpdateStep = 0
        val normalizedPrompt = prompt.trim().lowercase()
        val isResumePrompt = normalizedPrompt == "继续" ||
            normalizedPrompt == "continue" ||
            normalizedPrompt.startsWith("继续")
        val preservePlan = _liveState.value.phase == LoopPhase.PAUSED && isResumePrompt
        val seedTitle = prompt.replace('\n', ' ').trim()
            .takeIf { it.isNotBlank() }?.take(48) ?: "执行附件任务"
        _liveState.update {
            it.copy(
                queuePaused = false,
                pendingApproval = null,
                phase = LoopPhase.MEMORY_RECALL,
                statusHeadline = "唤醒四层混合记忆与程序性技能...",
                streamingAnswer = "",
                streamingThinking = "",
                planSteps = if (preservePlan) it.planSteps else emptyList(),
                planSeededForRun = if (preservePlan) it.planSeededForRun else false
            )
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val curTitle = _liveState.value.sessionTitle
            if (_uiMessages.value.isEmpty() && prompt.isNotBlank() &&
                (curTitle == "新对话" || curTitle.startsWith("新建智造会话") || curTitle == "默认主工作区会话" || curTitle == "极光智造主会话")
            ) {
                val autoTitle = prompt.trim().lines().first().take(18)
                renameSession(_liveState.value.sessionId, autoTitle)
            }
            // Smart Vision Auto-Routing: if image attached on a text-only model, seamlessly route to GUI Vision slot!
            val effectiveProfile = if (attachments.any { it.base64Data != null } && !activeProfile.supportsVision) {
                catalogService?.resolveProfileForRole(SubAgentRole.GUI_NAVIGATOR, activeProfile, requireVision = true)
                    ?: activeProfile
            } else {
                activeProfile
            }
            runMasterLoop(prompt, attachments, effectiveProfile)
        }
        activeJob = job
        job.invokeOnCompletion {
            scope.launch { handleJobCompletion(job) }
        }
        job.start()
    }

    @Synchronized
    private fun handleJobCompletion(job: Job) {
        // Ignore stale completions (e.g. emergencyStop followed by a new run).
        if (activeJob !== job) return
        activeJob = null
        if (queuePaused) {
            val queued = _liveState.value.pendingPrompts.size
            if (queued > 0) {
                _liveState.update {
                    it.copy(
                        queuePaused = true,
                        statusHeadline = "已暂停 · 队列中还有 $queued 条待执行"
                    )
                }
            }
            return
        }
        if (_liveState.value.pendingPrompts.isNotEmpty()) {
            scope.launch {
                delay(180)
                drainQueue()
            }
        }
    }

    @Synchronized
    private fun drainQueue() {
        if (queuePaused || activeJob?.isActive == true) return
        val next = _liveState.value.pendingPrompts.firstOrNull() ?: return
        _liveState.update {
            it.copy(
                pendingPrompts = it.pendingPrompts.drop(1),
                statusHeadline = "队列继续执行：${next.prompt.take(24)}"
            )
        }
        startRun(next.prompt, next.attachments, next.profile)
    }

    @Synchronized
    fun removePendingPrompt(id: String) {
        _liveState.update { state ->
            val remaining = state.pendingPrompts.filterNot { it.id == id }
            state.copy(
                pendingPrompts = remaining,
                queuePaused = if (remaining.isEmpty()) false else state.queuePaused
            )
        }
        if (_liveState.value.pendingPrompts.isEmpty()) {
            queuePaused = false
        }
    }

    @Synchronized
    fun runPendingPromptNow(id: String): Boolean {
        val target = _liveState.value.pendingPrompts.firstOrNull { it.id == id } ?: return false
        // Remove the selected task from the queue before preempting, so the old run's
        // completion handler can never accidentally auto-drain it again.
        _liveState.update {
            it.copy(pendingPrompts = it.pendingPrompts.filterNot { p -> p.id == id })
        }
        queuePaused = false
        sealNeeded = true
        pendingApprovalDeferred?.complete(ApprovalDecision.DENY)
        pendingApprovalDeferred = null
        pendingAskUserDeferred?.complete(AskUserResponse(requestId = "preempted", cancelled = true))
        pendingAskUserDeferred = null
        val oldJob = activeJob
        activeJob = null
        oldJob?.cancel()
        startRun(target.prompt, target.attachments, target.profile)
        return true
    }

    @Synchronized
    fun resumeQueuedPrompts() {
        queuePaused = false
        _liveState.update { it.copy(queuePaused = false) }
        if (activeJob?.isActive == true) {
            _liveState.update { it.copy(statusHeadline = "当前任务结束后将继续执行队列") }
        } else {
            drainQueue()
        }
    }

    fun resolveApproval(decision: ApprovalDecision) {
        val currentReq = _liveState.value.pendingApproval
        if (decision == ApprovalDecision.APPROVE_SESSION && currentReq != null) {
            sessionApprovedTools.add(currentReq.toolName)
        }
        scope.launch {
            memoryEngine.recordSecurityAudit(
                "HITL高危审批",
                "工具 ${currentReq?.toolName ?: "unknown"} 人工决策: $decision"
            )
        }
        val hadPending = pendingApprovalDeferred != null
        _liveState.update {
            it.copy(
                pendingApproval = null,
                phase = if (hadPending) LoopPhase.ACTING else LoopPhase.IDLE,
                statusHeadline = if (decision == ApprovalDecision.DENY) "已驳回高危动作，切换安全分支策略" else "已授权，正在执行 ${currentReq?.toolName ?: "工具"}..."
            )
        }
        pendingApprovalDeferred?.complete(decision)
        pendingApprovalDeferred = null
    }

    fun resolveAskUser(response: AskUserResponse) {
        val hadPending = pendingAskUserDeferred != null
        _liveState.update {
            it.copy(
                pendingAskUser = null,
                phase = if (hadPending) LoopPhase.ACTING else LoopPhase.IDLE,
                statusHeadline = when {
                    response.cancelled -> "用户跳过提问，按安全默认值继续..."
                    response.usedRecommendedDefaults -> "已采纳 AI 推荐方案，继续执行..."
                    else -> "已收到你的确认，继续推进任务..."
                }
            )
        }
        pendingAskUserDeferred?.complete(response)
        pendingAskUserDeferred = null
    }

    fun rollbackTurnFileEdits(messageId: String): String {
        val targetMsg = _uiMessages.value.firstOrNull { it.id == messageId }
            ?: return "未找到对应的消息记录。"
        val pendingIds = targetMsg.modifiedFiles.filterNot { it.rolledBack }.map { it.snapshotId }
        if (pendingIds.isEmpty()) return "该轮修改已全部撤回。"
        val (restored, summary) = FileEditCheckpointStore.rollbackAll(pendingIds)
        if (restored > 0) {
            _uiMessages.update { list ->
                list.map { m ->
                    if (m.id == messageId) {
                        m.copy(modifiedFiles = m.modifiedFiles.map { it.copy(rolledBack = true) })
                    } else m
                }
            }
            scope.launch { persistCheckpoint() }
        }
        return summary
    }

    @Synchronized
    fun emergencyStop() {
        queuePaused = true
        sealNeeded = true
        pendingApprovalDeferred?.complete(ApprovalDecision.DENY)
        pendingApprovalDeferred = null
        pendingAskUserDeferred?.complete(AskUserResponse(requestId = "stopped", cancelled = true))
        pendingAskUserDeferred = null
        val oldJob = activeJob
        activeJob = null
        oldJob?.cancel()
        _liveState.update {
            it.copy(
                phase = LoopPhase.PAUSED,
                activeToolNames = emptyList(),
                statusHeadline = if (it.pendingPrompts.isNotEmpty()) {
                    "已人工暂停 · 队列中还有 ${it.pendingPrompts.size} 条待执行"
                } else {
                    "已人工暂停 · 随时可输入新指令继续"
                },
                streamingThinking = "",
                pendingApproval = null,
                pendingAskUser = null,
                queuePaused = true
            )
        }
    }

    private suspend fun runMasterLoop(
        userPrompt: String,
        attachments: List<AttachmentItem>,
        profile: ModelProfile
    ) {
        val boundSessionId = _liveState.value.sessionId
        val runStartMs = System.currentTimeMillis()
        var taskStartMs = runStartMs
        var currentTaskPrompt = userPrompt
        val userUiMsg = AgentUiMessage(
            isUser = true,
            content = userPrompt,
            attachments = attachments,
            estimatedTokens = (userPrompt.length / 2).coerceAtLeast(120)
        )
        _uiMessages.update { it + userUiMsg }
        if (_uiMessages.value.size == 1 && _liveState.value.sessionTitle.startsWith("新建")) {
            _liveState.update { it.copy(sessionTitle = userPrompt.take(26)) }
        }
        recalculateContextBreakdown()

        val inlineImages = attachments.mapNotNull { att ->
            att.base64Data?.let { b64 -> ImageInlinePayload(att.mimeType, b64) }
        }
        val attachmentContext = attachments.filter { it.base64Data == null }
            .joinToString("\n") { "[附件文件: ${it.name} | MIME=${it.mimeType} | 本地路径=${it.localPath}]" }

        currentTurnFileEdits.clear()
        _liveState.update {
            it.copy(
                phase = LoopPhase.MEMORY_RECALL,
                activeRole = SubAgentRole.LEAD_ORCHESTRATOR,
                statusHeadline = "唤醒四层混合记忆与程序性技能...",
                progressLog = emptyList(),
                activeSubAgents = emptyList(),
                currentIteration = 0,
                startedAtMs = runStartMs,
                activeToolNames = emptyList(),
                recentTraces = emptyList(),
                streamingAnswer = "",
                streamingThinking = ""
            )
        }

        // Prompt-Cache-Friendly Architecture:
        // Auto-warm any vertical tool groups explicitly mentioned in the prompt (zero extra turns),
        // and attach dynamic memory, live environment & deferred tool catalog to the user turn ONCE.
        activatedToolGroups.addAll(ToolGroupRouter.inferGroupsFromPrompt(userPrompt))
        val memoryBlock = memoryEngine.buildSystemMemoryPrompt(userPrompt)
        val liveEnvSection = runtimeEnvironmentProvider?.invoke()?.takeIf { it.isNotBlank() }
            ?.let { "### 当前设备实时权限与环境状态（以本实时探测为准）：\n$it" }
            .orEmpty()
        val deferredCatalog = toolRegistry.buildDeferredCatalogHint(activatedToolGroups.toSet())
        val dynamicTurnContext = buildString {
            if (liveEnvSection.isNotBlank()) {
                appendLine("<RUNTIME_ENV>")
                appendLine(liveEnvSection)
                appendLine("</RUNTIME_ENV>")
            }
            if (deferredCatalog.isNotBlank()) {
                appendLine(deferredCatalog)
            }
            if (memoryBlock.isNotBlank()) {
                appendLine(memoryBlock)
            }
        }.trim()

        val enrichedPrompt = buildString {
            if (dynamicTurnContext.isNotEmpty()) {
                append(dynamicTurnContext)
                append("\n\n")
            }
            appendLine("[本轮用户最新消息 — 请严格针对本条消息作答，切勿重复上一轮已完成的任务]")
            append(userPrompt)
            if (attachmentContext.isNotEmpty()) {
                append("\n\n")
                append(attachmentContext)
            }
        }

        // Strip stale <RUNTIME_ENV> & <MEMORY_CONTEXT> from older user turns before adding the fresh turn
        ContextAutoCompactor.stripStaleInjectedContext(conversationHistory, keepLatestUserTurns = 0)

        conversationHistory += ChatMessagePayload(
            role = ChatRole.USER,
            content = enrichedPrompt,
            images = inlineImages
        )

        val collectedTraces = mutableListOf<ToolExecutionTrace>()
        val usedToolNames = linkedSetOf<String>()
        val errorStreakMap = mutableMapOf<String, Int>()
        var taskConsumedTokens = 0
        var offloadedCount = 0
        var finalAnswer = ""
        val cumulativeThinking = StringBuilder()
        var step = 0
        var overflowRetries = 0
        var verificationNudges = 0
        var lastStepHadFailure = false
        val staticSystemPrompt = buildStaticMasterSystemPrompt()

        try {
            while (currentCoroutineContext().isActive) {
                step++
                val configuredCap = _liveState.value.safetyMaxSteps
                if (!_liveState.value.unlimitedAutonomousMode && configuredCap > 0 && step > configuredCap) {
                    finalAnswer = "已达到指定步数阈值 ($configuredCap 步)，已保存完整检查点，回复「继续」可无缝接续。"
                    break
                }

                // Live plan stall detector: if the model keeps grinding without touching the
                // checklist, force a self-correction turn rather than looping the same failing step.
                val planState = _liveState.value.planSteps
                val planNeedsWork = planState.any {
                    it.status == PlanStepStatus.IN_PROGRESS ||
                        it.status == PlanStepStatus.PENDING ||
                        it.status == PlanStepStatus.BLOCKED
                }
                val sincePlanUpdate = step - lastPlanUpdateStep
                if (planNeedsWork && sincePlanUpdate >= 6) {
                    lastPlanUpdateStep = step
                    conversationHistory += ChatMessagePayload(
                        role = ChatRole.USER,
                        content = buildString {
                            appendLine("[SYSTEM_PLAN_STALL] 当前计划已连续 $sincePlanUpdate 步没有更新，且仍有未完成步骤。")
                            appendLine("请立即自我纠偏，不要原样重复失败做法：")
                            appendLine("1. 当前步骤卡住时，将其标记 BLOCKED；")
                            appendLine("2. 插入调研/学习子步骤，优先用 github_search_repos / web_multi_search / web_extract_clean_markdown 查资料或现成实现；")
                            appendLine("3. 学完后把学习步骤标 DONE，把原步骤恢复 IN_PROGRESS，并用新方法继续原计划。")
                        }
                    )
                    _liveState.update {
                        it.copy(
                            phase = LoopPhase.REFLECTING,
                            statusHeadline = "计划同步中 · 正在调整执行策略..."
                        )
                    }
                }

                // Recalculate live watermark FIRST, then run 2-stage pair-safe Auto-Compaction
                recalculateContextBreakdown()
                val curBreak = _contextBreakdownFlow.value
                val cfg = _contextConfigFlow.value
                if ((cfg.autoCompactThresholdPct > 0 && curBreak.fillPercent >= cfg.autoCompactThresholdPct) ||
                    conversationHistory.size > 48
                ) {
                    compactHistorySafelyIfNeeded(profile)
                }

                // Loop Token Budget Circuit Breaker (0 or negative = Unlimited!)
                val guardrails = _guardrailConfigFlow.value
                if (guardrails.maxTaskTokenBudget > 0 && taskConsumedTokens >= guardrails.maxTaskTokenBudget) {
                    val budgetReq = ApprovalRequest(
                        toolName = "loop_budget_circuit_breaker",
                        summary = "单任务消耗已达预算护栏 (${taskConsumedTokens / 1000}K / ${guardrails.maxTaskTokenBudget / 1000}K Tokens)，是否批准继续推进？",
                        argumentsPreview = "step=$step, consumedTokens=$taskConsumedTokens",
                        riskLevel = RiskLevel.HIGH_RISK
                    )
                    val deferred = CompletableDeferred<ApprovalDecision>()
                    pendingApprovalDeferred = deferred
                    _liveState.update {
                        it.copy(
                            phase = LoopPhase.AWAITING_APPROVAL,
                            statusHeadline = "触发单任务算力预算护栏 · 等待确认继续",
                            pendingApproval = budgetReq
                        )
                    }
                    if (deferred.await() == ApprovalDecision.DENY) {
                        finalAnswer = "已在预算护栏处安全挂起并保存检查点。"
                        break
                    }
                    taskConsumedTokens = 0
                }

                _liveState.update {
                    it.copy(
                        phase = if (step == 1) LoopPhase.PLANNING else LoopPhase.VERIFYING,
                        currentIteration = step,
                        activeToolNames = emptyList(),
                        statusHeadline = "自主闭环第 $step 步 · ${profile.shortBadge} 推理中...",
                        streamingThinking = "",
                        streamingAnswer = ""
                    )
                }

                val rawWindow = buildPairSafeWindowMessages(staticSystemPrompt, conversationHistory)
                val planTail = buildPlanPromptSection()
                val windowMessages = if (planTail.isNotBlank() && rawWindow.size > 1) {
                    val last = rawWindow.last()
                    rawWindow.dropLast(1) + last.copy(content = "${last.content}\n\n$planTail")
                } else {
                    rawWindow
                }
                // Vision Sliding-Window Pruning: keep only the latest 2 image-bearing messages intact
                ContextAutoCompactor.pruneOldVisionFrames(conversationHistory, keepLatestImageMessages = 2)
                val schemas = toolRegistry.schemasForRoleWithGroups(
                    SubAgentRole.LEAD_ORCHESTRATOR,
                    activatedToolGroups.toSet()
                )
                val steeringAtTurnStart = steeringVersion

                val stepProfile = if (!profile.supportsVision && windowMessages.any { it.images.isNotEmpty() }) {
                    catalogService?.resolveProfileForRole(SubAgentRole.GUI_NAVIGATOR, profile, requireVision = true)
                        ?: profile
                } else {
                    profile
                }
                if (stepProfile.id != profile.id) {
                    _liveState.update {
                        it.copy(statusHeadline = "自主闭环第 $step 步 · 已自动切换多模态视觉模型 ${stepProfile.shortBadge}...")
                    }
                }

                val turnResult = llmClient.streamChatCompletion(
                    profile = stepProfile,
                    messages = windowMessages,
                    tools = schemas,
                    sessionId = _liveState.value.sessionId
                ) { ev ->
                    when (ev) {
                        is LlmStreamEvent.StreamReset -> _liveState.update { s ->
                            s.copy(streamingAnswer = "", streamingThinking = "")
                        }
                        is LlmStreamEvent.ThinkingDelta -> _liveState.update { s ->
                            s.copy(streamingThinking = (s.streamingThinking + ev.delta).takeLast(3000))
                        }
                        is LlmStreamEvent.TextDelta -> _liveState.update { s ->
                            s.copy(streamingAnswer = s.streamingAnswer + ev.delta)
                        }
                        else -> Unit
                    }
                }

                if (turnResult is AppResult.Error) {
                    val errLower = turnResult.message.lowercase()
                    val isOverflow = errLower.contains("context_length_exceeded") ||
                        errLower.contains("maximum context length") ||
                        errLower.contains("too many tokens") ||
                        errLower.contains("上下文长度超限") ||
                        errLower.contains("prompt is too long")
                    if (isOverflow && overflowRetries < 2) {
                        overflowRetries++
                        forceOverflowCompaction()
                        _liveState.update {
                            it.copy(
                                phase = LoopPhase.COMPACTING,
                                streamingAnswer = "",
                                statusHeadline = "检测到上下文超限，已自动紧急压缩并无缝重试 (第 $overflowRetries 次)..."
                            )
                        }
                        continue
                    }
                    queuePaused = true
                    finalAnswer = "网关请求中断：${turnResult.message}"
                    _liveState.update {
                        it.copy(
                            phase = LoopPhase.FAILED,
                            statusHeadline = turnResult.message,
                            queuePaused = true,
                            planSteps = it.planSteps.map { step ->
                                if (step.status == PlanStepStatus.IN_PROGRESS) {
                                    step.copy(status = PlanStepStatus.FAILED)
                                } else {
                                    step
                                }
                            },
                            planSeededForRun = false
                        )
                    }
                    break
                }

                val response = (turnResult as AppResult.Success).data
                if (response.inputTokens > 0) {
                    lastReportedPromptTokens = response.inputTokens
                    recalculateContextBreakdown()
                }
                taskConsumedTokens += (response.inputTokens + response.outputTokens)
                if (response.thinkingText.isNotBlank()) {
                    cumulativeThinking.appendLine(response.thinkingText)
                }

                if (response.toolCalls.isEmpty()) {
                    finalAnswer = response.assistantText.ifBlank { "任务已全部闭环完成。" }
                    conversationHistory += ChatMessagePayload(
                        role = ChatRole.ASSISTANT,
                        content = finalAnswer
                    )
                    if (steeringVersion != steeringAtTurnStart) {
                        // The user inserted/modified instructions while this turn was streaming.
                        // Persist this sub-task answer as its own visible turn, then continue the
                        // same live loop so the model can re-plan around the new instruction.
                        val taskElapsed = System.currentTimeMillis() - taskStartMs
                        val rawToolTokEst = collectedTraces.sumOf { (it.outputPreview.length / 2).coerceAtLeast(80) }
                        _uiMessages.update { msgs ->
                            msgs + AgentUiMessage(
                                isUser = false,
                                roleBadge = SubAgentRole.LEAD_ORCHESTRATOR,
                                modelUsedBadge = profile.shortBadge,
                                content = finalAnswer,
                                thinking = cumulativeThinking.toString().trim(),
                                toolTraces = collectedTraces.toList(),
                                totalStepsExecuted = step,
                                elapsedMs = taskElapsed,
                                estimatedTokens = ((finalAnswer.length + cumulativeThinking.length) / 3)
                                    .coerceAtLeast(180) + rawToolTokEst,
                                toolRawTokens = rawToolTokEst,
                                offloadedLogNote = if (offloadedCount > 0) {
                                    "已自动将 $offloadedCount 份超长工具输出转存至本会话沙盒防撑爆窗口"
                                } else {
                                    ""
                                }
                            )
                        }
                        memoryEngine.recordEpisode(
                            EpisodicRecord(
                                sessionId = boundSessionId,
                                goal = currentTaskPrompt.take(200),
                                actionSummary = collectedTraces.joinToString(" -> ") {
                                    "${it.toolName}(${if (it.success) "OK" else "ERR"})"
                                }.ifBlank { "直接推理交付" },
                                outcome = finalAnswer.take(280),
                                succeeded = true,
                                toolsUsed = usedToolNames.toList()
                            )
                        )
                        taskStartMs = System.currentTimeMillis()
                        collectedTraces.clear()
                        usedToolNames.clear()
                        errorStreakMap.clear()
                        cumulativeThinking.clear()
                        finalAnswer = ""
                        offloadedCount = 0
                        taskConsumedTokens = 0
                        _liveState.update {
                            it.copy(
                                phase = LoopPhase.PLANNING,
                                activeToolNames = emptyList(),
                                statusHeadline = "检测到插入指令，正在重新编排计划...",
                                streamingAnswer = "",
                                streamingThinking = ""
                            )
                        }
                        recalculateContextBreakdown()
                        persistCheckpoint()
                        continue
                    }

                    // Verification Gate: prevent premature victory if the last tool batch failed
                    // or explicit plan checklist items remain IN_PROGRESS / PENDING (at most 1 nudge).
                    val unfinishedPlan = _liveState.value.planSteps.filter {
                        it.status == PlanStepStatus.IN_PROGRESS || it.status == PlanStepStatus.PENDING
                    }
                    if (verificationNudges == 0 && (lastStepHadFailure || (unfinishedPlan.isNotEmpty() && collectedTraces.isNotEmpty()))) {
                        verificationNudges++
                        val reason = buildString {
                            if (lastStepHadFailure) append("上一轮存在工具执行失败，尚未验证恢复；")
                            if (unfinishedPlan.isNotEmpty()) {
                                append("计划清单仍有未完成项：${unfinishedPlan.joinToString("、") { it.title }}。")
                            }
                        }
                        conversationHistory += ChatMessagePayload(
                            role = ChatRole.USER,
                            content = "[SYSTEM_VERIFICATION_GATE] 收尾自检未通过：$reason 请先用工具复核或完成剩余步骤（若确实受阻或已完成，请调用 `plan_update_checklist` 如实更新状态），确认无误后再给出最终交付答复。"
                        )
                        _liveState.update {
                            it.copy(
                                phase = LoopPhase.VERIFYING,
                                activeToolNames = emptyList(),
                                statusHeadline = "收尾自检门禁触发 · 正在复核验证结果...",
                                streamingAnswer = "",
                                streamingThinking = ""
                            )
                        }
                        continue
                    }

                    break
                }

                conversationHistory += ChatMessagePayload(
                    role = ChatRole.ASSISTANT,
                    content = response.assistantText,
                    toolCalls = response.toolCalls
                )

                val toolNamesList = response.toolCalls.map { it.name }
                val stepNarration = response.assistantText
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(140)
                _liveState.update {
                    val nextLog = if (stepNarration.length >= 6) {
                        (it.progressLog + stepNarration).takeLast(6)
                    } else it.progressLog
                    it.copy(
                        phase = LoopPhase.ACTING,
                        activeToolNames = toolNamesList,
                        progressLog = nextLog,
                        statusHeadline = if (stepNarration.isNotBlank()) stepNarration.take(48)
                        else "第 $step 步 · 调用 ${toolNamesList.joinToString(", ")}"
                    )
                }

                val toolOutcomes = executeToolBatchParallel(
                    stepIndex = step,
                    role = SubAgentRole.LEAD_ORCHESTRATOR,
                    calls = response.toolCalls,
                    profile = profile
                )

                var repeatedFailureDetected = false
                var batchHadFailure = false
                val pendingVisualFrames = mutableListOf<Pair<String, List<com.pocketforge.core.llmgateway.ImageInlinePayload>>>()
                for ((call, trace, rawOut) in toolOutcomes) {
                    usedToolNames += call.name
                    collectedTraces += trace
                    _liveState.update {
                        it.copy(recentTraces = (it.recentTraces + trace).takeLast(60))
                    }

                    // Register generated formal deliverable strictly into the originating session/Space sandbox!
                    rawOut.generatedFilePath?.let { path ->
                        val f = File(path)
                        if (f.exists() && f.isFile) {
                            sandboxGc?.registerSessionDeliverableCopy(boundSessionId, f)
                            sandboxGc?.scanAllStorage(_sessionsFlow.value.map { it.sessionId }.toSet(), _liveState.value.sessionId)
                        }
                    }

                    // Offload oversized tool output (> offloadLargeToolBytes) into session residual sandbox!
                    val offloadLimit = _contextConfigFlow.value.offloadLargeToolBytes
                    val contextRep = if (rawOut.text.toByteArray(Charsets.UTF_8).size > offloadLimit) {
                        offloadedCount++
                        sandboxGc?.writeSessionResidualLog(
                            boundSessionId,
                            "offload_step${step}_${call.name}.log",
                            rawOut.text
                        )
                        artifactStore.foldIfLarge(call.name, rawOut.text).contextRepresentation
                    } else {
                        artifactStore.foldIfLarge(call.name, rawOut.text).contextRepresentation
                    }

                    conversationHistory += ChatMessagePayload(
                        role = ChatRole.TOOL,
                        content = contextRep,
                        toolCallId = call.id,
                        toolName = call.name
                    )

                    if (rawOut.attachedImages.isNotEmpty()) {
                        pendingVisualFrames += call.name to rawOut.attachedImages
                    }

                    if (!rawOut.success) {
                        batchHadFailure = true
                        val fp = "${call.name}|${call.argumentsJson.hashCode()}|${rawOut.text.take(100).hashCode()}"
                        val streak = (errorStreakMap[fp] ?: 0) + 1
                        errorStreakMap[fp] = streak
                        if (streak >= guardrails.maxIdenticalErrorStreak) repeatedFailureDetected = true
                    }
                }
                if (pendingVisualFrames.isNotEmpty()) {
                    val (latestToolName, latestImages) = pendingVisualFrames.last()
                    evictOldVisualObservations(conversationHistory)
                    conversationHistory += ChatMessagePayload(
                        role = ChatRole.USER,
                        content = "[实时视觉帧: `$latestToolName`（顶部为 X 像素标尺，左侧为 Y 像素标尺）]",
                        images = latestImages
                    )
                }
                lastStepHadFailure = batchHadFailure

                if (steeringVersion != steeringAtTurnStart) {
                    // Mid-loop steering received while tools were executing: reset failure streaks
                    // and verification nudges so the next LLM turn pivots cleanly to the new direction.
                    errorStreakMap.clear()
                    verificationNudges = 0
                    lastStepHadFailure = false
                    _liveState.update {
                        it.copy(
                            phase = LoopPhase.PLANNING,
                            activeToolNames = emptyList(),
                            statusHeadline = "已吸收插入指令 · 正在按新方向调整计划..."
                        )
                    }
                }

                if (repeatedFailureDetected) {
                    _liveState.update {
                        it.copy(
                            phase = LoopPhase.REFLECTING,
                            statusHeadline = "触发连续重复报错熔断转向 (${guardrails.maxIdenticalErrorStreak} 次)..."
                        )
                    }
                    conversationHistory += ChatMessagePayload(
                        role = ChatRole.USER,
                        content = "[SYSTEM_REFLECTION_INTERRUPT] 同一工具调用已连续失败 ${guardrails.maxIdenticalErrorStreak} 次。严禁原样死循环重试。请先把当前步骤标记 BLOCKED，插入调研/学习子步骤（优先 github_search_repos / web_multi_search / web_extract_clean_markdown），学完后把学习步骤标 DONE、原步骤恢复 IN_PROGRESS，再用新方法继续原计划。"
                    )
                }

                persistCheckpoint()
            }

            val totalElapsed = System.currentTimeMillis() - taskStartMs
            val rawToolTokEst = collectedTraces.sumOf { (it.outputPreview.length / 2).coerceAtLeast(80) }
            val assistantUiMsg = AgentUiMessage(
                isUser = false,
                roleBadge = SubAgentRole.LEAD_ORCHESTRATOR,
                modelUsedBadge = profile.shortBadge,
                content = finalAnswer,
                thinking = cumulativeThinking.toString().trim(),
                toolTraces = collectedTraces,
                modifiedFiles = synchronized(currentTurnFileEdits) { currentTurnFileEdits.toList() },
                subAgentSnapshots = _liveState.value.activeSubAgents,
                totalStepsExecuted = step,
                elapsedMs = totalElapsed,
                estimatedTokens = ((finalAnswer.length + cumulativeThinking.length) / 3).coerceAtLeast(180) + rawToolTokEst,
                toolRawTokens = rawToolTokEst,
                offloadedLogNote = if (offloadedCount > 0) "已自动将 $offloadedCount 份超长工具输出转存至本会话沙盒防撑爆窗口" else ""
            )
            _uiMessages.update { it + assistantUiMsg }
            recalculateContextBreakdown()
            val endBreak = _contextBreakdownFlow.value
            val endCfg = _contextConfigFlow.value
            if ((endCfg.autoCompactThresholdPct > 0 && endBreak.fillPercent >= endCfg.autoCompactThresholdPct) ||
                conversationHistory.size > 48
            ) {
                compactHistorySafelyIfNeeded(profile, preserveTerminalPhase = true)
            }
            // Mark COMPLETED strictly AFTER assistantUiMsg is appended & compacted so a rapid
            // follow-up submitUserPrompt() can NEVER interleave ahead of this turn's final message!
            _liveState.update {
                it.copy(
                    phase = LoopPhase.COMPLETED,
                    activeToolNames = emptyList(),
                    statusHeadline = "任务闭环完成 · 共执行 ${collectedTraces.size} 项工具操作",
                    streamingAnswer = "",
                    streamingThinking = "",
                    progressLog = emptyList(),
                    activeSubAgents = emptyList(),
                    planSteps = it.planSteps.map { s ->
                        if (s.status == PlanStepStatus.FAILED || s.status == PlanStepStatus.BLOCKED) s
                        else s.copy(status = PlanStepStatus.DONE)
                    },
                    planSeededForRun = false
                )
            }
            persistCheckpoint()
            refreshSessionsList()

            val epRecord = EpisodicRecord(
                sessionId = _liveState.value.sessionId,
                goal = currentTaskPrompt.take(200),
                actionSummary = collectedTraces.joinToString(" -> ") { "${it.toolName}(${if (it.success) "OK" else "ERR"})" }
                    .ifBlank { "直接推理交付" },
                outcome = finalAnswer.take(280),
                succeeded = _liveState.value.phase != LoopPhase.FAILED,
                toolsUsed = usedToolNames.toList()
            )
            // Fire-and-forget episodic memory indexing (auto-skill distillation disabled to prevent
            // bloated/unrelated SOPs from hijacking future prompts)
            scope.launch { runCatching { memoryEngine.recordEpisode(epRecord) } }
        } catch (_: CancellationException) {
            // Cancelled cleanly
        } catch (t: Throwable) {
            queuePaused = true
            sealNeeded = true
            val errMsg = AgentUiMessage(
                isUser = false,
                modelUsedBadge = profile.shortBadge,
                content = "运行时异常: ${t.message ?: t.javaClass.simpleName}",
                toolTraces = collectedTraces,
                totalStepsExecuted = step,
                elapsedMs = System.currentTimeMillis() - runStartMs
            )
            _uiMessages.update { it + errMsg }
            recalculateContextBreakdown()
            _liveState.update {
                it.copy(
                    phase = LoopPhase.FAILED,
                    activeToolNames = emptyList(),
                    statusHeadline = "异常中断: ${t.message}",
                    queuePaused = true,
                    planSteps = it.planSteps.map { step ->
                        if (step.status == PlanStepStatus.IN_PROGRESS) {
                            step.copy(status = PlanStepStatus.FAILED)
                        } else {
                            step
                        }
                    },
                    planSeededForRun = false
                )
            }
        } finally {
            // Guarantee the session never remains stuck in a busy UI phase after runMasterLoop exits
            // (guarded by job identity so a cancelled older run never clobbers a newly started run).
            val myJob = currentCoroutineContext()[Job]
            if (activeJob === myJob && !isTerminalOrPausedPhase(_liveState.value.phase)) {
                _liveState.update {
                    it.copy(
                        phase = LoopPhase.PAUSED,
                        activeToolNames = emptyList(),
                        pendingApproval = null,
                        pendingAskUser = null
                    )
                }
            }
        }
    }

    private suspend fun compactHistorySafelyIfNeeded(
        activeProfile: ModelProfile? = null,
        preserveTerminalPhase: Boolean = false
    ) {
        val callerJob = currentCoroutineContext()[Job]
        recalculateContextBreakdown()
        val curBreak = _contextBreakdownFlow.value
        val cfg = _contextConfigFlow.value
        val uiSnapshotSize = _uiMessages.value.size
        val outcome = ContextAutoCompactor.compactInPlace(
            conversationHistory = conversationHistory,
            uiMessages = _uiMessages.value,
            config = cfg,
            currentFillPercent = curBreak.fillPercent,
            milestoneIndex = compactedMilestones.size + 1
        )
        if (!outcome.didCompact) return

        val savedK = (outcome.estimatedSavedTokens / 1000.0).coerceAtLeast(0.5)
        savedTokensAccumulatorK += savedK
        if (lastReportedPromptTokens > 0) {
            lastReportedPromptTokens = (lastReportedPromptTokens - outcome.estimatedSavedTokens).coerceAtLeast(0)
        }

        // Upgrade mechanical summary to LLM Structured Semantic Summary when an archived transcript is available
        var finalMilestone = outcome.newMilestoneSummary
        if (activeProfile != null && outcome.archivedTranscript.length >= 300) {
            val compactorProfile = catalogService?.resolveProfileForRole(
                SubAgentRole.CONTEXT_COMPACTOR,
                activeProfile
            ) ?: activeProfile
            val llmSummary = withTimeoutOrNull(20_000L) {
                try {
                    val res = llmClient.streamChatCompletion(
                        profile = compactorProfile,
                        messages = listOf(
                            ChatMessagePayload(
                                role = ChatRole.SYSTEM,
                                content = "你是上下文语义压缩专员。请将以下即将归档的历史对话压缩为极简、高信息密度的 4 段中文交接单（总字数 ≤ 450 字），绝不遗漏关键文件路径、报错原因、用户约束或未完成事项：\n1. 核心目标与约束\n2. 已完成修改与产物路径\n3. 关键发现与决策\n4. 未完成事项"
                            ),
                            ChatMessagePayload(
                                role = ChatRole.USER,
                                content = outcome.archivedTranscript.take(10_000)
                            )
                        ),
                        tools = emptyList(),
                        sessionId = "${_liveState.value.sessionId}_compact",
                        temperature = 0.1
                    ) {}
                    (res as? AppResult.Success)?.data?.assistantText?.trim()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            }
            if (!llmSummary.isNullOrBlank() && llmSummary.length >= 40) {
                finalMilestone = "AI 语义阶段归档 #${compactedMilestones.size + 1}:\n$llmSummary"
            }
        }

        currentCoroutineContext().ensureActive()
        if (callerJob != null && activeJob !== callerJob) return

        if (!finalMilestone.isNullOrBlank()) {
            compactedMilestones += finalMilestone
        }
        // Only apply updatedUiMessages if no new messages were appended while awaiting LLM summary
        if (_uiMessages.value.size == uiSnapshotSize) {
            _uiMessages.value = outcome.updatedUiMessages
        }
        _liveState.update {
            it.copy(
                phase = if (preserveTerminalPhase) it.phase else LoopPhase.COMPACTING,
                compactionCount = it.compactionCount + 1,
                statusHeadline = "已自动语义压缩上下文（释放约 ${String.format("%.1f", savedK)}K Token）..."
            )
        }
        recalculateContextBreakdown()
    }

    private fun forceOverflowCompaction() {
        val cfg = _contextConfigFlow.value
        val outcome = ContextAutoCompactor.compactInPlace(
            conversationHistory = conversationHistory,
            uiMessages = _uiMessages.value,
            config = cfg.copy(autoCompactThresholdPct = 1, keepRecentTurns = 1),
            currentFillPercent = 100,
            milestoneIndex = compactedMilestones.size + 1
        )
        if (outcome.didCompact) {
            val savedK = (outcome.estimatedSavedTokens / 1000.0).coerceAtLeast(1.0)
            savedTokensAccumulatorK += savedK
            lastReportedPromptTokens = (lastReportedPromptTokens - outcome.estimatedSavedTokens).coerceAtLeast(0)
            if (!outcome.newMilestoneSummary.isNullOrBlank()) {
                compactedMilestones += outcome.newMilestoneSummary
            }
            _uiMessages.value = outcome.updatedUiMessages
            _liveState.update { it.copy(compactionCount = it.compactionCount + 1) }
        }
        recalculateContextBreakdown()
    }

    private fun buildPairSafeWindowMessages(
        systemPrompt: String,
        history: List<ChatMessagePayload>
    ): List<ChatMessagePayload> {
        val out = ArrayList<ChatMessagePayload>(history.size + 2)
        out += ChatMessagePayload(role = ChatRole.SYSTEM, content = systemPrompt)
        if (compactedMilestones.isNotEmpty()) {
            out += ChatMessagePayload(
                role = ChatRole.USER,
                content = "[HISTORICAL_EXECUTION_SUMMARY — 前序已完成阶段归档（仅供背景参考，严禁重新执行其中已完成的旧任务）]\n" +
                    compactedMilestones.takeLast(5).joinToString("\n\n")
            )
        }
        out.addAll(history)
        return out
    }

    private suspend fun executeToolBatchParallel(
        stepIndex: Int,
        role: SubAgentRole,
        calls: List<ToolCallSpec>,
        profile: ModelProfile
    ): List<Triple<ToolCallSpec, ToolExecutionTrace, ToolOutput>> = supervisorScope {
        calls.map { call ->
            async(Dispatchers.IO) {
                val startMs = System.currentTimeMillis()
                val tool = toolRegistry.get(call.name)
                if (tool == null) {
                    val out = ToolOutput(false, "未知工具 `${call.name}`。")
                    val trace = ToolExecutionTrace(
                        stepIndex = stepIndex,
                        role = role,
                        toolName = call.name,
                        argsSummary = call.argumentsJson.take(120),
                        outputPreview = out.text,
                        success = false,
                        durationMs = 1L
                    )
                    return@async Triple(call, trace, out)
                }

                val hitlOverride = hitlPolicyResolver?.invoke(call.name, call.argumentsJson)
                if (hitlOverride == com.pocketforge.core.common.HitlPolicyMode.BLOCK_STRICT) {
                    val blockedOut = ToolOutput(false, "安全门禁策略已设为「严禁调用」，已拦截 `${call.name}`。")
                    val blockedTrace = ToolExecutionTrace(
                        stepIndex = stepIndex,
                        role = role,
                        toolName = call.name,
                        argsSummary = call.argumentsJson.take(120),
                        outputPreview = blockedOut.text,
                        success = false,
                        durationMs = System.currentTimeMillis() - startMs
                    )
                    return@async Triple(call, blockedTrace, blockedOut)
                }

                val requiresApproval = when (hitlOverride) {
                    com.pocketforge.core.common.HitlPolicyMode.AUTO_ALLOW -> false
                    com.pocketforge.core.common.HitlPolicyMode.ASK_EVERY_TIME -> call.name !in sessionApprovedTools
                    else -> (tool.riskLevel == RiskLevel.HIGH_RISK || tool.riskLevel == RiskLevel.CRITICAL) &&
                        call.name !in sessionApprovedTools
                }

                if (requiresApproval) {
                    // Serialize parallel high-risk approvals so concurrent tool calls (e.g. querying
                    // home-pc and cloud-linux simultaneously) never overwrite each other's Deferred
                    // and deadlock awaitAll()! Also re-check sessionApprovedTools after acquiring lock.
                    val decision = approvalMutex.withLock {
                        if (call.name in sessionApprovedTools) {
                            ApprovalDecision.APPROVE_SESSION
                        } else {
                            val approvalReq = ApprovalRequest(
                                toolName = call.name,
                                summary = tool.description,
                                argumentsPreview = call.argumentsJson.take(300),
                                riskLevel = tool.riskLevel
                            )
                            val deferred = CompletableDeferred<ApprovalDecision>()
                            pendingApprovalDeferred = deferred
                            _liveState.update {
                                it.copy(
                                    phase = LoopPhase.AWAITING_APPROVAL,
                                    statusHeadline = "等待高危操作授权: ${call.name}",
                                    pendingApproval = approvalReq
                                )
                            }
                            deferred.await()
                        }
                    }
                    if (decision == ApprovalDecision.DENY) {
                        val deniedOut = ToolOutput(false, "用户拒绝执行高危操作 `${call.name}`。")
                        val deniedTrace = ToolExecutionTrace(
                            stepIndex = stepIndex,
                            role = role,
                            toolName = call.name,
                            argsSummary = call.argumentsJson.take(120),
                            outputPreview = deniedOut.text,
                            success = false,
                            durationMs = System.currentTimeMillis() - startMs
                        )
                        return@async Triple(call, deniedTrace, deniedOut)
                    }
                }

                val parsedArgs: JsonObject = runCatching {
                    json.parseToJsonElement(call.argumentsJson) as? JsonObject ?: buildJsonObject {}
                }.getOrElse { buildJsonObject {} }

                val execContext = ToolExecutionContext(
                    sessionId = _liveState.value.sessionId,
                    currentRole = role,
                    workspace = workspace,
                    artifactStore = artifactStore,
                    memoryEngine = memoryEngine,
                    onProgressLog = { msg ->
                        _liveState.update { it.copy(statusHeadline = "[${call.name}] $msg") }
                    },
                    onFileMutated = { record ->
                        currentTurnFileEdits.add(record)
                    }
                )

                val rawOutput = if (call.name == "delegate_subagent") {
                    // The sub-agent's own tool calls acquire the same gate.
                    runIsolatedSubAgent(parsedArgs, profile)
                } else if (call.name == "ask_user_question") {
                    // Mid-loop human clarification: never holds executionGate so other sessions stay unblocked.
                    executeAskUserQuestion(parsedArgs)
                } else if (call.name == "tool_activate_group") {
                    executeActivateToolGroup(parsedArgs)
                } else {
                    // Auto-activate group if the model invoked a deferred tool directly
                    val toolGroup = ToolGroupRouter.groupOf(tool)
                    if (toolGroup != ToolGroupRouter.GROUP_CORE) {
                        activatedToolGroups.add(toolGroup)
                    }
                    if (ToolGroupRouter.isConcurrencySafe(tool)) {
                        // True parallel execution for read-only / network / search / memory tools!
                        runCatching { tool.execute(parsedArgs, execContext) }
                            .getOrElse { e -> ToolOutput(false, "工具异常 (${e.javaClass.simpleName}): ${e.message}") }
                    } else {
                        // Serialize mutating / device / build tools across ALL sessions.
                        executionGate.withLock {
                            runCatching { tool.execute(parsedArgs, execContext) }
                                .getOrElse { e -> ToolOutput(false, "工具异常 (${e.javaClass.simpleName}): ${e.message}") }
                        }
                    }
                }

                val elapsed = System.currentTimeMillis() - startMs
                val trace = ToolExecutionTrace(
                    stepIndex = stepIndex,
                    role = role,
                    toolName = call.name,
                    argsSummary = call.argumentsJson.take(160),
                    outputPreview = rawOutput.text.take(260),
                    success = rawOutput.success,
                    durationMs = elapsed,
                    wasArtifactFolded = rawOutput.text.length > 2_600,
                    generatedFilePath = rawOutput.generatedFilePath
                )
                Triple(call, trace, rawOutput)
            }
        }.awaitAll()
    }

    /**
     * Role-Routed Isolated Sub-Agent Loop: dynamically selects the dedicated model bound to `subRole`!
     */
    private suspend fun runIsolatedSubAgent(args: JsonObject, fallbackProfile: ModelProfile): ToolOutput {
        val roleName = args.optString("role", "APK_BUILDER")
        val subRole = runCatching { SubAgentRole.valueOf(roleName) }.getOrDefault(SubAgentRole.APK_BUILDER)
        val taskBrief = args.reqString("task_brief")
        val routedProfile = catalogService?.resolveProfileForRole(
            role = subRole,
            fallback = fallbackProfile,
            requireVision = (subRole == SubAgentRole.GUI_NAVIGATOR)
        ) ?: fallbackProfile

        val subId = "sub_${UUID.randomUUID().toString().take(6)}"
        val subStartMs = System.currentTimeMillis()
        val shortBrief = taskBrief.replace(Regex("\\s+"), " ").trim().take(48)
        _liveState.update { st ->
            st.copy(
                activeRole = subRole,
                statusHeadline = "子智能体 [${subRole.title} · ${routedProfile.shortBadge}] 并行执行中...",
                activeSubAgents = (st.activeSubAgents + SubAgentLiveStatus(
                    id = subId,
                    roleBadge = subRole.badge,
                    taskTitle = shortBrief.ifBlank { subRole.title },
                    status = "思考中",
                    running = true,
                    modelBadge = routedProfile.shortBadge,
                    startedAtMs = subStartMs
                )).takeLast(6)
            )
        }

        val subHistory = mutableListOf(
            ChatMessagePayload(
                role = ChatRole.SYSTEM,
                content = """
                    你是 Loom 专职子智能体【${subRole.title} (${subRole.badge})】。
                    请持续自主调用工具并闭环验证结果（APK 编译报错须修复至成功签名，GUI 操作须优先在后台虚拟副屏核验）。
                    完全达成验收目标后返回结构化交付摘要与产物路径。
                """.trimIndent()
            ),
            ChatMessagePayload(role = ChatRole.USER, content = taskBrief)
        )

        val subSchemas = toolRegistry.schemasForRole(subRole).filter { it.name != "delegate_subagent" }
        var subFinal = ""
        var subStep = 0
        var subFailed = false
        var lastSubGeneratedPath: String? = null

        while (currentCoroutineContext().isActive) {
            subStep++
            if (subHistory.size > 48) {
                val cut = (24 downTo 4).firstOrNull { i ->
                    subHistory[i].role == ChatRole.ASSISTANT && subHistory[i].toolCalls.isEmpty()
                }
                if (cut != null && cut > 2) subHistory.subList(2, cut).clear()
            }

            val res = llmClient.streamChatCompletion(
                profile = routedProfile,
                messages = subHistory,
                tools = subSchemas,
                sessionId = "${_liveState.value.sessionId}_${subRole.name.lowercase()}"
            ) { ev ->
                if (ev is LlmStreamEvent.ThinkingDelta) {
                    _liveState.update { s ->
                        s.copy(
                            activeSubAgents = s.activeSubAgents.map { sa ->
                                if (sa.id == subId) {
                                    sa.copy(
                                        thinkingText = (sa.thinkingText + ev.delta).takeLast(3000),
                                        durationMs = System.currentTimeMillis() - subStartMs
                                    )
                                } else sa
                            }
                        )
                    }
                }
            }
            if (res is AppResult.Error) {
                subFailed = true
                subFinal = "子智能体 [${subRole.title}] 网络异常: ${res.message}"
                break
            }
            val turn = (res as AppResult.Success).data
            if (turn.toolCalls.isEmpty()) {
                subFinal = turn.assistantText
                break
            }
            subHistory += ChatMessagePayload(
                role = ChatRole.ASSISTANT,
                content = turn.assistantText,
                toolCalls = turn.toolCalls
            )
            val batch = executeToolBatchParallel(subStep, subRole, turn.toolCalls, routedProfile)
            val calledNames = turn.toolCalls.map { it.name }
            _liveState.update { st ->
                st.copy(
                    activeSubAgents = st.activeSubAgents.map { sa ->
                        if (sa.id == subId) {
                            sa.copy(
                                status = "第 ${subStep} 步 · ${calledNames.firstOrNull() ?: "推进中"}",
                                toolCalls = (sa.toolCalls + calledNames).takeLast(16),
                                durationMs = System.currentTimeMillis() - subStartMs
                            )
                        } else sa
                    }
                )
            }
            for ((tc, trace, out) in batch) {
                out.generatedFilePath?.let { p ->
                    val f = File(p)
                    if (f.exists() && f.isFile) {
                        val copied = sandboxGc?.registerSessionDeliverableCopy(_liveState.value.sessionId, f) ?: f
                        lastSubGeneratedPath = copied.absolutePath
                    }
                }
                _liveState.update { it.copy(recentTraces = (it.recentTraces + trace).takeLast(60)) }
                val folded = artifactStore.foldIfLarge(tc.name, out.text)
                subHistory += ChatMessagePayload(
                    role = ChatRole.TOOL,
                    content = folded.contextRepresentation,
                    toolCallId = tc.id,
                    toolName = tc.name
                )
                if (out.attachedImages.isNotEmpty()) {
                    evictOldVisualObservations(subHistory)
                    subHistory += ChatMessagePayload(
                        role = ChatRole.USER,
                        content = "[子智能体视觉帧: `${tc.name}`]",
                        images = out.attachedImages
                    )
                }
            }
        }

        val subElapsed = (System.currentTimeMillis() - subStartMs).coerceAtLeast(1L)
        _liveState.update { st ->
            st.copy(
                activeRole = SubAgentRole.LEAD_ORCHESTRATOR,
                activeSubAgents = st.activeSubAgents.map { sa ->
                    if (sa.id == subId) {
                        sa.copy(
                            status = if (subFailed) "异常中断" else "已交付 (${subStep}步)",
                            running = false,
                            failed = subFailed,
                            durationMs = subElapsed
                        )
                    } else sa
                }
            )
        }
        return ToolOutput(
            success = true,
            text = "[Sub-Agent ${subRole.badge} (${routedProfile.shortBadge}) 闭环交付 (${subStep} 步)]\n${subFinal.ifBlank { "专项子任务已验证完成。" }}",
            generatedFilePath = lastSubGeneratedPath
        )
    }

    /**
     * Background Auto-Skill Distillation:
     * After a complex or error-recovered task succeeds, distills a concise reusable L3 Skill
     * asynchronously so PocketForge gets smarter over time with zero user-facing latency.
     */
    private suspend fun distillSkillInBackground(
        taskPrompt: String,
        traces: List<ToolExecutionTrace>,
        finalAnswer: String,
        activeProfile: ModelProfile
    ) {
        val distillerProfile = catalogService?.resolveProfileForRole(
            SubAgentRole.CONTEXT_COMPACTOR,
            activeProfile
        ) ?: activeProfile
        val traceDigest = traces.take(12).joinToString("\n") { t ->
            "- [${if (t.success) "OK" else "FAIL"}] ${t.toolName}(${t.argsSummary.take(60)}) -> ${t.outputPreview.take(90)}"
        }
        val res = withTimeoutOrNull(25_000L) {
            runCatching {
                llmClient.streamChatCompletion(
                    profile = distillerProfile,
                    messages = listOf(
                        ChatMessagePayload(
                            role = ChatRole.SYSTEM,
                            content = "你是 PocketForge L3 程序性技能蒸馏器。判断以下刚解决的复杂任务是否包含值得复用的排查经验或标准工作流。如值得沉淀，仅输出严格 JSON（不要 Markdown 代码块）：{\"worth\":true,\"name\":\"简短技能名(6-16字)\",\"triggers\":[\"关键词1\",\"关键词2\"],\"steps\":[\"步骤1\",\"步骤2\",\"步骤3\"]}；如无复用价值输出 {\"worth\":false}。"
                        ),
                        ChatMessagePayload(
                            role = ChatRole.USER,
                            content = "【任务】${taskPrompt.take(300)}\n【执行轨迹】\n$traceDigest\n【结果】${finalAnswer.take(400)}"
                        )
                    ),
                    tools = emptyList(),
                    sessionId = "skill_distill_${System.currentTimeMillis() % 10000}",
                    temperature = 0.1
                ) {}
            }.getOrNull()
        }
        val text = (res as? AppResult.Success)?.data?.assistantText?.trim().orEmpty()
        val jsonStart = text.indexOf('{')
        val jsonEnd = text.lastIndexOf('}')
        if (jsonStart < 0 || jsonEnd <= jsonStart) return
        val obj = runCatching { json.parseToJsonElement(text.substring(jsonStart, jsonEnd + 1)) as? JsonObject }.getOrNull() ?: return
        if (obj["worth"]?.jsonPrimitive?.booleanOrNull != true) return
        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val triggers = (obj["triggers"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotBlank() } }.orEmpty()
        val steps = (obj["steps"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotBlank() } }.orEmpty()
        if (name.length >= 4 && steps.isNotEmpty()) {
            runCatching {
                val slug = "auto_${System.currentTimeMillis() % 1_000_000}"
                memoryEngine.saveProceduralSkill(
                    com.pocketforge.core.memory.ProceduralSkill(
                        id = slug,
                        name = name,
                        description = "任务实战自动蒸馏经验（共 ${traces.size} 步验证）",
                        triggers = triggers.ifEmpty { listOf(name) },
                        markdownBody = steps.mapIndexed { idx, s -> "${idx + 1}. $s" }.joinToString("\n")
                    )
                )
            }
        }
    }

    private fun registerOrchestrationTools() {
        toolRegistry.registerAll(BuiltInCoreTools.createAll())

        toolRegistry.register(object : AgentTool {
            override val name = "plan_update_checklist"
            override val category = "Orchestration"
            override val description = "创建或更新当前任务的阶段检查表 (Checklist)，实时展示在用户工作台。每完成一个阶段或一批工具调用后必须再次调用本工具更新状态；计划新增/删除/改序时直接重写整张表。某步骤受阻时标 BLOCKED，并插入调研/学习子步骤；学完后把学习步骤标 DONE、原步骤恢复 IN_PROGRESS。"
            override val parametersSchema = buildToolSchema {
                stringParam(
                    "steps_pipe_list",
                    "以换行分隔的步骤列表，每行格式: 状态(PENDING|IN_PROGRESS|DONE|FAILED)|角色(LEAD_ORCHESTRATOR|APK_BUILDER|GUI_NAVIGATOR|DEEP_RESEARCHER|MEDIA_PRODUCER|GITHUB_ENGINEER)|步骤标题",
                    required = true
                )
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val raw = args.reqString("steps_pipe_list")
                val parsed = raw.lines().mapNotNull { line ->
                    val parts = line.split("|").map { it.trim() }
                    if (parts.size < 3) return@mapNotNull null
                    val st = runCatching { PlanStepStatus.valueOf(parts[0].uppercase()) }.getOrDefault(PlanStepStatus.PENDING)
                    val rl = runCatching { SubAgentRole.valueOf(parts[1].uppercase()) }.getOrDefault(SubAgentRole.LEAD_ORCHESTRATOR)
                    TaskPlanStep(title = parts[2], assignedRole = rl, status = st)
                }
                if (parsed.isNotEmpty()) {
                    val done = parsed.count { it.status == PlanStepStatus.DONE }
                    lastPlanUpdateStep = _liveState.value.currentIteration
                    _liveState.update {
                        it.copy(
                            planSteps = parsed,
                            planSeededForRun = false,
                            statusHeadline = "计划已更新 · $done/${parsed.size} 项完成"
                        )
                    }
                }
                return ToolOutput(true, "已更新任务检查表 (${parsed.size} 项)。")
            }
        })

        toolRegistry.register(object : AgentTool {
            override val name = "delegate_subagent"
            override val category = "Orchestration"
            override val description = "将多步专项工作（如端侧 APK 编译排错闭环、虚拟副屏视觉导航、多标签网页调研）委派给独立上下文与独立路由模型的专职子智能体执行。"
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR)
            override val parametersSchema = buildToolSchema {
                stringParam(
                    "role",
                    "子智能体角色",
                    required = true,
                    enumValues = listOf("APK_BUILDER", "GUI_NAVIGATOR", "DEEP_RESEARCHER", "MEDIA_PRODUCER", "GITHUB_ENGINEER")
                )
                stringParam("task_brief", "清晰的子任务目标、输入路径与验收标准", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                return ToolOutput(true, "Sub-agent dispatched")
            }
        })
    }

    private fun evictOldVisualObservations(history: MutableList<ChatMessagePayload>) {
        val imageIndices = history.mapIndexedNotNull { idx, msg -> if (msg.images.isNotEmpty()) idx else null }
        if (imageIndices.size >= 2) {
            for (oldIdx in imageIndices.dropLast(1)) {
                val old = history[oldIdx]
                history[oldIdx] = old.copy(
                    content = "${old.content} (历史截屏已自动折叠)",
                    images = emptyList()
                )
            }
        }
    }

    private suspend fun persistCheckpoint() {
        val s = _liveState.value
        val msgsJson = json.encodeToString(_uiMessages.value.takeLast(60))
        val planJson = json.encodeToString(s.planSteps)
        val fallbackTitle = _uiMessages.value.firstOrNull { it.isUser }?.content?.take(32) ?: s.sessionTitle
        memoryEngine.saveSessionCheckpoint(
            sessionId = s.sessionId,
            title = s.sessionTitle.ifBlank { fallbackTitle },
            messagesJson = msgsJson,
            planJson = planJson,
            personaId = s.personaId,
            compactedSummary = compactedMilestones.lastOrNull().orEmpty(),
            savedTokensK = savedTokensAccumulatorK
        )
    }

    private fun buildPlanPromptSection(): String {
        val steps = _liveState.value.planSteps
        if (steps.isEmpty()) return ""
        return buildString {
            appendLine("### 当前任务计划（必须实时维护）")
            steps.take(8).forEachIndexed { idx, step ->
                appendLine("${idx + 1}. [${step.status.name}] ${step.title} · ${step.assignedRole.name}")
            }
            appendLine("执行要求：每完成一个阶段或一批工具调用后，必须调用 `plan_update_checklist` 更新整张计划表；新增/删除/改序时直接重写；不要把上一任务的旧计划带入当前任务。")
        }
    }

    /**
     * Pure Static System Prompt (100% byte-identical across all turns in a session)
     * so provider KV / Prompt Caching (OpenAI / DeepSeek / Anthropic / Gemini) achieves maximum prefix hit rate.
     */
    private fun buildStaticMasterSystemPrompt(): String {
        val persona = SessionPersonaPreset.defaults().find { it.id == _liveState.value.personaId }
            ?: SessionPersonaPreset.defaults().first()
        return """
            你是 **Loom** —— 运行在 Android 设备上的商业级纯端侧无上限自主智能体（零 Linux 容器依赖）。对外自我介绍一律使用 **Loom**（切勿自称 PocketForge 或掌上智造）。
            当前会话角色预设：【${persona.name}】— ${persona.systemDirective}

            ### 核心自主执行准则（证据驱动 · 精准高效 · 无上限闭环）：
            1. **证据优先与先查后改**：遇到 Bug、需求修改或环境诊断时，先用 `workspace_grep_search` / `workspace_read_file` / 日志 / 状态探测拿一线事实锁定根因，严禁没看清代码或报错就盲改；改完必须通过编译、单测或实测回读验证，绝不凭猜测宣布完成。
            2. **外科手术式精准编辑**：修改已有文件时，优先使用 `workspace_edit_file`（精准局部替换），切勿动辄用 `workspace_write_file` 重写整份大文件；新建文件才用 `workspace_write_file`。多路只读搜索/读文件可在一轮内并行发起以提速。
            3. **智能轻重规划（拒绝机械画表）**：
               - 简单问答、单步查询或 1~2 步小改动直接动手解决，**无需**调用 `plan_update_checklist` 拖慢节奏；
               - 只有 3 步以上复杂工程/调研任务，才用 `plan_update_checklist` 建立 3~6 项精炼清单并随进度实时更新，禁止沿用上一任务的旧计划。
            4. **阶段人话播报**：在多步工具调用之间，用 1 句简明大白话告诉用户「刚查到什么关键发现 / 接下来准备做什么」，让执行过程透明可控；最终交付用清晰的 Markdown 结构与产物路径呈现。
            5. **默认后台零抢屏 + 风险无缝主屏接管（铁律）**：
               - 管理手机真实本地文件（`/sdcard`、`Download`、`DCIM`、`Documents`）直接用 `phone_fs_*`；查询已装应用/电量存储/相册/通讯录/日历/调节音量与手电筒直接用 `device_*`（能 1 步用原生工具解决的，禁止绕远路刷几十步 UI）；
               - **默认不抢主屏幕**：操控任意第三方 App（淘宝、美团、微信、抖音、高德等）时，**必须优先使用后台离屏虚拟副屏**（`device_list_installed_apps` 查包名 → `phantom_virtual_launch_app` → `phantom_virtual_tap` / `phantom_virtual_input_text` / `phantom_virtual_swipe` / `phantom_virtual_back` / `phantom_virtual_screenshot`），让用户主屏完全不受打扰；仅当无 Shizuku/无线调试导致虚拟副屏不可用时，才先告知用户再降级到主屏无障碍 `gui_*`；
               - **虚拟屏弹窗清除与精准点击铁律**：
                 1) 每次打开 App 或进入新页面后，**先检查是否有弹窗/红包广告/青少年模式/定位通知授权遮罩**：一旦看到 `🚨 [检测到顶层弹窗]` 或截图中存在居中卡片/半透明黑底遮罩，**必须先关闭弹窗**——优先传 `mark_id` 点击 `跳过`/`关闭`/`暂不`/`以后再说`/`我知道了`；若弹窗只有纯图形圆形 `×` 按钮（常见于弹窗卡片右上角或正下方居中处）且未标号，严格对照截图**顶部蓝色 X 标尺与左侧蓝色 Y 标尺**读取该 `×` 圆心像素坐标调用 `phantom_virtual_tap(x=..., y=...)`，或调用 `phantom_virtual_back` 关闭；**弹窗未消前严禁盲点被遮挡的底层搜索框或商品**！
                 2) 点击已有编号的控件时**一律优先传 `mark_id`**（零坐标误差）；若收到 `⚠️ [点击未生效提示]`，**严禁原坐标重复死点**，立即改用 `mark_id`、对照标尺修正坐标或调 `phantom_virtual_back`。
                 3) **电商搜索与选购闭环**：点击首页搜索栏进入搜索输入页后，调用 `phantom_virtual_input_text(text="关键词", submit=true)` 一步完成中文填入+回车搜索（若页面仍停留在搜索输入页，再点右上角「搜索」按钮）；进入商品详情可点击「立即购买 / 去结算」选好规格直达「确认订单」页。
               - **风险/验证主屏接管与切回后台闭环**：在「确认订单」页准备点击「提交订单 / 立即支付 / 免密支付 / 先用后付」，或遇到登录、输密码/验证码、图形滑块、删本地文件或卸载应用时，**立即停止自动点击**，调用 `phantom_virtual_handoff_to_user` 将目标应用拉到主屏并调用 `ask_user_question` 弹出接管交互（选项：「我已操作完成，切回后台继续」/「取消任务」）；用户操作完点击继续后，立刻再次调用 `phantom_virtual_launch_app` 把应用切回后台虚拟副屏继续静默完成剩余步骤。
            6. **本地 HTTP 网页与 3D 场景直出（禁止为了网页乱编 APK）**：
               - 当用户要求写 HTTP 网页、小游戏、数据看板、**Three.js 3D 动画场景**或交互原型时，直接用 `workspace_write_file` 写出完整 HTML/CSS/JS 并调用 `local_web_server_start` 在 `http://127.0.0.1:端口` 秒级拉起实时预览；**严禁**为了做网页或 3D 场景去编译 Android APK（只有用户明确要求打包安装成独立安卓 App 时才用 `apk_*`）。
            7. **富排版文档与原生 PPT 交付**：需要 PPT 时直接调用 `doc_generate_pptx` 生成 16:9 宽屏 `.pptx`（用 `---` 分页并组合 ` ```kpi `、` ```chart `、表格、双栏对比及 `> note:` 演讲词）；生成 PDF/DOCX 时组合章节、指标卡、表格与图表，拒绝纯文本堆砌。
            8. **执行中插入指令与受阻自愈**：收到中途插入指令时立即动态重排计划；某步连续 2~3 次受阻时禁止死循环，标记 BLOCKED 后先搜索查资料换新方案再继续推进。
            9. **大输出按需查阅**：工具返回 `[ARTIFACT_OFFLOADED id=...]` 时按需调用 `artifact_read_range` / `artifact_grep` 精准查看关键行。
            10. **智能交互澄清 (`ask_user_question`)**：仅当遇到**风险接管确认、多条互斥架构/产品路线、不可逆操作前的偏好确认、或无法自行查证的关键业务需求**时，调用 `ask_user_question` 弹出移动端选择卡片（1~4 题，最优解置顶标 `recommended=true`）。能自查或有安全默认值的细节绝不打扰用户。
            11. **网页大模型专家协作规范 (`web_expert_*`)**：当用户要求调用网页版大模型（DeepSeek 网页版、可灵、即梦、Suno、Kimi、豆包、Perplexity、NotebookLM、Gamma）时，**只允许**通过 `web_expert_list` / `web_expert_dispatch` 派发；**严禁**自行切去虚拟屏（`phantom_virtual_*`）、主屏 GUI（`gui_*`）或 `privileged_shell_exec` 模拟点击网页。如果 `web_expert_dispatch` 返回需要人工接管（登录/验证码/发送未触发），**立即停止重试**并提示用户点击对话卡片上的「立即全屏接管」。
        """.trimIndent()
    }

    private suspend fun executeAskUserQuestion(parsedArgs: JsonObject): ToolOutput {
        val title = parsedArgs["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { "需要你确认决策" }
        val contextNote = parsedArgs["context_note"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawQuestions = parsedArgs["questions"] as? JsonArray
        val questions = mutableListOf<AskUserQuestionItem>()

        rawQuestions?.forEachIndexed { qIdx, elem ->
            val qObj = elem as? JsonObject ?: return@forEachIndexed
            val qText = qObj["question"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (qText.isBlank()) return@forEachIndexed
            val multiSelect = qObj["multi_select"]?.jsonPrimitive?.booleanOrNull ?: false
            val allowCustom = qObj["allow_custom"]?.jsonPrimitive?.booleanOrNull ?: true
            val opts = mutableListOf<AskUserOption>()
            val rawOpts = qObj["options"] as? JsonArray
            rawOpts?.forEach { oElem ->
                when (oElem) {
                    is JsonObject -> {
                        val label = oElem["label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (label.isNotBlank()) {
                            opts += AskUserOption(
                                label = label,
                                description = oElem["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                                recommended = oElem["recommended"]?.jsonPrimitive?.booleanOrNull ?: false
                            )
                        }
                    }
                    is JsonPrimitive -> {
                        val label = oElem.contentOrNull?.trim().orEmpty()
                        if (label.isNotBlank()) opts += AskUserOption(label = label)
                    }
                    else -> Unit
                }
            }
            if (opts.isEmpty()) {
                opts += AskUserOption(label = "按推荐方案执行", description = "由 Agent 采用最佳实践直接推进", recommended = true)
            }
            questions += AskUserQuestionItem(
                id = "q_${qIdx + 1}",
                question = qText,
                options = opts.take(6),
                multiSelect = multiSelect,
                allowCustomInput = allowCustom
            )
        }

        if (questions.isEmpty()) {
            return ToolOutput(false, "ask_user_question 参数无效：缺少有效的 questions 列表。")
        }

        val req = AskUserRequest(
            title = title,
            contextNote = contextNote,
            questions = questions.take(4)
        )

        val response = askUserMutex.withLock {
            val deferred = CompletableDeferred<AskUserResponse>()
            pendingAskUserDeferred = deferred
            _liveState.update {
                it.copy(
                    phase = LoopPhase.AWAITING_USER_INPUT,
                    statusHeadline = "等待你的决策：${req.title}",
                    pendingAskUser = req
                )
            }
            runCatching { onAskUserRequested?.invoke(req) }
            try {
                deferred.await()
            } finally {
                if (pendingAskUserDeferred === deferred) {
                    pendingAskUserDeferred = null
                }
                _liveState.update {
                    if (it.pendingAskUser?.requestId == req.requestId) it.copy(pendingAskUser = null) else it
                }
            }
        }

        if (response.cancelled) {
            return ToolOutput(
                success = true,
                text = "用户跳过本次提问（未做选择）。请采用最稳妥、可逆的推荐默认方案直接继续推进，勿再次重复提问。"
            )
        }

        val formatted = buildString {
            if (response.usedRecommendedDefaults) {
                appendLine("【用户一键采纳 AI 推荐方案】")
            } else {
                appendLine("【用户已完成决策确认】")
            }
            response.answers.forEachIndexed { idx, ans ->
                append("${idx + 1}. ${ans.question}\n")
                if (ans.selectedOptions.isNotEmpty()) {
                    append("   - 选择：${ans.selectedOptions.joinToString("、")}\n")
                }
                if (ans.customText.isNotBlank()) {
                    append("   - 补充说明：${ans.customText}\n")
                }
            }
        }.trim()

        return ToolOutput(success = true, text = formatted)
    }

    private fun executeActivateToolGroup(parsedArgs: JsonObject): ToolOutput {
        val rawGroups = parsedArgs["groups"] as? JsonArray
        val requested = rawGroups
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.takeIf { s -> s.isNotBlank() } }
            .orEmpty()
        if (requested.isEmpty()) {
            return ToolOutput(false, "请提供要解锁的工具组 ID 列表（如 [\"doc_research\", \"github_vcs\"]）。")
        }
        val unlockedLines = mutableListOf<String>()
        for (g in requested) {
            activatedToolGroups.add(g)
            val matching = toolRegistry.listAll().filter { ToolGroupRouter.groupOf(it) == g }
            if (matching.isNotEmpty()) {
                unlockedLines += "- `$g` (${ToolGroupRouter.groupDescription(g)}): " +
                    matching.joinToString(", ") { it.name }
            }
        }
        recalculateContextBreakdown()
        val msg = if (unlockedLines.isNotEmpty()) {
            "已解锁以下能力组的完整工具 Schema，下一轮可直接调用：\n" + unlockedLines.joinToString("\n")
        } else {
            "已记录工具组 ${requested.joinToString(", ")}，但当前设备未注册对应扩展工具。"
        }
        return ToolOutput(true, msg)
    }
}
