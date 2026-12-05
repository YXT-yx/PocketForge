package com.pocketforge.agent.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pocketforge.agent.AppContainer
import com.pocketforge.agent.service.AgentForegroundService
import com.pocketforge.agent.ui.design.MuseThemeMode
import com.pocketforge.capabilities.apkbuilder.ApkBuildResult
import com.pocketforge.capabilities.apkbuilder.TargetCrashRegistry
import com.pocketforge.capabilities.guiautomator.FloatingCapsuleService
import com.pocketforge.capabilities.guiautomator.PocketAccessibilityService
import com.pocketforge.capabilities.guiautomator.ShizukuBridgeStatus
import com.pocketforge.capabilities.guiautomator.ShizukuPrivilegeBridge
import com.pocketforge.capabilities.guiautomator.WirelessAdbPrivilegeEngine
import com.pocketforge.capabilities.guiautomator.WirelessAdbState
import com.pocketforge.capabilities.guiautomator.VirtualPipMode
import com.pocketforge.capabilities.guiautomator.VirtualScreenOrientation
import com.pocketforge.core.common.AppResult
import com.pocketforge.core.common.ApprovalDecision
import com.pocketforge.core.common.AttachmentItem
import com.pocketforge.core.common.GcLifecycleRules
import com.pocketforge.core.common.HitlPolicyMode
import com.pocketforge.core.common.HitlPolicyRule
import com.pocketforge.core.common.McpServerEndpoint
import com.pocketforge.core.common.ModelProfile
import com.pocketforge.core.common.ModelProviderType
import com.pocketforge.core.common.MuseSpaceCategory
import com.pocketforge.core.common.MuseSpaceRecord
import com.pocketforge.core.common.ReasoningEffort
import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.common.SessionDeleteMode
import com.pocketforge.core.common.SpaceCheckItem
import com.pocketforge.core.common.SpaceQuickAction
import com.pocketforge.core.common.SubAgentRole
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.pocketforge.core.memory.CoreMemoryBlock
import com.pocketforge.core.memory.HybridMemoryHit
import com.pocketforge.core.memory.ProceduralSkill
import com.pocketforge.core.memory.SecurityAuditLogRecord
import com.pocketforge.core.memory.TemporalTriple
import com.pocketforge.core.runtime.ContextCompactionConfig
import com.pocketforge.core.runtime.LoopGuardrailConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class FullscreenSubScreen {
    NONE,
    ARTIFACT_GALLERY,
    MEMORY_HUB,
    APK_PROJECTS,
    APK_IDE,
    SANDBOX_FILE_MANAGER,
    GITHUB_STUDIO,
    DOC_READER,
    MEDIA_OCR_STUDIO,
    EXTENSION_STORE,
    AUTOMATIONS,
    WEB_EXPERTS
}

enum class CommercialModalType {
    NONE,
    QUICK_MODEL_PICKER,
    CONTEXT_STUDIO,
    SESSION_FILES,
    DELETE_SESSION_CONFIRM,
    VIRTUAL_COCKPIT,
    LIVE_BROWSER,
    TASK_QUEUE,
    PERSONA_SHEET,
    SPACES_HUB,
    CREATE_SPACE_SHEET,
    DEEP_AUDIT_INSPECTOR
}

data class PendingSpaceDraft(
    val title: String = "",
    val subtitle: String = "",
    val systemGoal: String = "",
    val checklistLines: String = "",
    val sourceFilePaths: List<String> = emptyList()
)

class MainViewModel(val container: AppContainer) : ViewModel() {

    private val spacesJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var lastMainChatSessionId: String? = null

    // Global Navigation, Muse Spaces & Commercial Overlays
    private val _selectedTab = MutableStateFlow(0)
    val selectedTab: StateFlow<Int> = _selectedTab.asStateFlow()

    private val _activeSpaceId = MutableStateFlow<String?>(null)
    val activeSpaceId: StateFlow<String?> = _activeSpaceId.asStateFlow()

    private val _spaceBoardOpen = MutableStateFlow(false)
    val spaceBoardOpen: StateFlow<Boolean> = _spaceBoardOpen.asStateFlow()

    private val _settingsOpen = MutableStateFlow(false)
    val settingsOpen: StateFlow<Boolean> = _settingsOpen.asStateFlow()

    private val _pendingSpaceDraft = MutableStateFlow(PendingSpaceDraft())
    val pendingSpaceDraft: StateFlow<PendingSpaceDraft> = _pendingSpaceDraft.asStateFlow()

    private val _spacesFlow = MutableStateFlow(loadInitialSpaces())
    val spacesFlow: StateFlow<List<MuseSpaceRecord>> = _spacesFlow.asStateFlow()

    private val _themeMode = MutableStateFlow(
        runCatching {
            MuseThemeMode.valueOf(container.vault.getSecret(SecureVault.KEY_THEME_MODE) ?: "LIGHT")
        }.getOrDefault(MuseThemeMode.LIGHT)
    )
    val themeMode: StateFlow<MuseThemeMode> = _themeMode.asStateFlow()

    private val _messageReactions = MutableStateFlow<Map<String, String>>(emptyMap())
    val messageReactions: StateFlow<Map<String, String>> = _messageReactions.asStateFlow()

    private val _fullscreenSub = MutableStateFlow(FullscreenSubScreen.NONE)
    val fullscreenSub: StateFlow<FullscreenSubScreen> = _fullscreenSub.asStateFlow()

    private val _activeModal = MutableStateFlow(CommercialModalType.NONE)
    val activeModal: StateFlow<CommercialModalType> = _activeModal.asStateFlow()

    private val _leftDrawerOpen = MutableStateFlow(false)
    val leftDrawerOpen: StateFlow<Boolean> = _leftDrawerOpen.asStateFlow()

    private val _sessionSearchQuery = MutableStateFlow("")
    val sessionSearchQuery: StateFlow<String> = _sessionSearchQuery.asStateFlow()

    private val _sessionGroupFilter = MutableStateFlow("all")
    val sessionGroupFilter: StateFlow<String> = _sessionGroupFilter.asStateFlow()

    private val _pendingDeleteSessionId = MutableStateFlow<String?>(null)
    val pendingDeleteSessionId: StateFlow<String?> = _pendingDeleteSessionId.asStateFlow()

    private val _uiToast = MutableStateFlow("")
    val uiToast: StateFlow<String> = _uiToast.asStateFlow()

    private val _previewingFilePath = MutableStateFlow<String?>(null)
    val previewingFilePath: StateFlow<String?> = _previewingFilePath.asStateFlow()

    private val _uiScaleFactor = MutableStateFlow(
        container.vault.getSecret(SecureVault.KEY_UI_SCALE_FACTOR)?.toFloatOrNull()?.coerceIn(0.68f, 1.15f) ?: 0.88f
    )
    val uiScaleFactor: StateFlow<Float> = _uiScaleFactor.asStateFlow()

    private val _injectedPromptDraft = MutableStateFlow("")
    val injectedPromptDraft: StateFlow<String> = _injectedPromptDraft.asStateFlow()

    // Model Ecosystem & Routing Flows
    val providersFlow = container.catalogService.providersFlow
    val catalogModelsFlow = container.catalogService.catalogFlow
    val roleRoutingFlow = container.catalogService.roleRoutingFlow

    private val _selectedProfile = MutableStateFlow(
        container.catalogService.catalogFlow.value.find {
            it.id == container.vault.getSecret(SecureVault.KEY_ACTIVE_PROFILE_ID)
        } ?: container.catalogService.catalogFlow.value.first()
    )
    val selectedProfile: StateFlow<ModelProfile> = _selectedProfile.asStateFlow()

    private val _isSyncingModels = MutableStateFlow(false)
    val isSyncingModels: StateFlow<Boolean> = _isSyncingModels.asStateFlow()

    private val _pendingAttachments = MutableStateFlow<List<AttachmentItem>>(emptyList())
    val pendingAttachments: StateFlow<List<AttachmentItem>> = _pendingAttachments.asStateFlow()

    // APK Studio State
    private val _apkProjects = MutableStateFlow<List<File>>(emptyList())
    val apkProjects: StateFlow<List<File>> = _apkProjects.asStateFlow()

    private val _activeProjectFiles = MutableStateFlow<List<File>>(emptyList())
    val activeProjectFiles: StateFlow<List<File>> = _activeProjectFiles.asStateFlow()

    private val _editingFile = MutableStateFlow<File?>(null)
    val editingFile: StateFlow<File?> = _editingFile.asStateFlow()

    private val _editingContent = MutableStateFlow("")
    val editingContent: StateFlow<String> = _editingContent.asStateFlow()

    private val _isBuildingApk = MutableStateFlow(false)
    val isBuildingApk: StateFlow<Boolean> = _isBuildingApk.asStateFlow()

    private val _latestApkBuildResult = MutableStateFlow<ApkBuildResult?>(null)
    val latestApkBuildResult: StateFlow<ApkBuildResult?> = _latestApkBuildResult.asStateFlow()

    // GitHub Hub State
    private val _localRepos = MutableStateFlow<List<File>>(emptyList())
    val localRepos: StateFlow<List<File>> = _localRepos.asStateFlow()

    private val _gitConsoleOutput = MutableStateFlow("端侧 JGit + GitHub Release 协同舱已就绪。")
    val gitConsoleOutput: StateFlow<String> = _gitConsoleOutput.asStateFlow()

    // Memory, MCP, HITL & Audit State
    private val _coreBlocks = MutableStateFlow<List<CoreMemoryBlock>>(emptyList())
    val coreBlocks: StateFlow<List<CoreMemoryBlock>> = _coreBlocks.asStateFlow()

    private val _graphTriples = MutableStateFlow<List<TemporalTriple>>(emptyList())
    val graphTriples: StateFlow<List<TemporalTriple>> = _graphTriples.asStateFlow()

    private val _skills = MutableStateFlow<List<ProceduralSkill>>(emptyList())
    val skills: StateFlow<List<ProceduralSkill>> = _skills.asStateFlow()

    private val _memorySearchHits = MutableStateFlow<List<HybridMemoryHit>>(emptyList())
    val memorySearchHits: StateFlow<List<HybridMemoryHit>> = _memorySearchHits.asStateFlow()

    private val _semanticChunks = MutableStateFlow<List<com.pocketforge.core.memory.SemanticChunkRecord>>(emptyList())
    val semanticChunks: StateFlow<List<com.pocketforge.core.memory.SemanticChunkRecord>> = _semanticChunks.asStateFlow()

    private val _dreamJournal = MutableStateFlow<List<com.pocketforge.core.memory.DreamJournalEntry>>(emptyList())
    val dreamJournal: StateFlow<List<com.pocketforge.core.memory.DreamJournalEntry>> = _dreamJournal.asStateFlow()

    private val _isDreaming = MutableStateFlow(false)
    val isDreaming: StateFlow<Boolean> = _isDreaming.asStateFlow()

    private val _auditLogs = MutableStateFlow<List<SecurityAuditLogRecord>>(emptyList())
    val auditLogs: StateFlow<List<SecurityAuditLogRecord>> = _auditLogs.asStateFlow()

    private val _mcpServers = MutableStateFlow(
        listOf(
            McpServerEndpoint("mcp_gh", "GitHub Enterprise MCP", "https://api.githubcopilot.com/mcp/", "Streamable HTTP", 14, true),
            McpServerEndpoint("mcp_sqlite", "On-Device SQLite Analytics MCP", "local://sqlite-bridge", "Local Bridge", 6, true)
        )
    )
    val mcpServers: StateFlow<List<McpServerEndpoint>> = _mcpServers.asStateFlow()

    val mcpServerStatuses: StateFlow<List<com.pocketforge.core.runtime.McpServerStatus>> =
        container.mcpClientManager.statusesFlow
    private val _isSyncingMcp = MutableStateFlow(false)
    val isSyncingMcp: StateFlow<Boolean> = _isSyncingMcp.asStateFlow()

    private val _onlineMcpCatalog = MutableStateFlow<List<com.pocketforge.core.runtime.McpStoreItem>>(emptyList())
    val onlineMcpCatalog: StateFlow<List<com.pocketforge.core.runtime.McpStoreItem>> = _onlineMcpCatalog.asStateFlow()
    private val _onlineMcpNextCursor = MutableStateFlow<String?>(null)
    val onlineMcpNextCursor: StateFlow<String?> = _onlineMcpNextCursor.asStateFlow()

    private val _onlineSkillCatalog = MutableStateFlow<List<com.pocketforge.core.runtime.SkillStoreItem>>(emptyList())
    val onlineSkillCatalog: StateFlow<List<com.pocketforge.core.runtime.SkillStoreItem>> = _onlineSkillCatalog.asStateFlow()

    private val _onlinePluginCatalog = MutableStateFlow<List<com.pocketforge.core.runtime.PluginBundleItem>>(emptyList())
    val onlinePluginCatalog: StateFlow<List<com.pocketforge.core.runtime.PluginBundleItem>> = _onlinePluginCatalog.asStateFlow()

    private val _storeFeedUrls = MutableStateFlow<List<String>>(loadSavedStoreFeedUrls())
    val storeFeedUrls: StateFlow<List<String>> = _storeFeedUrls.asStateFlow()

    private val _isLoadingOnlineStore = MutableStateFlow(false)
    val isLoadingOnlineStore: StateFlow<Boolean> = _isLoadingOnlineStore.asStateFlow()
    private val _storeSourceSummary = MutableStateFlow("正在准备在线扩展源…")
    val storeSourceSummary: StateFlow<String> = _storeSourceSummary.asStateFlow()
    private val _storeStatusBanner = MutableStateFlow("")
    val storeStatusBanner: StateFlow<String> = _storeStatusBanner.asStateFlow()

