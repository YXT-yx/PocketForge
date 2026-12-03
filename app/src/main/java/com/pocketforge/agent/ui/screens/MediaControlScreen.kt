package com.pocketforge.agent.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pocketforge.agent.ui.CommercialModalType
import com.pocketforge.agent.ui.FullscreenSubScreen
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.design.V5Button
import com.pocketforge.agent.ui.design.V5IconButton
import com.pocketforge.agent.ui.design.V5Motion
import com.pocketforge.agent.ui.design.V5SegmentedControl
import com.pocketforge.agent.ui.design.V5SettingsGroup
import com.pocketforge.agent.ui.design.V5SettingsRow
import com.pocketforge.agent.ui.design.V5SurfaceCard
import com.pocketforge.agent.ui.design.V5Tag
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.agent.ui.design.v5Pressable
import com.pocketforge.capabilities.guiautomator.ShizukuBridgeStatus
import com.pocketforge.capabilities.guiautomator.WirelessAdbPhase
import com.pocketforge.core.common.ReasoningEffort
import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.common.SubAgentRole

private enum class SettingsSubPage(val title: String) {
    PROVIDERS_MODELS("模型与服务商"),
    ROLE_ROUTER("子智能体路由"),
    MCP_SERVERS("MCP 外部工具扩展"),
    REMOTE_DEVICES("多端设备互联"),
    CONTEXT_BUDGET("上下文与算力预算"),
    STORAGE_BACKUP("存储与加密备份"),
    SECURITY_PERMS("权限与安全审计")
}

