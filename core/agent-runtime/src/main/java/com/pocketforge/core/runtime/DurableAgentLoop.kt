package com.pocketforge.core.runtime

import com.pocketforge.core.common.ApprovalDecision
import com.pocketforge.core.common.ArtifactBlobStore
import com.pocketforge.core.common.AttachmentItem
import com.pocketforge.core.common.ModelProfile
import com.pocketforge.core.common.SessionDeleteMode
import com.pocketforge.core.common.SessionSandboxGcManager
import com.pocketforge.core.common.WorkspaceManager
import com.pocketforge.core.llmgateway.DynamicModelCatalogService
import com.pocketforge.core.llmgateway.MultiProviderLlmClient
import com.pocketforge.core.memory.DurableSessionRecord
import com.pocketforge.core.memory.HybridMemoryEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Multi-session façade used by the UI.
 *
 * Each session owns an independent [SessionAgentRuntime]. Switching the active
 * session only changes which runtime the UI observes; it never cancels another
 * runtime's job. This is what allows a Space task to keep running while the
 * user returns to the main chat.
 *
 * Tool execution is serialized across all sessions by a shared gate, so two
 * runtimes cannot build APKs, inject GUI gestures or write the same shared
 * project at the same time. LLM streaming/planning remains concurrent.
 */