    private val _storeSkillPreviewCache = MutableStateFlow<Map<String, String>>(emptyMap())
    val storeSkillPreviewCache: StateFlow<Map<String, String>> = _storeSkillPreviewCache.asStateFlow()
    private val _loadingSkillPreviewId = MutableStateFlow<String?>(null)
    val loadingSkillPreviewId: StateFlow<String?> = _loadingSkillPreviewId.asStateFlow()

    private val _storeTranslationCache = MutableStateFlow<Map<String, String>>(emptyMap())
    val storeTranslationCache: StateFlow<Map<String, String>> = _storeTranslationCache.asStateFlow()
    private val _translatingStoreItemKey = MutableStateFlow<String?>(null)
    val translatingStoreItemKey: StateFlow<String?> = _translatingStoreItemKey.asStateFlow()
    private val _storeCardChineseSummaries = MutableStateFlow<Map<String, String>>(emptyMap())
    val storeCardChineseSummaries: StateFlow<Map<String, String>> = _storeCardChineseSummaries.asStateFlow()
    private val _storeCardChineseTitles = MutableStateFlow<Map<String, String>>(emptyMap())
    val storeCardChineseTitles: StateFlow<Map<String, String>> = _storeCardChineseTitles.asStateFlow()
    private val _isTranslatingStoreList = MutableStateFlow(false)
    val isTranslatingStoreList: StateFlow<Boolean> = _isTranslatingStoreList.asStateFlow()

    val automationRulesFlow: StateFlow<List<com.pocketforge.core.runtime.AutomationRule>> =
        container.automationStore.rulesFlow

    private val _embeddingStatusMessage = MutableStateFlow(
        if (container.cloudEmbeddingClient.isConfigured()) {
            "已启用云端语义向量 (${container.cloudEmbeddingClient.currentModel()})"
        } else {
            "当前使用本地离线 256 维向量 · 可填入 NVIDIA_API_KEY 升级真实语义检索"
        }
    )
    val embeddingStatusMessage: StateFlow<String> = _embeddingStatusMessage.asStateFlow()
    private val _isTestingEmbedding = MutableStateFlow(false)
    val isTestingEmbedding: StateFlow<Boolean> = _isTestingEmbedding.asStateFlow()

    fun currentEmbeddingEndpoint(): String = container.cloudEmbeddingClient.currentEndpoint()
    fun currentEmbeddingModel(): String = container.cloudEmbeddingClient.currentModel()