/**
 * V5 Tab 4: 设置与总控中心
 * Replaces the 6 scrolling pill tabs with an iOS / Linear-style Grouped Settings list
 * that drills smoothly into secondary subpages with spring slide transitions!
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaControlScreen(
    vm: MainViewModel,
    modifier: Modifier = Modifier,
    forceMediaMode: Boolean = false,
    onBack: (() -> Unit)? = null,
    onCloseSettings: (() -> Unit)? = null
) {
    val context = LocalContext.current
    if (forceMediaMode) {
        V5MediaOcrStudioSubpage(vm = vm, onBack = onBack, modifier = modifier)
        return
    }

    val providers by vm.providersFlow.collectAsState()
    val catalogModels by vm.catalogModelsFlow.collectAsState()
    val roleRouting by vm.roleRoutingFlow.collectAsState()
    val isSyncing by vm.isSyncingModels.collectAsState()
    val guardrails by vm.guardrailConfigFlow.collectAsState()
    val usage by vm.usageSnapshot.collectAsState()
    val globalStorage by vm.globalStorageFlow.collectAsState()
    val a11yInstance by vm.accessibilityInstance.collectAsState()
    val shizukuStatus by vm.shizukuStatusFlow.collectAsState()
    val wirelessAdb by vm.wirelessAdbFlow.collectAsState()
    val shizukuAutoAuth by vm.shizukuAutoAuthFlow.collectAsState()
    val vdState by vm.phantomScreenFlow.collectAsState()
    val hitlPolicies by vm.hitlPolicies.collectAsState()
    val savedCookies by vm.savedCookieDomainsFlow.collectAsState()
    val auditLogs by vm.auditLogs.collectAsState()
    val uiScale by vm.uiScaleFactor.collectAsState()
    val themeMode by vm.themeMode.collectAsState()
    val mcpStatuses by vm.mcpServerStatuses.collectAsState()
    val isSyncingMcp by vm.isSyncingMcp.collectAsState()
    val embeddingStatus by vm.embeddingStatusMessage.collectAsState()
    val isTestingEmbedding by vm.isTestingEmbedding.collectAsState()
    val remoteHub by vm.remoteHubFlow.collectAsState()

    var currentSubPage by rememberSaveable { mutableStateOf<SettingsSubPage?>(null) }
    var remoteUrlInput by rememberSaveable { mutableStateOf(vm.savedRemoteHubUrl()) }
    var remoteTokenInput by rememberSaveable { mutableStateOf(vm.savedRemoteHubToken()) }
    var showRemoteGuide by rememberSaveable { mutableStateOf(false) }
    var pickingRoleTarget by remember { mutableStateOf<Triple<SubAgentRole, String, Boolean>?>(null) }
    var rolePickerSearch by remember { mutableStateOf("") }
    var modelSearch by rememberSaveable { mutableStateOf("") }
    var openCodeKeyInput by rememberSaveable { mutableStateOf("") }
    var embEndpointInput by rememberSaveable { mutableStateOf(vm.currentEmbeddingEndpoint()) }
    var embModelInput by rememberSaveable { mutableStateOf(vm.currentEmbeddingModel()) }
    var embKeyInput by rememberSaveable { mutableStateOf("") }
    var newProvName by rememberSaveable { mutableStateOf("") }
    var newProvUrl by rememberSaveable { mutableStateOf("") }
    var newProvKey by rememberSaveable { mutableStateOf("") }
    var newMcpName by rememberSaveable { mutableStateOf("") }
    var newMcpUrl by rememberSaveable { mutableStateOf("") }
    var newMcpToken by rememberSaveable { mutableStateOf("") }
    var wirelessCodeInput by rememberSaveable { mutableStateOf("") }
    var wirelessPortInput by rememberSaveable { mutableStateOf("") }
    var showInlinePairBox by rememberSaveable { mutableStateOf(false) }

    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        vm.startWirelessPairingNotification(context)
    }

    BackHandler(enabled = currentSubPage != null) {
        currentSubPage = null
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(V5Tokens.Colors.Bg),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Unified Single Top Header (eliminates double back bar!)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = V5Tokens.Space.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Surface(
                color = V5Tokens.Colors.S2,
                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                modifier = Modifier.v5Pressable {
                    if (currentSubPage != null) currentSubPage = null else onCloseSettings?.invoke()
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = V5Tokens.Colors.TextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (currentSubPage != null) "设置" else "对话",
                        color = V5Tokens.Colors.TextPrimary,
                        fontSize = V5Tokens.TypeSize.caption,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Text(
                text = currentSubPage?.title ?: "设置与密钥",
                color = V5Tokens.Colors.TextPrimary,
                fontSize = V5Tokens.TypeSize.title,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.width(56.dp))
        }

        AnimatedContent(
            targetState = currentSubPage,
            transitionSpec = { V5Motion.drillInTransition(targetState != null) },
            label = "settingsDrillIn",
            modifier = Modifier
                .widthIn(max = 860.dp)
                .fillMaxSize()
                .padding(horizontal = V5Tokens.Space.lg)
        ) { subPage ->
            if (subPage == null) {
                // Root Grouped Settings List
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(top = V5Tokens.Space.sm, bottom = 44.dp),
                    verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.xl)
                ) {
                    V5SettingsGroup(title = "外观与触感") {
                        Column(modifier = Modifier.padding(V5Tokens.Space.lg), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Muse 界面风格", fontWeight = FontWeight.Medium, fontSize = V5Tokens.TypeSize.body)
                            V5SegmentedControl(
                                items = com.pocketforge.agent.ui.design.MuseThemeMode.entries.map { it.label },
                                selectedIndex = com.pocketforge.agent.ui.design.MuseThemeMode.entries.indexOf(themeMode).coerceAtLeast(0),
                                onSelect = { idx -> vm.setThemeMode(com.pocketforge.agent.ui.design.MuseThemeMode.entries[idx]) }
                            )
                        }
                    }

                    V5SettingsGroup(title = "模型生态") {
                        V5SettingsRow(
                            icon = Icons.Rounded.Hub,
                            title = "模型与服务商",
                            subtitle = "动态拉取 /models 列表、管理密钥与模型开关",
                            trailingText = "${catalogModels.count { it.enabled }} 已启用",
                            onClick = { currentSubPage = SettingsSubPage.PROVIDERS_MODELS }
                        )
                        V5SettingsRow(
                            icon = Icons.Rounded.AccountTree,
                            title = "子智能体路由",
                            subtitle = "主控、编码、视觉、深研、压缩专员独立绑定模型",
                            trailingText = "6 角色",
                            onClick = { currentSubPage = SettingsSubPage.ROLE_ROUTER }
                        )
                        val totalMcpTools = mcpStatuses.sumOf { it.toolCount }
                        V5SettingsRow(
                            icon = Icons.Rounded.CloudSync,
                            title = "MCP 外部工具扩展",
                            subtitle = "接入 Streamable HTTP MCP 服务器，动态挂载外部工具",
                            trailingText = if (totalMcpTools > 0) "$totalMcpTools 工具" else "${mcpStatuses.size} 服务",
                            showDivider = false,
                            onClick = { currentSubPage = SettingsSubPage.MCP_SERVERS }
                        )
                    }

                    V5SettingsGroup(title = "运行护栏与存储") {
                        V5SettingsRow(
                            icon = Icons.Rounded.Compress,
                            title = "上下文与算力预算",
                            subtitle = "自动压缩策略、单任务预算熔断与调用统计",
                            trailingText = if (guardrails.maxTaskTokenBudget <= 0) "无限制" else "${guardrails.maxTaskTokenBudget / 1000}K 护栏",
                            onClick = { currentSubPage = SettingsSubPage.CONTEXT_BUDGET }
                        )
                        V5SettingsRow(
                            icon = Icons.Rounded.Storage,
                            title = "存储与加密备份",
                            subtitle = "自动缓存清理规则与 AES-256 离线迁移包",
                            trailingText = "${String.format("%.1f", globalStorage.totalMb)} MB",
                            showDivider = false,
                            onClick = { currentSubPage = SettingsSubPage.STORAGE_BACKUP }
                        )
                    }

                    V5SettingsGroup(title = "系统与显示") {
                        V5SettingsRow(
                            icon = Icons.Rounded.CastConnected,
                            title = "多端设备互联",
                            subtitle = "连接云服务器与家里电脑，支持 AI 操控与虚拟屏实时画面",
                            trailingText = if (remoteHub.connected) "${remoteHub.nodes.size} 台在线" else "未连接",
                            onClick = { currentSubPage = SettingsSubPage.REMOTE_DEVICES }
                        )
                        V5SettingsRow(
                            icon = Icons.Rounded.Security,
                            title = "权限与安全审计",
                            subtitle = "无线调试自动提权、离屏虚拟屏、无障碍与安全门禁",
                            trailingText = when {
                                wirelessAdb.phase == WirelessAdbPhase.ELEVATED || shizukuStatus == ShizukuBridgeStatus.GRANTED -> "已提权"
                                a11yInstance != null -> "已就绪"
                                else -> "待配置"
                            },
                            onClick = { currentSubPage = SettingsSubPage.SECURITY_PERMS }
                        )
                        V5SettingsRow(
                            icon = Icons.Rounded.AspectRatio,
                            title = "界面显示比例",
                            subtitle = "点按循环切换全局密度 (68% ~ 100%)",
                            trailingText = "${(uiScale * 100).toInt()}%",
                            showDivider = false,
                            onClick = { vm.cycleUiScaleFactor() }
                        )
                    }
                }
            } else {
                // Secondary Subpage Container (no redundant second back row!)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(top = V5Tokens.Space.sm, bottom = 84.dp),
                    verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.lg)
                ) {
                    when (subPage) {
                        SettingsSubPage.PROVIDERS_MODELS -> {
                            V5SettingsGroup(title = "已配置服务商") {
                                providers.forEachIndexed { idx, p ->
                                    V5SettingsRow(
                                        icon = Icons.Rounded.CloudSync,
                                        title = p.name,
                                        subtitle = p.baseUrl,
                                        showDivider = idx < providers.lastIndex,
                                        trailingContent = {
                                            V5Button(
                                                text = if (isSyncing) "同步中" else "拉取模型",
                                                icon = Icons.Rounded.Refresh,
                                                primary = false,
                                                enabled = !isSyncing,
                                                onClick = { vm.syncProviderModels(p.id) }
                                            )
                                        }
                                    )
                                }
                            }

                            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(V5Tokens.Space.md)) {
                                Text("语义向量 Embedding（记忆引擎升级）", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = embeddingStatus,
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                                Spacer(Modifier.height(8.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = embEndpointInput,
                                        onValueChange = { embEndpointInput = it },
                                        label = { Text("Embedding Endpoint URL") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = embModelInput,
                                        onValueChange = { embModelInput = it },
                                        label = { Text("Embedding 模型（默认 nvidia/nemotron-3.5-embed-1b）") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = embKeyInput,
                                        onValueChange = { embKeyInput = it },
                                        label = { Text("NVIDIA_API_KEY 或通用 Embedding Key") },
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation(),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        V5Button(
                                            text = if (isTestingEmbedding) "测试中…" else "保存并测试向量",
                                            enabled = !isTestingEmbedding,
                                            onClick = {
                                                vm.saveAndTestEmbeddingConfig(embEndpointInput, embModelInput, embKeyInput)
                                                embKeyInput = ""
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                        V5Button(
                                            text = "重建旧记忆",
                                            primary = false,
                                            enabled = !isTestingEmbedding,
                                            onClick = { vm.reindexMemoryWithCloudEmbedding() }
                                        )
                                    }
                                }
                            }

                            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(V5Tokens.Space.md)) {
                                Text("更新 OpenCode Go 密钥", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = openCodeKeyInput,
                                        onValueChange = { openCodeKeyInput = it },
                                        placeholder = { Text("oc_sk_...", fontSize = V5Tokens.TypeSize.caption) },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        shape = RoundedCornerShape(V5Tokens.Radius.md),
                                        modifier = Modifier.weight(1f)
                                    )
                                    V5Button("保存", icon = Icons.Rounded.Key, onClick = {
                                        if (openCodeKeyInput.isNotBlank()) {
                                            vm.saveApiSecret(SecureVault.KEY_OPENCODE_GO_API, openCodeKeyInput)
                                            openCodeKeyInput = ""
                                        }
                                    })
                                }
                            }

                            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(V5Tokens.Space.md)) {
                                Text("添加自定义兼容服务商", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(value = newProvName, onValueChange = { newProvName = it }, placeholder = { Text("显示名称") }, singleLine = true, shape = RoundedCornerShape(V5Tokens.Radius.md), modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(value = newProvUrl, onValueChange = { newProvUrl = it }, placeholder = { Text("Base URL") }, singleLine = true, shape = RoundedCornerShape(V5Tokens.Radius.md), modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(value = newProvKey, onValueChange = { newProvKey = it }, placeholder = { Text("API Key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, shape = RoundedCornerShape(V5Tokens.Radius.md), modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(10.dp))
                                V5Button("添加服务商", onClick = {
                                    vm.addCustomProvider(newProvName, newProvUrl, newProvKey)
                                    newProvName = ""; newProvUrl = ""; newProvKey = ""
                                }, modifier = Modifier.fillMaxWidth())
                            }

                            OutlinedTextField(
                                value = modelSearch,
                                onValueChange = { modelSearch = it },
                                placeholder = { Text("搜索模型名称或 ID", fontSize = V5Tokens.TypeSize.caption) },
                                singleLine = true,
                                shape = RoundedCornerShape(V5Tokens.Radius.md),
                                modifier = Modifier.fillMaxWidth()
                            )

                            val models = catalogModels.filter { modelSearch.isBlank() || it.name.contains(modelSearch, true) || it.modelId.contains(modelSearch, true) }
                            V5SettingsGroup(title = "模型列表 (${models.size})") {
                                models.forEachIndexed { idx, m ->
                                    V5SettingsRow(
                                        icon = if (m.starred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                        title = m.name,
                                        subtitle = "${m.modelId} · ${m.maxContextTokens / 1000}K · ${m.rateLabel}",
                                        showDivider = idx < models.lastIndex,
                                        trailingContent = {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                if (m.supportsReasoning) {
                                                    V5Button(
                                                        text = m.reasoningEffort.label,
                                                        primary = false,
                                                        onClick = {
                                                            val all = ReasoningEffort.entries
                                                            val next = all[(all.indexOf(m.reasoningEffort) + 1) % all.size]
                                                            vm.updateModelEffort(m.id, next)
                                                        }
                                                    )
                                                }
                                                Switch(checked = m.enabled, onCheckedChange = { vm.toggleModelEnabled(m.id) })
                                            }
                                        },
                                        onClick = { vm.toggleModelStarred(m.id) }
                                    )
                                }
                            }
                        }

                        SettingsSubPage.ROLE_ROUTER -> {
                            val slots = listOf(
                                Triple(SubAgentRole.LEAD_ORCHESTRATOR, "主控编排大脑", false),
                                Triple(SubAgentRole.APK_BUILDER, "端侧工程编码", false),
                                Triple(SubAgentRole.GUI_NAVIGATOR, "虚拟副屏视觉领航", true),
                                Triple(SubAgentRole.DEEP_RESEARCHER, "多标签网页深研", false),
                                Triple(SubAgentRole.CONTEXT_COMPACTOR, "上下文无损压缩专员", false),
                                Triple(SubAgentRole.GITHUB_ENGINEER, "GitHub 研发协同", false)
                            )
                            V5SettingsGroup(title = "点击任意角色选择要绑定的模型") {
                                slots.forEachIndexed { idx, (role, label, mustVision) ->
                                    val boundId = roleRouting[role].orEmpty()
                                    val boundName = catalogModels.find { it.id == boundId }?.name ?: boundId
                                    V5SettingsRow(
                                        icon = Icons.Rounded.AccountTree,
                                        title = label,
                                        subtitle = "当前：$boundName" + if (mustVision) " · 限定多模态视觉" else "",
                                        trailingText = "更换",
                                        showDivider = idx < slots.lastIndex,
                                        onClick = {
                                            rolePickerSearch = ""
                                            pickingRoleTarget = Triple(role, label, mustVision)
                                        }
                                    )
                                }
                            }
                        }

                        SettingsSubPage.CONTEXT_BUDGET -> {
                            V5SurfaceCard(color = V5Tokens.Colors.S1) {
                                Text("单任务消耗护栏", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                                Text(
                                    text = if (guardrails.maxTaskTokenBudget <= 0) "当前已设为无限制：长程复杂任务将全程自主执行不暂停"
                                    else "单任务累计超过该阈值时将暂停询问是否继续",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.micro
                                )
                                Spacer(Modifier.height(8.dp))
                                val budgets = listOf(100_000 to "100K", 300_000 to "300K", 1_000_000 to "1M", 0 to "无限制")
                                val selectedBudgetIdx = budgets.indexOfFirst {
                                    if (it.first == 0) guardrails.maxTaskTokenBudget <= 0
                                    else it.first == guardrails.maxTaskTokenBudget
                                }.let { if (it >= 0) it else 1 }
                                V5SegmentedControl(
                                    items = budgets.map { it.second },
                                    selectedIndex = selectedBudgetIdx,
                                    onSelect = { vm.updateGuardrails(guardrails.copy(maxTaskTokenBudget = budgets[it].first)) }
                                )
                                Spacer(Modifier.height(14.dp))
                                Text("连续同错重试上限", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                                Spacer(Modifier.height(8.dp))
                                val retries = listOf(3, 4, 6)
                                V5SegmentedControl(
                                    items = retries.map { "${it}次" },
                                    selectedIndex = retries.indexOf(guardrails.maxIdenticalErrorStreak).coerceAtLeast(1),
                                    onSelect = { vm.updateGuardrails(guardrails.copy(maxIdenticalErrorStreak = retries[it])) }
                                )
                            }

                            V5SurfaceCard(color = V5Tokens.Colors.S1) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("累计 Token 与缓存命中", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                                    Text(
                                        "缓存 ${usage.overallCacheHitPercent}%",
                                        color = if (usage.overallCacheHitPercent > 0) V5Tokens.Colors.Success else V5Tokens.Colors.TextSecondary,
                                        fontSize = V5Tokens.TypeSize.caption,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "请求 ${usage.totalRequests} 次 · 输入 ${usage.totalInputTokens} · 输出 ${usage.totalOutputTokens}",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption,
                                    fontFamily = FontFamily.Monospace
                                )
                                Spacer(Modifier.height(4.dp))
                                val ttftLabel = if (usage.lastTtftMs > 0L) "${usage.lastTtftMs}ms" else "--"
                                Text(
                                    "Prompt 缓存：本轮 ${usage.lastCacheHitPercent}% · 累计命中 ${usage.totalCachedInputTokens} · 首字 $ttftLabel",
                                    color = if (usage.totalCachedInputTokens > 0L) V5Tokens.Colors.Success else V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.micro,
                                    fontFamily = FontFamily.Monospace
                                )
                                Spacer(Modifier.height(10.dp))
                                V5Button(
                                    text = "打开当前会话压缩工作台",
                                    onClick = { vm.openModal(CommercialModalType.CONTEXT_STUDIO) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        SettingsSubPage.STORAGE_BACKUP -> {
                            V5SettingsGroup(title = "存储治理") {
                                V5SettingsRow(
                                    icon = Icons.Rounded.Storage,
                                    title = "浏览全屏文件与缓存管理",
                                    subtitle = "已用 ${String.format("%.1f", globalStorage.totalMb)} MB · 可释放 ${String.format("%.1f", globalStorage.reclaimableMb)} MB",
                                    onClick = { vm.openFullscreenSub(FullscreenSubScreen.SANDBOX_FILE_MANAGER) }
                                )
                                V5SettingsRow(
                                    icon = Icons.Rounded.CloudSync,
                                    title = "导出 AES-256 加密备份包",
                                    subtitle = "打包配置、技能包与会话元数据为 .pfbackup",
                                    showDivider = false,
                                    onClick = { vm.exportEncryptedBackup() }
                                )
                            }
                            V5Button(
                                text = "一键清空全部临时缓存",
                                onClick = { vm.purgeAllResidualsGlobal() },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        SettingsSubPage.SECURITY_PERMS -> {
                            // Dedicated Built-in Wireless Debugging Auto-Elevation Card
                            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("无线调试自动提权", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                                        Text(
                                            text = wirelessAdb.statusDetail,
                                            color = V5Tokens.Colors.TextSecondary,
                                            fontSize = V5Tokens.TypeSize.micro
                                        )
                                    }
                                    val (tagText, tagColor, tagBg) = when (wirelessAdb.phase) {
                                        WirelessAdbPhase.ELEVATED -> Triple("已提权生效", V5Tokens.Colors.Success, V5Tokens.Colors.SuccessSoft)
                                        WirelessAdbPhase.CONNECTING -> Triple("自动握手中", V5Tokens.Colors.Brand, V5Tokens.Colors.BrandSoft)
                                        WirelessAdbPhase.PAIRING_NEEDED -> Triple("待首次配对", V5Tokens.Colors.Warning, V5Tokens.Colors.WarningSoft)
                                        else -> Triple(if (wirelessAdb.hasPairedBefore) "监听中" else "未绑定", V5Tokens.Colors.TextSecondary, V5Tokens.Colors.S2)
                                    }
                                    V5Tag(tagText, color = tagColor, containerColor = tagBg)
                                }

                                Spacer(Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    V5Button(
                                        text = if (wirelessAdb.hasPairedBefore) "重新配对" else "通知栏免切屏配对",
                                        primary = wirelessAdb.phase != WirelessAdbPhase.ELEVATED && !wirelessAdb.hasPairedBefore,
                                        onClick = {
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                            ) {
                                                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            } else {
                                                vm.startWirelessPairingNotification(context)
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    V5Button(
                                        text = if (wirelessAdb.phase == WirelessAdbPhase.ELEVATED) "已连接" else "立即检测提权",
                                        primary = wirelessAdb.hasPairedBefore && wirelessAdb.phase != WirelessAdbPhase.ELEVATED,
                                        onClick = { vm.triggerWirelessAutoReconnect() },
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = if (showInlinePairBox) "收起分屏直填框 ▴" else "分屏/小窗模式下直接在此输入配对码 ▾",
                                    color = V5Tokens.Colors.Brand,
                                    fontSize = V5Tokens.TypeSize.micro,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.v5Pressable { showInlinePairBox = !showInlinePairBox }
                                )

                                if (showInlinePairBox) {
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        OutlinedTextField(
                                            value = wirelessCodeInput,
                                            onValueChange = { wirelessCodeInput = it.filter(Char::isDigit).take(6) },
                                            placeholder = { Text("6 位配对码", fontSize = V5Tokens.TypeSize.caption) },
                                            singleLine = true,
                                            shape = RoundedCornerShape(V5Tokens.Radius.md),
                                            modifier = Modifier.weight(1.1f)
                                        )
                                        OutlinedTextField(
                                            value = wirelessPortInput,
                                            onValueChange = { wirelessPortInput = it.filter(Char::isDigit).take(5) },
                                            placeholder = {
                                                Text(
                                                    if (wirelessAdb.pairingPort > 0) "已抓:${wirelessAdb.pairingPort}" else "端口(自动)",
                                                    fontSize = V5Tokens.TypeSize.caption
                                                )
                                            },
                                            singleLine = true,
                                            shape = RoundedCornerShape(V5Tokens.Radius.md),
                                            modifier = Modifier.weight(0.9f)
                                        )
                                        V5Button(
                                            text = "绑定",
                                            enabled = wirelessCodeInput.length == 6,
                                            onClick = {
                                                vm.submitWirelessPairingCode(context, wirelessCodeInput, wirelessPortInput)
                                                wirelessCodeInput = ""
                                            }
                                        )
                                    }
                                }
                            }

                            V5SettingsGroup(title = "执行环境与特权通道") {
                                V5SettingsRow(
                                    icon = Icons.Rounded.Refresh,
                                    title = "开启无线调试后自动无感提权",
                                    subtitle = if (shizukuAutoAuth) "已开启：只要打开系统「无线调试」，后台自动发现端口并静默提权"
                                    else "已关闭：仅在你手动点击「立即检测提权」时连接",
                                    trailingContent = {
                                        Switch(
                                            checked = shizukuAutoAuth,
                                            onCheckedChange = { vm.setShizukuAutoAuth(it) }
                                        )
                                    }
                                )
                                V5SettingsRow(
                                    icon = Icons.Rounded.Security,
                                    title = "系统通知监听（通知感知）",
                                    subtitle = if (com.pocketforge.core.runtime.NotificationInboxStore.isListenerConnected) {
                                        "已连接 · 已缓存 ${com.pocketforge.core.runtime.NotificationInboxStore.count()} 条通知，Agent 可随时汇总或提取验证码"
                                    } else {
                                        "点此授权「通知使用权」，让 Agent 读取/汇总手机通知"
                                    },
                                    trailingText = if (com.pocketforge.core.runtime.NotificationInboxStore.isListenerConnected) "已开启" else "去授权",
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    }
                                )
                                V5SettingsRow(
                                    icon = Icons.Rounded.Smartphone,
                                    title = "离屏 VirtualDisplay 沙盒",
                                    subtitle = "显示通道 #${vdState.displayId} · 点击打开实时交互驾驶舱",
                                    trailingText = if (vdState.isReady) "打开" else "待命",
                                    onClick = { vm.openModal(CommercialModalType.VIRTUAL_COCKPIT) }
                                )
                                V5SettingsRow(
                                    icon = Icons.Rounded.Shield,
                                    title = "外部 Shizuku 协同桥（可选）",
                                    subtitle = when (shizukuStatus) {
                                        ShizukuBridgeStatus.GRANTED -> "特权通道已生效（无线调试直连或 Shizuku 均已就绪）"
                                        ShizukuBridgeStatus.RUNNING_UNGRANTED -> "检测到外部 Shizuku 运行中 · 点击授权"
                                        ShizukuBridgeStatus.NOT_RUNNING -> "无需额外安装 Shizuku，使用上方无线调试即可直接提权"
                                    },
                                    trailingText = when (shizukuStatus) {
                                        ShizukuBridgeStatus.GRANTED -> "已就绪"
                                        ShizukuBridgeStatus.RUNNING_UNGRANTED -> "点击授权"
                                        ShizukuBridgeStatus.NOT_RUNNING -> "刷新"
                                    },
                                    onClick = { vm.requestShizukuAuth() }
                                )
                                V5SettingsRow(
                                    icon = Icons.Rounded.Security,
                                    title = "系统无障碍服务",
                                    subtitle = if (a11yInstance != null) "已激活运行中" else "点击前往系统设置开启",
                                    onClick = {
                                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    }
                                )
                                V5SettingsRow(
                                    icon = Icons.Rounded.AspectRatio,
                                    title = "桌面跨应用悬浮胶囊",
                                    subtitle = "退回手机桌面时显示迷你控制条",
                                    showDivider = false,
                                    onClick = { vm.toggleFloatingCapsule(context, true) }
                                )
                            }

                            V5SettingsGroup(title = "高危动作审批门禁 (点按切换)") {
                                hitlPolicies.forEachIndexed { idx, hp ->
                                    V5SettingsRow(
                                        icon = Icons.Rounded.Shield,
                                        title = hp.actionTitle,
                                        trailingText = hp.mode.label,
                                        showDivider = idx < hitlPolicies.lastIndex,
                                        onClick = { vm.cycleHitlPolicy(hp.id) }
                                    )
                                }
                            }

                            if (savedCookies.isNotEmpty()) {
                                V5SettingsGroup(title = "站点登录态保险箱") {
                                    savedCookies.forEachIndexed { idx, dom ->
                                        V5SettingsRow(
                                            icon = Icons.Rounded.Cookie,
                                            title = dom,
                                            showDivider = idx < savedCookies.lastIndex,
                                            trailingContent = {
                                                V5IconButton(
                                                    icon = Icons.Rounded.DeleteOutline,
                                                    tint = V5Tokens.Colors.Danger,
                                                    onClick = { vm.clearDomainCookie(dom) }
                                                )
                                            }
                                        )
                                    }
                                }
                            }

                            if (auditLogs.isNotEmpty()) {
                                V5SettingsGroup(title = "隐私安全审计流水") {
                                    auditLogs.take(6).forEachIndexed { idx, log ->
                                        V5SettingsRow(
                                            icon = Icons.Rounded.Security,
                                            title = log.tag,
                                            subtitle = log.detail,
                                            showDivider = idx < minOf(5, auditLogs.lastIndex)
                                        )
                                    }
                                }
                            }
                        }

                        SettingsSubPage.MCP_SERVERS -> {
                            V5Button(
                                text = "打开扩展商店（一键发现 MCP / 技能 / 插件包）",
                                onClick = {
                                    onCloseSettings?.invoke()
                                    vm.openFullscreenSub(com.pocketforge.agent.ui.FullscreenSubScreen.EXTENSION_STORE)
                                },
                                modifier = Modifier.fillMaxWidth()
                            )

                            V5SettingsGroup(title = "已挂载的 MCP 服务器") {
                                if (mcpStatuses.isEmpty()) {
                                    V5SettingsRow(
                                        icon = Icons.Rounded.CloudSync,
                                        title = "暂未配置外部 MCP 服务",
                                        subtitle = "在下方填入 Streamable HTTP MCP 地址（如 Notion / 飞书 / 自建网关）即可动态扩展 Agent 工具集。",
                                        showDivider = false
                                    )
                                } else {
                                    mcpStatuses.forEachIndexed { idx, status ->
                                        val cfg = status.config
                                        val subText = buildString {
                                            append(cfg.endpointUrl)
                                            if (status.connected) {
                                                append(" · ✅ 已挂载 ${status.toolCount} 个工具")
                                                if (status.toolNames.isNotEmpty()) {
                                                    append("\n")
                                                    append(status.toolNames.take(4).joinToString(", "))
                                                    if (status.toolNames.size > 4) append(" …")
                                                }
                                            } else if (!status.lastError.isNullOrBlank()) {
                                                append("\n⚠️ ${status.lastError}")
                                            } else if (!cfg.enabled) {
                                                append(" · 已停用")
                                            } else {
                                                append(" · 待同步")
                                            }
                                        }
                                        V5SettingsRow(
                                            icon = Icons.Rounded.CloudSync,
                                            title = cfg.name,
                                            subtitle = subText,
                                            showDivider = idx < mcpStatuses.lastIndex,
                                            trailingContent = {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Switch(
                                                        checked = cfg.enabled,
                                                        onCheckedChange = { vm.toggleMcpServer(cfg.id, it) }
                                                    )
                                                    V5IconButton(
                                                        icon = Icons.Rounded.DeleteOutline,
                                                        tint = V5Tokens.Colors.Danger,
                                                        onClick = { vm.removeMcpServer(cfg.id) }
                                                    )
                                                }
                                            }
                                        )
                                    }
                                }
                            }

                            if (mcpStatuses.isNotEmpty()) {
                                V5Button(
                                    text = if (isSyncingMcp) "正在握手并同步工具列表…" else "重新连接并刷新全部 MCP 工具",
                                    primary = false,
                                    enabled = !isSyncingMcp,
                                    onClick = { vm.syncAllMcpServers() },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            V5SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(V5Tokens.Space.lg),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        "挂载新 MCP 服务器 (Streamable HTTP)",
                                        color = V5Tokens.Colors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = V5Tokens.TypeSize.body
                                    )
                                    Text(
                                        "Token 使用 Android Keystore AES-256-GCM 硬件加密保存；挂载成功后所有会话与空间立即可用。",
                                        color = V5Tokens.Colors.TextSecondary,
                                        fontSize = V5Tokens.TypeSize.caption
                                    )
                                    OutlinedTextField(
                                        value = newMcpName,
                                        onValueChange = { newMcpName = it },
                                        label = { Text("服务器名称（如 Notion / NAS）") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = newMcpUrl,
                                        onValueChange = { newMcpUrl = it },
                                        label = { Text("MCP Endpoint URL (https://.../mcp)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = newMcpToken,
                                        onValueChange = { newMcpToken = it },
                                        label = { Text("Bearer Token（可选）") },
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation(),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    V5Button(
                                        text = if (isSyncingMcp) "连接中…" else "添加并自动发现工具",
                                        enabled = newMcpUrl.isNotBlank() && !isSyncingMcp,
                                        onClick = {
                                            vm.addMcpServer(newMcpName, newMcpUrl, newMcpToken)
                                            newMcpName = ""
                                            newMcpUrl = ""
                                            newMcpToken = ""
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }

                        SettingsSubPage.REMOTE_DEVICES -> {
                            val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                            val effectiveRelay = remoteUrlInput.trim().ifBlank { "ws://你的云服务器IP:8765" }
                            val effectiveToken = remoteTokenInput.trim().ifBlank { "your_secret_token" }
                            val linuxCmd = "npm install && node relay_server.js --port 8765 --token $effectiveToken --name cloud-linux"
                            val winCmd = "npm install && node windows_node.js --relay $effectiveRelay --token $effectiveToken --name home-pc"

                            // 1. Clean Hero Connection Card
                            V5SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(androidx.compose.foundation.shape.CircleShape)
                                                .background(
                                                    when {
                                                        remoteHub.connected -> V5Tokens.Colors.Success
                                                        remoteHub.connecting -> V5Tokens.Colors.Warning
                                                        else -> V5Tokens.Colors.TextMuted
                                                    }
                                                )
                                        )
                                        Column {
                                            Text(
                                                text = when {
                                                    remoteHub.connected -> "云中枢已互联"
                                                    remoteHub.connecting -> "正在建立加密通道..."
                                                    else -> "尚未连接云中枢"
                                                },
                                                fontSize = V5Tokens.TypeSize.body,
                                                fontWeight = FontWeight.SemiBold,
                                                color = V5Tokens.Colors.TextPrimary
                                            )
                                            Text(
                                                text = remoteHub.statusText,
                                                fontSize = V5Tokens.TypeSize.caption,
                                                color = V5Tokens.Colors.TextSecondary
                                            )
                                        }
                                    }
                                    if (remoteHub.connected) {
                                        V5Button(
                                            text = "断开",
                                            primary = false,
                                            onClick = { vm.disconnectRemoteHub() }
                                        )
                                    }
                                }
                            }

                            // 2. Online Devices List (with 1-tap Virtual Screen Casting!)
                            if (remoteHub.nodes.isNotEmpty()) {
                                V5SettingsGroup(title = "在线互联设备 (${remoteHub.nodes.size})") {
                                    remoteHub.nodes.forEachIndexed { idx, node ->
                                        val isCasting = remoteHub.activeScreenNodeId == node.nodeId
                                        V5SettingsRow(
                                            icon = if (node.hasScreen) Icons.Rounded.Computer else Icons.Rounded.Dns,
                                            title = node.name,
                                            subtitle = buildString {
                                                append(node.os)
                                                if (node.hasScreen) append(" · ${node.width}×${node.height}")
                                                append(" · id=${node.nodeId}")
                                            },
                                            iconTint = if (isCasting) V5Tokens.Colors.Success else V5Tokens.Colors.Brand,
                                            showDivider = idx < remoteHub.nodes.lastIndex,
                                            trailingContent = {
                                                if (node.hasScreen) {
                                                    V5Button(
                                                        text = if (isCasting) "查看画面" else "投屏到虚拟屏",
                                                        primary = !isCasting,
                                                        onClick = {
                                                            vm.selectVirtualScreenSource(node.nodeId)
                                                            vm.openModal(com.pocketforge.agent.ui.CommercialModalType.VIRTUAL_COCKPIT)
                                                        }
                                                    )
                                                } else {
                                                    Text(
                                                        "Shell 就绪",
                                                        fontSize = V5Tokens.TypeSize.caption,
                                                        color = V5Tokens.Colors.Success,
                                                        fontWeight = FontWeight.Medium
                                                    )
                                                }
                                            }
                                        )
                                    }
                                }
                            }

                            // 3. Clean Relay Connection Form
                            V5SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(
                                        "云中枢连接配置",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = V5Tokens.TypeSize.body,
                                        color = V5Tokens.Colors.TextPrimary
                                    )
                                    OutlinedTextField(
                                        value = remoteUrlInput,
                                        onValueChange = { remoteUrlInput = it },
                                        label = { Text("云服务器中枢地址 (ws:// 或 wss://)") },
                                        placeholder = { Text("ws://你的云服务器IP:8765") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(V5Tokens.Radius.md),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedTextField(
                                            value = remoteTokenInput,
                                            onValueChange = { remoteTokenInput = it },
                                            label = { Text("互联鉴权密钥 Token") },
                                            placeholder = { Text("三端一致的私密密钥") },
                                            singleLine = true,
                                            visualTransformation = PasswordVisualTransformation(),
                                            shape = RoundedCornerShape(V5Tokens.Radius.md),
                                            modifier = Modifier.weight(1f)
                                        )
                                        V5Button(
                                            text = "随机",
                                            primary = false,
                                            onClick = {
                                                val rnd = "pf_" + java.util.UUID.randomUUID().toString().replace("-", "").take(16)
                                                remoteTokenInput = rnd
                                                clipboard.setText(androidx.compose.ui.text.AnnotatedString(rnd))
                                                vm.showToastMessage("已生成并复制随机密钥")
                                            }
                                        )
                                    }
                                    V5Button(
                                        text = if (remoteHub.connecting) "连接中..." else "保存并连接中枢",
                                        enabled = remoteUrlInput.isNotBlank() && remoteTokenInput.isNotBlank() && !remoteHub.connecting,
                                        onClick = { vm.connectRemoteHub(remoteUrlInput, remoteTokenInput) },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            // 4. Collapsible 3-Step Setup Guide (clean by default, 1-tap copy when expanded)
                            V5SurfaceCard(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { showRemoteGuide = !showRemoteGuide }
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(
                                                "3 步快速接入指南",
                                                fontSize = V5Tokens.TypeSize.body,
                                                fontWeight = FontWeight.SemiBold,
                                                color = V5Tokens.Colors.TextPrimary
                                            )
                                            Text(
                                                "无需家里公网 IP · 电脑主动出站加密连云服务器",
                                                fontSize = V5Tokens.TypeSize.caption,
                                                color = V5Tokens.Colors.TextSecondary
                                            )
                                        }
                                        Text(
                                            if (showRemoteGuide) "收起 ▴" else "展开命令 ▾",
                                            fontSize = V5Tokens.TypeSize.caption,
                                            color = V5Tokens.Colors.Brand,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }

                                    if (showRemoteGuide) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                "① Linux 云服务器（放行 8765 端口，进入 remote-hub/node 目录执行）",
                                                fontSize = V5Tokens.TypeSize.caption,
                                                fontWeight = FontWeight.Medium,
                                                color = V5Tokens.Colors.TextPrimary
                                            )
                                            Surface(
                                                color = V5Tokens.Colors.S2,
                                                shape = RoundedCornerShape(V5Tokens.Radius.md),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .v5Pressable {
                                                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(linuxCmd))
                                                        vm.showToastMessage("已复制 Linux 云服务器启动命令")
                                                    }
                                            ) {
                                                Text(
                                                    text = "$linuxCmd\n（点此一键复制）",
                                                    fontSize = V5Tokens.TypeSize.micro,
                                                    color = V5Tokens.Colors.TextSecondary,
                                                    modifier = Modifier.padding(10.dp)
                                                )
                                            }

                                            Text(
                                                "② 家里 Windows 主机（进入 remote-hub/node 目录执行，免 Python）",
                                                fontSize = V5Tokens.TypeSize.caption,
                                                fontWeight = FontWeight.Medium,
                                                color = V5Tokens.Colors.TextPrimary
                                            )
                                            Surface(
                                                color = V5Tokens.Colors.S2,
                                                shape = RoundedCornerShape(V5Tokens.Radius.md),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .v5Pressable {
                                                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(winCmd))
                                                        vm.showToastMessage("已复制 Windows 主机启动命令")
                                                    }
                                            ) {
                                                Text(
                                                    text = "$winCmd\n（点此一键复制）",
                                                    fontSize = V5Tokens.TypeSize.micro,
                                                    color = V5Tokens.Colors.TextSecondary,
                                                    modifier = Modifier.padding(10.dp)
                                                )
                                            }

                                            Text(
                                                "③ 手机端点击上方「保存并连接中枢」，AI 即自动获得远程操控工具，虚拟屏也可一键切换查看电脑实时桌面。",
                                                fontSize = V5Tokens.TypeSize.caption,
                                                color = V5Tokens.Colors.TextMuted
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Searchable Role Model Picker Bottom Sheet
    pickingRoleTarget?.let { (role, roleLabel, mustVision) ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val boundId = roleRouting[role].orEmpty()
        val candidates = catalogModels
            .filter { m ->
                m.enabled &&
                    (!mustVision || m.supportsVision) &&
                    (rolePickerSearch.isBlank() ||
                        m.name.contains(rolePickerSearch, ignoreCase = true) ||
                        m.modelId.contains(rolePickerSearch, ignoreCase = true) ||
                        m.providerDisplayName.contains(rolePickerSearch, ignoreCase = true))
            }
            .sortedByDescending { it.starred }

        ModalBottomSheet(
            onDismissRequest = { pickingRoleTarget = null },
            sheetState = sheetState,
            containerColor = V5Tokens.Colors.Bg,
            contentColor = V5Tokens.Colors.TextPrimary,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("为「$roleLabel」选择模型", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)
                Text(
                    if (mustVision) "已自动筛选支持多模态视觉的可用模型 (${candidates.size})"
                    else "从已启用目录中选择绑定模型 (${candidates.size})",
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.micro
                )

                OutlinedTextField(
                    value = rolePickerSearch,
                    onValueChange = { rolePickerSearch = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, null, tint = V5Tokens.Colors.TextMuted, modifier = Modifier.size(18.dp)) },
                    placeholder = { Text("搜索模型名称、ID 或服务商...", fontSize = V5Tokens.TypeSize.caption) },
                    singleLine = true,
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    modifier = Modifier.fillMaxWidth()
                )

                candidates.forEach { m ->
                    val selected = m.id == boundId
                    V5SurfaceCard(
                        color = V5Tokens.Colors.S1,
                        selected = selected,
                        padding = PaddingValues(14.dp),
                        onClick = {
                            vm.bindRoleModelExplicit(role, m)
                            pickingRoleTarget = null
                        }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (m.starred) {
                                        Icon(Icons.Rounded.Star, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(14.dp))
                                    }
                                    Text(m.name, fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                                    if (m.supportsVision) {
                                        V5Tag("视觉", color = V5Tokens.Colors.SpaceApk, containerColor = V5Tokens.Colors.SpaceApk.copy(alpha = 0.14f))
                                    }
                                }
                                Text(
                                    "${m.providerDisplayName} · ${m.maxContextTokens / 1000}K · ${m.rateLabel}",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.micro,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            if (selected) {
                                Icon(Icons.Rounded.Check, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun V5MediaOcrStudioSubpage(
    vm: MainViewModel,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val mediaConsole by vm.mediaConsoleOutput.collectAsState()
    var watermarkText by rememberSaveable { mutableStateOf("PocketForge Studio") }
    var trimStartSec by rememberSaveable { mutableStateOf("0") }
    var trimEndSec by rememberSaveable { mutableStateOf("10") }
    var pendingImageMode by rememberSaveable { mutableStateOf("ocr") }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.runImageOcrOrFilter(context, uri, pendingImageMode, watermarkText)
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            vm.runVideoHardwareTrim(context, uri, trimStartSec.toIntOrNull() ?: 0, trimEndSec.toIntOrNull() ?: 10, watermarkText)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(V5Tokens.Colors.Bg)
            .padding(V5Tokens.Space.lg),
        verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.lg)
    ) {
        if (onBack != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.v5Pressable(onClick = onBack)
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = V5Tokens.Colors.TextPrimary, modifier = Modifier.size(20.dp))
                Text("音视频与图像工作站", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.Bold)
            }
        }

        V5SurfaceCard(color = V5Tokens.Colors.S1) {
            Text("离线中英文 OCR 与图像水印", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = watermarkText,
                onValueChange = { watermarkText = it },
                label = { Text("水印或字幕文本") },
                singleLine = true,
                shape = RoundedCornerShape(V5Tokens.Radius.md),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                V5Button("选图提取文字", icon = Icons.Rounded.DocumentScanner, onClick = { pendingImageMode = "ocr"; imagePicker.launch("image/*") }, modifier = Modifier.weight(1f))
                V5Button("添加水印", primary = false, onClick = { pendingImageMode = "cyber"; imagePicker.launch("image/*") }, modifier = Modifier.weight(1f))
            }
        }

        V5SurfaceCard(color = V5Tokens.Colors.S1) {
            Text("Media3 硬件视频裁剪", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = trimStartSec, onValueChange = { trimStartSec = it }, label = { Text("起始秒") }, singleLine = true, shape = RoundedCornerShape(V5Tokens.Radius.md), modifier = Modifier.weight(1f))
                OutlinedTextField(value = trimEndSec, onValueChange = { trimEndSec = it }, label = { Text("结束秒") }, singleLine = true, shape = RoundedCornerShape(V5Tokens.Radius.md), modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            V5Button("选择视频硬件导出", icon = Icons.Rounded.Movie, onClick = { videoPicker.launch("video/*") }, modifier = Modifier.fillMaxWidth())
        }

        V5SurfaceCard(color = V5Tokens.Colors.S1) {
            Text(mediaConsole, color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption, fontFamily = FontFamily.Monospace)
        }
    }
}