class DurableAgentLoop(
    private val workspace: WorkspaceManager,
    private val artifactStore: ArtifactBlobStore,
    private val memoryEngine: HybridMemoryEngine,
    private val llmClient: MultiProviderLlmClient,
    val toolRegistry: ToolRegistry,
    private val catalogService: DynamicModelCatalogService? = null,
    private val sandboxGc: SessionSandboxGcManager? = null,
    initialRuntimeEnvironmentProvider: (() -> String)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val runtimes = ConcurrentHashMap<String, SessionAgentRuntime>()
    private val executionGate = Mutex()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    private val _sessionsFlow = MutableStateFlow<List<DurableSessionRecord>>(emptyList())
    val sessionsFlow: StateFlow<List<DurableSessionRecord>> = _sessionsFlow.asStateFlow()

    private val _busySessionIds = MutableStateFlow<Set<String>>(emptySet())
    /** Session IDs with a running (or approval-waiting) agent job, for UI indicators. */
    val busySessionIds: StateFlow<Set<String>> = _busySessionIds.asStateFlow()

    private val _contextConfigFlow = MutableStateFlow(ContextCompactionConfig())
    val contextConfigFlow: StateFlow<ContextCompactionConfig> = _contextConfigFlow.asStateFlow()

    private val _guardrailConfigFlow = MutableStateFlow(LoopGuardrailConfig())
    val guardrailConfigFlow: StateFlow<LoopGuardrailConfig> = _guardrailConfigFlow.asStateFlow()

    var runtimeEnvironmentProvider: (() -> String)? = initialRuntimeEnvironmentProvider
        set(value) {
            field = value
            runtimes.values.forEach { it.runtimeEnvironmentProvider = value }
        }

    var hitlPolicyResolver: ((toolName: String, argsPreview: String) -> com.pocketforge.core.common.HitlPolicyMode?)? = null
        set(value) {
            field = value
            runtimes.values.forEach { it.hitlPolicyResolver = value }
        }

    var onAskUserRequested: ((AskUserRequest) -> Unit)? = null
        set(value) {
            field = value
            runtimes.values.forEach { it.onAskUserRequested = value }
        }

    init {
        // Low-cost busy poller: drives animated "running" indicators in the
        // session drawer, Space list and left rail.
        scope.launch {
            while (true) {
                delay(350)
                val busy = runtimes.entries
                    .filter { it.value.isBusy() }
                    .map { it.key }
                    .toSet()
                if (busy != _busySessionIds.value) {
                    _busySessionIds.value = busy
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiMessages: StateFlow<List<AgentUiMessage>> = _activeSessionId
        .flatMapLatest { sid ->
            sid?.let { runtimes[it] }?.uiMessages ?: flowOf(emptyList())
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val liveState: StateFlow<LiveLoopState> = _activeSessionId
        .flatMapLatest { sid ->
            sid?.let { runtimes[it] }?.liveState
                ?: flowOf(LiveLoopState(sessionId = sid ?: "sess_idle"))
        }
        .stateIn(scope, SharingStarted.Eagerly, LiveLoopState(sessionId = "sess_idle"))

    @OptIn(ExperimentalCoroutinesApi::class)
    val contextBreakdownFlow: StateFlow<ContextBreakdownSnapshot> = _activeSessionId
        .flatMapLatest { sid ->
            sid?.let { runtimes[it] }?.contextBreakdownFlow ?: flowOf(ContextBreakdownSnapshot())
        }
        .stateIn(scope, SharingStarted.Eagerly, ContextBreakdownSnapshot())

    // ---------------------------------------------------------------------
    // Runtime creation / activation
    // ---------------------------------------------------------------------

    private fun activeRuntime(): SessionAgentRuntime? =
        _activeSessionId.value?.let { runtimes[it] }

    private fun ensureRuntime(record: DurableSessionRecord): SessionAgentRuntime {
        runtimes[record.sessionId]?.let { return it }
        val runtime = SessionAgentRuntime(
            workspace = workspace,
            artifactStore = artifactStore,
            memoryEngine = memoryEngine,
            llmClient = llmClient,
            baseToolRegistry = toolRegistry,
            catalogService = catalogService,
            sandboxGc = sandboxGc,
            runtimeEnvironmentProvider = runtimeEnvironmentProvider,
            executionGate = executionGate,
            hitlPolicyResolver = hitlPolicyResolver
        )
        runtime.updateContextConfig(_contextConfigFlow.value)
        runtime.updateGuardrailConfig(_guardrailConfigFlow.value)
        runtime.onAskUserRequested = onAskUserRequested
        runtime.loadSession(record)
        runtimes[record.sessionId] = runtime
        return runtime
    }

    private suspend fun refreshSessionsInternal() {
        _sessionsFlow.value = memoryEngine.listSessionRecords()
        sandboxGc?.scanAllStorage(
            _sessionsFlow.value.map { it.sessionId }.toSet(),
            _activeSessionId.value.orEmpty()
        )
    }

    private suspend fun createNewSessionInternal(customTitle: String?, groupTag: String): String {
        val newSid = "sess_${UUID.randomUUID().toString().take(8)}"
        val title = customTitle?.takeIf { it.isNotBlank() } ?: "新对话"
        val record = DurableSessionRecord(
            sessionId = newSid,
            title = title,
            groupTag = groupTag
        )
        memoryEngine.upsertSessionRecord(record)
        workspace.sessionRoot(newSid)
        ensureRuntime(record)
        _activeSessionId.value = newSid
        refreshSessionsInternal()
        return newSid
    }

    suspend fun restoreLastCheckpointIfAvailable() {
        val all = memoryEngine.listSessionRecords()
        _sessionsFlow.value = all
        // Main chat should restore a normal conversation, not a Space-bound one.
        val latest = all.firstOrNull { !it.archived && !it.groupTag.startsWith("space:") }
            ?: all.firstOrNull { !it.archived }
            ?: all.firstOrNull()
        if (latest != null) {
            ensureRuntime(latest)
            _activeSessionId.value = latest.sessionId
            refreshSessionsInternal()
        } else {
            createNewSessionInternal(null, "apk")
        }
    }

    suspend fun refreshSessionsList() {
        refreshSessionsInternal()
    }

    // ---------------------------------------------------------------------
    // Session lifecycle
    // ---------------------------------------------------------------------

    fun switchSession(targetSessionId: String) {
        scope.launch {
            if (_activeSessionId.value == targetSessionId) return@launch
            activeRuntime()?.persistNow()
            val target = memoryEngine.loadSessionRecord(targetSessionId) ?: return@launch
            ensureRuntime(target)
            _activeSessionId.value = targetSessionId
            refreshSessionsInternal()
        }
    }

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
            if (_activeSessionId.value == resolvedSid) {
                onSessionReady(resolvedSid)
                return@launch
            }
            activeRuntime()?.persistNow()
            val existing = memoryEngine.loadSessionRecord(resolvedSid)
            if (existing != null) {
                ensureRuntime(existing)
            } else {
                val record = DurableSessionRecord(
                    sessionId = resolvedSid,
                    title = "空间 · $spaceTitle",
                    groupTag = "space:$spaceId"
                )
                memoryEngine.upsertSessionRecord(record)
                workspace.sessionRoot(resolvedSid)
                ensureRuntime(record)
            }
            _activeSessionId.value = resolvedSid
            refreshSessionsInternal()
            onSessionReady(resolvedSid)
        }
    }

    fun startNewSession(customTitle: String? = null, groupTag: String = "apk") {
        scope.launch {
            activeRuntime()?.persistNow()
            createNewSessionInternal(customTitle, groupTag)
        }
    }

    fun renameSession(sessionId: String, newTitle: String) {
        scope.launch {
            val rec = memoryEngine.loadSessionRecord(sessionId) ?: return@launch
            val updated = rec.copy(
                title = newTitle.trim().ifBlank { rec.title },
                updatedAtMs = System.currentTimeMillis()
            )
            memoryEngine.upsertSessionRecord(updated)
            runtimes[sessionId]?.setSessionTitle(updated.title)
            refreshSessionsInternal()
        }
    }

    fun togglePinSession(sessionId: String) {
        scope.launch {
            val rec = memoryEngine.loadSessionRecord(sessionId) ?: return@launch
            memoryEngine.upsertSessionRecord(rec.copy(pinned = !rec.pinned))
            refreshSessionsInternal()
        }
    }

    fun toggleArchiveSession(sessionId: String) {
        scope.launch {
            val rec = memoryEngine.loadSessionRecord(sessionId) ?: return@launch
            memoryEngine.upsertSessionRecord(rec.copy(archived = !rec.archived))
            refreshSessionsInternal()
        }
    }

    fun deleteSessionWithMode(
        sessionId: String,
        mode: SessionDeleteMode,
        onDone: (Long) -> Unit = {}
    ) {
        scope.launch {
            val wasActive = _activeSessionId.value == sessionId
            runtimes.remove(sessionId)?.shutdown()
            val freed = sandboxGc?.handleSessionDeletionFiles(sessionId, mode) ?: 0L
            memoryEngine.deleteSessionRecord(sessionId)
            val remaining = memoryEngine.listSessionRecords()
            if (remaining.isEmpty()) {
                createNewSessionInternal("新对话", "apk")
            } else if (wasActive) {
                // Prefer a normal chat session for the main workspace; a Space
                // session should only become active through its Space entry.
                val next = remaining.firstOrNull { !it.groupTag.startsWith("space:") }
                    ?: remaining.first()
                ensureRuntime(next)
                _activeSessionId.value = next.sessionId
            }
            refreshSessionsInternal()
            onDone(freed)
        }
    }

    // ---------------------------------------------------------------------
    // Context / message level operations (active session)
    // ---------------------------------------------------------------------

    fun toggleMessagePinInContext(messageId: String) {
        activeRuntime()?.toggleMessagePinInContext(messageId)
    }

    fun toggleMessageExcludeFromContext(messageId: String) {
        activeRuntime()?.toggleMessageExcludeFromContext(messageId)
    }

    fun forkSessionFromMessageIndex(index: Int) {
        scope.launch {
            val runtime = activeRuntime() ?: return@launch
            runtime.persistNow()
            val fork = runtime.buildForkRecord(index) ?: return@launch
            memoryEngine.upsertSessionRecord(fork)
            ensureRuntime(fork)
            _activeSessionId.value = fork.sessionId
            refreshSessionsInternal()
        }
    }

    fun rewindSessionToMessageIndex(index: Int) {
        activeRuntime()?.rewindSessionToMessageIndex(index)
    }

    suspend fun compactCurrentSessionNow(): String =
        activeRuntime()?.compactCurrentSessionNow() ?: "当前没有活动会话。"

    // ---------------------------------------------------------------------
    // Runtime controls (active session)
    // ---------------------------------------------------------------------

    fun configureStepPolicy(unlimited: Boolean, customCap: Int = 0) {
        activeRuntime()?.configureStepPolicy(unlimited, customCap)
    }

    fun updateContextConfig(newCfg: ContextCompactionConfig) {
        _contextConfigFlow.value = newCfg
        runtimes.values.forEach { it.updateContextConfig(newCfg) }
    }

    fun updateGuardrailConfig(newGuardrails: LoopGuardrailConfig) {
        _guardrailConfigFlow.value = newGuardrails
        runtimes.values.forEach { it.updateGuardrailConfig(newGuardrails) }
    }

    fun updateSessionPersona(personaId: String) {
        activeRuntime()?.updateSessionPersona(personaId)
    }

    fun triggerHighRiskApprovalSimulation() {
        activeRuntime()?.triggerHighRiskApprovalSimulation()
    }

    fun submitUserPrompt(
        prompt: String,
        attachments: List<AttachmentItem>,
        activeProfile: ModelProfile
    ) {
        val runtime = activeRuntime()
        if (runtime != null) {
            runtime.submitUserPrompt(prompt, attachments, activeProfile)
            return
        }
        scope.launch {
            createNewSessionInternal(null, "apk")
            activeRuntime()?.submitUserPrompt(prompt, attachments, activeProfile)
        }
    }

    fun resolveApproval(decision: ApprovalDecision) {
        activeRuntime()?.resolveApproval(decision)
    }

    fun resolveAskUser(response: AskUserResponse) {
        activeRuntime()?.resolveAskUser(response)
    }

    fun rollbackTurnFileEdits(messageId: String): String =
        activeRuntime()?.rollbackTurnFileEdits(messageId) ?: "当前无活跃会话"

    fun removePendingPrompt(id: String) = activeRuntime()?.removePendingPrompt(id)

    fun runPendingPromptNow(id: String) = activeRuntime()?.runPendingPromptNow(id) ?: false

    fun resumeQueuedPrompts() = activeRuntime()?.resumeQueuedPrompts()

    fun emergencyStop() {
        activeRuntime()?.emergencyStop()
    }

    /** True when any session (active or background) still has a running job. */
    fun hasRunningJobs(): Boolean = runtimes.values.any { it.isBusy() }

    /**
     * Propagates dynamically discovered tools (such as external MCP tools) into both
     * the base registry and every already-initialized session runtime immediately.
     */
    fun syncDynamicToolsByPrefix(prefix: String, tools: List<AgentTool>) {
        toolRegistry.removeByPrefix(prefix)
        toolRegistry.registerAll(tools)
        runtimes.values.forEach { rt ->
            rt.toolRegistry.removeByPrefix(prefix)
            rt.toolRegistry.registerAll(tools)
        }
    }
}