    fun saveAndTestEmbeddingConfig(endpointUrl: String, modelId: String, apiKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _isTestingEmbedding.value = true
            try {
                if (endpointUrl.isNotBlank()) container.vault.putSecret(SecureVault.KEY_EMBEDDING_BASE_URL, endpointUrl.trim())
                if (modelId.isNotBlank()) container.vault.putSecret(SecureVault.KEY_EMBEDDING_MODEL, modelId.trim())
                if (apiKey.isNotBlank()) container.vault.putSecret(SecureVault.KEY_EMBEDDING_API_KEY, apiKey.trim())
                val (ok, msg) = container.cloudEmbeddingClient.testConnection()
                _embeddingStatusMessage.value = if (ok) "✅ $msg" else "⚠️ $msg"
            } finally {
                _isTestingEmbedding.value = false
            }
        }
    }

    fun reindexMemoryWithCloudEmbedding() {
        viewModelScope.launch(Dispatchers.IO) {
            _isTestingEmbedding.value = true
            _embeddingStatusMessage.value = "正在用云端语义模型重建历史记忆向量…"
            try {
                val (upgraded, total) = container.memoryEngine.reindexAllChunksWithCloudEmbedding()
                _embeddingStatusMessage.value = "✅ 已完成历史记忆向量升级：$upgraded / $total 条"
            } catch (e: Throwable) {
                _embeddingStatusMessage.value = "⚠️ 重建失败：${e.message?.take(90)}"
            } finally {
                _isTestingEmbedding.value = false
            }
        }
    }

    private val _hitlPolicies = MutableStateFlow(loadSavedHitlPolicies())
    val hitlPolicies: StateFlow<List<HitlPolicyRule>> = _hitlPolicies.asStateFlow()

    private val _docActionToast = MutableStateFlow("")
    val docActionToast: StateFlow<String> = _docActionToast.asStateFlow()

    private val _mediaConsoleOutput = MutableStateFlow("选择本地图片或视频即可执行离线中英 OCR 或 Media3 硬件剪辑。")
    val mediaConsoleOutput: StateFlow<String> = _mediaConsoleOutput.asStateFlow()

    // Core Runtime & Engine Flows
    val uiMessages = container.agentLoop.uiMessages
    val liveLoopState = container.agentLoop.liveState
    val sessionsFlow = container.agentLoop.sessionsFlow
    val busySessionIds = container.agentLoop.busySessionIds
    val contextConfigFlow = container.agentLoop.contextConfigFlow
    val contextBreakdownFlow = container.agentLoop.contextBreakdownFlow
    val guardrailConfigFlow = container.agentLoop.guardrailConfigFlow

    val globalStorageFlow = container.sandboxGc.globalStorageFlow
    val gcRulesFlow = container.sandboxGc.rulesFlow
    val phantomScreenFlow = container.phantomVirtualEngine.stateFlow
    val phantomFrameFlow = container.phantomVirtualEngine.latestFrameFlow
    val remoteHubFlow = container.remoteDeviceHub.stateFlow
    val remoteFrameFlow = container.remoteDeviceHub.remoteFrameFlow

    fun savedRemoteHubUrl(): String = container.remoteDeviceHub.savedRelayUrl()
    fun savedRemoteHubToken(): String = container.remoteDeviceHub.savedToken()

    fun connectRemoteHub(url: String, token: String) {
        container.remoteDeviceHub.connect(url, token)
    }

    fun disconnectRemoteHub() {
        container.remoteDeviceHub.disconnect()
        showToastMessage("已断开多端互联中枢")
    }

    fun selectVirtualScreenSource(nodeId: String?) {
        container.remoteDeviceHub.selectScreenSource(nodeId)
        if (nodeId != null) {
            setVirtualPipMode(com.pocketforge.capabilities.guiautomator.VirtualPipMode.MINI_WINDOW)
        }
        syncRemoteStreamVisibility()
    }

    private fun syncRemoteStreamVisibility() {
        val pipVisible = container.phantomVirtualEngine.stateFlow.value.pipMode ==
            com.pocketforge.capabilities.guiautomator.VirtualPipMode.MINI_WINDOW
        val cockpitOpen = _activeModal.value == CommercialModalType.VIRTUAL_COCKPIT
        container.remoteDeviceHub.setScreenSurfaceVisible(pipVisible || cockpitOpen)
    }

    fun sendRemoteDesktopClick(nodeId: String, normX: Float, normY: Float, clicks: Int = 1, button: String = "left") {
        container.remoteDeviceHub.sendQuickClick(nodeId, normX, normY, button = button, clicks = clicks)
    }

    fun sendRemoteDesktopScroll(nodeId: String, amount: Int, normX: Float? = null, normY: Float? = null) {
        container.remoteDeviceHub.sendQuickScroll(nodeId, amount, normX, normY)
    }

    fun sendRemoteDesktopMouse(nodeId: String, action: String, normX: Float, normY: Float) {
        container.remoteDeviceHub.sendQuickMouseEvent(nodeId, action, normX, normY)
    }

    fun sendRemoteDesktopRelativeMove(nodeId: String, dx: Int, dy: Int) {
        container.remoteDeviceHub.sendQuickMouseRelative(nodeId, dx, dy)
    }

    fun sendRemoteDesktopCurrentClick(nodeId: String, button: String = "left", clicks: Int = 1) {
        container.remoteDeviceHub.sendQuickCurrentClick(nodeId, button, clicks)
    }

    fun cycleRemoteStreamQuality() {
        val cur = container.remoteDeviceHub.stateFlow.value.streamQuality
        val next = when (cur) {
            "smooth" -> "hd"
            "hd" -> "ultra"
            else -> "smooth"
        }
        container.remoteDeviceHub.setStreamQuality(next)
        val label = when (next) {
            "smooth" -> "流畅 720p60"
            "ultra" -> "超清 1080p60"
            else -> "高清 1080p"
        }
        showToastMessage("已切换画质：$label")
    }

    fun attachRemoteH264Surface(surface: android.view.Surface, width: Int, height: Int) {
        container.remoteDeviceHub.attachH264Surface(surface, width, height)
    }

    fun detachRemoteH264Surface() {
        container.remoteDeviceHub.detachH264Surface()
    }

    fun sendRemoteDesktopType(nodeId: String, text: String, pressEnter: Boolean = false) {
        container.remoteDeviceHub.sendQuickType(nodeId, text, pressEnter)
    }

    fun sendRemoteDesktopHotkey(nodeId: String, keys: List<String>) {
        container.remoteDeviceHub.sendQuickHotkey(nodeId, keys)
    }
    val browserTabsFlow = container.browserManager.tabsFlow
    val browserActiveTabFlow = container.browserManager.activeTabIndex
    val savedCookieDomainsFlow = container.browserManager.savedCookieDomains
    val webExpertsFlow = container.webExpertEngine.expertsFlow
    val activeWebExpertTaskFlow = container.webExpertEngine.activeTaskFlow
    val activeWebExpertWebViewFlow = container.webExpertEngine.activeWebViewFlow
    val webExpertNetworkHealthFlow = container.webExpertEngine.networkHealthFlow

    val buildLogs = container.apkBuildEngine.buildLogs
    val crashEvents = TargetCrashRegistry.events
    val memoryStats = container.memoryEngine.statsFlow
    val usageSnapshot = container.llmClient.usageMeter.snapshot
    val accessibilityInstance = PocketAccessibilityService.instanceFlow
    val shizukuStatusFlow: StateFlow<ShizukuBridgeStatus> = ShizukuPrivilegeBridge.statusFlow
    val wirelessAdbFlow: StateFlow<WirelessAdbState> = WirelessAdbPrivilegeEngine.stateFlow
    private val _shizukuAutoAuth = MutableStateFlow(
        (container.vault.getSecret(SecureVault.KEY_SHIZUKU_AUTO_AUTH) ?: "true").toBooleanStrictOrNull() ?: true
    )
    val shizukuAutoAuthFlow: StateFlow<Boolean> = _shizukuAutoAuth.asStateFlow()
    val configuredSecrets = container.vault.configuredKeysFlow

    init {
        container.agentLoop.hitlPolicyResolver = ::resolveHitlPolicyForTool
        ShizukuPrivilegeBridge.autoRequestEnabled = _shizukuAutoAuth.value
        ShizukuPrivilegeBridge.refreshStatus(allowAutoPrompt = false)
        container.vault.getSecret(SecureVault.KEY_GUARDRAIL_CONFIG)?.let { savedJson ->
            runCatching { spacesJson.decodeFromString<LoopGuardrailConfig>(savedJson) }.getOrNull()?.let { savedCfg ->
                container.agentLoop.updateGuardrailConfig(savedCfg)
            }
        }
        container.vault.getSecret(SecureVault.KEY_CONTEXT_CONFIG)?.let { savedJson ->
            runCatching { spacesJson.decodeFromString<ContextCompactionConfig>(savedJson) }.getOrNull()?.let { savedCfg ->
                container.agentLoop.updateContextConfig(savedCfg)
            }
        }
        refreshAllWorkspaces()
        // Keep the foreground service only while at least one session runtime is
        // executing. Background Space/session jobs may outlive the visible chat.
        viewModelScope.launch {
            while (true) {
                delay(1_500)
                if (!container.agentLoop.hasRunningJobs()) {
                    AgentForegroundService.stop(container.appContext)
                }
            }
        }
    }

    fun showToastMessage(msg: String) {
        viewModelScope.launch {
            _uiToast.value = msg
            delay(3400)
            if (_uiToast.value == msg) _uiToast.value = ""
        }
    }

    private fun loadInitialSpaces(): List<MuseSpaceRecord> {
        val rawV3 = container.vault.getSecret("muse_user_spaces_v3")
        if (rawV3 != null) {
            return runCatching { spacesJson.decodeFromString<List<MuseSpaceRecord>>(rawV3) }
                .getOrDefault(emptyList())
                .filter { it.isCustom }
        }
        // Migrate only user-created custom Spaces from v2, stripping all built-in tool tabs
        val rawV2 = container.vault.getSecret("muse_spaces_json_v2").orEmpty()
        val migrated = if (rawV2.isBlank()) emptyList() else {
            runCatching { spacesJson.decodeFromString<List<MuseSpaceRecord>>(rawV2) }
                .getOrDefault(emptyList())
                .filter { it.isCustom }
        }
        persistSpaces(migrated)
        return migrated
    }

    private fun persistSpaces(list: List<MuseSpaceRecord>) {
        val customsOnly = list.filter { it.isCustom }
        val encoded = runCatching { spacesJson.encodeToString(customsOnly) }.getOrDefault("[]")
        container.vault.putSecret("muse_user_spaces_v3", encoded)
    }

    fun openTrustSettings() {
        _settingsOpen.value = true
        _fullscreenSub.value = FullscreenSubScreen.NONE
        refreshAllWorkspaces()
    }

    fun closeTrustSettings() {
        _settingsOpen.value = false
    }

    /**
     * Pure Muse Space Navigation:
     * - Consistently enters `spaceId` from ANY entry point (top ribbon, sidebar, Spaces Hub).
     * - Saves `lastMainChatSessionId` when leaving Main Chat, switches `DurableAgentLoop` into
     *   the Space's own isolated `boundSessionId`, and restores `lastMainChatSessionId` on return!
     */
    fun openSpace(spaceId: String?) {
        _settingsOpen.value = false
        _fullscreenSub.value = FullscreenSubScreen.NONE
        _spaceBoardOpen.value = false

        if (spaceId == null) {
            _activeSpaceId.value = null
            _selectedTab.value = 0
            // Prefer the remembered main-chat session. After a process restart the
            // in-memory id is null, so fall back to the latest non-Space session.
            val remembered = lastMainChatSessionId?.let { sid ->
                sessionsFlow.value.firstOrNull { it.sessionId == sid }
                    ?.takeIf { !it.groupTag.startsWith("space:") }
            }
            val fallback = sessionsFlow.value.firstOrNull {
                !it.archived &&
                    !it.groupTag.startsWith("space:") &&
                    !it.sessionId.startsWith("sess_builtin_")
            }
            val restoreSid = (remembered ?: fallback)?.sessionId
            if (!restoreSid.isNullOrBlank()) {
                lastMainChatSessionId = restoreSid
                container.agentLoop.switchSession(restoreSid)
            } else {
                createNewSession()
            }
            refreshAllWorkspaces()
            return
        }

        val currentSid = liveLoopState.value.sessionId
        if (_activeSpaceId.value == null &&
            currentSid != "sess_idle" &&
            !currentSid.startsWith("sess_sp_") &&
            !currentSid.startsWith("sess_builtin_")
        ) {
            lastMainChatSessionId = currentSid
        }

        val targetSpace = _spacesFlow.value.find { it.id == spaceId }
        _activeSpaceId.value = spaceId
        _selectedTab.value = if (spaceId == "space_memory") 2 else 1

        if (targetSpace != null) {
            container.agentLoop.activateOrCreateSpaceSession(
                spaceId = targetSpace.id,
                spaceTitle = targetSpace.title,
                preferredSessionId = targetSpace.boundSessionId
            ) { readySid ->
                if (targetSpace.boundSessionId != readySid) {
                    val updated = _spacesFlow.value.map {
                        if (it.id == targetSpace.id) it.copy(boundSessionId = readySid) else it
                    }
                    _spacesFlow.value = updated
                    persistSpaces(updated)
                }
                refreshStorageScan()
            }
        }
        refreshAllWorkspaces()
    }

    fun openSpaceBoard() {
        _spaceBoardOpen.value = true
    }

    fun closeSpaceBoard() {
        _spaceBoardOpen.value = false
    }

    fun toggleSpaceBoard() {
        _spaceBoardOpen.value = !_spaceBoardOpen.value
    }

    fun togglePinSpace(spaceId: String) {
        val updated = _spacesFlow.value.map {
            if (it.id == spaceId) it.copy(pinned = !it.pinned) else it
        }
        _spacesFlow.value = updated
        persistSpaces(updated)
    }

    fun openBlankCreateSpaceSheet() {
        _pendingSpaceDraft.value = PendingSpaceDraft()
        _activeModal.value = CommercialModalType.CREATE_SPACE_SHEET
    }

    fun openCreateSpaceFromTurn(markdownBody: String, filePaths: List<String>) {
        val cleanLines = markdownBody.lines().map { it.trim() }.filter { it.isNotBlank() }
        val guessedTitle = cleanLines.firstOrNull()
            ?.replace(Regex("^[#*>`\\-•\\d.\\s]+"), "")
            ?.take(14)
            ?.ifBlank { "对话沉淀空间" } ?: "对话沉淀空间"

        val extractedBullets = cleanLines
            .filter { it.startsWith("- ") || it.startsWith("* ") || it.startsWith("• ") || Regex("^\\d+\\.\\s+").containsMatchIn(it) }
            .map { it.replace(Regex("^([\\-*•]|\\d+\\.)\\s+"), "").replace("**", "").take(48) }
            .filter { it.isNotBlank() }
            .take(6)

        _pendingSpaceDraft.value = PendingSpaceDraft(
            title = guessedTitle,
            subtitle = "由对话流一键沉淀的独立专属空间",
            systemGoal = "围绕「$guessedTitle」持续跟进任务、整理产物并迭代工作台。",
            checklistLines = extractedBullets.joinToString("\n"),
            sourceFilePaths = filePaths
        )
        _activeModal.value = CommercialModalType.CREATE_SPACE_SHEET
    }

    fun createCustomSpace(
        title: String,
        subtitle: String,
        systemGoal: String,
        checklistLines: String = "",
        sourceFilePaths: List<String> = emptyList()
    ) {
        val cleanGoal = systemGoal.trim().ifBlank { title.trim() }.ifBlank { "协助跟进日常任务与整理产出" }
        val cleanTitle = title.trim().ifBlank { inferSpaceTitleFromSentence(cleanGoal) }
        val cleanSub = subtitle.trim().ifBlank { cleanGoal.take(32) }
        val id = "custom_${System.currentTimeMillis() % 100000}"
        val dedicatedSid = "sess_sp_${id.takeLast(6)}"

        // Synthesize interactive checklist items (from user lines or smart decomposition of goal)
        val parsedChecks = checklistLines.lines()
            .map { it.trim().removePrefix("-").removePrefix("•").trim() }
            .filter { it.isNotBlank() }
            .map { SpaceCheckItem(text = it, done = false) }
            .ifEmpty { synthesizeSmartChecklist(cleanTitle, cleanGoal) }

        val quickActs = synthesizeQuickActions(cleanTitle, cleanGoal)

        val record = MuseSpaceRecord(
            id = id,
            title = cleanTitle,
            subtitle = cleanSub,
            category = MuseSpaceCategory.CUSTOM_MINI_APP,
            pinned = true,
            isCustom = true,
            boundSessionId = dedicatedSid,
            systemGoal = cleanGoal,
            checklist = parsedChecks,
            quickActions = quickActs
        )

        // Copy any source deliverables from conversation into this Space's isolated sandbox directory
        if (sourceFilePaths.isNotEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
                sourceFilePaths.forEach { path ->
                    val src = File(path)
                    if (src.exists()) {
                        container.sandboxGc.registerSessionDeliverableCopy(dedicatedSid, src)
                    }
                }
                refreshStorageScan()
            }
        }

        val updated = _spacesFlow.value + record
        _spacesFlow.value = updated
        persistSpaces(updated)
        _pendingSpaceDraft.value = PendingSpaceDraft()
        _activeModal.value = CommercialModalType.NONE
        openSpace(id)
        showToastMessage("已创建独立空间「$cleanTitle」")
    }

    private fun synthesizeSmartChecklist(title: String, goal: String): List<SpaceCheckItem> {
        val combined = "$title $goal"
        return when {
            "编译" in combined || "APK" in combined.uppercase() || "构建" in combined -> listOf(
                SpaceCheckItem(text = "检查工程源码与依赖配置"),
                SpaceCheckItem(text = "执行端侧无容器编译与 V3 签名"),
                SpaceCheckItem(text = "投送虚拟副屏完成启动核验")
            )
            "调研" in combined || "报告" in combined || "检索" in combined -> listOf(
                SpaceCheckItem(text = "采集多信源网页核心数据"),
                SpaceCheckItem(text = "交叉比对提炼关键结论"),
                SpaceCheckItem(text = "排版导出 PDF / Word 报告")
            )
            else -> listOf(
                SpaceCheckItem(text = "明确「$title」首阶段目标"),
                SpaceCheckItem(text = "让 Muse 执行核心自动化步骤"),
                SpaceCheckItem(text = "归档空间专属产出物")
            )
        }
    }

    private fun synthesizeQuickActions(title: String, goal: String): List<SpaceQuickAction> {
        return listOf(
            SpaceQuickAction(label = "按空间目标执行", prompt = goal),
            SpaceQuickAction(label = "汇报当前进度", prompt = "请结合「$title」空间的待办清单与已有文件，汇报当前进度并给出下一步建议。"),
            SpaceQuickAction(label = "导出阶段总结", prompt = "请将「$title」空间的成果整理并导出为一份结构化文档。")
        )
    }

    fun toggleSpaceCheckItem(spaceId: String, itemId: String) {
        val updated = _spacesFlow.value.map { sp ->
            if (sp.id != spaceId) sp else sp.copy(
                checklist = sp.checklist.map { if (it.id == itemId) it.copy(done = !it.done) else it }
            )
        }
        _spacesFlow.value = updated
        persistSpaces(updated)
    }

    fun addSpaceCheckItem(spaceId: String, text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        val updated = _spacesFlow.value.map { sp ->
            if (sp.id != spaceId) sp else sp.copy(
                checklist = sp.checklist + SpaceCheckItem(text = clean, done = false)
            )
        }
        _spacesFlow.value = updated
        persistSpaces(updated)
    }

    fun removeSpaceCheckItem(spaceId: String, itemId: String) {
        val updated = _spacesFlow.value.map { sp ->
            if (sp.id != spaceId) sp else sp.copy(
                checklist = sp.checklist.filterNot { it.id == itemId }
            )
        }
        _spacesFlow.value = updated
        persistSpaces(updated)
    }

    fun updateSpaceNotes(spaceId: String, notes: String) {
        val updated = _spacesFlow.value.map { sp ->
            if (sp.id != spaceId) sp else sp.copy(notes = notes)
        }
        _spacesFlow.value = updated
        persistSpaces(updated)
    }

    fun sendPromptInSpace(context: Context, space: MuseSpaceRecord, rawPrompt: String) {
        val clean = rawPrompt.trim()
        if (clean.isBlank() && _pendingAttachments.value.isEmpty()) return
        container.agentLoop.activateOrCreateSpaceSession(
            spaceId = space.id,
            spaceTitle = space.title,
            preferredSessionId = space.boundSessionId
        ) {
            val contextualPrompt = if (space.isCustom && space.systemGoal.isNotBlank() && uiMessages.value.isEmpty()) {
                "[所属空间：${space.title} | 空间背景：${space.systemGoal}]\n$clean"
            } else {
                clean
            }
            sendPrompt(context, contextualPrompt)
        }
    }

    fun deleteCustomSpace(spaceId: String) {
        val target = _spacesFlow.value.find { it.id == spaceId && it.isCustom }
        val updated = _spacesFlow.value.filterNot { it.id == spaceId && it.isCustom }
        _spacesFlow.value = updated
        persistSpaces(updated)
        if (target != null && target.boundSessionId.isNotBlank()) {
            container.agentLoop.deleteSessionWithMode(target.boundSessionId, SessionDeleteMode.SMART_CLEAN) {}
        }
        if (_activeSpaceId.value == spaceId) openSpace(null)
    }

    fun setThemeMode(mode: MuseThemeMode) {
        _themeMode.value = mode
        container.vault.putSecret(SecureVault.KEY_THEME_MODE, mode.name)
    }

    private fun inferSpaceTitleFromSentence(sentence: String): String {
        val stripped = sentence
            .replace(Regex("^(请|帮我|我想|创建一个|建一个|做一个|用来|围绕|关于|跟进|管理)+"), "")
            .replace(Regex("(的专属空间|的空间|看板|工作台|追踪器)+$"), "")
            .trim()
        return if (stripped.isNotBlank()) stripped.take(10) else "我的专属空间"
    }

    fun cycleThemeMode() {
        val next = if (com.pocketforge.agent.ui.design.V5Tokens.isDark) MuseThemeMode.LIGHT else MuseThemeMode.DARK
        setThemeMode(next)
        showToastMessage("已切换为${next.label}")
    }

    fun toggleMessageReaction(msgId: String, reactionLabel: String) {
        val cur = _messageReactions.value.toMutableMap()
        if (cur[msgId] == reactionLabel) cur.remove(msgId) else cur[msgId] = reactionLabel
        _messageReactions.value = cur
    }

    fun navigateTab(index: Int) {
        _selectedTab.value = index
        when (index) {
            0 -> openSpace(null)
            1 -> openFullscreenSub(FullscreenSubScreen.ARTIFACT_GALLERY)
            2 -> openFullscreenSub(FullscreenSubScreen.MEMORY_HUB)
            else -> openTrustSettings()
        }
    }

    fun openFullscreenSub(sub: FullscreenSubScreen) {
        _fullscreenSub.value = sub
        refreshAllWorkspaces()
    }

    fun openModal(modal: CommercialModalType) {
        if (modal == CommercialModalType.LIVE_BROWSER) {
            _activeModal.value = CommercialModalType.NONE
            openFullscreenSub(FullscreenSubScreen.WEB_EXPERTS)
            return
        }
        _activeModal.value = modal
        if (modal == CommercialModalType.SESSION_FILES) refreshStorageScan()
        syncRemoteStreamVisibility()
    }

    fun closeModal() {
        _activeModal.value = CommercialModalType.NONE
        syncRemoteStreamVisibility()
    }

    fun openFilePreview(absolutePath: String) {
        _activeModal.value = CommercialModalType.NONE
        _previewingFilePath.value = absolutePath
    }

    fun closeFilePreview() {
        _previewingFilePath.value = null
    }

    fun cycleUiScaleFactor() {
        val presets = listOf(0.76f, 0.82f, 0.88f, 0.94f, 1.0f)
        val cur = _uiScaleFactor.value
        val curIdx = presets.indexOfFirst { kotlin.math.abs(it - cur) < 0.03f }
        val next = presets[(curIdx + 1) % presets.size]
        setUiScaleFactor(next)
    }

    fun setUiScaleFactor(scale: Float) {
        val safe = scale.coerceIn(0.68f, 1.15f)
        _uiScaleFactor.value = safe
        container.vault.putSecret(SecureVault.KEY_UI_SCALE_FACTOR, safe.toString())
        showToastMessage("显示比例已调整为 ${(safe * 100).toInt()}%")
    }

    fun runDirectFileOcr(file: File, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val txt = runCatching { container.mediaEngine.runOfflineChineseOcr(file) }
                .getOrElse { "OCR 提取异常: ${it.message}" }
            onResult(txt)
        }
    }

    fun toggleLeftDrawer(open: Boolean) {
        _leftDrawerOpen.value = open
        if (open) refreshStorageScan()
    }

    fun updateSessionSearch(q: String) {
        _sessionSearchQuery.value = q
    }

    fun updateSessionGroupFilter(group: String) {
        _sessionGroupFilter.value = group
    }

    fun consumeInjectedDraft(): String {
        val v = _injectedPromptDraft.value
        _injectedPromptDraft.value = ""
        return v
    }

    fun injectMemoryNodeToStage(label: String, text: String) {
        _injectedPromptDraft.value = "[引用记忆: $label] $text："
        openSpace(null)
        showToastMessage("已将记忆「$label」带回主对话")
    }

    // -------------------- Session Lifecycle & Sandbox GC --------------------

    fun createNewSession(title: String? = null, groupTag: String = "apk") {
        _leftDrawerOpen.value = false
        _settingsOpen.value = false
        _activeSpaceId.value = null
        _selectedTab.value = 0
        _fullscreenSub.value = FullscreenSubScreen.NONE
        container.agentLoop.startNewSession(title, groupTag)
        viewModelScope.launch {
            delay(80)
            lastMainChatSessionId = liveLoopState.value.sessionId
        }
        showToastMessage("已开启新对话")
    }

    fun switchSession(sessionId: String) {
        lastMainChatSessionId = sessionId
        _leftDrawerOpen.value = false
        _settingsOpen.value = false
        _activeSpaceId.value = null
        _selectedTab.value = 0
        _fullscreenSub.value = FullscreenSubScreen.NONE
        container.agentLoop.switchSession(sessionId)
    }

    fun togglePinSession(sessionId: String) = container.agentLoop.togglePinSession(sessionId)

    fun toggleArchiveSession(sessionId: String) {
        container.agentLoop.toggleArchiveSession(sessionId)
        showToastMessage("已更新会话归档状态")
    }

    fun renameSessionQuick(sessionId: String, currentTitle: String) {
        val next = if (currentTitle.startsWith("[星标] ")) currentTitle.removePrefix("[星标] ") else "[星标] $currentTitle"
        container.agentLoop.renameSession(sessionId, next)
        showToastMessage("已重命名会话：$next")
    }

    fun promptDeleteSession(sessionId: String) {
        _pendingDeleteSessionId.value = sessionId
        _leftDrawerOpen.value = false
        _activeModal.value = CommercialModalType.DELETE_SESSION_CONFIRM
    }

    fun executeDeleteSession(mode: SessionDeleteMode) {
        val sid = _pendingDeleteSessionId.value ?: return
        _activeModal.value = CommercialModalType.NONE
        container.agentLoop.deleteSessionWithMode(sid, mode) { freedBytes ->
            val mb = String.format("%.2f", freedBytes / (1024.0 * 1024.0))
            val msg = when (mode) {
                SessionDeleteMode.SMART_CLEAN -> "已智能清理会话过程残留 ($mb MB)，正式产物已归档保留"
                SessionDeleteMode.SHRED_ALL -> "已彻底粉碎会话及伴生沙盒目录 ($mb MB)"
                SessionDeleteMode.KEEP_ALL_FILES -> "已仅删除对话记录，原沙盒文件保留"
            }
            showToastMessage(msg)
            refreshStorageScan()
        }
    }

    fun toggleMessagePin(msgId: String) {
        container.agentLoop.toggleMessagePinInContext(msgId)
        showToastMessage("已切换该轮消息上下文锁定保护")
    }

    fun toggleMessageExclude(msgId: String) {
        container.agentLoop.toggleMessageExcludeFromContext(msgId)
        showToastMessage("已切换该轮消息上下文省流状态")
    }

    fun forkFromMessage(index: Int) {
        container.agentLoop.forkSessionFromMessageIndex(index)
        showToastMessage("⑂ 已从第 ${index + 1} 步分叉创建新会话与克隆沙盒")
    }

    fun rewindToMessage(index: Int) {
        container.agentLoop.rewindSessionToMessageIndex(index)
        showToastMessage("↺ 已回滚至第 ${index + 1} 步检查点并清理后续临时缓存")
    }

    fun updateContextConfig(cfg: ContextCompactionConfig) {
        container.agentLoop.updateContextConfig(cfg)
        runCatching { spacesJson.encodeToString(cfg) }.getOrNull()?.let { encoded ->
            container.vault.putSecret(SecureVault.KEY_CONTEXT_CONFIG, encoded)
        }
    }

    fun compactCurrentSessionNow() {
        viewModelScope.launch {
            val report = container.agentLoop.compactCurrentSessionNow()
            showToastMessage(report)
            refreshAllWorkspaces()
        }
    }

    fun updateGuardrails(cfg: LoopGuardrailConfig) {
        container.agentLoop.updateGuardrailConfig(cfg)
        runCatching { spacesJson.encodeToString(cfg) }.getOrNull()?.let { encoded ->
            container.vault.putSecret(SecureVault.KEY_GUARDRAIL_CONFIG, encoded)
        }
        val label = if (cfg.maxTaskTokenBudget <= 0) "无限制" else "${cfg.maxTaskTokenBudget / 1000}K"
        showToastMessage("单任务算力护栏已设为：$label")
    }

    fun cleanCurrentSessionResiduals() {
        viewModelScope.launch(Dispatchers.IO) {
            val sid = liveLoopState.value.sessionId
            val freed = container.sandboxGc.cleanSessionResiduals(sid)
            refreshStorageScan()
            showToastMessage("已清空当前会话过程残留 (${String.format("%.2f", freed / 1048576.0)} MB)，正式产物完好保留")
        }
    }

    fun purgeAllResidualsGlobal() {
        viewModelScope.launch(Dispatchers.IO) {
            val ids = sessionsFlow.value.map { it.sessionId }.toSet()
            val freed = container.sandboxGc.purgeAllResidualsAndOrphans(ids)
            container.memoryEngine.recordSecurityAudit("沙盒GC清理", "全局清理过程残留与孤儿碎片 ${freed / 1024} KB")
            refreshAllWorkspaces()
            showToastMessage("全局残留清理完成 (${String.format("%.2f", freed / 1048576.0)} MB)")
        }
    }

    fun deleteSingleSandboxFile(path: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.sandboxGc.deleteSingleFile(path)
            refreshStorageScan()
        }
    }

    fun updateGcRules(rules: GcLifecycleRules) {
        container.sandboxGc.updateRules(rules)
    }

    fun exportEncryptedBackup() {
        viewModelScope.launch(Dispatchers.IO) {
            val meta = """{"sessions":${sessionsFlow.value.size},"models":${catalogModelsFlow.value.size},"ts":${System.currentTimeMillis()}}"""
            val out = container.sandboxGc.exportEncryptedBackupArchive(meta)
            container.memoryEngine.recordSecurityAudit("加密备份", "导出 AES-256 备份包 ${out.name}")
            refreshAllWorkspaces()
            showToastMessage("已导出加密备份包: ${out.name}")
        }
    }

    fun refreshStorageScan() {
        viewModelScope.launch(Dispatchers.IO) {
            val ids = sessionsFlow.value.map { it.sessionId }.toSet()
            container.sandboxGc.scanAllStorage(ids, liveLoopState.value.sessionId)
        }
    }

    // -------------------- Model Provider Sync & 6-Role Router --------------------

    fun selectModelProfile(profile: ModelProfile) {
        _selectedProfile.value = profile
        container.vault.putSecret(SecureVault.KEY_ACTIVE_PROFILE_ID, profile.id)
    }

    fun syncProviderModels(providerId: String) {
        if (_isSyncingModels.value) return
        viewModelScope.launch {
            _isSyncingModels.value = true
            val res = container.catalogService.syncProviderModels(providerId)
            _isSyncingModels.value = false
            when (res) {
                is AppResult.Success -> showToastMessage("已实时拉取并解析 ${res.data} 款模型能力标签")
                is AppResult.Error -> showToastMessage("拉取提示: ${res.message}")
            }
        }
    }

    fun addCustomProvider(name: String, baseUrl: String, apiKey: String) {
        val created = container.catalogService.addCustomProvider(
            name = name,
            baseUrl = baseUrl,
            apiKey = apiKey,
            protocol = ModelProviderType.OPENAI_COMPATIBLE
        )
        showToastMessage("已添加服务商「${created.name}」，可点击拉取 /models")
    }

    fun toggleModelEnabled(profileId: String) = container.catalogService.toggleModelEnabled(profileId)
    fun toggleModelStarred(profileId: String) = container.catalogService.toggleModelStarred(profileId)
    fun updateModelEffort(profileId: String, effort: ReasoningEffort) = container.catalogService.updateModelEffort(profileId, effort)

    fun cycleRoleSlot(role: SubAgentRole, mustVision: Boolean) {
        val chosen = container.catalogService.cycleRoleModel(role, mustVision)
        if (chosen != null) {
            showToastMessage("已将 [${role.title}] 绑定至 ${chosen.name}")
        }
    }

    fun bindRoleModelExplicit(role: SubAgentRole, profile: ModelProfile) {
        container.catalogService.bindRoleToModel(role, profile.id)
        showToastMessage("已将「${role.title}」绑定至 ${profile.name}")
    }

    // -------------------- Phantom Virtual Display & Live Browser --------------------

    fun setVirtualPipMode(mode: VirtualPipMode) {
        container.phantomVirtualEngine.setPipMode(mode)
        syncRemoteStreamVisibility()
    }

    fun setVirtualOrientation(mode: VirtualScreenOrientation) {
        val msg = container.phantomVirtualEngine.setOrientationMode(mode)
        showToastMessage(msg)
    }

    fun launchBuiltApkInVirtualScreen(packageName: String, label: String, apkPath: String? = null) {
        viewModelScope.launch {
            showToastMessage("正在离屏虚拟屏编译挂载「$label」...")
            val res = container.phantomVirtualEngine.launchPackageInVirtualDisplay(
                packageName = packageName,
                displayLabel = label,
                explicitApkFile = apkPath?.let(::File)
            )
            _activeModal.value = CommercialModalType.VIRTUAL_COCKPIT
            showToastMessage(res.lines().firstOrNull()?.take(48) ?: res)
        }
    }

    fun launchProjectInVirtualScreen(projectDir: File) {
        viewModelScope.launch {
            val mf = File(projectDir, "src/main/AndroidManifest.xml")
            val pkg = runCatching {
                Regex("""package\s*=\s*"([^"]+)"""").find(mf.readText())?.groupValues?.getOrNull(1)
            }.getOrNull() ?: "com.pocketforge.${projectDir.name.lowercase()}"
            launchBuiltApkInVirtualScreen(pkg, projectDir.name)
        }
    }

    fun openWebInVirtualScreen(url: String) {
        viewModelScope.launch {
            val res = container.phantomVirtualEngine.launchWebUrlInVirtualDisplay(url, "离屏网页沙盒")
            _activeModal.value = CommercialModalType.VIRTUAL_COCKPIT
            showToastMessage(res)
        }
    }

    fun tapVirtualScreen(x: Int, y: Int, note: String = "触控 ($x, $y)") {
        viewModelScope.launch {
            container.phantomVirtualEngine.injectTapInVirtualDisplay(x, y, note)
        }
    }

    fun swipeVirtualScreen(startX: Int, startY: Int, endX: Int, endY: Int) {
        viewModelScope.launch {
            container.phantomVirtualEngine.injectSwipeInVirtualDisplay(startX, startY, endX, endY)
        }
    }

    fun pressBackInVirtualScreen() {
        viewModelScope.launch {
            container.phantomVirtualEngine.pressBackInVirtualDisplay()
        }
    }

    fun inputTextToVirtualScreen(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            val res = container.phantomVirtualEngine.injectTextInVirtualDisplay(text)
            showToastMessage(res.lines().firstOrNull() ?: res)
        }
    }

    fun triggerVirtualPasswordIntercept() {
        container.phantomVirtualEngine.triggerPasswordPrivacyIntercept("检测到 6 位安全口令框")
        viewModelScope.launch {
            container.memoryEngine.recordSecurityAudit("隐私防窥断流", "虚拟副屏检测到口令框，已硬件级切断 AI 视觉截屏流")
            _auditLogs.value = container.memoryEngine.listSecurityAuditLogs()
        }
        _activeModal.value = CommercialModalType.VIRTUAL_COCKPIT
    }

    fun inputVirtualPinDigit() = container.phantomVirtualEngine.inputHumanTakeoverPinDigit()

    fun resumeVirtualAiAfterPin() {
        container.phantomVirtualEngine.resumeAiControlAfterHumanTakeover()
        showToastMessage("口令安全验证完成，AI 已恢复后台离屏执行")
    }

    fun recordVirtualTrajectoryAsSkill() {
        viewModelScope.launch {
            val hist = phantomScreenFlow.value.actionHistory.ifEmpty { listOf("虚拟副屏启动目标应用", "Set-of-Mark 定位点击验收", "CrashProbe 零异常核验") }
            val id = "phantom-sop-${System.currentTimeMillis() % 10000}"
            container.memoryEngine.saveProceduralSkill(
                ProceduralSkill(
                    id = id,
                    name = "虚拟副屏自动化验收 SOP ($id)",
                    description = "从后台虚拟副屏成功执行轨迹一键固化的标准操作流程",
                    triggers = listOf("虚拟屏", "自测", "导出"),
                    markdownBody = hist.mapIndexed { idx, s -> "${idx + 1}. $s" }.joinToString("\n"),
                    usageCount = 1
                )
            )
            refreshAllWorkspaces()
            showToastMessage("已将虚拟副屏轨迹固化为可复用 SKILL.md")
        }
    }

    fun openBrowserUrl(url: String) {
        container.browserManager.openAndExtractTab(url)
        openFullscreenSub(FullscreenSubScreen.WEB_EXPERTS)
    }

    fun completeBrowserLogin(tabId: String, url: String) {
        container.browserManager.markHumanLoginCompleted(tabId, url)
        showToastMessage("站点加密 Cookie 已存入保险箱，AI 已恢复免密读取")
    }

    fun clearDomainCookie(domain: String) {
        container.browserManager.clearCookiesForDomain(domain)
        showToastMessage("已清除 $domain 授权登录态")
    }

    fun verifyAndSaveWebExpertLogin(
        expertId: String,
        liveUrl: String,
        hasPasswordInput: Boolean,
        hasChatInput: Boolean,
        hasAuthStorage: Boolean
    ) {
        if (hasPasswordInput) {
            showToastMessage("页面仍显示密码登录框，请先完成登录再保存")
            return
        }
        val onLoginUrl = container.webExpertEngine.isLoginPageUrl(liveUrl)
        if (onLoginUrl && !hasChatInput) {
            showToastMessage("当前仍在登录页，请先完成登录进入主界面后再保存")
            return
        }
        val ok = container.webExpertEngine.markLoginCompleted(expertId, liveUrl, forceAllowIfChatReady = hasChatInput || hasAuthStorage)
        if (ok) {
            showToastMessage("已验证并保存登录态，Agent 后续可直接协同调用")
        } else {
            showToastMessage("未检测到有效登录态，请先完成登录")
        }
    }

    fun markWebExpertLoggedIn(expertId: String, currentUrl: String = "") {
        val ok = container.webExpertEngine.markLoginCompleted(expertId, currentUrl)
        if (ok) {
            showToastMessage("已保存该专家网站登录态，Agent 后续可直接协同调用")
        } else {
            showToastMessage("当前仍在登录页，请先完成登录进入主界面后再点击保存")
        }
    }

    fun clearWebExpertLogin(expertId: String) {
        container.webExpertEngine.clearExpertLogin(expertId)
        showToastMessage("已清除该专家网站登录态")
    }

    fun dismissActiveWebExpertTask() {
        container.webExpertEngine.dismissActiveTask()
    }

    fun enterWebExpertHumanTakeover() {
        container.webExpertEngine.enterHumanTakeover()
    }

    fun resumeWebExpertHumanTakeover(aborted: Boolean = false) {
        container.webExpertEngine.resumeAfterHumanTakeover(aborted = aborted)
    }

    fun refreshWebExpertNetworkHealth() {
        viewModelScope.launch(Dispatchers.IO) {
            showToastMessage("正在检测各专家站点网络连通性并预热已登录站点...")
            container.webExpertEngine.probeAllNetworksAndWarmPool(warmLoggedIn = true)
            showToastMessage("网络体检与预热池更新完成")
        }
    }

    fun addCustomWebExpert(name: String, url: String, category: String, capabilities: String) {
        val created = container.webExpertEngine.addCustomExpert(name, url, category, capabilities)
        showToastMessage("已添加 AI 专家：${created.name}")
    }

    fun removeCustomWebExpert(expertId: String) {
        if (container.webExpertEngine.removeCustomExpert(expertId)) {
            showToastMessage("已移除自定义专家")
        }
    }

    fun saveWebExpertCapturedText(expert: com.pocketforge.capabilities.docresearch.WebAiExpert, capturedText: String) {
        if (capturedText.isBlank()) {
            showToastMessage("当前页面未检测到可提取文本")
            return
        }
        val prompt = container.webExpertEngine.activeTaskFlow.value?.prompt.orEmpty()
        val file = container.webExpertEngine.saveCapturedOutput(expert, prompt, capturedText)
        refreshAllWorkspaces()
        showToastMessage("已保存 ${expert.name} 产出至 ${file.name}")
    }

    // -------------------- MCP & HITL Governance --------------------

    fun addSampleMcpServer(name: String, url: String) {
        _mcpServers.value = listOf(
            McpServerEndpoint(
                name = name.ifBlank { "Custom SSE MCP" },
                endpointUrl = url.ifBlank { "https://mcp.example.com/sse" },
                transport = "SSE / HTTP",
                toolCount = 9,
                enabled = true
            )
        ) + _mcpServers.value
        showToastMessage("已挂载外部 MCP 服务并启用懒加载工具集")
    }

    fun toggleMcpServer(id: String) {
        _mcpServers.value = _mcpServers.value.map { if (it.id == id) it.copy(enabled = !it.enabled) else it }
    }

    fun cycleHitlPolicy(id: String) {
        val modes = HitlPolicyMode.entries
        val updated = _hitlPolicies.value.map {
            if (it.id == id) it.copy(mode = modes[(modes.indexOf(it.mode) + 1) % modes.size]) else it
        }
        _hitlPolicies.value = updated
        persistHitlPolicies(updated)
    }

    private fun defaultHitlPolicies(): List<HitlPolicyRule> = listOf(
        HitlPolicyRule("hp_git_force", "Git 强制推送 / 覆盖远端分支", HitlPolicyMode.ASK_EVERY_TIME),
        HitlPolicyRule("hp_ext_del", "清理外部公共存储目录文件", HitlPolicyMode.ASK_EVERY_TIME),
        HitlPolicyRule("hp_vd_apk", "后台虚拟副屏静默安装自编 APK", HitlPolicyMode.AUTO_ALLOW),
        HitlPolicyRule("hp_pay_pin", "虚拟副屏或浏览器涉及口令/支付框", HitlPolicyMode.ASK_EVERY_TIME)
    )

    private fun loadSavedHitlPolicies(): List<HitlPolicyRule> {
        val raw = container.vault.getSecret(SecureVault.KEY_HITL_POLICIES_JSON).orEmpty()
        if (raw.isBlank()) return defaultHitlPolicies()
        return runCatching {
            val saved = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                .decodeFromString<List<HitlPolicyRule>>(raw)
            if (saved.isEmpty()) defaultHitlPolicies() else saved
        }.getOrDefault(defaultHitlPolicies())
    }

    private fun persistHitlPolicies(list: List<HitlPolicyRule>) {
        runCatching {
            val encoded = kotlinx.serialization.json.Json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(HitlPolicyRule.serializer()),
                list
            )
            container.vault.putSecret(SecureVault.KEY_HITL_POLICIES_JSON, encoded)
        }
    }

    private fun resolveHitlPolicyForTool(toolName: String, argsPreview: String): HitlPolicyMode? {
        val rules = _hitlPolicies.value.associateBy { it.id }
        val lowerArgs = argsPreview.lowercase()
        return when {
            toolName == "git_commit_and_push" && lowerArgs.contains("force") -> rules["hp_git_force"]?.mode
            toolName == "privileged_shell_exec" && (lowerArgs.contains("rm ") || lowerArgs.contains("delete")) -> rules["hp_ext_del"]?.mode
            toolName == "apk_install_and_verify" -> rules["hp_vd_apk"]?.mode
            (toolName.startsWith("phantom_virtual_") || toolName.startsWith("gui_")) &&
                (lowerArgs.contains("password") || lowerArgs.contains("pay") || lowerArgs.contains("支付") || lowerArgs.contains("密码")) ->
                rules["hp_pay_pin"]?.mode
            else -> null
        }
    }

    fun triggerHighRiskDemo() {
        container.agentLoop.triggerHighRiskApprovalSimulation()
        _selectedTab.value = 0
        _activeSpaceId.value = null
        _fullscreenSub.value = FullscreenSubScreen.NONE
        showToastMessage("已触发敏感操作护栏，请在对话中确认")
    }

    // -------------------- Chat, Studio, GitHub, Memory & Media --------------------

    fun sendPrompt(context: Context, prompt: String) {
        val atts = _pendingAttachments.value
        _pendingAttachments.value = emptyList()
        AgentForegroundService.start(context, "正在执行: ${prompt.take(32)}")
        container.agentLoop.submitUserPrompt(prompt, atts, _selectedProfile.value)
    }

    fun attachUri(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val resolver = context.contentResolver
                val mime = resolver.getType(uri) ?: "application/octet-stream"
                var fileName = "attachment_${System.currentTimeMillis()}"
                resolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) fileName = cursor.getString(idx)
                    }
                }
                val dest = File(container.workspace.sessionDeliverablesDir(liveLoopState.value.sessionId), fileName)
                resolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { out -> input.copyTo(out) }
                }
                val b64 = if (mime.startsWith("image/") && dest.length() < 4_500_000L) {
                    Base64.encodeToString(dest.readBytes(), Base64.NO_WRAP)
                } else null

                _pendingAttachments.value = _pendingAttachments.value + AttachmentItem(
                    name = fileName,
                    mimeType = mime,
                    localPath = dest.absolutePath,
                    sizeBytes = dest.length(),
                    base64Data = b64
                )
            }
        }
    }

    fun removeAttachment(id: String) {
        _pendingAttachments.value = _pendingAttachments.value.filterNot { it.id == id }
    }

    /**
     * Ingests text, URLs, images, or files shared from other Android apps via
     * ACTION_SEND / ACTION_SEND_MULTIPLE into the active chat composer.
     * Returns true if any shared payload was consumed.
     */
    @Suppress("DEPRECATION")
    fun ingestSharedIntent(context: Context, intent: Intent?): Boolean {
        if (intent == null) return false
        val action = intent.action ?: return false
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return false

        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()

        val uris = mutableListOf<Uri>()
        if (action == Intent.ACTION_SEND) {
            val single = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (single != null) uris.add(single)
        } else {
            val list = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            }
            if (!list.isNullOrEmpty()) uris.addAll(list)
        }

        if (subject.isEmpty() && sharedText.isEmpty() && uris.isEmpty()) return false

        uris.forEach { uri -> attachUri(context, uri) }

        val draftText = buildString {
            if (subject.isNotEmpty() && !sharedText.contains(subject)) {
                append(subject)
                if (sharedText.isNotEmpty()) append('\n')
            }
            if (sharedText.isNotEmpty()) {
                append(sharedText)
            } else if (uris.isNotEmpty()) {
                append("请分析我分享的 ${uris.size} 个文件")
            }
        }.trim()

        if (draftText.isNotEmpty()) {
            _injectedPromptDraft.value = draftText
        }
        _settingsOpen.value = false
        _fullscreenSub.value = FullscreenSubScreen.NONE
        _leftDrawerOpen.value = false
        return true
    }

    fun addMcpServer(name: String, endpointUrl: String, bearerToken: String = "") {
        if (endpointUrl.isBlank()) return
        container.mcpClientManager.upsertServer(
            name = name.ifBlank { "MCP 服务" },
            endpointUrl = endpointUrl,
            bearerToken = bearerToken,
            enabled = true
        )
        syncAllMcpServers()
    }

    fun toggleMcpServer(serverId: String, enabled: Boolean) {
        container.mcpClientManager.setServerEnabled(serverId, enabled)
        syncAllMcpServers()
    }

    fun removeMcpServer(serverId: String) {
        container.mcpClientManager.removeServer(serverId)
        syncAllMcpServers()
    }

    fun syncAllMcpServers() {
        viewModelScope.launch(Dispatchers.IO) {
            _isSyncingMcp.value = true
            try {
                container.mcpClientManager.syncAllServers(container.toolRegistry) { tools ->
                    container.agentLoop.syncDynamicToolsByPrefix(
                        com.pocketforge.core.runtime.McpClientManager.MCP_TOOL_PREFIX,
                        tools
                    )
                }
            } finally {
                _isSyncingMcp.value = false
            }
        }
    }

    private fun loadSavedStoreFeedUrls(): List<String> {
        val raw = container.vault.getSecret(SecureVault.KEY_STORE_FEED_URLS_JSON).orEmpty()
        if (raw.isBlank()) {
            return listOf(com.pocketforge.core.runtime.ExtensionStoreCatalog.DEFAULT_MARKETPLACE_FEED_URL)
        }
        return runCatching {
            raw.lines().map { it.trim() }.filter { it.startsWith("http://") || it.startsWith("https://") }
        }.getOrDefault(emptyList())
    }

    private fun saveStoreFeedUrls(urls: List<String>) {
        val clean = urls.map { it.trim() }.filter { it.startsWith("http://") || it.startsWith("https://") }.distinct()
        _storeFeedUrls.value = clean
        container.vault.putSecret(SecureVault.KEY_STORE_FEED_URLS_JSON, clean.joinToString("\n"))
    }

    fun addStoreFeedUrl(url: String) {
        val clean = url.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            _storeStatusBanner.value = "请输入以 https:// 开头的 marketplace.json 链接"
            return
        }
        saveStoreFeedUrls(_storeFeedUrls.value + clean)
        _storeStatusBanner.value = "已添加云端商店源，正在同步…"
        refreshOnlineExtensionStore()
    }

    fun removeStoreFeedUrl(url: String) {
        saveStoreFeedUrls(_storeFeedUrls.value.filterNot { it == url })
        _storeStatusBanner.value = "已移除商店订阅源"
        refreshOnlineExtensionStore()
    }

    fun clearStoreBanner() {
        _storeStatusBanner.value = ""
    }

    fun loadOnlineSkillPreview(skillId: String, downloadUrl: String) {
        if (downloadUrl.isBlank()) return
        if (_storeSkillPreviewCache.value.containsKey(skillId)) return
        viewModelScope.launch(Dispatchers.IO) {
            _loadingSkillPreviewId.value = skillId
            runCatching {
                val githubPat = container.vault.getSecret(SecureVault.KEY_GITHUB_PAT)
                val parsed = com.pocketforge.core.runtime.ExtensionStoreCatalog.fetchSkillFromUrl(
                    url = downloadUrl,
                    githubToken = githubPat
                )
                val fullPreview = buildString {
                    appendLine("# ${parsed.name}")
                    if (parsed.description.isNotBlank()) {
                        appendLine()
                        appendLine(parsed.description)
                    }
                    appendLine()
                    appendLine(parsed.markdownBody)
                }.trim()
                _storeSkillPreviewCache.value = _storeSkillPreviewCache.value + (skillId to fullPreview)
            }.onFailure { e ->
                _storeSkillPreviewCache.value = _storeSkillPreviewCache.value + (
                    skillId to "在线预览拉取失败：${e.message?.take(120)}"
                )
            }
            if (_loadingSkillPreviewId.value == skillId) {
                _loadingSkillPreviewId.value = null
            }
        }
    }

    fun translateStoreDetailToChinese(itemKey: String, title: String, rawText: String) {
        val cleanText = rawText.trim()
        if (cleanText.isEmpty()) return
        if (_translatingStoreItemKey.value == itemKey) return
        viewModelScope.launch(Dispatchers.IO) {
            _translatingStoreItemKey.value = itemKey
            val acc = StringBuilder()
            try {
                val sysMsg = com.pocketforge.core.llmgateway.ChatMessagePayload(
                    role = com.pocketforge.core.llmgateway.ChatRole.SYSTEM,
                    content = "你是一位精通软件工程与 AI 工具生态的中文技术翻译助手。请将用户提供的 MCP 服务、技能说明或插件详情准确翻译并提炼为通顺、易读的简体中文，保留专有名词、URL、命令与关键步骤，直接输出中文结果，不要多余寒暄。"
                )
                val userMsg = com.pocketforge.core.llmgateway.ChatMessagePayload(
                    role = com.pocketforge.core.llmgateway.ChatRole.USER,
                    content = "请将以下扩展详情翻译成简体中文（如内容较长，请在保留全部核心功能与用法的前提下清晰分段）：\n\n标题：$title\n\n原文：\n${cleanText.take(6000)}"
                )
                val res = container.llmClient.streamChatCompletion(
                    profile = resolveTranslationProfile(),
                    messages = listOf(sysMsg, userMsg),
                    tools = emptyList(),
                    sessionId = "store_translate_${itemKey.take(16)}",
                    temperature = 0.2
                ) { ev ->
                    if (ev is com.pocketforge.core.llmgateway.LlmStreamEvent.TextDelta) {
                        acc.append(ev.delta)
                        _storeTranslationCache.value = _storeTranslationCache.value + (itemKey to acc.toString())
                    }
                }
                when (res) {
                    is AppResult.Success -> {
                        val finalText = res.data.assistantText.ifBlank { acc.toString() }
                        if (finalText.isNotBlank()) {
                            _storeTranslationCache.value = _storeTranslationCache.value + (itemKey to finalText)
                        }
                    }
                    is AppResult.Error -> {
                        _storeTranslationCache.value = _storeTranslationCache.value + (
                            itemKey to "翻译失败：${res.message}"
                        )
                    }
                }
            } catch (e: Throwable) {
                _storeTranslationCache.value = _storeTranslationCache.value + (
                    itemKey to "翻译异常：${e.message?.take(120)}"
                )
            } finally {
                if (_translatingStoreItemKey.value == itemKey) {
                    _translatingStoreItemKey.value = null
                }
            }
        }
    }

    fun needsChineseTranslation(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.length < 12) return false
        var cjk = 0
        var latin = 0
        for (ch in trimmed) {
            when {
                ch in '\u4E00'..'\u9FFF' -> cjk++
                ch in 'a'..'z' || ch in 'A'..'Z' -> latin++
            }
        }
        return latin >= 12 && cjk * 5 < latin
    }

    private fun resolveTranslationProfile(): ModelProfile {
        val current = _selectedProfile.value
        if (!container.vault.getSecret(current.apiKeyAlias).isNullOrBlank()) return current
        return catalogModelsFlow.value.firstOrNull { m ->
            m.enabled && !container.vault.getSecret(m.apiKeyAlias).isNullOrBlank()
        } ?: current
    }

    fun triggerAutoTranslateStoreLists(
        mcps: List<com.pocketforge.core.runtime.McpStoreItem> = _onlineMcpCatalog.value,
        skills: List<com.pocketforge.core.runtime.SkillStoreItem> = _onlineSkillCatalog.value
    ) {
        data class Entry(val key: String, val name: String, val desc: String)
        val pending = mutableListOf<Entry>()
        mcps.forEach { item ->
            val key = "mcp:${item.endpointUrl.lowercase()}"
            val alreadyDone = _storeCardChineseSummaries.value.containsKey(key)
            if (!alreadyDone && (needsChineseTranslation(item.summary) || needsChineseTranslation(item.name))) {
                pending += Entry(key, item.name, item.summary.replace('\n', ' ').take(180))
            }
        }
        skills.forEach { sk ->
            val key = "skill:${sk.id}"
            val alreadyDone = _storeCardChineseTitles.value.containsKey(key)
            if (!alreadyDone && needsChineseTranslation(sk.name)) {
                pending += Entry(key, sk.name, sk.description.replace('\n', ' ').take(140))
            }
        }
        if (pending.isEmpty()) return
        if (_isTranslatingStoreList.value) return

        val profile = resolveTranslationProfile()
        if (container.vault.getSecret(profile.apiKeyAlias).isNullOrBlank()) return

        viewModelScope.launch(Dispatchers.IO) {
            _isTranslatingStoreList.value = true
            try {
                // Translate in chunks of 12 so every visible card updates quickly and reliably
                pending.chunked(12).forEach { batch ->
                    runCatching {
                        val promptLines = batch.mapIndexed { idx, e ->
                            "$idx|||${e.name}|||${e.desc}"
                        }.joinToString("\n")
                        val sysMsg = com.pocketforge.core.llmgateway.ChatMessagePayload(
                            role = com.pocketforge.core.llmgateway.ChatRole.SYSTEM,
                            content = "你是软件商店中文化翻译器。输入每行格式为 `编号|||英文标题|||英文简介`。请将标题和简介都翻译为自然简洁的简体中文（知名品牌/域名如 GitHub、inference.sh 可保留并附中文含义）。严格按 `编号|||中文标题|||中文简介` 格式逐行输出，不要使用代码块、序号点或多余说明。"
                        )
                        val userMsg = com.pocketforge.core.llmgateway.ChatMessagePayload(
                            role = com.pocketforge.core.llmgateway.ChatRole.USER,
                            content = promptLines
                        )
                        val res = container.llmClient.streamChatCompletion(
                            profile = profile,
                            messages = listOf(sysMsg, userMsg),
                            tools = emptyList(),
                            sessionId = "store_batch_zh_${System.currentTimeMillis() % 10000}",
                            temperature = 0.1
                        ) {}
                        if (res is AppResult.Success) {
                            val titlesMap = LinkedHashMap(_storeCardChineseTitles.value)
                            val summariesMap = LinkedHashMap(_storeCardChineseSummaries.value)
                            res.data.assistantText.lineSequence().forEach { rawLine ->
                                val clean = rawLine.trim()
                                    .removePrefix("- ")
                                    .removePrefix("* ")
                                    .replace("**", "")
                                val parts = clean.split("|||")
                                if (parts.size >= 2) {
                                    val idx = Regex("""\d+""").find(parts[0])?.value?.toIntOrNull()
                                    if (idx != null && idx in batch.indices) {
                                        val key = batch[idx].key
                                        val zhTitle = parts[1].trim()
                                        val zhDesc = parts.getOrNull(2)?.trim().orEmpty()
                                        if (zhTitle.isNotEmpty()) titlesMap[key] = zhTitle
                                        if (zhDesc.isNotEmpty()) summariesMap[key] = zhDesc
                                    }
                                }
                            }
                            _storeCardChineseTitles.value = titlesMap
                            _storeCardChineseSummaries.value = summariesMap
                        }
                    }
                }
            } finally {
                _isTranslatingStoreList.value = false
            }
        }
    }

    /**
     * Translates a batch of visible text snippets extracted from an embedded WebView DOM
     * back into Chinese so the user can browse foreign web pages in-place in Chinese.
     */
    suspend fun translateWebPageLinesToChinese(lines: List<String>): Map<Int, String> = withContext(Dispatchers.IO) {
        val indexed = lines.mapIndexedNotNull { idx, text ->
            val clean = text.replace(Regex("""\s+"""), " ").trim()
            if (clean.length >= 6 && needsChineseTranslation(clean)) idx to clean.take(220) else null
        }.take(40)
        if (indexed.isEmpty()) return@withContext emptyMap()

        val prompt = indexed.joinToString("\n") { (idx, t) -> "[$idx] $t" }
        val sysMsg = com.pocketforge.core.llmgateway.ChatMessagePayload(
            role = com.pocketforge.core.llmgateway.ChatRole.SYSTEM,
            content = "你是一个网页实时翻译引擎。将下面带编号的英文网页文本片段逐条翻译成自然通顺的简体中文，保留代码/专有名词。严格输出 `[编号] 中文译文` 格式，每条一行，不要输出其他任何内容。"
        )
        val userMsg = com.pocketforge.core.llmgateway.ChatMessagePayload(
            role = com.pocketforge.core.llmgateway.ChatRole.USER,
            content = prompt
        )
        val res = runCatching {
            container.llmClient.streamChatCompletion(
                profile = resolveTranslationProfile(),
                messages = listOf(sysMsg, userMsg),
                tools = emptyList(),
                sessionId = "store_web_dom_zh",
                temperature = 0.1
            ) {}
        }.getOrNull() ?: return@withContext emptyMap()

        if (res !is AppResult.Success) return@withContext emptyMap()
        val out = linkedMapOf<Int, String>()
        val regex = Regex("""^\[(\d+)]\s*(.+)$""")
        res.data.assistantText.lineSequence().forEach { line ->
            val m = regex.find(line.trim()) ?: return@forEach
            val idx = m.groupValues[1].toIntOrNull() ?: return@forEach
            val zh = m.groupValues[2].trim()
            if (zh.isNotEmpty()) out[idx] = zh
        }
        out
    }

    /**
     * Dynamically fetches the entire Extension Store live from the network:
     * 1. Official MCP Registry (`registry.modelcontextprotocol.io`)
     * 2. Live GitHub public `SKILL.md` repository (`anthropics/skills` or custom)
     * 3. All subscribed remote `marketplace.json` feeds
     * Falls back to disk cache if offline.
     */
    fun refreshOnlineExtensionStore(
        mcpQuery: String = "",
        skillRepoSlug: String = com.pocketforge.core.runtime.ExtensionStoreCatalog.DEFAULT_GITHUB_SKILL_REPO,
        skillSubPath: String = com.pocketforge.core.runtime.ExtensionStoreCatalog.DEFAULT_GITHUB_SKILL_SUBPATH
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val cacheFile = File(container.workspace.rootDir, "cache/extension_store_cache.json")
            if (_onlineMcpCatalog.value.isEmpty() && _onlineSkillCatalog.value.isEmpty()) {
                com.pocketforge.core.runtime.ExtensionStoreCatalog.loadCache(cacheFile)?.let { cached ->
                    _onlineMcpCatalog.value = cached.mcps
                    _onlineSkillCatalog.value = cached.skills
                    _onlinePluginCatalog.value = cached.plugins
                    _storeSourceSummary.value = "已加载本地离线缓存 · 正在联网刷新最新目录…"
                }
            }

            _isLoadingOnlineStore.value = true
            val githubPat = container.vault.getSecret(SecureVault.KEY_GITHUB_PAT)
            val fetchedMcps = mutableListOf<com.pocketforge.core.runtime.McpStoreItem>()
            val fetchedSkills = mutableListOf<com.pocketforge.core.runtime.SkillStoreItem>()
            val fetchedPlugins = mutableListOf<com.pocketforge.core.runtime.PluginBundleItem>()
            val okSources = mutableListOf<String>()
            val errors = mutableListOf<String>()

            // 1. Subscribed remote marketplace.json feeds
            for (feedUrl in _storeFeedUrls.value) {
                runCatching {
                    com.pocketforge.core.runtime.ExtensionStoreCatalog.fetchRemoteMarketplaceFeed(
                        feedUrl = feedUrl,
                        githubToken = githubPat
                    )
                }.onSuccess { feed ->
                    fetchedMcps += feed.mcps
                    fetchedSkills += feed.skills
                    fetchedPlugins += feed.plugins
                    okSources += feed.name
                }.onFailure { e ->
                    errors += "源(${feedUrl.substringAfterLast('/')}): ${e.message?.take(48)}"
                }
            }

            // 2. Official public MCP Registry (remote HTTP/SSE servers)
            runCatching {
                com.pocketforge.core.runtime.ExtensionStoreCatalog.fetchOnlineMcpServers(query = mcpQuery)
            }.onSuccess { page ->
                fetchedMcps += page.items
                _onlineMcpNextCursor.value = page.nextCursor
                okSources += "MCP Registry (${page.items.size})"
            }.onFailure { e ->
                errors += "MCP Registry: ${e.message?.take(48)}"
            }

            // 3. Live GitHub public SKILL.md repository
            runCatching {
                com.pocketforge.core.runtime.ExtensionStoreCatalog.fetchOnlineGitHubSkills(
                    repoSlug = skillRepoSlug,
                    subPath = skillSubPath,
                    githubToken = githubPat
                )
            }.onSuccess { ghSkills ->
                fetchedSkills += ghSkills
                okSources += "GitHub:$skillRepoSlug (${ghSkills.size})"
            }.onFailure { e ->
                errors += "GitHub 技能仓: ${e.message?.take(48)}"
            }

            val dedupMcps = fetchedMcps.distinctBy { it.endpointUrl.lowercase() }
            val dedupSkills = fetchedSkills.distinctBy { it.id }
            val dedupPlugins = fetchedPlugins.distinctBy { it.id }

            if (dedupMcps.isNotEmpty() || dedupSkills.isNotEmpty() || dedupPlugins.isNotEmpty()) {
                _onlineMcpCatalog.value = dedupMcps
                _onlineSkillCatalog.value = dedupSkills
                _onlinePluginCatalog.value = dedupPlugins
                triggerAutoTranslateStoreLists(dedupMcps, dedupSkills)
                com.pocketforge.core.runtime.ExtensionStoreCatalog.saveCache(
                    cacheFile,
                    com.pocketforge.core.runtime.ExtensionStoreCache(
                        updatedAtMs = System.currentTimeMillis(),
                        mcps = dedupMcps,
                        skills = dedupSkills,
                        plugins = dedupPlugins
                    )
                )
            }

            _storeSourceSummary.value = when {
                okSources.isNotEmpty() -> "在线已同步：${okSources.joinToString(" · ")}"
                else -> "离线模式（网络不可达：${errors.firstOrNull().orEmpty()}）"
            }
            if (okSources.isEmpty() && errors.isNotEmpty()) {
                _storeStatusBanner.value = "在线拉取失败：${errors.joinToString("；")}"
            }
            _isLoadingOnlineStore.value = false
        }
    }

    fun loadMoreOnlineMcps(query: String = "") {
        val cursor = _onlineMcpNextCursor.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _isLoadingOnlineStore.value = true
            runCatching {
                com.pocketforge.core.runtime.ExtensionStoreCatalog.fetchOnlineMcpServers(
                    query = query,
                    cursor = cursor
                )
            }.onSuccess { page ->
                _onlineMcpNextCursor.value = page.nextCursor
                val merged = (_onlineMcpCatalog.value + page.items)
                    .distinctBy { it.endpointUrl.lowercase() }
                _onlineMcpCatalog.value = merged
                triggerAutoTranslateStoreLists(merged, _onlineSkillCatalog.value)
            }.onFailure { e ->
                _storeStatusBanner.value = "加载更多失败：${e.message?.take(80)}"
            }
            _isLoadingOnlineStore.value = false
        }
    }

    fun installMcpStoreItem(
        item: com.pocketforge.core.runtime.McpStoreItem,
        bearerToken: String = ""
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _isSyncingMcp.value = true
            try {
                val existing = container.mcpClientManager.serversFlow.value
                    .firstOrNull { it.endpointUrl.equals(item.endpointUrl, ignoreCase = true) }
                container.mcpClientManager.upsertServer(
                    name = item.name,
                    endpointUrl = item.endpointUrl,
                    bearerToken = bearerToken.ifBlank { existing?.bearerToken.orEmpty() },
                    enabled = true,
                    existingId = existing?.id
                )
                val statuses = container.mcpClientManager.syncAllServers(container.toolRegistry) { tools ->
                    container.agentLoop.syncDynamicToolsByPrefix(
                        com.pocketforge.core.runtime.McpClientManager.MCP_TOOL_PREFIX,
                        tools
                    )
                }
                val st = statuses.firstOrNull { it.config.endpointUrl.equals(item.endpointUrl, ignoreCase = true) }
                _storeStatusBanner.value = if (st?.connected == true) {
                    "✅ 已安装「${item.name}」并挂载 ${st.toolCount} 个外部工具"
                } else {
                    "⚠️ 已添加「${item.name}」，但握手未完成：${st?.lastError ?: "请检查网络或 Token"}"
                }
            } finally {
                _isSyncingMcp.value = false
            }
        }
    }

    fun uninstallMcpByEndpoint(endpointUrl: String) {
        val target = container.mcpClientManager.serversFlow.value
            .firstOrNull { it.endpointUrl.equals(endpointUrl, ignoreCase = true) } ?: return
        removeMcpServer(target.id)
        _storeStatusBanner.value = "已卸载 MCP 服务「${target.name}」"
    }

    fun installSkillStoreItem(item: com.pocketforge.core.runtime.SkillStoreItem) {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoadingOnlineStore.value = true
            runCatching {
                val githubPat = container.vault.getSecret(SecureVault.KEY_GITHUB_PAT)
                val skill = if (item.downloadUrl.isNotBlank() && item.markdownBody.isBlank()) {
                    val downloaded = com.pocketforge.core.runtime.ExtensionStoreCatalog.fetchSkillFromUrl(
                        url = item.downloadUrl,
                        githubToken = githubPat
                    )
                    downloaded.copy(id = item.id)
                } else {
                    com.pocketforge.core.memory.ProceduralSkill(
                        id = item.id,
                        name = item.name,
                        description = item.description,
                        triggers = item.triggers,
                        markdownBody = item.markdownBody
                    )
                }
                container.memoryEngine.saveProceduralSkill(skill)
                _skills.value = container.memoryEngine.listProceduralSkills()
                _storeStatusBanner.value = "✅ 已在线下载并安装技能「${skill.name}」，所有会话立即可调用"
            }.onFailure { e ->
                _storeStatusBanner.value = "下载安装技能失败：${e.message?.take(90)}"
            }
            _isLoadingOnlineStore.value = false
        }
    }

    fun uninstallSkillById(skillId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.memoryEngine.deleteProceduralSkill(skillId)
            _skills.value = container.memoryEngine.listProceduralSkills()
            _storeStatusBanner.value = "已卸载技能 ($skillId)"
        }
    }

    fun importSkillFromUrlOrMarkdown(input: String) {
        val raw = input.trim()
        if (raw.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _isLoadingOnlineStore.value = true
            runCatching {
                val githubPat = container.vault.getSecret(SecureVault.KEY_GITHUB_PAT)
                val skill = if (raw.startsWith("http://") || raw.startsWith("https://")) {
                    com.pocketforge.core.runtime.ExtensionStoreCatalog.fetchSkillFromUrl(raw, githubPat)
                } else {
                    com.pocketforge.core.runtime.ExtensionStoreCatalog.parseImportedSkillMarkdown(raw)
                }
                container.memoryEngine.saveProceduralSkill(skill)
                _skills.value = container.memoryEngine.listProceduralSkills()
                _storeStatusBanner.value = "✅ 已在线导入并安装技能「${skill.name}」"
            }.onFailure { e ->
                _storeStatusBanner.value = "导入技能失败：${e.message?.take(90)}"
            }
            _isLoadingOnlineStore.value = false
        }
    }

    fun installPluginBundle(bundle: com.pocketforge.core.runtime.PluginBundleItem) {
        viewModelScope.launch(Dispatchers.IO) {
            _isSyncingMcp.value = true
            try {
                val githubPat = container.vault.getSecret(SecureVault.KEY_GITHUB_PAT)
                var installedSkillCount = 0
                bundle.skillUrls.forEach { url ->
                    runCatching {
                        val sk = com.pocketforge.core.runtime.ExtensionStoreCatalog.fetchSkillFromUrl(url, githubPat)
                        container.memoryEngine.saveProceduralSkill(sk)
                        installedSkillCount++
                    }
                }
                _skills.value = container.memoryEngine.listProceduralSkills()

                bundle.mcpEndpoints.forEach { ref ->
                    val existing = container.mcpClientManager.serversFlow.value
                        .firstOrNull { it.endpointUrl.equals(ref.endpointUrl, ignoreCase = true) }
                    container.mcpClientManager.upsertServer(
                        name = ref.name,
                        endpointUrl = ref.endpointUrl,
                        bearerToken = existing?.bearerToken.orEmpty(),
                        enabled = true,
                        existingId = existing?.id
                    )
                }
                if (bundle.mcpEndpoints.isNotEmpty()) {
                    container.mcpClientManager.syncAllServers(container.toolRegistry) { tools ->
                        container.agentLoop.syncDynamicToolsByPrefix(
                            com.pocketforge.core.runtime.McpClientManager.MCP_TOOL_PREFIX,
                            tools
                        )
                    }
                }
                _storeStatusBanner.value = "✅ 云端插件包「${bundle.name}」已装配（${bundle.mcpEndpoints.size} MCP + $installedSkillCount 技能）"
            } finally {
                _isSyncingMcp.value = false
            }
        }
    }

    fun uninstallPluginBundle(bundle: com.pocketforge.core.runtime.PluginBundleItem) {
        viewModelScope.launch(Dispatchers.IO) {
            bundle.mcpEndpoints.forEach { ref ->
                container.mcpClientManager.serversFlow.value
                    .firstOrNull { it.endpointUrl.equals(ref.endpointUrl, ignoreCase = true) }
                    ?.let { container.mcpClientManager.removeServer(it.id) }
            }
            _skills.value = container.memoryEngine.listProceduralSkills()
            syncAllMcpServers()
            _storeStatusBanner.value = "已卸载插件包「${bundle.name}」关联的 MCP 服务"
        }
    }

    fun addAutomationRule(
        context: Context,
        name: String,
        prompt: String,
        intervalMinutes: Long,
        useDailyTime: Boolean = false,
        dailyHour: Int = 8,
        dailyMinute: Int = 30
    ) {
        if (prompt.isBlank()) return
        val saved = container.automationStore.upsertRule(
            com.pocketforge.core.runtime.AutomationRule(
                name = name.ifBlank { "定时自动化任务" },
                prompt = prompt,
                intervalMinutes = intervalMinutes,
                useDailyTime = useDailyTime,
                dailyHour = dailyHour,
                dailyMinute = dailyMinute,
                enabled = true,
                lastStatus = "已排程"
            )
        )
        com.pocketforge.agent.service.AutomationSchedulerWorker.scheduleRule(context, saved)
    }

    fun toggleAutomationRule(context: Context, ruleId: String, enabled: Boolean) {
        val updated = container.automationStore.setRuleEnabled(ruleId, enabled) ?: return
        if (enabled) {
            com.pocketforge.agent.service.AutomationSchedulerWorker.scheduleRule(context, updated)
        } else {
            com.pocketforge.agent.service.AutomationSchedulerWorker.cancelRule(context, ruleId)
        }
    }

    fun runAutomationRuleNow(context: Context, ruleId: String) {
        container.automationStore.recordRunResult(ruleId, "⏳ 正在后台执行…", "任务已派发至后台执行队列，完成后自动更新结果并推送通知。")
        com.pocketforge.agent.service.AutomationSchedulerWorker.runRuleNow(context, ruleId)
    }

    fun deleteAutomationRule(context: Context, ruleId: String) {
        com.pocketforge.agent.service.AutomationSchedulerWorker.cancelRule(context, ruleId)
        container.automationStore.deleteRule(ruleId)
    }

    fun approveOrDeny(decision: ApprovalDecision) = container.agentLoop.resolveApproval(decision)

    fun resolveAskUser(response: com.pocketforge.core.runtime.AskUserResponse) =
        container.agentLoop.resolveAskUser(response)

    fun rollbackTurnFileEdits(messageId: String) {
        val result = container.agentLoop.rollbackTurnFileEdits(messageId)
        showToastMessage(result)
    }

    fun removeQueuedPrompt(id: String) = container.agentLoop.removePendingPrompt(id)

    fun runQueuedPromptNow(id: String) = container.agentLoop.runPendingPromptNow(id)

    fun resumeQueuedPrompts() = container.agentLoop.resumeQueuedPrompts()

    fun emergencyStop(context: Context) {
        container.agentLoop.emergencyStop()
        container.webExpertEngine.dismissActiveTask()
        // If another Space/session is still running in the background, keep the
        // foreground service alive so Android does not kill its runtime.
        if (!container.agentLoop.hasRunningJobs()) {
            AgentForegroundService.stop(context)
        }
    }

    fun refreshAllWorkspaces() {
        viewModelScope.launch(Dispatchers.IO) {
            val projs = container.workspace.projectsDir.listFiles()
                ?.filter { it.isDirectory }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            _apkProjects.value = projs
            if (_editingFile.value == null && projs.isNotEmpty()) {
                loadProjectFiles(projs.first())
            }
            _localRepos.value = container.localGitEngine.listLocalRepos()
            _coreBlocks.value = container.memoryEngine.getCoreBlocks()
            _graphTriples.value = container.memoryEngine.queryKnowledgeGraph(includeHistorical = true)
            _semanticChunks.value = container.memoryEngine.listSemanticChunks(limit = 60)
            _dreamJournal.value = container.memoryEngine.getDreamJournal()
            _skills.value = container.memoryEngine.listProceduralSkills()
            _auditLogs.value = container.memoryEngine.listSecurityAuditLogs()
            container.agentLoop.refreshSessionsList()
        }
    }

    fun createNewApkProject(name: String, pkg: String, title: String, feature: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val dir = container.apkBuildEngine.scaffoldSampleProject(name, pkg, title, feature)
            refreshAllWorkspaces()
            loadProjectFiles(dir)
        }
    }

    fun loadProjectFiles(projectDir: File) {
        viewModelScope.launch(Dispatchers.IO) {
            val files = projectDir.walkTopDown()
                .filter { it.isFile && !it.path.contains("build_pocketforge") }
                .toList()
            _activeProjectFiles.value = files
            val mainJava = files.find { it.name == "MainActivity.java" } ?: files.firstOrNull()
            if (mainJava != null) openFileInEditor(mainJava)
        }
    }

    fun openFileInEditor(file: File) {
        viewModelScope.launch(Dispatchers.IO) {
            _editingFile.value = file
            _editingContent.value = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        }
    }

    fun updateEditorContent(newText: String) {
        _editingContent.value = newText
    }

    fun saveEditorFile() {
        val f = _editingFile.value ?: return
        val content = _editingContent.value
        viewModelScope.launch(Dispatchers.IO) {
            f.writeText(content, Charsets.UTF_8)
        }
    }

    fun buildAndSignProject(projectDir: File, andLaunchInVirtualScreen: Boolean = false) {
        if (_isBuildingApk.value) return
        viewModelScope.launch {
            saveEditorFile()
            _isBuildingApk.value = true
            val autoClean = gcRulesFlow.value.autoCleanDexAfterSign
            val res = container.apkBuildEngine.compileAndSignProject(
                projectDir = projectDir,
                injectCrashProbe = true,
                cleanIntermediatesAfterSign = autoClean
            )
            _latestApkBuildResult.value = res
            val signedPath = res.signedApkPath
            if (res.success && signedPath != null) {
                container.sandboxGc.registerSessionDeliverableCopy(liveLoopState.value.sessionId, File(signedPath))
            }
            _isBuildingApk.value = false
            refreshStorageScan()
            if (res.success && andLaunchInVirtualScreen && signedPath != null) {
                container.apkInstallerVerifier.installAndLaunchVerify(File(signedPath), res.packageName)
                launchBuiltApkInVirtualScreen(res.packageName, "${res.projectName} · 虚拟屏实测", signedPath)
            }
        }
    }

    fun installBuiltApk(apkPath: String, packageName: String = "") {
        viewModelScope.launch {
            var apkFile = File(apkPath)
            // Stale APK built by an older encoder may fail system parsing — rebuild from its project first.
            @Suppress("DEPRECATION")
            val parsable = withContext(Dispatchers.IO) {
                runCatching { appPm().getPackageArchiveInfo(apkFile.absolutePath, 0) != null }.getOrDefault(false)
            }
            if (!parsable) {
                val projName = apkFile.nameWithoutExtension.removeSuffix("-signed")
                val projDir = File(container.workspace.projectsDir, projName)
                if (projDir.isDirectory) {
                    showToastMessage("检测到旧版安装包无法解析，正在重新编译「$projName」...")
                    val res = container.apkBuildEngine.compileAndSignProject(projDir, injectCrashProbe = true)
                    if (!res.success || res.signedApkPath == null) {
                        showToastMessage("重新编译失败: ${res.summaryReport.lines().firstOrNull().orEmpty()}")
                        return@launch
                    }
                    apkFile = File(res.signedApkPath!!)
                    if (apkFile.absolutePath != apkPath) {
                        runCatching { apkFile.copyTo(File(apkPath), overwrite = true) }
                    }
                    _latestApkBuildResult.value = res
                } else {
                    showToastMessage("安装包无法被系统解析，且未找到对应工程「$projName」可重编")
                    return@launch
                }
            }
            val msg = container.apkInstallerVerifier.installAndLaunchVerify(apkFile, packageName)
            showToastMessage(msg.lines().firstOrNull()?.take(56) ?: msg)
            _latestApkBuildResult.value = _latestApkBuildResult.value?.copy(
                summaryReport = (_latestApkBuildResult.value?.summaryReport ?: "") + "\n\n[安装器反馈] $msg"
            )
        }
    }

    private fun appPm() = container.appContext.packageManager

    fun searchGitHubRepos(query: String) {
        viewModelScope.launch {
            _gitConsoleOutput.value = "正在检索 GitHub 仓库 `$query`..."
            _gitConsoleOutput.value = container.githubClient.searchRepositories(query)
        }
    }

    fun cloneOrInitRepo(name: String, remoteUrl: String) {
        viewModelScope.launch {
            _gitConsoleOutput.value = "正在通过端侧 JGit 处理仓库 `$name`..."
            val res = runCatching {
                val dir = container.localGitEngine.cloneOrInitRepository(name, remoteUrl.ifBlank { null })
                refreshAllWorkspaces()
                "仓库就绪: ${dir.absolutePath}\n" + container.localGitEngine.statusAndDiff(dir)
            }.getOrElse { "JGit 错误: ${it.message}" }
            _gitConsoleOutput.value = res
        }
    }

    fun inspectRepoDiff(repoDir: File) {
        viewModelScope.launch {
            _gitConsoleOutput.value = runCatching { container.localGitEngine.statusAndDiff(repoDir) }
                .getOrElse { "读取 Diff 失败: ${it.message}" }
        }
    }

    fun commitRepo(repoDir: File, message: String, push: Boolean) {
        viewModelScope.launch {
            _gitConsoleOutput.value = runCatching {
                container.localGitEngine.commitAndOptionalPush(repoDir, message, pushToRemote = push)
            }.getOrElse { "提交异常: ${it.message}" }
        }
    }

    fun runMemoryHybridSearch(query: String) {
        viewModelScope.launch {
            _memorySearchHits.value = container.memoryEngine.hybridSearch(query, 8)
            _graphTriples.value = container.memoryEngine.queryKnowledgeGraph(query, includeHistorical = true)
        }
    }

    fun addTemporalFact(sub: String, pred: String, obj: String) {
        viewModelScope.launch {
            container.memoryEngine.recordTemporalFact(sub, pred, obj, source = "manual_workbench")
            _graphTriples.value = container.memoryEngine.queryKnowledgeGraph(includeHistorical = true)
        }
    }

    fun deleteSemanticChunk(chunkId: String) {
        viewModelScope.launch {
            if (container.memoryEngine.deleteSemanticChunk(chunkId)) {
                _semanticChunks.value = container.memoryEngine.listSemanticChunks(limit = 60)
                _memorySearchHits.value = _memorySearchHits.value.filterNot { it.chunkId == chunkId }
                showToastMessage("已删除该条语义记忆")
            }
        }
    }

    fun deleteKnowledgeTriple(tripleId: String) {
        viewModelScope.launch {
            if (container.memoryEngine.deleteKnowledgeTriple(tripleId)) {
                _graphTriples.value = container.memoryEngine.queryKnowledgeGraph(includeHistorical = true)
                showToastMessage("已删除该条知识图谱事实")
            }
        }
    }

    fun triggerSleepConsolidationNow() {
        if (_isDreaming.value) return
        viewModelScope.launch {
            _isDreaming.value = true
            try {
                val report = container.memoryEngine.runSleepConsolidation()
                _docActionToast.value = report
                showToastMessage(report)
                refreshAllWorkspaces()
            } finally {
                _isDreaming.value = false
            }
        }
    }

    fun exportQuickDocument(format: String, title: String, content: String) {
        viewModelScope.launch {
            val stamp = System.currentTimeMillis() % 100000
            val resultMsg = runCatching {
                val outFile = when (format) {
                    "pdf" -> container.docEngine.generatePdfReport(
                        File(container.workspace.documentsDir, "report_$stamp.pdf"), title, content
                    )
                    "pptx" -> container.docEngine.generatePptxPresentation(
                        outputFile = File(container.workspace.documentsDir, "deck_$stamp.pptx"),
                        title = title,
                        slidesMarkdown = content,
                        subtitle = "PocketForge 16:9 原生演示文稿",
                        theme = "obsidian",
                        baseDir = container.workspace.rootDir
                    )
                    "docx" -> container.docEngine.generateDocxDocument(
                        File(container.workspace.documentsDir, "doc_$stamp.docx"), title, content
                    )
                    else -> {
                        val rows = content.lines().filter { it.isNotBlank() }.map { it.split("|", ",").map(String::trim) }
                        container.docEngine.generateXlsxSpreadsheet(
                            File(container.workspace.documentsDir, "sheet_$stamp.xlsx"), title, rows
                        )
                    }
                }
                container.sandboxGc.registerSessionDeliverableCopy(liveLoopState.value.sessionId, outFile)
                refreshStorageScan()
                _previewingFilePath.value = outFile.absolutePath
                "已导出并打开预览: ${outFile.name}"
            }.getOrElse { "导出失败: ${it.message}" }
            _docActionToast.value = resultMsg
            showToastMessage(resultMsg)
        }
    }

    fun runImageOcrOrFilter(context: Context, uri: Uri, mode: String, watermark: String) {
        viewModelScope.launch {
            _mediaConsoleOutput.value = "正在端侧处理图像 ($mode)..."
            val tempFile = copyUriToTemp(context, uri, "img_${System.currentTimeMillis()}.jpg")
            _mediaConsoleOutput.value = runCatching {
                if (mode == "ocr") {
                    container.mediaEngine.runOfflineChineseOcr(tempFile)
                } else {
                    val out = container.mediaEngine.processImage(
                        inputFile = tempFile,
                        outputFileName = "studio_${mode}_${System.currentTimeMillis()}.jpg",
                        filterMode = mode,
                        watermarkText = watermark
                    )
                    container.sandboxGc.registerSessionDeliverableCopy(liveLoopState.value.sessionId, out)
                    refreshStorageScan()
                    _previewingFilePath.value = out.absolutePath
                    "图像处理成功并已打开预览: ${out.name} (${out.length() / 1024} KB)"
                }
            }.getOrElse { "图像处理失败: ${it.message}" }
        }
    }

    fun runVideoHardwareTrim(context: Context, uri: Uri, startSec: Int, endSec: Int, caption: String) {
        viewModelScope.launch {
            _mediaConsoleOutput.value = "正在启动 Media3 SoC 硬件管线渲染视频..."
            val tempVideo = copyUriToTemp(context, uri, "vid_${System.currentTimeMillis()}.mp4")
            _mediaConsoleOutput.value = runCatching {
                val out = container.mediaEngine.trimScaleAndCaptionVideo(
                    inputFile = tempVideo,
                    outputFileName = "cut_${System.currentTimeMillis()}.mp4",
                    startMs = startSec * 1000L,
                    endMs = if (endSec > startSec) endSec * 1000L else -1L,
                    captionOverlayText = caption
                )
                container.sandboxGc.registerSessionDeliverableCopy(liveLoopState.value.sessionId, out)
                refreshStorageScan()
                _previewingFilePath.value = out.absolutePath
                "Media3 硬件视频剪辑完成并已打开播放器！\n输出路径: ${out.absolutePath} (${out.length() / 1024} KB)"
            }.getOrElse { "硬件视频渲染异常: ${it.message}" }
        }
    }

    fun toggleFloatingCapsule(context: Context, enable: Boolean) {
        val nativeLiveReady = FloatingCapsuleService.canUseNativeLiveUpdates(context)
        val hasA11y = com.pocketforge.capabilities.guiautomator.PocketAccessibilityService.instanceFlow.value != null
        if (!nativeLiveReady && !hasA11y && !Settings.canDrawOverlays(context)) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        }
        val svcIntent = Intent(context, FloatingCapsuleService::class.java)
        if (enable) {
            context.startService(svcIntent)
            showToastMessage(
                when {
                    nativeLiveReady -> "已开启系统原生实时通知（状态栏胶囊 / Now Bar），切到后台自动显示"
                    hasA11y -> "灵动岛已开启（无障碍顶层模式），切到后台自动显示"
                    else -> "灵动岛已开启，切到后台自动显示"
                }
            )
        } else {
            context.stopService(svcIntent)
            showToastMessage("已关闭灵动实时通知")
        }
    }

    fun requestShizukuAuth() {
        val msg = ShizukuPrivilegeBridge.requestPermissionIfPossible()
        _mediaConsoleOutput.value = msg
        showToastMessage(msg)
    }

    fun setShizukuAutoAuth(enabled: Boolean) {
        _shizukuAutoAuth.value = enabled
        ShizukuPrivilegeBridge.autoRequestEnabled = enabled
        WirelessAdbPrivilegeEngine.autoElevateEnabled = enabled
        if (enabled) {
            WirelessAdbPrivilegeEngine.startMdnsConnectWatcher(container.appContext)
            viewModelScope.launch { WirelessAdbPrivilegeEngine.tryAutoElevateSilently() }
        }
        container.vault.putSecret(SecureVault.KEY_SHIZUKU_AUTO_AUTH, enabled.toString())
        showToastMessage(if (enabled) "已开启无线调试自动检测与无感提权" else "已切换为手动提权模式")
    }

    fun startWirelessPairingNotification(context: Context) {
        val msg = WirelessAdbPrivilegeEngine.startNotificationPairingFlow(context)
        showToastMessage(msg)
    }

    fun submitWirelessPairingCode(context: Context, code: String, portText: String = "") {
        viewModelScope.launch {
            showToastMessage("正在执行无线调试 TLS 配对与自动提权...")
            val manualPort = portText.trim().toIntOrNull() ?: -1
            val (_, msg) = WirelessAdbPrivilegeEngine.pairWithSixDigitCode(context, code, manualPort)
            showToastMessage(msg)
        }
    }

    fun triggerWirelessAutoReconnect() {
        viewModelScope.launch {
            WirelessAdbPrivilegeEngine.startMdnsConnectWatcher(container.appContext)
            val ok = WirelessAdbPrivilegeEngine.tryAutoElevateSilently()
            if (ok) {
                showToastMessage("无线调试自动提权已连接生效 (UID 2000)！")
            } else {
                showToastMessage(wirelessAdbFlow.value.statusDetail)
            }
        }
    }

    fun saveApiSecret(alias: String, value: String) {
        container.vault.putSecret(alias, value)
        showToastMessage("密钥已通过 Android Keystore AES-256 硬件加密保存")
    }

    private suspend fun copyUriToTemp(context: Context, uri: Uri, fallbackName: String): File =
        withContext(Dispatchers.IO) {
            val out = File(container.workspace.mediaOutputDir, "input_$fallbackName")
            context.contentResolver.openInputStream(uri)?.use { input ->
                out.outputStream().use { fos -> input.copyTo(fos) }
            }
            out
        }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MainViewModel(container) as T
    }
}
