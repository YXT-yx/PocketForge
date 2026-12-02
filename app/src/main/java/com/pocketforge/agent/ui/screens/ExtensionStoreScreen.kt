package com.pocketforge.agent.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.design.V5Button
import com.pocketforge.agent.ui.design.V5IconButton
import com.pocketforge.agent.ui.design.V5SegmentedControl
import com.pocketforge.agent.ui.design.V5SurfaceCard
import com.pocketforge.agent.ui.design.V5Tag
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.core.runtime.ExtensionStoreCatalog
import com.pocketforge.core.runtime.McpStoreItem
import com.pocketforge.core.runtime.PluginBundleItem
import com.pocketforge.core.runtime.SkillStoreItem

private sealed class StoreDetailTarget {
    data class Mcp(val item: McpStoreItem) : StoreDetailTarget()
    data class Skill(val item: SkillStoreItem) : StoreDetailTarget()
    data class Plugin(val item: PluginBundleItem) : StoreDetailTarget()
}

/**
 * Fully Online Dynamic 3-Tab Extension Store:
 * - Tab 0: MCP 商店（实时拉取官方 MCP Registry + 云端订阅源 + 分页加载）
 * - Tab 1: 技能商店（实时拉取 GitHub 开源 SKILL.md 仓库 + 自定义仓库/链接导入）
 * - Tab 2: 插件包与订阅源（实时拉取远程 marketplace.json 插件包 + 订阅源管理）
 * - 点击任意卡片可展开详情页，支持在线预览 SKILL.md 与一键流式翻译成简体中文
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtensionStoreScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val mcpStatuses by vm.mcpServerStatuses.collectAsState()
    val isSyncingMcp by vm.isSyncingMcp.collectAsState()
    val onlineMcps by vm.onlineMcpCatalog.collectAsState()
    val nextMcpCursor by vm.onlineMcpNextCursor.collectAsState()
    val onlineSkills by vm.onlineSkillCatalog.collectAsState()
    val onlinePlugins by vm.onlinePluginCatalog.collectAsState()
    val feedUrls by vm.storeFeedUrls.collectAsState()
    val isLoadingStore by vm.isLoadingOnlineStore.collectAsState()
    val sourceSummary by vm.storeSourceSummary.collectAsState()
    val installedSkills by vm.skills.collectAsState()
    val statusBanner by vm.storeStatusBanner.collectAsState()
    val skillPreviewCache by vm.storeSkillPreviewCache.collectAsState()
    val loadingSkillPreviewId by vm.loadingSkillPreviewId.collectAsState()
    val translationCache by vm.storeTranslationCache.collectAsState()
    val translatingItemKey by vm.translatingStoreItemKey.collectAsState()
    val cardChineseSummaries by vm.storeCardChineseSummaries.collectAsState()
    val cardChineseTitles by vm.storeCardChineseTitles.collectAsState()
    val isTranslatingList by vm.isTranslatingStoreList.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var customSkillRepo by rememberSaveable { mutableStateOf(ExtensionStoreCatalog.DEFAULT_GITHUB_SKILL_REPO) }
    var skillImportInput by rememberSaveable { mutableStateOf("") }
    var newFeedUrlInput by rememberSaveable { mutableStateOf("") }
    var tokenPromptTarget by remember { mutableStateOf<McpStoreItem?>(null) }
    var tokenPromptValue by remember { mutableStateOf("") }
    var detailTarget by remember { mutableStateOf<StoreDetailTarget?>(null) }
    var detailModeIndex by remember { mutableIntStateOf(0) } // 0=中文详情, 1=原网页(Web), 2=原文

    // Auto-fetch live online catalog on entering the store
    LaunchedEffect(Unit) {
        vm.refreshOnlineExtensionStore(skillRepoSlug = customSkillRepo)
    }

    val installedMcpEndpoints = remember(mcpStatuses) {
        mcpStatuses.associateBy { it.config.endpointUrl.lowercase() }
    }
    val installedSkillIds = remember(installedSkills) {
        installedSkills.map { it.id }.toSet()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(V5Tokens.Colors.Bg)
    ) {
        // Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = V5Tokens.Space.md, vertical = V5Tokens.Space.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            V5IconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                onClick = onBack
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "在线扩展商店",
                    color = V5Tokens.Colors.TextPrimary,
                    fontSize = V5Tokens.TypeSize.title,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (isTranslatingList) "$sourceSummary · 正在自动翻译中文…" else sourceSummary,
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.caption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            V5IconButton(
                icon = Icons.Rounded.Translate,
                contentDescription = "翻译当前列表为中文",
                onClick = { vm.triggerAutoTranslateStoreLists() }
            )
            V5IconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "刷新全部在线源",
                onClick = {
                    vm.refreshOnlineExtensionStore(
                        mcpQuery = searchQuery,
                        skillRepoSlug = customSkillRepo
                    )
                }
            )
        }

        if (isLoadingStore || isSyncingMcp) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = V5Tokens.Colors.Brand,
                trackColor = V5Tokens.Colors.S2
            )
        }

        // 4-Tab Segmented Control
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = V5Tokens.Space.md, vertical = 6.dp)
        ) {
            V5SegmentedControl(
                items = listOf(
                    "MCP (${onlineMcps.size})",
                    "技能 (${onlineSkills.size})",
                    "插件 (${onlinePlugins.size})",
                    "已安装 (${mcpStatuses.size + installedSkills.size})"
                ),
                selectedIndex = selectedTab,
                onSelect = { selectedTab = it },
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Live Status Banner
        if (statusBanner.isNotBlank()) {
            Surface(
                color = V5Tokens.Colors.BrandSoft,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = V5Tokens.Space.md, vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = statusBanner,
                        color = V5Tokens.Colors.TextPrimary,
                        fontSize = V5Tokens.TypeSize.caption,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { vm.clearStoreBanner() }) {
                        Text("关闭", fontSize = V5Tokens.TypeSize.caption)
                    }
                }
            }
        }

        when (selectedTab) {
            // ================= TAB 0: 全在线 MCP 商店 =================
            0 -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(V5Tokens.Space.md),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(12.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    label = { Text("实时搜索官方 MCP Registry (如 github / search / docs)") },
                                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                V5Button(
                                    text = if (isLoadingStore) "正在联网检索…" else "联网搜索 MCP 注册表",
                                    icon = Icons.Rounded.CloudDownload,
                                    enabled = !isLoadingStore,
                                    onClick = {
                                        vm.refreshOnlineExtensionStore(
                                            mcpQuery = searchQuery,
                                            skillRepoSlug = customSkillRepo
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = "全部列表由官方 MCP Registry 与云端订阅源实时拉取，并自动过滤仅支持手机端的 Streamable HTTP / SSE 远程服务。",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                            }
                        }
                    }

                    if (onlineMcps.isEmpty() && !isLoadingStore) {
                        item {
                            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(16.dp)) {
                                Text(
                                    text = "暂无在线 MCP 目录，请检查网络连接后点击右上角刷新，或在「插件与源」页添加自定义商店源。",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                            }
                        }
                    }

                    items(onlineMcps, key = { "mcp_${it.endpointUrl.lowercase()}" }) { item ->
                        val mcpKey = "mcp:${item.endpointUrl.lowercase()}"
                        McpStoreCard(
                            item = item,
                            chineseTitle = cardChineseTitles[mcpKey],
                            chineseSummary = cardChineseSummaries[mcpKey],
                            installedStatus = installedMcpEndpoints[item.endpointUrl.lowercase()],
                            isBusy = isSyncingMcp,
                            onCardClick = {
                                detailTarget = StoreDetailTarget.Mcp(item)
                                detailModeIndex = 0
                            },
                            onInstallClick = {
                                tokenPromptTarget = item
                                tokenPromptValue = ""
                            },
                            onUninstallClick = { vm.uninstallMcpByEndpoint(item.endpointUrl) }
                        )
                    }

                    if (!nextMcpCursor.isNullOrBlank()) {
                        item {
                            V5Button(
                                text = if (isLoadingStore) "加载中…" else "加载更多在线 MCP",
                                primary = false,
                                enabled = !isLoadingStore,
                                onClick = { vm.loadMoreOnlineMcps(searchQuery) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            // ================= TAB 1: 全在线技能商店 =================
            1 -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(V5Tokens.Space.md),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(12.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "在线 GitHub 技能仓库源",
                                    color = V5Tokens.Colors.TextPrimary,
                                    fontSize = V5Tokens.TypeSize.body,
                                    fontWeight = FontWeight.SemiBold
                                )
                                OutlinedTextField(
                                    value = customSkillRepo,
                                    onValueChange = { customSkillRepo = it },
                                    label = { Text("GitHub 仓库（如 anthropics/skills）") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                V5Button(
                                    text = if (isLoadingStore) "拉取中…" else "从该 GitHub 仓库拉取在线技能列表",
                                    icon = Icons.Rounded.CloudDownload,
                                    primary = false,
                                    enabled = customSkillRepo.contains("/") && !isLoadingStore,
                                    onClick = {
                                        vm.refreshOnlineExtensionStore(
                                            mcpQuery = searchQuery,
                                            skillRepoSlug = customSkillRepo
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    item {
                        V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(12.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "直链导入单个 SKILL.md",
                                    color = V5Tokens.Colors.TextPrimary,
                                    fontSize = V5Tokens.TypeSize.body,
                                    fontWeight = FontWeight.SemiBold
                                )
                                OutlinedTextField(
                                    value = skillImportInput,
                                    onValueChange = { skillImportInput = it },
                                    label = { Text("粘贴 https://github.com/.../SKILL.md 或 Markdown") },
                                    maxLines = 2,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                V5Button(
                                    text = "联网下载并写入本地 L3 技能库",
                                    enabled = skillImportInput.isNotBlank() && !isLoadingStore,
                                    onClick = {
                                        vm.importSkillFromUrlOrMarkdown(skillImportInput)
                                        skillImportInput = ""
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    if (onlineSkills.isEmpty() && !isLoadingStore) {
                        item {
                            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(16.dp)) {
                                Text(
                                    text = "暂未拉取到在线技能（如遇 GitHub 匿名限流，可在设置中配置 GitHub PAT 后刷新）。",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                            }
                        }
                    }

                    items(onlineSkills, key = { it.id }) { skill ->
                        val isInstalled = skill.id in installedSkillIds
                        V5SurfaceCard(
                            color = V5Tokens.Colors.S1,
                            padding = PaddingValues(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    detailTarget = StoreDetailTarget.Skill(skill)
                                    detailModeIndex = 0
                                    if (skill.downloadUrl.isNotBlank() && skill.markdownBody.isBlank()) {
                                        vm.loadOnlineSkillPreview(skill.id, skill.downloadUrl)
                                    }
                                }
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoAwesome,
                                        contentDescription = null,
                                        tint = V5Tokens.Colors.Brand,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    val skKey = "skill:${skill.id}"
                                    val zhSkillTitle = cardChineseTitles[skKey]
                                    Text(
                                        text = if (!zhSkillTitle.isNullOrBlank()) "$zhSkillTitle (${skill.name})" else skill.name,
                                        color = V5Tokens.Colors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = V5Tokens.TypeSize.body,
                                        modifier = Modifier.weight(1f)
                                    )
                                    V5Tag(
                                        text = skill.sourceTag,
                                        color = V5Tokens.Colors.Brand,
                                        containerColor = V5Tokens.Colors.BrandSoft
                                    )
                                }
                                Text(
                                    text = skill.description,
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                                if (skill.downloadUrl.isNotBlank()) {
                                    Text(
                                        text = skill.downloadUrl,
                                        color = V5Tokens.Colors.TextSecondary,
                                        fontSize = V5Tokens.TypeSize.caption,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (isInstalled) {
                                        V5Tag(
                                            text = "已下载安装",
                                            color = V5Tokens.Colors.Success,
                                            containerColor = V5Tokens.Colors.SuccessSoft
                                        )
                                        Spacer(Modifier.weight(1f))
                                        V5Button(
                                            text = "卸载",
                                            icon = Icons.Rounded.DeleteOutline,
                                            primary = false,
                                            onClick = { vm.uninstallSkillById(skill.id) }
                                        )
                                    } else {
                                        V5Button(
                                            text = if (isLoadingStore) "下载中…" else "在线下载安装",
                                            enabled = !isLoadingStore,
                                            onClick = { vm.installSkillStoreItem(skill) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ================= TAB 2: 云端插件包 & 商店源订阅 =================
            2 -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(V5Tokens.Space.md),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(12.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.RssFeed,
                                        contentDescription = null,
                                        tint = V5Tokens.Colors.Brand,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "云端商店订阅源 (marketplace.json)",
                                        color = V5Tokens.Colors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = V5Tokens.TypeSize.body
                                    )
                                }
                                Text(
                                    text = "订阅任意托管在 GitHub 或静态服务器的 marketplace.json，无需更新 APK 即可热同步最新 MCP、技能与插件包。",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                                feedUrls.forEach { url ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = url,
                                            color = V5Tokens.Colors.TextPrimary,
                                            fontSize = V5Tokens.TypeSize.caption,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        V5IconButton(
                                            icon = Icons.Rounded.DeleteOutline,
                                            tint = V5Tokens.Colors.Danger,
                                            onClick = { vm.removeStoreFeedUrl(url) }
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = newFeedUrlInput,
                                    onValueChange = { newFeedUrlInput = it },
                                    label = { Text("添加远程 marketplace.json URL") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                V5Button(
                                    text = "添加并拉取云端源",
                                    icon = Icons.Rounded.Add,
                                    primary = false,
                                    enabled = newFeedUrlInput.isNotBlank() && !isLoadingStore,
                                    onClick = {
                                        vm.addStoreFeedUrl(newFeedUrlInput)
                                        newFeedUrlInput = ""
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    if (onlinePlugins.isEmpty() && !isLoadingStore) {
                        item {
                            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(16.dp)) {
                                Text(
                                    text = "当前云端订阅源未返回插件包（如使用私有 GitHub 仓库的 marketplace.json，请先将 marketplace.json 推送到远端并在设置中填入 GitHub PAT，或添加公开 JSON 源）。",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                            }
                        }
                    }

                    items(onlinePlugins, key = { it.id }) { bundle ->
                        val allMcpsInstalled = bundle.mcpEndpoints.isNotEmpty() && bundle.mcpEndpoints.all {
                            it.endpointUrl.lowercase() in installedMcpEndpoints
                        }
                        V5SurfaceCard(
                            color = V5Tokens.Colors.S1,
                            padding = PaddingValues(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    detailTarget = StoreDetailTarget.Plugin(bundle)
                                    detailModeIndex = 0
                                }
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Extension,
                                        contentDescription = null,
                                        tint = V5Tokens.Colors.Brand,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = bundle.name,
                                        color = V5Tokens.Colors.TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = V5Tokens.TypeSize.body,
                                        modifier = Modifier.weight(1f)
                                    )
                                    V5Tag(
                                        text = bundle.badge,
                                        color = V5Tokens.Colors.Success,
                                        containerColor = V5Tokens.Colors.SuccessSoft
                                    )
                                }
                                Text(
                                    text = bundle.description,
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                                Text(
                                    text = "包含：${bundle.mcpEndpoints.size} 个远程 MCP + ${bundle.skillUrls.size} 个在线 SKILL.md",
                                    color = V5Tokens.Colors.TextPrimary,
                                    fontSize = V5Tokens.TypeSize.caption,
                                    fontWeight = FontWeight.Medium
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (allMcpsInstalled) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.CheckCircle,
                                                contentDescription = null,
                                                tint = V5Tokens.Colors.Success,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                "已装配",
                                                color = V5Tokens.Colors.Success,
                                                fontSize = V5Tokens.TypeSize.caption,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Spacer(Modifier.weight(1f))
                                        V5Button(
                                            text = "卸载",
                                            primary = false,
                                            enabled = !isSyncingMcp,
                                            onClick = { vm.uninstallPluginBundle(bundle) }
                                        )
                                    } else {
                                        V5Button(
                                            text = if (isSyncingMcp) "在线装配中…" else "一键在线装配",
                                            enabled = !isSyncingMcp,
                                            onClick = { vm.installPluginBundle(bundle) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ================= TAB 3: 已安装统一管理 =================
            else -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(V5Tokens.Space.md),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(14.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "已安装扩展总览",
                                    color = V5Tokens.Colors.TextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = V5Tokens.TypeSize.body
                                )
                                Text(
                                    text = "MCP 服务：${mcpStatuses.size} 个（已挂载 ${mcpStatuses.sumOf { it.toolCount }} 个外部工具） · L3 技能：${installedSkills.size} 个 · 订阅源：${feedUrls.size} 个",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                                if (mcpStatuses.isNotEmpty()) {
                                    V5Button(
                                        text = if (isSyncingMcp) "正在重新握手…" else "重新连接并刷新全部已挂载 MCP",
                                        icon = Icons.Rounded.Refresh,
                                        primary = false,
                                        enabled = !isSyncingMcp,
                                        onClick = { vm.syncAllMcpServers() },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }

                    // Section 1: Installed MCP Servers
                    item {
                        Text(
                            text = "已挂载的 MCP 服务 (${mcpStatuses.size})",
                            color = V5Tokens.Colors.TextSecondary,
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (mcpStatuses.isEmpty()) {
                        item {
                            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(14.dp)) {
                                Text(
                                    text = "暂未挂载外部 MCP 服务，可在「MCP」标签页一键挂载。",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                            }
                        }
                    } else {
                        items(mcpStatuses, key = { "inst_mcp_${it.config.id}" }) { status ->
                            val cfg = status.config
                            V5SurfaceCard(
                                color = V5Tokens.Colors.S1,
                                padding = PaddingValues(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        detailTarget = StoreDetailTarget.Mcp(
                                            McpStoreItem(
                                                id = cfg.id,
                                                name = cfg.name,
                                                category = "已挂载 MCP",
                                                summary = if (status.connected) {
                                                    "已连接并发现 ${status.toolCount} 个外部工具。"
                                                } else {
                                                    status.lastError ?: "等待握手同步"
                                                },
                                                endpointUrl = cfg.endpointUrl,
                                                requiresToken = cfg.bearerToken.isNotBlank(),
                                                sourceTag = "本机已装"
                                            )
                                        )
                                        detailModeIndex = 0
                                    }
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Hub,
                                            contentDescription = null,
                                            tint = V5Tokens.Colors.Brand,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = cfg.name,
                                            color = V5Tokens.Colors.TextPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = V5Tokens.TypeSize.body,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Switch(
                                            checked = cfg.enabled,
                                            onCheckedChange = { vm.toggleMcpServer(cfg.id, it) }
                                        )
                                        V5IconButton(
                                            icon = Icons.Rounded.DeleteOutline,
                                            tint = V5Tokens.Colors.Danger,
                                            contentDescription = "卸载 MCP",
                                            onClick = { vm.removeMcpServer(cfg.id) }
                                        )
                                    }
                                    Text(
                                        text = cfg.endpointUrl,
                                        color = V5Tokens.Colors.TextSecondary,
                                        fontSize = V5Tokens.TypeSize.caption,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val statusText = when {
                                        !cfg.enabled -> "⚪ 已停用"
                                        status.connected -> "✅ 已连接 · ${status.toolCount} 个工具" +
                                            if (status.toolNames.isNotEmpty()) " (${status.toolNames.take(3).joinToString(", ")})" else ""
                                        else -> "⚠️ ${status.lastError ?: "未连接"}"
                                    }
                                    Text(
                                        text = statusText,
                                        color = when {
                                            !cfg.enabled -> V5Tokens.Colors.TextSecondary
                                            status.connected -> V5Tokens.Colors.Success
                                            else -> V5Tokens.Colors.Danger
                                        },
                                        fontSize = V5Tokens.TypeSize.caption,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    // Section 2: Installed L3 Procedural Skills
                    item {
                        Text(
                            text = "已安装的 L3 技能 (${installedSkills.size})",
                            color = V5Tokens.Colors.TextSecondary,
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (installedSkills.isEmpty()) {
                        item {
                            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(14.dp)) {
                                Text(
                                    text = "暂未安装任何技能，可在「技能」标签页在线下载安装。",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                            }
                        }
                    } else {
                        items(installedSkills, key = { "inst_skill_${it.id}" }) { sk ->
                            V5SurfaceCard(
                                color = V5Tokens.Colors.S1,
                                padding = PaddingValues(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        detailTarget = StoreDetailTarget.Skill(
                                            SkillStoreItem(
                                                id = sk.id,
                                                name = sk.name,
                                                category = "本机已装 L3 技能",
                                                description = sk.description,
                                                triggers = sk.triggers,
                                                markdownBody = sk.markdownBody,
                                                sourceTag = "本机已装"
                                            )
                                        )
                                        detailModeIndex = 0
                                    }
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.AutoAwesome,
                                            contentDescription = null,
                                            tint = V5Tokens.Colors.Brand,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = sk.name,
                                            color = V5Tokens.Colors.TextPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = V5Tokens.TypeSize.body,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        V5IconButton(
                                            icon = Icons.Rounded.DeleteOutline,
                                            tint = V5Tokens.Colors.Danger,
                                            contentDescription = "卸载技能",
                                            onClick = { vm.uninstallSkillById(sk.id) }
                                        )
                                    }
                                    Text(
                                        text = sk.description,
                                        color = V5Tokens.Colors.TextSecondary,
                                        fontSize = V5Tokens.TypeSize.caption,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (sk.triggers.isNotEmpty()) {
                                        Text(
                                            text = "触发词：${sk.triggers.joinToString(" · ")}",
                                            color = V5Tokens.Colors.TextSecondary,
                                            fontSize = V5Tokens.TypeSize.caption,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Section 3: Subscribed Cloud Feeds
                    if (feedUrls.isNotEmpty()) {
                        item {
                            Text(
                                text = "已订阅的云端商店源 (${feedUrls.size})",
                                color = V5Tokens.Colors.TextSecondary,
                                fontSize = V5Tokens.TypeSize.caption,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        items(feedUrls, key = { "inst_feed_$it" }) { url ->
                            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.RssFeed,
                                        contentDescription = null,
                                        tint = V5Tokens.Colors.Brand,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = url,
                                        color = V5Tokens.Colors.TextPrimary,
                                        fontSize = V5Tokens.TypeSize.caption,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    V5IconButton(
                                        icon = Icons.Rounded.DeleteOutline,
                                        tint = V5Tokens.Colors.Danger,
                                        contentDescription = "移除订阅源",
                                        onClick = { vm.removeStoreFeedUrl(url) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Detail BottomSheet with live SKILL.md preview + streaming Chinese translation
    detailTarget?.let { target ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val itemKey = when (target) {
            is StoreDetailTarget.Mcp -> "mcp:${target.item.endpointUrl.lowercase()}"
            is StoreDetailTarget.Skill -> "skill:${target.item.id}"
            is StoreDetailTarget.Plugin -> "plugin:${target.item.id}"
        }
        val title = when (target) {
            is StoreDetailTarget.Mcp -> target.item.name
            is StoreDetailTarget.Skill -> target.item.name
            is StoreDetailTarget.Plugin -> target.item.name
        }
        val subtitleMeta = when (target) {
            is StoreDetailTarget.Mcp -> "${target.item.sourceTag} · ${target.item.category}\n${target.item.endpointUrl}"
            is StoreDetailTarget.Skill -> "${target.item.sourceTag} · ${target.item.category}\n${target.item.downloadUrl.ifBlank { "内置/云端 SKILL.md" }}"
            is StoreDetailTarget.Plugin -> "${target.item.sourceTag} · ${target.item.category} · ${target.item.badge}"
        }
        val isPreviewLoading = target is StoreDetailTarget.Skill && loadingSkillPreviewId == target.item.id
        val rawDetailText = when (target) {
            is StoreDetailTarget.Mcp -> buildString {
                appendLine(target.item.summary.ifBlank { "远程 Streamable HTTP MCP 服务" })
                if (target.item.tokenHint.isNotBlank()) {
                    appendLine()
                    appendLine("鉴权说明：${target.item.tokenHint}")
                }
                val liveStatus = installedMcpEndpoints[target.item.endpointUrl.lowercase()]
                if (liveStatus != null && liveStatus.toolNames.isNotEmpty()) {
                    appendLine()
                    appendLine("已发现工具 (${liveStatus.toolCount})：")
                    liveStatus.toolNames.forEach { appendLine("- $it") }
                }
            }.trim()
            is StoreDetailTarget.Skill -> {
                val liveMd = skillPreviewCache[target.item.id]
                when {
                    !liveMd.isNullOrBlank() -> liveMd
                    target.item.markdownBody.isNotBlank() -> target.item.markdownBody
                    else -> target.item.description
                }
            }
            is StoreDetailTarget.Plugin -> buildString {
                appendLine(target.item.description)
                if (target.item.mcpEndpoints.isNotEmpty()) {
                    appendLine()
                    appendLine("包含远程 MCP 服务：")
                    target.item.mcpEndpoints.forEach { appendLine("- ${it.name}: ${it.endpointUrl}") }
                }
                if (target.item.skillUrls.isNotEmpty()) {
                    appendLine()
                    appendLine("包含在线 SKILL.md：")
                    target.item.skillUrls.forEach { appendLine("- $it") }
                }
            }.trim()
        }

        val translatedText = translationCache[itemKey]
        val isTranslating = translatingItemKey == itemKey
        val targetWebUrl = when (target) {
            is StoreDetailTarget.Mcp -> target.item.webUrl.ifBlank { target.item.endpointUrl }
            is StoreDetailTarget.Skill -> target.item.webUrl.ifBlank { target.item.downloadUrl }
            is StoreDetailTarget.Plugin -> target.item.skillUrls.firstOrNull()
                ?: target.item.mcpEndpoints.firstOrNull()?.endpointUrl.orEmpty()
        }

        // Auto-translate English detail immediately on open (no manual click needed!)
        LaunchedEffect(itemKey, rawDetailText, isPreviewLoading) {
            if (!isPreviewLoading &&
                rawDetailText.isNotBlank() &&
                translatedText == null &&
                !isTranslating &&
                vm.needsChineseTranslation(rawDetailText)
            ) {
                vm.translateStoreDetailToChinese(itemKey, title, rawDetailText)
            }
        }

        ModalBottomSheet(
            onDismissRequest = { detailTarget = null },
            sheetState = sheetState,
            containerColor = V5Tokens.Colors.Bg
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = V5Tokens.Space.lg)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = title,
                    color = V5Tokens.Colors.TextPrimary,
                    fontSize = V5Tokens.TypeSize.title,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = subtitleMeta,
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.caption,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                // 3-Mode Bar: 中文详情 (自动翻译) | 原网页 (内嵌 WebView + 网页翻译) | 原文
                V5SegmentedControl(
                    items = listOf("中文详情", "原网页 (Web)", "原文"),
                    selectedIndex = detailModeIndex,
                    onSelect = { detailModeIndex = it },
                    modifier = Modifier.fillMaxWidth()
                )

                if (detailModeIndex == 1 && targetWebUrl.isNotBlank()) {
                    EmbeddedTranslatableWebView(
                        initialUrl = targetWebUrl,
                        fallbackTitle = title,
                        fallbackMarkdown = translatedText?.takeIf { it.isNotBlank() } ?: rawDetailText,
                        vm = vm,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp)
                    )
                } else {
                    if (isPreviewLoading || (detailModeIndex == 0 && isTranslating)) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = V5Tokens.Colors.Brand,
                            trackColor = V5Tokens.Colors.S2
                        )
                    }

                    V5SurfaceCard(
                        color = V5Tokens.Colors.S1,
                        padding = PaddingValues(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 140.dp, max = 380.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                        ) {
                            val displayBody = when {
                                isPreviewLoading -> "正在从 GitHub 在线拉取完整 SKILL.md 原文…"
                                detailModeIndex == 0 && !translatedText.isNullOrBlank() -> translatedText
                                detailModeIndex == 0 && isTranslating -> "正在自动翻译为简体中文…"
                                else -> rawDetailText
                            }
                            Text(
                                text = displayBody,
                                color = V5Tokens.Colors.TextPrimary,
                                fontSize = V5Tokens.TypeSize.caption
                            )
                        }
                    }

                    if (detailModeIndex == 0 && !isPreviewLoading && !isTranslating && rawDetailText.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = { vm.translateStoreDetailToChinese(itemKey, title, rawDetailText) }
                            ) {
                                Icon(Icons.Rounded.Translate, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text(
                                    if (translatedText == null) "手动翻译成中文" else "重新翻译",
                                    fontSize = V5Tokens.TypeSize.caption
                                )
                            }
                        }
                    }
                }

                // Direct Install / Uninstall Primary Action
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (target) {
                        is StoreDetailTarget.Mcp -> {
                            val isInst = target.item.endpointUrl.lowercase() in installedMcpEndpoints
                            V5Button(
                                text = if (isInst) "卸载该 MCP" else "一键挂载该 MCP",
                                primary = !isInst,
                                enabled = !isSyncingMcp,
                                onClick = {
                                    if (isInst) {
                                        vm.uninstallMcpByEndpoint(target.item.endpointUrl)
                                        detailTarget = null
                                    } else {
                                        detailTarget = null
                                        tokenPromptTarget = target.item
                                        tokenPromptValue = ""
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        is StoreDetailTarget.Skill -> {
                            val isInst = target.item.id in installedSkillIds
                            V5Button(
                                text = if (isInst) "卸载该技能" else "在线下载并安装技能",
                                primary = !isInst,
                                enabled = !isLoadingStore,
                                onClick = {
                                    if (isInst) vm.uninstallSkillById(target.item.id)
                                    else vm.installSkillStoreItem(target.item)
                                    detailTarget = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        is StoreDetailTarget.Plugin -> {
                            val isInst = target.item.mcpEndpoints.isNotEmpty() && target.item.mcpEndpoints.all {
                                it.endpointUrl.lowercase() in installedMcpEndpoints
                            }
                            V5Button(
                                text = if (isInst) "卸载插件包" else "一键在线装配插件包",
                                primary = !isInst,
                                enabled = !isSyncingMcp,
                                onClick = {
                                    if (isInst) vm.uninstallPluginBundle(target.item)
                                    else vm.installPluginBundle(target.item)
                                    detailTarget = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }

    // Optional Bearer Token Dialog for online MCP servers
    tokenPromptTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { tokenPromptTarget = null },
            title = { Text("挂载 ${target.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = target.tokenHint.ifBlank { "如服务端需要鉴权请填写 Bearer Token；免密钥公开服务可直接留空点击确认。" },
                        fontSize = V5Tokens.TypeSize.caption,
                        color = V5Tokens.Colors.TextSecondary
                    )
                    OutlinedTextField(
                        value = tokenPromptValue,
                        onValueChange = { tokenPromptValue = it },
                        label = { Text(if (target.requiresToken) "Bearer Token（必填）" else "Bearer Token（可选）") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !target.requiresToken || tokenPromptValue.isNotBlank(),
                    onClick = {
                        vm.installMcpStoreItem(target, tokenPromptValue)
                        tokenPromptTarget = null
                    }
                ) {
                    Text("确认挂载")
                }
            },
            dismissButton = {
                TextButton(onClick = { tokenPromptTarget = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
private fun EmbeddedTranslatableWebView(
    initialUrl: String,
    fallbackTitle: String,
    fallbackMarkdown: String,
    vm: MainViewModel,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    var pageProgress by remember { mutableIntStateOf(0) }
    var isTranslatingDom by remember { mutableStateOf(false) }
    var webTranslateHint by remember { mutableStateOf("") }
    var renderedFallback by remember(initialUrl) { mutableStateOf(false) }

    fun loadStyledMarkdownFallback(wv: WebView, reason: String) {
        if (renderedFallback) return
        renderedFallback = true
        webTranslateHint = "$reason，已自动切换为高清阅读网页视图"
        val escapedTitle = fallbackTitle
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        val escapedBody = fallbackMarkdown
            .ifBlank { "暂无正文内容" }
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .lines()
            .joinToString("\n") { line ->
                when {
                    line.startsWith("### ") -> "<h3>${line.removePrefix("### ")}</h3>"
                    line.startsWith("## ") -> "<h2>${line.removePrefix("## ")}</h2>"
                    line.startsWith("# ") -> "<h1>${line.removePrefix("# ")}</h1>"
                    line.startsWith("- ") || line.startsWith("* ") -> "<li>${line.drop(2)}</li>"
                    line.isBlank() -> "<br/>"
                    else -> "<p>$line</p>"
                }
            }
        val html = """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8"/>
              <meta name="viewport" content="width=device-width,initial-scale=1"/>
              <style>
                body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; margin: 0; padding: 16px; background: #ffffff; color: #1f2328; line-height: 1.65; font-size: 14px; }
                h1 { font-size: 20px; border-bottom: 1px solid #d0d7de; padding-bottom: 6px; margin-top: 8px; }
                h2 { font-size: 17px; margin-top: 16px; color: #0969da; }
                h3 { font-size: 15px; margin-top: 12px; }
                p { margin: 6px 0; word-break: break-word; }
                li { margin: 4px 0 4px 18px; }
                .badge { display: inline-block; background: #ddf4ff; color: #0969da; border-radius: 999px; padding: 2px 10px; font-size: 12px; margin-bottom: 8px; }
              </style>
            </head>
            <body>
              <div class="badge">PocketForge 内置网页阅读渲染</div>
              <h1>$escapedTitle</h1>
              $escapedBody
            </body>
            </html>
        """.trimIndent()
        wv.loadDataWithBaseURL(initialUrl, html, "text/html", "UTF-8", null)
    }

    fun runInPageChineseTranslation() {
        val wv = webViewRef ?: return
        if (isTranslatingDom) return
        isTranslatingDom = true
        webTranslateHint = "正在提取网页正文并翻译成中文…"
        val extractJs = """
            (function() {
              try {
                var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null);
                var nodes = [];
                var texts = [];
                var n;
                while ((n = walker.nextNode()) && texts.length < 40) {
                  var p = n.parentElement;
                  if (!p) continue;
                  var tag = p.tagName;
                  if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'CODE' || tag === 'PRE' || tag === 'NOSCRIPT') continue;
                  var t = (n.nodeValue || '').replace(/\s+/g, ' ').trim();
                  if (t.length >= 6) {
                    nodes.push(n);
                    texts.push(t);
                  }
                }
                window.__pfTransNodes = nodes;
                return JSON.stringify(texts);
              } catch (e) {
                return '[]';
              }
            })();
        """.trimIndent()
        wv.evaluateJavascript(extractJs) { rawJson ->
            scope.launch {
                try {
                    val decoded = if (rawJson != null && rawJson.startsWith("\"") && rawJson.endsWith("\"")) {
                        org.json.JSONTokener(rawJson).nextValue()?.toString().orEmpty()
                    } else {
                        rawJson.orEmpty()
                    }
                    val arr = runCatching { JSONArray(decoded) }.getOrNull() ?: JSONArray()
                    val lines = (0 until arr.length()).map { arr.optString(it) }
                    val translated = vm.translateWebPageLinesToChinese(lines)
                    if (translated.isEmpty()) {
                        webTranslateHint = "当前网页已是中文或暂无可翻译英文段落"
                    } else {
                        val payloadObj = JSONObject()
                        translated.forEach { (idx, zh) -> payloadObj.put(idx.toString(), zh) }
                        val applyJs = """
                            (function(map) {
                              var nodes = window.__pfTransNodes || [];
                              var count = 0;
                              for (var k in map) {
                                var i = parseInt(k, 10);
                                if (nodes[i]) {
                                  nodes[i].nodeValue = map[k];
                                  count++;
                                }
                              }
                              return count;
                            })($payloadObj);
                        """.trimIndent()
                        wv.evaluateJavascript(applyJs, null)
                        webTranslateHint = "✅ 已原地翻译 ${translated.size} 处网页内容为中文"
                    }
                } catch (e: Throwable) {
                    webTranslateHint = "网页翻译失败：${e.message?.take(60)}"
                } finally {
                    isTranslatingDom = false
                }
            }
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Mini Browser Toolbar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            V5IconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "网页后退",
                onClick = { if (webViewRef?.canGoBack() == true) webViewRef?.goBack() }
            )
            V5IconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "刷新网页",
                onClick = { webViewRef?.reload() }
            )
            Icon(
                Icons.Rounded.Language,
                contentDescription = null,
                tint = V5Tokens.Colors.TextSecondary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = currentUrl,
                color = V5Tokens.Colors.TextSecondary,
                fontSize = V5Tokens.TypeSize.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            V5Button(
                text = if (isTranslatingDom) "翻译中…" else "网页译中文",
                icon = Icons.Rounded.Translate,
                enabled = !isTranslatingDom,
                onClick = { runInPageChineseTranslation() }
            )
        }

        if (pageProgress in 1..99 || isTranslatingDom) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = V5Tokens.Colors.Brand,
                trackColor = V5Tokens.Colors.S2
            )
        }

        if (webTranslateHint.isNotBlank()) {
            Text(
                text = webTranslateHint,
                color = V5Tokens.Colors.Brand,
                fontSize = V5Tokens.TypeSize.caption
            )
        }

        Surface(
            color = V5Tokens.Colors.S1,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        // Standard Chrome Mobile UA prevents GitHub/Cloudflare from returning 500 Unicorn to "; wv"
                        settings.userAgentString =
                            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                        runCatching {
                            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
                            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        }
                        // Allow smooth vertical scrolling inside ModalBottomSheet
                        setOnTouchListener { v, _ ->
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            false
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (!url.isNullOrBlank()) currentUrl = url
                                // Detect GitHub Unicorn 500/503 error pages even if HTTP status was masked
                                view?.evaluateJavascript(
                                    "(function(){return document.body ? document.body.innerText.slice(0, 260) : '';})()"
                                ) { snippet ->
                                    if (snippet != null && (
                                            snippet.contains("Unicorns have taken over", ignoreCase = true) ||
                                                snippet.contains("having a really bad day", ignoreCase = true)
                                            )
                                    ) {
                                        loadStyledMarkdownFallback(view, "原站临时返回异常页")
                                    }
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: android.webkit.WebResourceRequest?,
                                errorResponse: android.webkit.WebResourceResponse?
                            ) {
                                if (request?.isForMainFrame == true && view != null) {
                                    val code = errorResponse?.statusCode ?: 500
                                    if (code >= 400) {
                                        loadStyledMarkdownFallback(view, "原网页返回 HTTP $code")
                                    }
                                }
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: android.webkit.WebResourceRequest?,
                                error: android.webkit.WebResourceError?
                            ) {
                                if (request?.isForMainFrame == true && view != null) {
                                    loadStyledMarkdownFallback(view, "原网页加载受限")
                                }
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                pageProgress = newProgress
                            }
                        }
                        loadUrl(initialUrl)
                        webViewRef = this
                    }
                },
                update = { wv ->
                    webViewRef = wv
                }
            )
        }
    }
}

@Composable
private fun McpStoreCard(
    item: McpStoreItem,
    chineseTitle: String?,
    chineseSummary: String?,
    installedStatus: com.pocketforge.core.runtime.McpServerStatus?,
    isBusy: Boolean,
    onCardClick: () -> Unit,
    onInstallClick: () -> Unit,
    onUninstallClick: () -> Unit
) {
    val isInstalled = installedStatus != null
    V5SurfaceCard(
        color = V5Tokens.Colors.S1,
        padding = PaddingValues(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onCardClick)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Hub,
                    contentDescription = null,
                    tint = V5Tokens.Colors.Brand,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = chineseTitle?.takeIf { it.isNotBlank() } ?: item.name,
                    color = V5Tokens.Colors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = V5Tokens.TypeSize.body,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                V5Tag(
                    text = if (item.requiresToken) "需密钥" else "在线可用",
                    color = if (item.requiresToken) V5Tokens.Colors.Brand else V5Tokens.Colors.Success,
                    containerColor = if (item.requiresToken) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.SuccessSoft
                )
            }
            Text(
                text = chineseSummary?.takeIf { it.isNotBlank() } ?: item.summary,
                color = V5Tokens.Colors.TextSecondary,
                fontSize = V5Tokens.TypeSize.caption
            )
            Text(
                text = item.endpointUrl,
                color = V5Tokens.Colors.TextSecondary,
                fontSize = V5Tokens.TypeSize.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (installedStatus != null) {
                val liveLine = if (installedStatus.connected) {
                    "✅ 已连接 · 挂载 ${installedStatus.toolCount} 个工具"
                } else {
                    "⚠️ 已添加 · ${installedStatus.lastError ?: "等待同步"}"
                }
                Text(
                    text = liveLine,
                    color = if (installedStatus.connected) V5Tokens.Colors.Success else V5Tokens.Colors.Danger,
                    fontSize = V5Tokens.TypeSize.caption,
                    fontWeight = FontWeight.Medium
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                V5Tag(
                    text = "${item.sourceTag} · ${item.category}",
                    color = V5Tokens.Colors.TextSecondary,
                    containerColor = V5Tokens.Colors.S2
                )
                Spacer(Modifier.weight(1f))
                if (isInstalled) {
                    V5Button(
                        text = "卸载",
                        icon = Icons.Rounded.DeleteOutline,
                        primary = false,
                        enabled = !isBusy,
                        onClick = onUninstallClick
                    )
                } else {
                    V5Button(
                        text = if (isBusy) "挂载中…" else "一键挂载",
                        enabled = !isBusy,
                        onClick = onInstallClick
                    )
                }
            }
        }
    }
}
