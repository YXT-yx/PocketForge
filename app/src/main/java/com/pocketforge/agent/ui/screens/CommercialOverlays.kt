package com.pocketforge.agent.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.pocketforge.agent.ui.CommercialModalType
import com.pocketforge.agent.ui.FullscreenSubScreen
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.MediaExportShareHelper
import com.pocketforge.agent.ui.PreviewMediaCategory
import com.pocketforge.core.common.MuseSpaceCategory
import com.pocketforge.agent.ui.design.MuseCompanionAvatar
import com.pocketforge.agent.ui.design.V5Button
import com.pocketforge.agent.ui.design.V5IconButton
import com.pocketforge.agent.ui.design.V5Motion
import com.pocketforge.agent.ui.design.V5PulseDot
import com.pocketforge.agent.ui.design.V5SegmentedControl
import com.pocketforge.agent.ui.design.V5SurfaceCard
import com.pocketforge.agent.ui.design.V5Tag
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.agent.ui.design.v5Pressable
import com.pocketforge.capabilities.guiautomator.VirtualPipMode
import com.pocketforge.capabilities.guiautomator.VirtualScreenOrientation
import com.pocketforge.core.common.SandboxFileKind
import com.pocketforge.core.common.SessionDeleteMode
import com.pocketforge.core.common.SessionPersonaPreset
import com.pocketforge.core.memory.DurableSessionRecord
import com.pocketforge.core.runtime.CompactionStrategy
import com.pocketforge.core.runtime.PlanStepStatus
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

/**
 * 1. Muse Sidebar Drawer Sheet:
 * - Companion Presence + New Thread CTA
 * - Modular Pinned Spaces list + "+ 定制新空间"
 * - Time-grouped conversational threads
 * - Footer: Theme Mode switch + Trust & Preferences + Storage indicator
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun V5SessionDrawerSheet(
    vm: MainViewModel,
    onCloseDrawer: () -> Unit
) {
    val sessions by vm.sessionsFlow.collectAsState()
    val loopState by vm.liveLoopState.collectAsState()
    val searchQuery by vm.sessionSearchQuery.collectAsState()
    val spaces by vm.spacesFlow.collectAsState()
    val activeSpaceId by vm.activeSpaceId.collectAsState()
    val busyIds by vm.busySessionIds.collectAsState()

    val normalChats = remember(sessions, searchQuery) {
        sessions.filter { s ->
            val isNormalChat = !s.groupTag.startsWith("space:") && !s.sessionId.startsWith("sess_builtin_") && !s.archived
            val queryMatch = searchQuery.isBlank() ||
                s.title.contains(searchQuery, ignoreCase = true) ||
                s.messagesJson.contains(searchQuery, ignoreCase = true)
            isNormalChat && queryMatch
        }
    }

    val now = System.currentTimeMillis()
    val pinnedGroup = normalChats.filter { it.pinned }
    val todayGroup = normalChats.filter { !it.pinned && (now - it.updatedAtMs) < 86_400_000L }
    val olderGroup = normalChats.filter { !it.pinned && (now - it.updatedAtMs) >= 86_400_000L }

    Surface(
        modifier = Modifier
            .width(304.dp)
            .fillMaxHeight(),
        color = V5Tokens.Colors.Bg
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(V5Tokens.Space.lg),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. Clean Top Header: Muse + New Chat
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MuseCompanionAvatar(size = 30.dp)
                        Text(
                            "Loom",
                            color = V5Tokens.Colors.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    V5Button(
                        text = "新对话",
                        icon = Icons.Rounded.Add,
                        onClick = {
                            vm.createNewSession()
                            onCloseDrawer()
                        }
                    )
                }

                // 2. Section 1: Pure User-Created Spaces ONLY
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "我的空间",
                            color = V5Tokens.Colors.TextMuted,
                            fontSize = V5Tokens.TypeSize.micro,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                        if (spaces.isNotEmpty()) {
                            Text(
                                text = "管理",
                                color = V5Tokens.Colors.Brand,
                                fontSize = V5Tokens.TypeSize.micro,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.v5Pressable {
                                    onCloseDrawer()
                                    vm.openModal(CommercialModalType.SPACES_HUB)
                                }
                            )
                        }
                    }

                    spaces.forEach { sp ->
                        val isSelectedSpace = activeSpaceId == sp.id
                        val spaceBusy = sp.boundSessionId.isNotBlank() && sp.boundSessionId in busyIds
                        Surface(
                            color = if (isSelectedSpace) V5Tokens.Colors.S2 else V5Tokens.Colors.S1,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(
                                width = 0.8.dp,
                                color = if (isSelectedSpace) V5Tokens.Colors.BrandBorder else V5Tokens.Colors.CardBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .v5Pressable {
                                    vm.openSpace(sp.id)
                                    onCloseDrawer()
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (spaceBusy) {
                                    V5PulseDot(color = V5Tokens.Colors.Brand, size = 5.dp)
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(V5Tokens.Colors.Brand)
                                    )
                                }
                                Text(
                                    text = sp.title,
                                    color = V5Tokens.Colors.TextPrimary,
                                    fontSize = V5Tokens.TypeSize.body,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (spaceBusy) {
                                    Text(
                                        text = "执行中",
                                        color = V5Tokens.Colors.Brand,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                if (sp.checklist.isNotEmpty()) {
                                    Text(
                                        text = "${sp.checklist.count { it.done }}/${sp.checklist.size}",
                                        color = V5Tokens.Colors.TextMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }

                    // One-sentence Space creation trigger
                    Surface(
                        color = if (spaces.isEmpty()) V5Tokens.Colors.S1 else Color.Transparent,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.8.dp, if (spaces.isEmpty()) V5Tokens.Colors.CardBorder else V5Tokens.Colors.Divider),
                        modifier = Modifier
                            .fillMaxWidth()
                            .v5Pressable {
                                onCloseDrawer()
                                vm.openBlankCreateSpaceSheet()
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.Add, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(16.dp))
                            Text(
                                text = if (spaces.isEmpty()) "一句话创建我的第一个专属空间" else "新建专属空间...",
                                color = if (spaces.isEmpty()) V5Tokens.Colors.TextPrimary else V5Tokens.Colors.TextSecondary,
                                fontSize = V5Tokens.TypeSize.caption,
                                fontWeight = if (spaces.isEmpty()) FontWeight.Medium else FontWeight.Normal
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.6.dp, color = V5Tokens.Colors.Divider)

                // 3. Section 2: Clean Chat History
                if (sessions.size > 4 || searchQuery.isNotBlank()) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { vm.updateSessionSearch(it) },
                        leadingIcon = { Icon(Icons.Rounded.Search, null, tint = V5Tokens.Colors.TextMuted, modifier = Modifier.size(17.dp)) },
                        placeholder = { Text("搜索聊天记录", fontSize = V5Tokens.TypeSize.caption, color = V5Tokens.Colors.TextMuted) },
                        singleLine = true,
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (pinnedGroup.isNotEmpty()) {
                    SessionTimeSection(
                        label = "置顶",
                        items = pinnedGroup,
                        activeId = if (activeSpaceId == null) loopState.sessionId else "",
                        busyIds = busyIds,
                        onSelect = {
                            vm.switchSession(it)
                            onCloseDrawer()
                        },
                        onTogglePin = { vm.togglePinSession(it) },
                        onArchive = { vm.toggleArchiveSession(it) },
                        onDelete = { vm.promptDeleteSession(it) }
                    )
                }
                if (todayGroup.isNotEmpty()) {
                    SessionTimeSection(
                        label = "最近聊天",
                        items = todayGroup,
                        activeId = if (activeSpaceId == null) loopState.sessionId else "",
                        busyIds = busyIds,
                        onSelect = {
                            vm.switchSession(it)
                            onCloseDrawer()
                        },
                        onTogglePin = { vm.togglePinSession(it) },
                        onArchive = { vm.toggleArchiveSession(it) },
                        onDelete = { vm.promptDeleteSession(it) }
                    )
                }
                if (olderGroup.isNotEmpty()) {
                    SessionTimeSection(
                        label = "更早",
                        items = olderGroup,
                        activeId = if (activeSpaceId == null) loopState.sessionId else "",
                        busyIds = busyIds,
                        onSelect = {
                            vm.switchSession(it)
                            onCloseDrawer()
                        },
                        onTogglePin = { vm.togglePinSession(it) },
                        onArchive = { vm.toggleArchiveSession(it) },
                        onDelete = { vm.promptDeleteSession(it) }
                    )
                }
            }

            // 4. Clean Footer: Tucked-Away Built-in Libraries + Settings & Light/Dark Toggle
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                HorizontalDivider(thickness = 0.6.dp, color = V5Tokens.Colors.Divider)

                // Subtle 4-chip Built-in Asset & Sandbox Utility Strip (kept completely separate from Spaces!)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DrawerUtilityChip(
                        label = "作品库",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onCloseDrawer()
                            vm.openFullscreenSub(FullscreenSubScreen.ARTIFACT_GALLERY)
                        }
                    )
                    DrawerUtilityChip(
                        label = "记忆",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onCloseDrawer()
                            vm.openFullscreenSub(FullscreenSubScreen.MEMORY_HUB)
                        }
                    )
                    DrawerUtilityChip(
                        label = "虚拟屏",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onCloseDrawer()
                            vm.openModal(CommercialModalType.VIRTUAL_COCKPIT)
                        }
                    )
                    DrawerUtilityChip(
                        label = "工程台",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onCloseDrawer()
                            vm.openFullscreenSub(FullscreenSubScreen.APK_PROJECTS)
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DrawerUtilityChip(
                        label = "扩展商店",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onCloseDrawer()
                            vm.openFullscreenSub(FullscreenSubScreen.EXTENSION_STORE)
                        }
                    )
                    DrawerUtilityChip(
                        label = "定时自动化",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onCloseDrawer()
                            vm.openFullscreenSub(FullscreenSubScreen.AUTOMATIONS)
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DrawerUtilityChip(
                        label = "AI 专家工坊 · 浏览器",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onCloseDrawer()
                            vm.openModal(CommercialModalType.LIVE_BROWSER)
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        color = V5Tokens.Colors.S1,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                        modifier = Modifier
                            .weight(1f)
                            .v5Pressable {
                                onCloseDrawer()
                                vm.openTrustSettings()
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.Shield, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(16.dp))
                            Text("设置与密钥", fontSize = V5Tokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                        }
                    }

                    Surface(
                        color = V5Tokens.Colors.S1,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                        modifier = Modifier.v5Pressable { vm.cycleThemeMode() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (V5Tokens.isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                                contentDescription = null,
                                tint = V5Tokens.Colors.TextPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (V5Tokens.isDark) "浅色" else "深色",
                                fontSize = V5Tokens.TypeSize.caption,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerUtilityChip(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        color = V5Tokens.Colors.S2,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.v5Pressable(onClick = onClick)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(vertical = 8.dp)
        ) {
            Text(
                text = label,
                color = V5Tokens.Colors.TextSecondary,
                fontSize = V5Tokens.TypeSize.micro,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionTimeSection(
    label: String,
    items: List<DurableSessionRecord>,
    activeId: String,
    busyIds: Set<String>,
    onSelect: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    onArchive: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            color = V5Tokens.Colors.TextMuted,
            fontSize = V5Tokens.TypeSize.micro,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, top = 2.dp)
        )
        items.forEach { s ->
            val selected = s.sessionId == activeId
            val dismissState = rememberSwipeToDismissBoxState(
                confirmValueChange = { value ->
                    when (value) {
                        SwipeToDismissBoxValue.EndToStart -> {
                            onDelete(s.sessionId)
                            false
                        }
                        SwipeToDismissBoxValue.StartToEnd -> {
                            onArchive(s.sessionId)
                            false
                        }
                        SwipeToDismissBoxValue.Settled -> false
                    }
                }
            )
            val isSwiping = dismissState.targetValue != SwipeToDismissBoxValue.Settled

            SwipeToDismissBox(
                state = dismissState,
                backgroundContent = {
                    if (isSwiping) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(14.dp))
                                .background(V5Tokens.Colors.S2)
                                .padding(horizontal = V5Tokens.Space.md),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Archive, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(16.dp))
                            Icon(Icons.Rounded.DeleteOutline, null, tint = V5Tokens.Colors.Danger, modifier = Modifier.size(16.dp))
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxSize())
                    }
                }
            ) {
                // Opaque surface prevents any background bleed-through!
                Surface(
                    color = if (selected) V5Tokens.Colors.S2 else V5Tokens.Colors.Bg,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .v5Pressable(onClick = { onSelect(s.sessionId) })
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (s.pinned) Icons.Rounded.PushPin else Icons.Rounded.ChatBubbleOutline,
                            contentDescription = null,
                            tint = if (selected || s.pinned) V5Tokens.Colors.Brand else V5Tokens.Colors.TextMuted,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = s.title,
                            color = if (selected) V5Tokens.Colors.TextPrimary else V5Tokens.Colors.TextSecondary,
                            fontSize = V5Tokens.TypeSize.body,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (s.sessionId in busyIds) {
                            Text(
                                text = "执行中",
                                color = V5Tokens.Colors.Brand,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            )
                            V5PulseDot(color = V5Tokens.Colors.Brand, size = 5.dp)
                        }
                        V5IconButton(
                            icon = Icons.Rounded.PushPin,
                            size = 24.dp,
                            iconSize = 13.dp,
                            tint = if (s.pinned) V5Tokens.Colors.Brand else V5Tokens.Colors.TextMuted,
                            onClick = { onTogglePin(s.sessionId) }
                        )
                    }
                }
            }
        }
    }
}

/**
 * 2. Draggable Edge-Snapping Virtual Display PiP Window.
 */
@Composable
fun InAppPhantomVirtualPip(vm: MainViewModel, modifier: Modifier = Modifier) {
    val vdState by vm.phantomScreenFlow.collectAsState()
    val latestBmp by vm.phantomFrameFlow.collectAsState()
    val remoteHub by vm.remoteHubFlow.collectAsState()
    val remoteBmp by vm.remoteFrameFlow.collectAsState()
    val activeRemoteNode = remember(remoteHub.nodes, remoteHub.activeScreenNodeId) {
        remoteHub.nodes.find { it.nodeId == remoteHub.activeScreenNodeId }
    }
    if (vdState.pipMode == VirtualPipMode.HIDDEN && activeRemoteNode == null) return

    if (vdState.pipMode == VirtualPipMode.DOCKED_EDGE) {
        Surface(
            color = V5Tokens.Colors.S1,
            shape = RoundedCornerShape(topStart = V5Tokens.Radius.pill, bottomStart = V5Tokens.Radius.pill),
            shadowElevation = if (V5Tokens.isDark) 4.dp else 8.dp,
            border = BorderStroke(
                0.9.dp,
                if (vdState.passwordPrivacyIntercepted) V5Tokens.Colors.Warning else V5Tokens.Colors.CardBorder
            ),
            modifier = modifier.v5Pressable { vm.setVirtualPipMode(VirtualPipMode.MINI_WINDOW) }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                V5PulseDot(
                    color = if (vdState.passwordPrivacyIntercepted) V5Tokens.Colors.Warning else V5Tokens.Colors.Success,
                    size = 6.dp,
                    pulsing = vdState.passwordPrivacyIntercepted
                )
                Icon(Icons.Rounded.Smartphone, null, tint = V5Tokens.Colors.TextPrimary, modifier = Modifier.size(14.dp))
                Icon(Icons.Rounded.ChevronLeft, null, tint = V5Tokens.Colors.TextMuted, modifier = Modifier.size(14.dp))
            }
        }
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val pipLandscape = activeRemoteNode != null || vdState.width > vdState.height
        val pipW = if (pipLandscape) 168.dp else 116.dp
        val pipH = if (pipLandscape) 104.dp else 156.dp
        val maxX = with(density) { (maxWidth - pipW - 12.dp).toPx().coerceAtLeast(0f) }
        val maxY = with(density) { (maxHeight - pipH - 80.dp).toPx().coerceAtLeast(0f) }
        val minX = with(density) { 12.dp.toPx() }
        val minY = with(density) { 52.dp.toPx() }

        val offsetX = remember { Animatable(maxX) }
        val offsetY = remember { Animatable(minY) }
        val scope = rememberCoroutineScope()

        LaunchedEffect(maxX) {
            if (offsetX.value > maxX || offsetX.value == 0f) offsetX.snapTo(maxX)
        }

        Surface(
            modifier = Modifier
                .offset { IntOffset(offsetX.value.roundToInt(), offsetY.value.roundToInt()) }
                .width(pipW)
                .height(pipH)
                .pointerInput(maxX, maxY) {
                    detectDragGestures(
                        onDragEnd = {
                            val targetEdgeX = if (offsetX.value < (maxX + minX) / 2f) minX else maxX
                            scope.launch {
                                offsetX.animateTo(targetEdgeX, V5Motion.snappyFloatSpring)
                            }
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                offsetX.snapTo((offsetX.value + dragAmount.x).coerceIn(minX, maxX))
                                offsetY.snapTo((offsetY.value + dragAmount.y).coerceIn(minY, maxY))
                            }
                        }
                    )
                },
            shape = RoundedCornerShape(18.dp),
            color = V5Tokens.Colors.S1,
            shadowElevation = if (V5Tokens.isDark) 6.dp else 12.dp,
            border = BorderStroke(
                1.dp,
                if (vdState.passwordPrivacyIntercepted) V5Tokens.Colors.Warning else V5Tokens.Colors.CardBorder
            )
        ) {
            Column(modifier = Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        V5PulseDot(
                            color = if (vdState.passwordPrivacyIntercepted) V5Tokens.Colors.Warning else V5Tokens.Colors.Success,
                            size = 6.dp,
                            pulsing = vdState.passwordPrivacyIntercepted
                        )
                        Text(
                            activeRemoteNode?.name?.take(8) ?: "副屏#${vdState.displayId}",
                            color = V5Tokens.Colors.TextPrimary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        V5IconButton(
                            icon = Icons.Rounded.ChevronRight,
                            size = 20.dp,
                            iconSize = 13.dp,
                            onClick = { vm.setVirtualPipMode(VirtualPipMode.DOCKED_EDGE) }
                        )
                        V5IconButton(
                            icon = Icons.Rounded.OpenInFull,
                            size = 20.dp,
                            iconSize = 11.dp,
                            tint = V5Tokens.Colors.Brand,
                            onClick = { vm.openModal(CommercialModalType.VIRTUAL_COCKPIT) }
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(V5Tokens.Colors.S2)
                        .v5Pressable { vm.openModal(CommercialModalType.VIRTUAL_COCKPIT) }
                ) {
                    val displayBmp = if (activeRemoteNode != null) remoteBmp else latestBmp
                    if (displayBmp != null && (activeRemoteNode != null || !vdState.passwordPrivacyIntercepted)) {
                        Image(
                            bitmap = displayBmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            activeRemoteNode?.os ?: vdState.targetAppTitle,
                            color = V5Tokens.Colors.TextSecondary,
                            fontSize = 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (activeRemoteNode == null && vdState.passwordPrivacyIntercepted) {
                            V5Tag("需验证", color = V5Tokens.Colors.Warning, containerColor = V5Tokens.Colors.WarningSoft)
                        }
                        Text(
                            if (activeRemoteNode != null) "${remoteHub.frameWidth}×${remoteHub.frameHeight} 实时" else vdState.stepSubtitle,
                            color = V5Tokens.Colors.TextPrimary,
                            fontSize = 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * 3. Muse Modal BottomSheet Dispatcher
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommercialModalDispatcher(vm: MainViewModel) {
    val modal by vm.activeModal.collectAsState()
    if (modal == CommercialModalType.NONE) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = { vm.closeModal() },
        sheetState = sheetState,
        containerColor = V5Tokens.Colors.Bg,
        contentColor = V5Tokens.Colors.TextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        tonalElevation = 0.dp
    ) {
        when (modal) {
            CommercialModalType.SPACES_HUB -> MuseSpacesHubSheet(vm)
            CommercialModalType.CREATE_SPACE_SHEET -> MuseCreateSpaceSheet(vm)
            CommercialModalType.DEEP_AUDIT_INSPECTOR -> MuseDeepAuditSheet(vm)
            CommercialModalType.CONTEXT_STUDIO -> V5ContextStudioSheet(vm)
            CommercialModalType.SESSION_FILES -> V5SessionFilesSheet(vm)
            CommercialModalType.DELETE_SESSION_CONFIRM -> V5DeleteSessionSheet(vm)
            CommercialModalType.VIRTUAL_COCKPIT -> V5VirtualCockpitSheet(vm)
            CommercialModalType.LIVE_BROWSER -> V5LiveBrowserSheet(vm)
            CommercialModalType.QUICK_MODEL_PICKER -> V5ModelPickerSheet(vm)
            CommercialModalType.TASK_QUEUE -> V5TaskQueueSheet(vm)
            CommercialModalType.PERSONA_SHEET -> V5PersonaSheet(vm)
            CommercialModalType.NONE -> Unit
        }
    }
}

/**
 * Muse Spaces Hub Sheet: Browse, open, pin/unpin, or create custom modular Spaces.
 */
@Composable
private fun MuseSpacesHubSheet(vm: MainViewModel) {
    val spaces by vm.spacesFlow.collectAsState()
    val busyIds by vm.busySessionIds.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("全部空间 (Spaces)", fontSize = V5Tokens.TypeSize.display, fontWeight = FontWeight.SemiBold)
                Text("每个空间拥有独立绑定的会话、看板与文件，互不串流", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
            }
            V5Button(
                text = "新建空间",
                icon = Icons.Rounded.Add,
                onClick = { vm.openBlankCreateSpaceSheet() }
            )
        }

        spaces.forEach { sp ->
            val accent = spaceAccentFor(sp.category)
            val busy = sp.boundSessionId.isNotBlank() && sp.boundSessionId in busyIds
            V5SurfaceCard(
                color = V5Tokens.Colors.S1,
                radius = V5Tokens.Radius.lg,
                padding = PaddingValues(16.dp),
                onClick = {
                    vm.closeModal()
                    vm.openSpace(sp.id)
                }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.GridView, null, tint = accent, modifier = Modifier.size(19.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(sp.title, fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                            if (sp.isCustom) {
                                val badgeTxt = if (sp.checklist.isNotEmpty()) {
                                    "定制 · ${sp.checklist.count { it.done }}/${sp.checklist.size}"
                                } else "定制"
                                V5Tag(badgeTxt, color = V5Tokens.Colors.Brand, containerColor = V5Tokens.Colors.BrandSoft)
                            }
                            if (busy) {
                                V5Tag("执行中", color = V5Tokens.Colors.Brand, containerColor = V5Tokens.Colors.BrandSoft)
                            }
                        }
                        Text(sp.subtitle, color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.micro, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (busy) {
                        V5PulseDot(color = V5Tokens.Colors.Brand, size = 5.dp)
                    }
                    V5IconButton(
                        icon = Icons.Rounded.PushPin,
                        tint = if (sp.pinned) V5Tokens.Colors.Brand else V5Tokens.Colors.TextMuted,
                        containerColor = if (sp.pinned) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.S2,
                        size = 32.dp,
                        iconSize = 15.dp,
                        onClick = { vm.togglePinSpace(sp.id) }
                    )
                    if (sp.isCustom) {
                        V5IconButton(
                            icon = Icons.Rounded.DeleteOutline,
                            tint = V5Tokens.Colors.Danger,
                            containerColor = V5Tokens.Colors.DangerSoft,
                            size = 32.dp,
                            iconSize = 15.dp,
                            onClick = { vm.deleteCustomSpace(sp.id) }
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

/**
 * Authentic Muse One-Sentence Space Creator:
 * Users simply write ONE natural sentence describing what they want (no 4-field form!).
 */
@Composable
private fun MuseCreateSpaceSheet(vm: MainViewModel) {
    val draft by vm.pendingSpaceDraft.collectAsState()
    var sentence by remember(draft) {
        mutableStateOf(draft.systemGoal.ifBlank { draft.title })
    }
    var customTitle by remember(draft) { mutableStateOf(draft.title) }
    var showAdvanced by remember(draft) { mutableStateOf(draft.checklistLines.isNotBlank()) }
    var checksText by remember(draft) { mutableStateOf(draft.checklistLines) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MuseCompanionAvatar(size = 34.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text("创建专属空间", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)
                Text("只需说一句话，Loom 会为你搭好独立看板与对话空间", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.micro)
            }
            if (draft.sourceFilePaths.isNotEmpty()) {
                V5Tag("含 ${draft.sourceFilePaths.size} 份文件", color = V5Tokens.Colors.SpaceApk, containerColor = V5Tokens.Colors.SpaceApk.copy(alpha = 0.14f))
            }
        }

        // 1-Tap Natural Examples
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val examples = listOf(
                "读书与灵感收集看板" to "帮我记录平时读到的好想法与网页摘录，定期整理成清爽笔记。",
                "应用开发进度追踪" to "帮我跟进安卓项目的代码修改、本机编译签名与测试清单。",
                "每日习惯与待办清单" to "帮我规划并打卡每天最重要的三件事，保持专注节奏。"
            )
            examples.forEach { (shortName, fullPrompt) ->
                Surface(
                    color = V5Tokens.Colors.S2,
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    modifier = Modifier.v5Pressable {
                        customTitle = shortName
                        sentence = fullPrompt
                    }
                ) {
                    Text(
                        text = shortName,
                        color = V5Tokens.Colors.TextPrimary,
                        fontSize = V5Tokens.TypeSize.micro,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }

        // Single Natural-Language Box
        OutlinedTextField(
            value = sentence,
            onValueChange = { sentence = it },
            placeholder = { Text("例如：帮我跟踪最近在做的番茄钟 App 进度与待办...", fontSize = V5Tokens.TypeSize.body, color = V5Tokens.Colors.TextMuted) },
            minLines = 3,
            maxLines = 5,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        )

        // Optional lightweight detail tweak
        Text(
            text = if (showAdvanced) "收起自定义名称与清单 ▴" else "自定义空间名称或初始清单（可选）▾",
            color = V5Tokens.Colors.TextMuted,
            fontSize = V5Tokens.TypeSize.micro,
            modifier = Modifier.v5Pressable { showAdvanced = !showAdvanced }
        )

        if (showAdvanced) {
            OutlinedTextField(
                value = customTitle,
                onValueChange = { customTitle = it },
                label = { Text("空间名称（留空自动生成）") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = checksText,
                onValueChange = { checksText = it },
                label = { Text("初始清单（每行一项，留空自动拆解）") },
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        V5Button(
            text = "立即生成空间",
            enabled = sentence.isNotBlank() || customTitle.isNotBlank(),
            onClick = {
                vm.createCustomSpace(
                    title = customTitle,
                    subtitle = sentence.take(30),
                    systemGoal = sentence,
                    checklistLines = checksText,
                    sourceFilePaths = draft.sourceFilePaths
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
    }
}

/**
 * Layer 3 of Muse's Three-Layer Status System: Deep Technical Audit & Reasoning Sheet.
 */
@Composable
private fun MuseDeepAuditSheet(vm: MainViewModel) {
    val loopState by vm.liveLoopState.collectAsState()
    val messages by vm.uiMessages.collectAsState()
    val breakdown by vm.contextBreakdownFlow.collectAsState()

    val latestAssistant = messages.lastOrNull { !it.isUser }
    val reasoningText = loopState.streamingThinking.ifBlank { latestAssistant?.thinking.orEmpty() }
    val traces = loopState.recentTraces.ifEmpty { latestAssistant?.toolTraces.orEmpty() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Terminal, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(20.dp))
                Column {
                    Text("底层推理与审计日志", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)
                    Text("第 3 层深度透视 · 供开发者核验每一步决策与工具耗时", color = V5Tokens.Colors.TextSecondary, fontSize = 11.5.sp)
                }
            }
            V5Tag("${breakdown.fillPercent}% 窗口", color = V5Tokens.Colors.Brand, containerColor = V5Tokens.Colors.BrandSoft)
        }

        // DAG Plan Steps
        if (loopState.planSteps.isNotEmpty()) {
            V5SurfaceCard(color = V5Tokens.Colors.S1) {
                Text("自主规划节点 (${loopState.planSteps.size})", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.caption)
                Spacer(Modifier.height(8.dp))
                loopState.planSteps.forEach { st ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val c = when (st.status) {
                            PlanStepStatus.DONE -> V5Tokens.Colors.Success
                            PlanStepStatus.IN_PROGRESS -> V5Tokens.Colors.Brand
                            PlanStepStatus.BLOCKED -> V5Tokens.Colors.Warning
                            PlanStepStatus.FAILED -> V5Tokens.Colors.Danger
                            PlanStepStatus.PENDING -> V5Tokens.Colors.TextMuted
                        }
                        V5PulseDot(color = c, size = 7.dp, pulsing = st.status == PlanStepStatus.IN_PROGRESS)
                        Text(st.title, fontSize = V5Tokens.TypeSize.caption, modifier = Modifier.weight(1f))
                        V5Tag(st.assignedRole.title)
                    }
                }
            }
        }

        // Raw Model Reasoning
        V5SurfaceCard(color = V5Tokens.Colors.CodeSurface) {
            Text("模型内部思维链 (Reasoning)", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.caption, color = V5Tokens.Colors.TextSecondary)
            Spacer(Modifier.height(6.dp))
            Text(
                text = reasoningText.ifBlank { "当前轮次采用直觉快思考或尚未产生额外思维链日志。" },
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = V5Tokens.Colors.TextPrimary
            )
        }

        // Granular Tool Waterfall
        V5SurfaceCard(color = V5Tokens.Colors.S1) {
            Text("工具调用瀑布流 (${traces.size})", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.caption)
            Spacer(Modifier.height(8.dp))
            if (traces.isEmpty()) {
                Text("暂无底层工具调用记录", color = V5Tokens.Colors.TextMuted, fontSize = V5Tokens.TypeSize.caption)
            } else {
                traces.forEachIndexed { idx, tr ->
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(
                                    imageVector = if (tr.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (tr.success) V5Tokens.Colors.Success else V5Tokens.Colors.Danger,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(tr.toolName, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            }
                            Text("${tr.durationMs} ms · ${tr.role.title}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = V5Tokens.Colors.TextMuted)
                        }
                        if (tr.argsSummary.isNotBlank()) {
                            Text("入参: ${tr.argsSummary}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = V5Tokens.Colors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (tr.outputPreview.isNotBlank()) {
                            Text("摘要: ${tr.outputPreview.take(140)}", fontSize = 11.5.sp, color = V5Tokens.Colors.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (idx < traces.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp, color = V5Tokens.Colors.Divider)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun V5ContextStudioSheet(vm: MainViewModel) {
    val breakdown by vm.contextBreakdownFlow.collectAsState()
    val cfg by vm.contextConfigFlow.collectAsState()
    val usage by vm.usageSnapshot.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.lg)
    ) {
        Text("上下文与自动压缩", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)

        V5SurfaceCard(color = V5Tokens.Colors.S1) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "${String.format("%.1f", breakdown.totalK)}K / ${breakdown.maxK}K Tokens",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = V5Tokens.TypeSize.body
                )
                Text(
                    "${breakdown.fillPercent}%",
                    fontFamily = FontFamily.Monospace,
                    color = if (breakdown.fillPercent >= 75) V5Tokens.Colors.Warning else V5Tokens.Colors.Brand
                )
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { (breakdown.fillPercent / 100f).coerceIn(0.02f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
                color = if (breakdown.fillPercent >= 75) V5Tokens.Colors.Warning else V5Tokens.Colors.Brand,
                trackColor = V5Tokens.Colors.S2
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "指令 ${breakdown.systemTokens / 1000.0}K · 记忆 ${breakdown.memoryTokens / 1000.0}K · 对话 ${breakdown.conversationTokens / 1000.0}K · 工具 ${breakdown.toolRawOutputTokens / 1000.0}K",
                color = V5Tokens.Colors.TextSecondary,
                fontSize = V5Tokens.TypeSize.micro,
                fontFamily = FontFamily.Monospace
            )
        }

        // Prompt Cache Hit Rate & TTFT Telemetry Card
        V5SurfaceCard(color = V5Tokens.Colors.S1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "⚡ Prompt 缓存命中率",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = V5Tokens.TypeSize.body
                )
                Text(
                    if (usage.totalRequests > 0) "本轮 ${usage.lastCacheHitPercent}% · 累计 ${usage.overallCacheHitPercent}%"
                    else "待首轮请求",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = V5Tokens.TypeSize.caption,
                    color = if (usage.lastCacheHitPercent > 0 || usage.overallCacheHitPercent > 0) {
                        V5Tokens.Colors.Success
                    } else {
                        V5Tokens.Colors.TextSecondary
                    }
                )
            }
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { (usage.overallCacheHitPercent / 100f).coerceIn(0.02f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
                color = if (usage.overallCacheHitPercent > 0) V5Tokens.Colors.Success else V5Tokens.Colors.TextMuted,
                trackColor = V5Tokens.Colors.S2
            )
            Spacer(Modifier.height(8.dp))
            val cachedK = String.format("%.1f", usage.totalCachedInputTokens / 1000.0)
            val totalInK = String.format("%.1f", usage.totalInputTokens / 1000.0)
            val ttftText = if (usage.lastTtftMs > 0L) "${usage.lastTtftMs}ms" else "--"
            Text(
                "命中 ${cachedK}K / ${totalInK}K 输入 · 首字延迟 $ttftText · 累计 ${usage.totalRequests} 次请求",
                color = V5Tokens.Colors.TextSecondary,
                fontSize = V5Tokens.TypeSize.micro,
                fontFamily = FontFamily.Monospace
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("窗口上限", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
            val winOptions = listOf(32_000 to "32K", 64_000 to "64K", 128_000 to "128K", 256_000 to "256K", 1_000_000 to "1M")
            V5SegmentedControl(
                items = winOptions.map { it.second },
                selectedIndex = winOptions.indexOfFirst { it.first == cfg.maxWindowTokens }.coerceAtLeast(2),
                onSelect = { vm.updateContextConfig(cfg.copy(maxWindowTokens = winOptions[it].first)) }
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("自动整理阈值", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
            val pctOptions = listOf(65 to "65%", 75 to "75%", 85 to "85%", 0 to "手动")
            V5SegmentedControl(
                items = pctOptions.map { it.second },
                selectedIndex = pctOptions.indexOfFirst { it.first == cfg.autoCompactThresholdPct }.coerceAtLeast(1),
                onSelect = { vm.updateContextConfig(cfg.copy(autoCompactThresholdPct = pctOptions[it].first)) }
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("整理策略", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
            CompactionStrategy.entries.forEach { st ->
                val sel = cfg.strategy == st
                V5SurfaceCard(
                    color = V5Tokens.Colors.S1,
                    selected = sel,
                    padding = PaddingValues(V5Tokens.Space.md),
                    onClick = { vm.updateContextConfig(cfg.copy(strategy = st)) }
                ) {
                    Text(st.title, fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                    Text(st.subtitle, color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
                }
            }
        }

        V5Button(
            text = "立即无损整理当前对话",
            onClick = {
                vm.compactCurrentSessionNow()
                vm.closeModal()
            },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(V5Tokens.Space.md))
    }
}

@Composable
private fun V5SessionFilesSheet(vm: MainViewModel) {
    val context = LocalContext.current
    val loopState by vm.liveLoopState.collectAsState()
    val globalStorage by vm.globalStorageFlow.collectAsState()
    val myFiles = globalStorage.files.filter { it.sessionId == loopState.sessionId }
    val delivs = myFiles.filter { it.kind == SandboxFileKind.DELIVERABLE }
    val st = vm.container.sandboxGc.summarizeSessionStorage(loopState.sessionId, globalStorage)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.md)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("本对话产出文件", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)
            V5Button(
                text = "全部画廊",
                primary = false,
                onClick = {
                    vm.closeModal()
                    vm.openFullscreenSub(FullscreenSubScreen.ARTIFACT_GALLERY)
                }
            )
        }

        if (st.residualMb > 0.05) {
            V5SurfaceCard(color = V5Tokens.Colors.WarningSoft, padding = PaddingValues(V5Tokens.Space.md)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("可清理过程缓存 ${String.format("%.1f", st.residualMb)} MB", color = V5Tokens.Colors.Warning, fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.caption)
                        Text("正式产出文件将完好保留", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.micro)
                    }
                    V5Button(
                        text = "清理",
                        icon = Icons.Rounded.CleaningServices,
                        onClick = { vm.cleanCurrentSessionResiduals() }
                    )
                }
            }
        }

        if (delivs.isEmpty()) {
            Text("当前对话尚未生成文件", color = V5Tokens.Colors.TextMuted, fontSize = V5Tokens.TypeSize.body)
        } else {
            delivs.take(15).forEach { f ->
                val fileObj = File(f.absolutePath)
                val cat = MediaExportShareHelper.classifyFile(fileObj)
                V5SurfaceCard(
                    color = V5Tokens.Colors.S1,
                    padding = PaddingValues(V5Tokens.Space.md),
                    onClick = { vm.openFilePreview(f.absolutePath) }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(V5Tokens.Radius.sm))
                                .background(V5Tokens.Colors.BrandSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = when (cat) {
                                    PreviewMediaCategory.IMAGE -> Icons.Rounded.Image
                                    PreviewMediaCategory.VIDEO -> Icons.Rounded.Movie
                                    PreviewMediaCategory.APK -> Icons.Rounded.Smartphone
                                    else -> Icons.Rounded.Description
                                },
                                contentDescription = null,
                                tint = V5Tokens.Colors.Brand,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(f.name, fontWeight = FontWeight.Medium, fontSize = V5Tokens.TypeSize.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(formatSizeReadable(f.sizeBytes), color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.micro, fontFamily = FontFamily.Monospace)
                        }
                        V5IconButton(
                            icon = Icons.Rounded.Download,
                            containerColor = V5Tokens.Colors.S2,
                            onClick = {
                                vm.showToastMessage(MediaExportShareHelper.exportToPublicGalleryOrDownloads(context, fileObj))
                            }
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(V5Tokens.Space.md))
    }
}

@Composable
private fun V5DeleteSessionSheet(vm: MainViewModel) {
    val targetId by vm.pendingDeleteSessionId.collectAsState()
    val sessions by vm.sessionsFlow.collectAsState()
    val target = sessions.find { it.sessionId == targetId }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.md)
    ) {
        Text("删除对话「${target?.title ?: ""}」", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)
        Text("请选择关联文件的保留方式：", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)

        V5SurfaceCard(
            color = V5Tokens.Colors.S1,
            selected = true,
            onClick = { vm.executeDeleteSession(SessionDeleteMode.SMART_CLEAN) }
        ) {
            Text("智能清理（推荐）", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
            Text("清理临时编译与日志缓存，安全保留正式生成的文档、音视频与签名 APK", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
        }

        V5SurfaceCard(
            color = V5Tokens.Colors.DangerSoft,
            onClick = { vm.executeDeleteSession(SessionDeleteMode.SHRED_ALL) }
        ) {
            Text("彻底删除全部关联文件", color = V5Tokens.Colors.Danger, fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
            Text("不可逆删除聊天记录及该会话目录下的所有文件", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
        }

        V5Button(
            text = "仅删除聊天记录",
            primary = false,
            onClick = { vm.executeDeleteSession(SessionDeleteMode.KEEP_ALL_FILES) },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(V5Tokens.Space.md))
    }
}

@Composable
private fun V5VirtualCockpitSheet(vm: MainViewModel) {
    val vdState by vm.phantomScreenFlow.collectAsState()
    val latestBmp by vm.phantomFrameFlow.collectAsState()
    val remoteHub by vm.remoteHubFlow.collectAsState()
    val remoteBmp by vm.remoteFrameFlow.collectAsState()
    val apkProjects by vm.apkProjects.collectAsState()
    var webUrlInput by remember { mutableStateOf("https://news.ycombinator.com") }
    var virtualTextInput by remember { mutableStateOf("") }
    var remoteTextInput by remember { mutableStateOf("") }
    var showFullScreenRemote by remember { mutableStateOf(false) }
    var showWebBar by remember { mutableStateOf(false) }
    var lastTapCoord by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    val screenNodes = remember(remoteHub.nodes) { remoteHub.nodes.filter { it.hasScreen } }
    val activeRemoteNode = remember(screenNodes, remoteHub.activeScreenNodeId) {
        screenNodes.find { it.nodeId == remoteHub.activeScreenNodeId }
    }

    val interactiveNodes = remember(vdState.somNodes) {
        vdState.somNodes.filter { it.clickable || it.editable }
    }
    val hasEditableNode = remember(vdState.somNodes) {
        vdState.somNodes.any { it.editable }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Header with real VirtualDisplay status
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (vdState.displayId > 0) "离屏虚拟副屏 #${vdState.displayId}" else "离屏虚拟副屏",
                    fontSize = V5Tokens.TypeSize.title,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "${vdState.width}×${vdState.height} 真实离屏渲染 · ${if (vdState.width > vdState.height) "横屏" else "竖屏"} · 直接点按下方屏幕即可实时交互",
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.micro
                )
            }
            V5Tag(
                text = when {
                    vdState.passwordPrivacyIntercepted -> "等待你的验证"
                    vdState.isReady -> "真实离屏就绪"
                    else -> "受限"
                },
                color = when {
                    vdState.passwordPrivacyIntercepted -> V5Tokens.Colors.Warning
                    vdState.isReady -> V5Tokens.Colors.Success
                    else -> V5Tokens.Colors.Danger
                },
                containerColor = when {
                    vdState.passwordPrivacyIntercepted -> V5Tokens.Colors.WarningSoft
                    vdState.isReady -> V5Tokens.Colors.SuccessSoft
                    else -> V5Tokens.Colors.DangerSoft
                }
            )
        }

        // 1a. Device Screen Source Switcher (Local VirtualDisplay vs Connected Home Windows PC)
        if (screenNodes.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("画面源", color = V5Tokens.Colors.TextMuted, fontSize = V5Tokens.TypeSize.micro)
                val localSelected = activeRemoteNode == null
                Surface(
                    color = if (localSelected) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.S1,
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    border = BorderStroke(0.8.dp, if (localSelected) V5Tokens.Colors.BrandBorder else V5Tokens.Colors.CardBorder),
                    modifier = Modifier.v5Pressable { vm.selectVirtualScreenSource(null) }
                ) {
                    Text(
                        "本机副屏",
                        color = if (localSelected) V5Tokens.Colors.Brand else V5Tokens.Colors.TextSecondary,
                        fontSize = V5Tokens.TypeSize.caption,
                        fontWeight = if (localSelected) FontWeight.SemiBold else FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                screenNodes.forEach { node ->
                    val selected = activeRemoteNode?.nodeId == node.nodeId
                    Surface(
                        color = if (selected) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.S1,
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        border = BorderStroke(0.8.dp, if (selected) V5Tokens.Colors.BrandBorder else V5Tokens.Colors.CardBorder),
                        modifier = Modifier.v5Pressable { vm.selectVirtualScreenSource(node.nodeId) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            V5PulseDot(color = V5Tokens.Colors.Success, size = 6.dp, pulsing = selected)
                            Text(
                                node.name,
                                color = if (selected) V5Tokens.Colors.Brand else V5Tokens.Colors.TextSecondary,
                                fontSize = V5Tokens.TypeSize.caption,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        if (activeRemoteNode != null) {
            V5SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${activeRemoteNode.name} · ${remoteHub.frameWidth}×${remoteHub.frameHeight}",
                                fontSize = V5Tokens.TypeSize.caption,
                                fontWeight = FontWeight.SemiBold,
                                color = V5Tokens.Colors.TextPrimary
                            )
                            Text(
                                "单击左键 · 双击打开 · 长按右键",
                                fontSize = V5Tokens.TypeSize.micro,
                                color = V5Tokens.Colors.TextMuted
                            )
                        }
                        V5Button(
                            text = "全屏横屏操控",
                            icon = Icons.Rounded.OpenInFull,
                            onClick = { showFullScreenRemote = true }
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio((remoteHub.frameWidth.toFloat() / remoteHub.frameHeight.coerceAtLeast(1)).coerceIn(1.2f, 2.2f))
                            .clip(RoundedCornerShape(14.dp))
                            .background(V5Tokens.Colors.S2)
                            .pointerInput(activeRemoteNode.nodeId) {
                                detectTapGestures(
                                    onTap = { offset ->
                                        val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        vm.sendRemoteDesktopClick(activeRemoteNode.nodeId, nx, ny, clicks = 1, button = "left")
                                    },
                                    onDoubleTap = { offset ->
                                        val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        vm.sendRemoteDesktopClick(activeRemoteNode.nodeId, nx, ny, clicks = 2, button = "left")
                                    },
                                    onLongPress = { offset ->
                                        val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        vm.sendRemoteDesktopClick(activeRemoteNode.nodeId, nx, ny, clicks = 1, button = "right")
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (!showFullScreenRemote) {
                            if (remoteBmp != null && !remoteHub.h264Active) {
                                Image(
                                    bitmap = remoteBmp!!.asImageBitmap(),
                                    contentDescription = "远程桌面实时画面",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                // Single stable TextureView slot (never recreated when h264Active flips true!)
                                RemoteH264TextureSurface(
                                    frameWidth = remoteHub.frameWidth,
                                    frameHeight = remoteHub.frameHeight,
                                    vm = vm,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (!remoteHub.h264Active) {
                                    Text(
                                        "正在建立 ${activeRemoteNode.name} 60fps 硬件视频流...",
                                        fontSize = V5Tokens.TypeSize.caption,
                                        color = V5Tokens.Colors.TextMuted
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = remoteTextInput,
                            onValueChange = { remoteTextInput = it },
                            placeholder = { Text("输入文字发送到远程电脑...", fontSize = V5Tokens.TypeSize.caption) },
                            singleLine = true,
                            shape = RoundedCornerShape(V5Tokens.Radius.md),
                            modifier = Modifier.weight(1f)
                        )
                        V5Button(
                            text = "发送",
                            onClick = {
                                if (remoteTextInput.isNotBlank()) {
                                    vm.sendRemoteDesktopType(activeRemoteNode.nodeId, remoteTextInput, pressEnter = true)
                                    remoteTextInput = ""
                                }
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        V5Button(
                            text = "Enter",
                            primary = false,
                            onClick = { vm.sendRemoteDesktopHotkey(activeRemoteNode.nodeId, listOf("enter")) },
                            modifier = Modifier.weight(1f)
                        )
                        V5Button(
                            text = "Esc",
                            primary = false,
                            onClick = { vm.sendRemoteDesktopHotkey(activeRemoteNode.nodeId, listOf("esc")) },
                            modifier = Modifier.weight(1f)
                        )
                        V5Button(
                            text = "切窗口",
                            primary = false,
                            onClick = { vm.sendRemoteDesktopHotkey(activeRemoteNode.nodeId, listOf("alt", "tab")) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            if (showFullScreenRemote) {
                FullScreenRemoteDesktopDialog(
                    nodeId = activeRemoteNode.nodeId,
                    nodeName = activeRemoteNode.name,
                    frameWidth = remoteHub.frameWidth,
                    frameHeight = remoteHub.frameHeight,
                    h264Active = remoteHub.h264Active,
                    bitmap = remoteBmp,
                    vm = vm,
                    onDismiss = { showFullScreenRemote = false }
                )
            }
            return
        }

        // 1b. Orientation policy: AUTO follows target manifest; manual override for wide-designed apps.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "屏幕方向",
                color = V5Tokens.Colors.TextMuted,
                fontSize = V5Tokens.TypeSize.micro
            )
            listOf(
                VirtualScreenOrientation.AUTO to "自动",
                VirtualScreenOrientation.PORTRAIT to "竖屏",
                VirtualScreenOrientation.LANDSCAPE to "横屏"
            ).forEach { (mode, label) ->
                val selected = vdState.orientationMode == mode
                Surface(
                    color = if (selected) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.S1,
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    border = BorderStroke(
                        0.8.dp,
                        if (selected) V5Tokens.Colors.BrandBorder else V5Tokens.Colors.CardBorder
                    ),
                    modifier = Modifier.v5Pressable { vm.setVirtualOrientation(mode) }
                ) {
                    Text(
                        text = label,
                        color = if (selected) V5Tokens.Colors.Brand else V5Tokens.Colors.TextSecondary,
                        fontSize = V5Tokens.TypeSize.caption,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // 2. Quick Launch Strip: Run local Android APK projects or off-screen WebView in 1 tap!
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            apkProjects.forEach { proj ->
                Surface(
                    color = V5Tokens.Colors.BrandSoft,
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    border = BorderStroke(0.8.dp, V5Tokens.Colors.BrandBorder),
                    modifier = Modifier.v5Pressable { vm.launchProjectInVirtualScreen(proj) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.Smartphone, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(14.dp))
                        Text(
                            text = "运行 ${proj.name}",
                            color = V5Tokens.Colors.Brand,
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Surface(
                color = V5Tokens.Colors.S1,
                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                modifier = Modifier.v5Pressable {
                    vm.launchBuiltApkInVirtualScreen("com.android.settings", "系统设置 · 离屏投射")
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.Shield, null, tint = V5Tokens.Colors.TextPrimary, modifier = Modifier.size(14.dp))
                    Text("离屏打开系统设置", fontSize = V5Tokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                }
            }
            Surface(
                color = if (showWebBar) V5Tokens.Colors.S3 else V5Tokens.Colors.S1,
                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                modifier = Modifier.v5Pressable { showWebBar = !showWebBar }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.Search, null, tint = V5Tokens.Colors.TextPrimary, modifier = Modifier.size(14.dp))
                    Text("离屏打开网页", fontSize = V5Tokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                }
            }
            Surface(
                color = V5Tokens.Colors.S1,
                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                modifier = Modifier.v5Pressable {
                    val nextMode = if (vdState.pipMode == VirtualPipMode.MINI_WINDOW) VirtualPipMode.DOCKED_EDGE else VirtualPipMode.MINI_WINDOW
                    vm.setVirtualPipMode(nextMode)
                }
            ) {
                Text(
                    text = if (vdState.pipMode == VirtualPipMode.MINI_WINDOW) "收起悬浮小窗" else "展开悬浮小窗",
                    fontSize = V5Tokens.TypeSize.caption,
                    color = V5Tokens.Colors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }

        if (showWebBar) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = webUrlInput,
                    onValueChange = { webUrlInput = it },
                    placeholder = { Text("输入网址在离屏虚拟屏打开", fontSize = V5Tokens.TypeSize.caption) },
                    singleLine = true,
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    modifier = Modifier.weight(1f)
                )
                V5Button(
                    text = "加载",
                    onClick = {
                        vm.openWebInVirtualScreen(webUrlInput)
                        showWebBar = false
                    }
                )
            }
        }

        // 3. Interactive 9:16 Virtual Screen Viewport OR Privacy PIN Takeover Pad
        if (vdState.passwordPrivacyIntercepted) {
            V5SurfaceCard(color = V5Tokens.Colors.S1) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Lock, null, tint = V5Tokens.Colors.Warning, modifier = Modifier.size(18.dp))
                    Text(
                        "隐私护栏已开启：AI 视觉截屏已物理切断 (${vdState.enteredPinCount}/6)",
                        color = V5Tokens.Colors.Warning,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = V5Tokens.TypeSize.caption
                    )
                }
                Spacer(Modifier.height(V5Tokens.Space.md))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (col in listOf(listOf(1, 4, 7), listOf(2, 5, 8), listOf(3, 6, 9))) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                            col.forEach { d ->
                                V5Button(
                                    text = d.toString(),
                                    primary = false,
                                    onClick = { vm.inputVirtualPinDigit() },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(V5Tokens.Space.md))
                V5Button(
                    text = "验证完成，交还 Loom 继续",
                    onClick = { vm.resumeVirtualAiAfterPin() },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else {
            V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(12.dp)) {
                val landscapeViewport = vdState.width > vdState.height

                val bezel: @Composable (Modifier) -> Unit = { outerModifier ->
                    Box(
                        modifier = outerModifier
                            .clip(RoundedCornerShape(20.dp))
                            .border(2.dp, V5Tokens.Colors.CardBorder, RoundedCornerShape(20.dp))
                            .background(Color(0xFF161513))
                            .pointerInput(vdState.width, vdState.height) {
                                detectTapGestures { offset ->
                                    if (size.width > 0 && size.height > 0) {
                                        val vx = ((offset.x / size.width) * vdState.width)
                                            .roundToInt()
                                            .coerceIn(1, (vdState.width - 1).coerceAtLeast(1))
                                        val vy = ((offset.y / size.height) * vdState.height)
                                            .roundToInt()
                                            .coerceIn(1, (vdState.height - 1).coerceAtLeast(1))
                                        lastTapCoord = vx to vy
                                        vm.tapVirtualScreen(vx, vy, "手指触控 ($vx, $vy)")
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (latestBmp != null) {
                            Image(
                                bitmap = latestBmp!!.asImageBitmap(),
                                contentDescription = "Live Virtual Display",
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                "虚拟屏画面初始化中...",
                                color = Color(0xFFA8A39A),
                                fontSize = V5Tokens.TypeSize.caption
                            )
                        }
                    }
                }

                val controls: @Composable () -> Unit = {
                    V5Button(
                        text = "返回",
                        primary = false,
                        onClick = { vm.pressBackInVirtualScreen() }
                    )
                    V5Button(
                        text = "上翻",
                        primary = false,
                        onClick = {
                            val cx = vdState.width / 2
                            val from = (vdState.height * 0.30f).roundToInt()
                            val to = (vdState.height * 0.75f).roundToInt()
                            vm.swipeVirtualScreen(cx, from, cx, to)
                        }
                    )
                    V5Button(
                        text = "下翻",
                        primary = false,
                        onClick = {
                            val cx = vdState.width / 2
                            val from = (vdState.height * 0.75f).roundToInt()
                            val to = (vdState.height * 0.30f).roundToInt()
                            vm.swipeVirtualScreen(cx, from, cx, to)
                        }
                    )
                }

                if (landscapeViewport) {
                    // Landscape: controls move BELOW the viewport so the 2:1 bezel keeps full width.
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        bezel(
                            Modifier
                                .fillMaxWidth(0.86f)
                                .aspectRatio(vdState.width.toFloat() / vdState.height.coerceAtLeast(1))
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            controls()
                        }
                        lastTapCoord?.let { (tx, ty) ->
                            Text(
                                text = "($tx,$ty)",
                                color = V5Tokens.Colors.TextMuted,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Real Touch-Interactive VirtualDisplay Bezel (portrait 9:16)
                        bezel(
                            Modifier
                                .heightIn(max = 350.dp)
                                .aspectRatio(vdState.width.toFloat() / vdState.height.coerceAtLeast(1))
                        )

                        Spacer(Modifier.width(12.dp))

                        // Side Ergonomic Scroll / Page / Back Controls for VirtualDisplay
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            controls()
                            lastTapCoord?.let { (tx, ty) ->
                                Text(
                                    text = "($tx,$ty)",
                                    color = V5Tokens.Colors.TextMuted,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(vdState.targetAppTitle, fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                Text(vdState.stepSubtitle, color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)

                // Live Text Injection Bar when virtual screen has an EditText (or user wants to type)
                if (hasEditableNode || vdState.targetPackage.startsWith("http")) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = virtualTextInput,
                            onValueChange = { virtualTextInput = it },
                            placeholder = { Text("向虚拟屏输入框发送文字...", fontSize = V5Tokens.TypeSize.caption) },
                            singleLine = true,
                            shape = RoundedCornerShape(V5Tokens.Radius.pill),
                            modifier = Modifier.weight(1f)
                        )
                        V5Button(
                            text = "填入",
                            enabled = virtualTextInput.isNotBlank(),
                            onClick = {
                                vm.inputTextToVirtualScreen(virtualTextInput)
                                virtualTextInput = ""
                            }
                        )
                    }
                }

                // Live Set-of-Mark [#1..#N] One-Tap Target Chips
                if (interactiveNodes.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "实时识别可点击控件 (Set-of-Mark · 点按即触发)：",
                        color = V5Tokens.Colors.TextMuted,
                        fontSize = V5Tokens.TypeSize.micro
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        interactiveNodes.take(12).forEach { node ->
                            val label = node.text.ifBlank { node.typeName }.take(14)
                            Surface(
                                color = V5Tokens.Colors.S2,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(0.7.dp, V5Tokens.Colors.CardBorder),
                                modifier = Modifier.v5Pressable {
                                    val cx = node.bounds.centerX()
                                    val cy = node.bounds.centerY()
                                    lastTapCoord = cx to cy
                                    vm.tapVirtualScreen(cx, cy, "点击 [#${node.markId}] $label")
                                }
                            ) {
                                Text(
                                    text = "[#${node.markId}] $label",
                                    color = V5Tokens.Colors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                V5Button(
                    text = "演练隐私断流",
                    primary = false,
                    onClick = { vm.triggerVirtualPasswordIntercept() },
                    modifier = Modifier.weight(1f)
                )
                V5Button(
                    text = "轨迹存为技能",
                    onClick = {
                        vm.recordVirtualTrajectoryAsSkill()
                        vm.closeModal()
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Spacer(Modifier.height(V5Tokens.Space.md))
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun V5LiveBrowserSheet(vm: MainViewModel) {
    val tabs by vm.browserTabsFlow.collectAsState()
    val activeIdx by vm.browserActiveTabFlow.collectAsState()
    val curTab = tabs.getOrNull(activeIdx) ?: tabs.first()
    val experts by vm.webExpertsFlow.collectAsState()
    val activeExpertTask by vm.activeWebExpertTaskFlow.collectAsState()

    var mode by remember { mutableStateOf(if (activeExpertTask != null) "experts" else "experts") }
    var selectedExpertId by remember { mutableStateOf(activeExpertTask?.expertId ?: "") }
    var showAddExpertForm by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newUrl by remember { mutableStateOf("") }
    var newCategory by remember { mutableStateOf("自定义专家") }
    var newCaps by remember { mutableStateOf("") }
    var expertWebViewRef by remember { mutableStateOf<WebView?>(null) }
    var expertCurrentUrl by remember { mutableStateOf("") }

    var urlInput by remember(curTab.id) { mutableStateOf(curTab.url) }
    var liveWebView by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                if (mode == "experts") "AI 专家工坊 · 网页大模型" else "协同阅读浏览器",
                fontSize = V5Tokens.TypeSize.title,
                fontWeight = FontWeight.SemiBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("experts" to "AI 专家", "browser" to "协同浏览").forEach { (id, label) ->
                    val sel = mode == id
                    V5SurfaceCard(
                        color = if (sel) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.S1,
                        selected = sel,
                        radius = V5Tokens.Radius.pill,
                        padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        onClick = { mode = id }
                    ) {
                        Text(
                            label,
                            fontSize = V5Tokens.TypeSize.caption,
                            color = if (sel) V5Tokens.Colors.Brand else V5Tokens.Colors.TextSecondary,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        if (mode == "experts") {
            activeExpertTask?.let { task ->
                V5SurfaceCard(
                    color = if (task.needHumanAction) V5Tokens.Colors.WarningSoft else V5Tokens.Colors.BrandSoft,
                    padding = PaddingValues(V5Tokens.Space.md)
                ) {
                    Text(
                        "${task.expertName} · ${if (task.needHumanAction) "需要你接管/登录" else "协同任务中"}",
                        fontSize = V5Tokens.TypeSize.body,
                        fontWeight = FontWeight.SemiBold,
                        color = if (task.needHumanAction) V5Tokens.Colors.Warning else V5Tokens.Colors.Brand
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(task.status, fontSize = V5Tokens.TypeSize.caption, color = V5Tokens.Colors.TextSecondary)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        V5Button(
                            "打开该专家页",
                            primary = true,
                            onClick = { selectedExpertId = task.expertId },
                            modifier = Modifier.weight(1f)
                        )
                        V5Button(
                            "复制 Prompt",
                            primary = false,
                            onClick = {
                                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("Prompt", task.prompt))
                                vm.showToastMessage("已复制派发 Prompt，可直接粘贴到网页")
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            val openedExpert = experts.firstOrNull { it.id == selectedExpertId }
            if (openedExpert != null) {
                V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(V5Tokens.Space.md)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(openedExpert.name, fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                            Text(openedExpert.capabilities, fontSize = V5Tokens.TypeSize.caption, color = V5Tokens.Colors.TextSecondary, maxLines = 1)
                        }
                        V5Button("返回列表", primary = false, onClick = { selectedExpertId = "" })
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        V5Button(
                            "保存登录态",
                            primary = true,
                            onClick = { vm.markWebExpertLoggedIn(openedExpert.id, expertCurrentUrl.ifBlank { openedExpert.url }) },
                            modifier = Modifier.weight(1f)
                        )
                        V5Button(
                            "抓取本页入工作区",
                            primary = false,
                            onClick = {
                                expertWebViewRef?.evaluateJavascript("(document.body && document.body.innerText) ? document.body.innerText.slice(0, 12000) : ''") { raw ->
                                    val decoded = runCatching {
                                        kotlinx.serialization.json.Json.decodeFromString<String>(raw)
                                    }.getOrDefault(raw.trim('"'))
                                    vm.saveWebExpertCapturedText(openedExpert, decoded)
                                } ?: vm.showToastMessage("网页尚未加载完成")
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                AndroidView(
                    factory = { c ->
                        WebView(c).apply {
                            val cm = android.webkit.CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) expertCurrentUrl = url
                                    runCatching { android.webkit.CookieManager.getInstance().flush() }
                                }
                            }
                            expertWebViewRef = this
                            loadUrl(openedExpert.url)
                        }
                    },
                    update = { wv -> expertWebViewRef = wv },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp)
                        .clip(RoundedCornerShape(V5Tokens.Radius.md))
                )
            } else {
                Text(
                    "在内置浏览器中手动登录一次你常用的垂直大模型网站（如可灵、即梦、Suno、Kimi、Perplexity），登录态自动持久保存，Agent 可按需外包重型任务并取回成品。",
                    fontSize = V5Tokens.TypeSize.caption,
                    color = V5Tokens.Colors.TextSecondary
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    V5Button(
                        if (showAddExpertForm) "收起表单" else "+ 添加自定义 AI 网站",
                        primary = false,
                        onClick = { showAddExpertForm = !showAddExpertForm }
                    )
                }

                if (showAddExpertForm) {
                    V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(V5Tokens.Space.md)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = newName,
                                onValueChange = { newName = it },
                                label = { Text("专家名称，如 海螺 AI 视频") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = newUrl,
                                onValueChange = { newUrl = it },
                                label = { Text("网站 URL，如 https://hailuoai.com/video") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = newCategory,
                                onValueChange = { newCategory = it },
                                label = { Text("分类（视频生成 / 图像创作 / 音乐音频 / 深度研究）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = newCaps,
                                onValueChange = { newCaps = it },
                                label = { Text("擅长领域说明（便于 Agent 自动匹配）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            V5Button(
                                "保存到 AI 专家工坊",
                                onClick = {
                                    if (newName.isNotBlank() && newUrl.isNotBlank()) {
                                        vm.addCustomWebExpert(newName, newUrl, newCategory, newCaps)
                                        newName = ""
                                        newUrl = ""
                                        newCaps = ""
                                        showAddExpertForm = false
                                    } else {
                                        vm.showToastMessage("请填写名称与网站 URL")
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                experts.forEach { exp ->
                    V5SurfaceCard(
                        color = V5Tokens.Colors.S1,
                        padding = PaddingValues(V5Tokens.Space.md),
                        onClick = { selectedExpertId = exp.id }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(exp.name, fontSize = V5Tokens.TypeSize.body, fontWeight = FontWeight.SemiBold, color = V5Tokens.Colors.TextPrimary)
                                    Text(
                                        exp.category,
                                        fontSize = 10.sp,
                                        color = V5Tokens.Colors.Brand,
                                        modifier = Modifier
                                            .background(V5Tokens.Colors.BrandSoft, RoundedCornerShape(V5Tokens.Radius.pill))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Text(exp.capabilities, fontSize = V5Tokens.TypeSize.caption, color = V5Tokens.Colors.TextSecondary, maxLines = 2)
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    if (exp.isLoggedIn) "已登录" else "去登录",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (exp.isLoggedIn) V5Tokens.Colors.Success else V5Tokens.Colors.Warning
                                )
                                if (exp.isCustom) {
                                    Text(
                                        "删除",
                                        fontSize = 10.sp,
                                        color = V5Tokens.Colors.Danger,
                                        modifier = Modifier.clickable { vm.removeCustomWebExpert(exp.id) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(V5Tokens.Space.md))
            return@Column
        }

        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tabs.forEachIndexed { idx, tab ->
                val sel = idx == activeIdx
                V5SurfaceCard(
                    color = if (sel) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.S1,
                    selected = sel,
                    radius = V5Tokens.Radius.pill,
                    padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    onClick = { vm.container.browserManager.selectTab(idx) }
                ) {
                    Text(
                        tab.title.replace(Regex("^[\\p{So}\\p{Cn}\\s]+"), "").take(16),
                        fontSize = V5Tokens.TypeSize.caption,
                        color = if (sel) V5Tokens.Colors.Brand else V5Tokens.Colors.TextSecondary,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                singleLine = true,
                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                modifier = Modifier.weight(1f)
            )
            V5Button("打开", onClick = { vm.openBrowserUrl(urlInput) })
        }

        if (curTab.needHumanLogin) {
            V5SurfaceCard(color = V5Tokens.Colors.WarningSoft, padding = PaddingValues(V5Tokens.Space.md)) {
                Text("需要你登录一次该站点", color = V5Tokens.Colors.Warning, fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                Text("完成登录后，加密凭证将安全保存，后续调研无需重复输入。", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    V5Button(if (liveWebView) "收起网页" else "展开网页登录", primary = false, onClick = { liveWebView = !liveWebView }, modifier = Modifier.weight(1f))
                    V5Button("已完成登录", onClick = { vm.completeBrowserLogin(curTab.id, curTab.url) }, modifier = Modifier.weight(1f))
                }
            }
        }

        if (liveWebView) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = WebViewClient()
                        loadUrl(curTab.url)
                    }
                },
                modifier = Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(V5Tokens.Radius.md))
            )
        } else {
            V5SurfaceCard(color = V5Tokens.Colors.S1, onClick = { liveWebView = true }) {
                Text(curTab.cleanMarkdownSnippet, color = V5Tokens.Colors.TextPrimary, fontSize = V5Tokens.TypeSize.caption)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            V5Button(
                text = "排版为 Word",
                primary = false,
                onClick = { vm.exportQuickDocument("docx", curTab.title, curTab.cleanMarkdownSnippet) },
                modifier = Modifier.weight(1f)
            )
            V5Button(
                text = "记入知识花园",
                onClick = {
                    vm.addTemporalFact("网页调研", curTab.title.take(16), curTab.cleanMarkdownSnippet.take(60))
                    vm.closeModal()
                    vm.showToastMessage("已记入记忆花园")
                },
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(V5Tokens.Space.md))
    }
}

@Composable
private fun V5ModelPickerSheet(vm: MainViewModel) {
    val models by vm.catalogModelsFlow.collectAsState()
    val active by vm.selectedProfile.collectAsState()
    val enabled = models.filter { it.enabled }.sortedByDescending { it.starred }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.sm)
    ) {
        Text("选择思考模型", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        enabled.forEach { m ->
            val sel = m.id == active.id
            V5SurfaceCard(
                color = V5Tokens.Colors.S1,
                selected = sel,
                padding = PaddingValues(V5Tokens.Space.md),
                onClick = {
                    vm.selectModelProfile(m)
                    vm.closeModal()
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
                        }
                        Text(
                            "${m.providerDisplayName} · ${m.maxContextTokens / 1000}K · ${m.rateLabel}",
                            color = V5Tokens.Colors.TextSecondary,
                            fontSize = V5Tokens.TypeSize.micro,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    if (sel) {
                        Icon(Icons.Rounded.Check, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(V5Tokens.Space.sm))
        V5Button(
            text = "前往服务商与多角色路由配置",
            primary = false,
            onClick = {
                vm.closeModal()
                vm.openTrustSettings()
            },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(V5Tokens.Space.md))
    }
}

@Composable
private fun V5TaskQueueSheet(vm: MainViewModel) {
    val vdState by vm.phantomScreenFlow.collectAsState()
    val tabs by vm.browserTabsFlow.collectAsState()
    val guardrails by vm.guardrailConfigFlow.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.md)
    ) {
        Text("后台活跃环境", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)
        V5SurfaceCard(color = V5Tokens.Colors.S1, onClick = { vm.openModal(CommercialModalType.VIRTUAL_COCKPIT) }) {
            Text("虚拟副屏 #${vdState.displayId}", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
            Text(vdState.stepSubtitle, color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
        }
        V5SurfaceCard(color = V5Tokens.Colors.S1, onClick = { vm.openModal(CommercialModalType.LIVE_BROWSER) }) {
            Text("协同浏览器 (${tabs.size} 个页面)", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
            Text("共享站点登录态 · 正文自动提纯", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
        }
        V5SurfaceCard(color = V5Tokens.Colors.S1) {
            Text("安全算力护栏", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
            Text("单任务阈值 ${guardrails.maxTaskTokenBudget / 1000}K · 连续异常熔断 ${guardrails.maxIdenticalErrorStreak} 次", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
        }
        Spacer(Modifier.height(V5Tokens.Space.md))
    }
}

@Composable
private fun V5PersonaSheet(vm: MainViewModel) {
    val loopState by vm.liveLoopState.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = V5Tokens.Space.xl, vertical = V5Tokens.Space.md),
        verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.sm)
    ) {
        Text("对话伙伴风格", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)
        SessionPersonaPreset.defaults().forEach { p ->
            val sel = p.id == loopState.personaId
            V5SurfaceCard(
                color = V5Tokens.Colors.S1,
                selected = sel,
                onClick = {
                    vm.container.agentLoop.updateSessionPersona(p.id)
                    vm.closeModal()
                    vm.showToastMessage("已切换风格为 ${p.name}")
                }
            ) {
                Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                Text(p.systemDirective, color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
            }
        }
        Spacer(Modifier.height(V5Tokens.Space.md))
    }
}

/**
 * Full-Screen Landscape-Capable Remote Desktop Controller
 * Supports: 1-tap landscape/portrait toggle, 1x..4x pinch-to-zoom & pan,
 * exact zoomed tap/double-tap/long-press-right-click coordinate mapping,
 * scroll up/down, and a collapsible floating mini-toolbar + keyboard input bar.
 */
@Composable
private fun RemoteH264TextureSurface(
    frameWidth: Int,
    frameHeight: Int,
    vm: MainViewModel,
    modifier: Modifier = Modifier
) {
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { vm.detachRemoteH264Surface() }
    }
    AndroidView(
        factory = { ctx ->
            android.view.TextureView(ctx).apply {
                isOpaque = true
                surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                    private var boundSurface: android.view.Surface? = null
                    override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                        val s = android.view.Surface(st)
                        boundSurface = s
                        vm.attachRemoteH264Surface(s, frameWidth.coerceAtLeast(1280), frameHeight.coerceAtLeast(720))
                    }
                    override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) = Unit
                    override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                        vm.detachRemoteH264Surface()
                        boundSurface?.release()
                        boundSurface = null
                        return true
                    }
                    override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) = Unit
                }
            }
        },
        modifier = modifier
    )
}

@Composable
private fun FullScreenRemoteDesktopDialog(
    nodeId: String,
    nodeName: String,
    frameWidth: Int,
    frameHeight: Int,
    h264Active: Boolean,
    bitmap: android.graphics.Bitmap?,
    vm: MainViewModel,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = remember(context) {
        var ctx = context
        while (ctx is android.content.ContextWrapper) {
            if (ctx is android.app.Activity) break
            ctx = ctx.baseContext
        }
        ctx as? android.app.Activity
    }
    var isLandscape by remember { mutableStateOf(true) }
    var toolbarExpanded by remember { mutableStateOf(true) }
    var showKeyboardBar by remember { mutableStateOf(false) }
    var textInput by remember { mutableStateOf("") }
    // Control modes: 0 = 平板直触 (0ms tap + inertial scroll + long-press right/drag + 2-finger right), 1 = 精准拖拽, 2 = 触控板
    var controlMode by remember { mutableStateOf(0) }
    var ripplePoint by remember { mutableStateOf<Triple<Float, Float, Boolean>?>(null) } // (nx, ny, isRight)
    val liveFps by vm.container.remoteDeviceHub.h264Decoder.fpsFlow.collectAsState()
    val remoteState by vm.remoteHubFlow.collectAsState()
    val gestureScope = rememberCoroutineScope()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    var inertiaJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    androidx.compose.runtime.LaunchedEffect(ripplePoint) {
        if (ripplePoint != null) {
            kotlinx.coroutines.delay(260)
            ripplePoint = null
        }
    }

    var scale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var outerSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }

    androidx.compose.runtime.DisposableEffect(isLandscape) {
        activity?.requestedOrientation = if (isLandscape) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        onDispose {
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .onSizeChanged { outerSize = it }
                .pointerInput(Unit) {
                    // 2-finger pinch zoom (1x..4x) & pan
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (zoom != 1f || scale > 1.02f) {
                            val nextScale = (scale * zoom).coerceIn(1f, 4f)
                            scale = nextScale
                            if (nextScale <= 1.01f) {
                                panOffset = androidx.compose.ui.geometry.Offset.Zero
                            } else {
                                val maxX = (outerSize.width * (nextScale - 1f)) / 2f
                                val maxY = (outerSize.height * (nextScale - 1f)) / 2f
                                panOffset = androidx.compose.ui.geometry.Offset(
                                    x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                                    y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                                )
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val imgAspect = (frameWidth.coerceAtLeast(1).toFloat() / frameHeight.coerceAtLeast(1).toFloat()).coerceIn(1.1f, 2.4f)
            val containerAspect = (maxWidth.value / maxHeight.value.coerceAtLeast(1f))
            // Exact ContentScale.Fit box dimensions — NEVER overflows width or height!
            val (videoW, videoH) = if (imgAspect > containerAspect) {
                maxWidth to (maxWidth / imgAspect)
            } else {
                (maxHeight * imgAspect) to maxHeight
            }

            // Touch gestures attached DIRECTLY to the exact-fit video box (inside graphicsLayer)
            // so offset.x / size.width & offset.y / size.height are mathematically 100% pixel-exact!
            Box(
                modifier = Modifier
                    .width(videoW)
                    .height(videoH)
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = panOffset.x,
                        translationY = panOffset.y
                    )
                    .pointerInput(nodeId, controlMode) {
                        // Unified Native Tablet Touch Engine:
                        // - 0ms instant tap (zero 300ms double-tap wait; quick 2nd tap triggers native Windows double-click!)
                        // - Single-finger flick = 60Hz smooth inertial momentum scrolling
                        // - Hold 360ms + haptic = right-click (on lift) OR seamless drag (if finger moves after haptic!)
                        // - 2-finger tap = instant right-click; 2-finger pinch/pan = passed to outer zoom handler
                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = false)
                            inertiaJob?.cancel()
                            inertiaJob = null

                            val downPos = firstDown.position
                            val downTime = System.currentTimeMillis()
                            val startNx = (downPos.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val startNy = (downPos.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)

                            var movedBeyondSlop = false
                            var multiTouchSeen = false
                            var twoFingerMoved = false
                            var twoFingerMidPos = downPos
                            var longPressFired = false
                            var draggingLeft = false
                            var lastNx = startNx
                            var lastNy = startNy
                            var lastSendMs = 0L
                            var scrollAccumY = 0f
                            var relAccumX = 0f
                            var relAccumY = 0f
                            var lastEventMs = downTime
                            var smoothVelY = 0f

                            // 360ms hold timer for right-click OR hold-then-drag (tablet native!)
                            val longPressJob = gestureScope.launch {
                                kotlinx.coroutines.delay(360L)
                                if (!movedBeyondSlop && !multiTouchSeen) {
                                    longPressFired = true
                                    haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                    ripplePoint = Triple(startNx, startNy, true)
                                }
                            }

                            if (controlMode == 1) {
                                // Explicit drag mode starts mouse_down immediately on movement
                                longPressJob.cancel()
                            }

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }

                                    if (pressed.size >= 2) {
                                        multiTouchSeen = true
                                        longPressJob.cancel()
                                        if (draggingLeft) {
                                            draggingLeft = false
                                            vm.sendRemoteDesktopMouse(nodeId, "mouse_up", lastNx, lastNy)
                                        }
                                        val p0 = pressed[0]
                                        val p1 = pressed[1]
                                        twoFingerMidPos = androidx.compose.ui.geometry.Offset(
                                            (p0.position.x + p1.position.x) / 2f,
                                            (p0.position.y + p1.position.y) / 2f
                                        )
                                        if ((p0.position - p0.previousPosition).getDistance() > 6f ||
                                            (p1.position - p1.previousPosition).getDistance() > 6f
                                        ) {
                                            twoFingerMoved = true
                                        }
                                        // Do not consume multi-touch moves so outer pinch-zoom works smoothly!
                                        continue
                                    }

                                    if (pressed.isEmpty()) {
                                        // All fingers lifted!
                                        longPressJob.cancel()
                                        val elapsed = System.currentTimeMillis() - downTime
                                        if (multiTouchSeen) {
                                            // 2-finger quick tap -> Instant Right-Click!
                                            if (!twoFingerMoved && elapsed < 280L) {
                                                val rx = (twoFingerMidPos.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                val ry = (twoFingerMidPos.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                                ripplePoint = Triple(rx, ry, true)
                                                if (controlMode == 2) {
                                                    vm.sendRemoteDesktopCurrentClick(nodeId, button = "right", clicks = 1)
                                                } else {
                                                    vm.sendRemoteDesktopClick(nodeId, rx, ry, clicks = 1, button = "right")
                                                }
                                            }
                                        } else if (draggingLeft) {
                                            draggingLeft = false
                                            vm.sendRemoteDesktopMouse(nodeId, "mouse_up", lastNx, lastNy)
                                        } else if (longPressFired && !movedBeyondSlop) {
                                            // Held 360ms without dragging -> Right-Click!
                                            if (controlMode == 2) {
                                                vm.sendRemoteDesktopCurrentClick(nodeId, button = "right", clicks = 1)
                                            } else {
                                                vm.sendRemoteDesktopClick(nodeId, startNx, startNy, clicks = 1, button = "right")
                                            }
                                        } else if (!movedBeyondSlop) {
                                            // 0ms INSTANT TAP (zero 300ms delay!)
                                            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                            ripplePoint = Triple(startNx, startNy, false)
                                            if (controlMode == 2) {
                                                vm.sendRemoteDesktopCurrentClick(nodeId, button = "left", clicks = 1)
                                            } else {
                                                vm.sendRemoteDesktopClick(nodeId, startNx, startNy, clicks = 1, button = "left")
                                            }
                                        } else if (controlMode == 0 && !longPressFired && kotlin.math.abs(smoothVelY) > 320f) {
                                            // Tablet Inertial Momentum Scrolling (60fps exponential decay!)
                                            val coastNx = lastNx
                                            val coastNy = lastNy
                                            var vel = smoothVelY.coerceIn(-4200f, 4200f)
                                            inertiaJob = gestureScope.launch {
                                                while (kotlin.math.abs(vel) > 90f) {
                                                    kotlinx.coroutines.delay(16L)
                                                    val stepPx = vel * 0.016f
                                                    val wheelDelta = (stepPx * 2.4f).toInt().coerceIn(-360, 360)
                                                    if (kotlin.math.abs(wheelDelta) >= 12) {
                                                        vm.sendRemoteDesktopScroll(nodeId, wheelDelta, coastNx, coastNy)
                                                    }
                                                    vel *= 0.89f
                                                }
                                            }
                                        }
                                        break
                                    }

                                    // Single finger moving
                                    if (multiTouchSeen) continue
                                    val change = pressed.first()
                                    val delta = change.position - change.previousPosition
                                    val distFromDown = (change.position - downPos).getDistance()
                                    val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    val ny = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    lastNx = nx
                                    lastNy = ny

                                    if (!movedBeyondSlop && distFromDown > 12f) {
                                        movedBeyondSlop = true
                                        longPressJob.cancel()
                                        if (longPressFired || controlMode == 1) {
                                            // Seamless Hold-and-Drag (or explicit Drag mode)!
                                            draggingLeft = true
                                            vm.sendRemoteDesktopMouse(nodeId, "mouse_down", startNx, startNy)
                                        }
                                    }

                                    if (!movedBeyondSlop) continue
                                    change.consume()

                                    val nowMs = System.currentTimeMillis()
                                    val dtMs = (nowMs - lastEventMs).coerceAtLeast(4L)
                                    lastEventMs = nowMs
                                    val instVelY = (delta.y / (dtMs / 1000f))
                                    smoothVelY = smoothVelY * 0.55f + instVelY * 0.45f

                                    when {
                                        draggingLeft -> {
                                            if (nowMs - lastSendMs >= 16L) {
                                                lastSendMs = nowMs
                                                vm.sendRemoteDesktopMouse(nodeId, "mouse_move", nx, ny)
                                            }
                                        }
                                        controlMode == 2 -> {
                                            // MacBook Trackpad relative cursor at 60Hz (16ms) with smooth acceleration
                                            val speed = kotlin.math.hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
                                            val gain = (1.35f + (speed / 28f).coerceAtMost(1.5f))
                                            relAccumX += delta.x * gain
                                            relAccumY += delta.y * gain
                                            if (nowMs - lastSendMs >= 16L && (kotlin.math.abs(relAccumX) >= 1f || kotlin.math.abs(relAccumY) >= 1f)) {
                                                val dx = relAccumX.roundToInt()
                                                val dy = relAccumY.roundToInt()
                                                relAccumX -= dx
                                                relAccumY -= dy
                                                lastSendMs = nowMs
                                                vm.sendRemoteDesktopRelativeMove(nodeId, dx, dy)
                                            }
                                        }
                                        else -> {
                                            // Tablet 60Hz smooth finger scrolling
                                            scrollAccumY += delta.y
                                            if (nowMs - lastSendMs >= 16L && kotlin.math.abs(scrollAccumY) >= 6f) {
                                                val wheelDelta = (scrollAccumY * 2.8f).toInt().coerceIn(-380, 380)
                                                scrollAccumY = 0f
                                                lastSendMs = nowMs
                                                vm.sendRemoteDesktopScroll(nodeId, wheelDelta, nx, ny)
                                            }
                                        }
                                    }
                                }
                            } finally {
                                longPressJob.cancel()
                                if (draggingLeft) {
                                    vm.sendRemoteDesktopMouse(nodeId, "mouse_up", lastNx, lastNy)
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (bitmap != null && !h264Active) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "全屏远程桌面",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    val decoderStatus by vm.container.remoteDeviceHub.h264Decoder.statusFlow.collectAsState()
                    RemoteH264TextureSurface(
                        frameWidth = frameWidth,
                        frameHeight = frameHeight,
                        vm = vm,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (decoderStatus != "60fps 硬件解码运行中") {
                        Text(
                            "$nodeName · $decoderStatus",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = V5Tokens.TypeSize.caption
                        )
                    }
                }
                // Crisp Touch Ripple Indicator
                ripplePoint?.let { (rx, ry, isRight) ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(
                                x = videoW * rx - 14.dp,
                                y = videoH * ry - 14.dp
                            )
                            .size(28.dp)
                            .clip(CircleShape)
                            .border(
                                2.dp,
                                if (isRight) V5Tokens.Colors.Warning else V5Tokens.Colors.Brand,
                                CircleShape
                            )
                            .background((if (isRight) V5Tokens.Colors.Warning else V5Tokens.Colors.Brand).copy(alpha = 0.25f))
                    )
                }
            }

            // Trackpad Mode Bottom-Left Thumb Mouse Buttons (effortless 1-handed clicking!)
            if (controlMode == 2 && !showKeyboardBar) {
                Surface(
                    color = Color(0xCC12141A),
                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                    border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.18f)),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, bottom = 16.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            "左键" to { vm.sendRemoteDesktopCurrentClick(nodeId, "left", 1) },
                            "双击" to { vm.sendRemoteDesktopCurrentClick(nodeId, "left", 2) },
                            "右键" to { vm.sendRemoteDesktopCurrentClick(nodeId, "right", 1) },
                            "上滚" to { vm.sendRemoteDesktopScroll(nodeId, 360) },
                            "下滚" to { vm.sendRemoteDesktopScroll(nodeId, -360) }
                        ).forEach { (lbl, act) ->
                            Surface(
                                color = Color.White.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                modifier = Modifier.v5Pressable(onClick = act)
                            ) {
                                Text(
                                    lbl,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Collapsible Floating Mini-Toolbar (Top-Right)
            Surface(
                color = Color(0xCC12141A),
                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.18f)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 18.dp, end = 16.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (toolbarExpanded) {
                        @Composable
                        fun MiniChip(label: String, highlight: Boolean = false, onClick: () -> Unit) {
                            Surface(
                                color = if (highlight) V5Tokens.Colors.Brand else Color.White.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                modifier = Modifier.v5Pressable(onClick = onClick)
                            ) {
                                Text(
                                    text = label,
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                        val modeLabel = when (controlMode) {
                            1 -> "精准拖拽"
                            2 -> "触控板"
                            else -> "平板直触"
                        }
                        MiniChip(modeLabel, highlight = controlMode != 0) { controlMode = (controlMode + 1) % 3 }
                        val qLabel = when (remoteState.streamQuality) {
                            "smooth" -> "流畅"
                            "ultra" -> "超清"
                            else -> "高清"
                        }
                        val linkTag = when (remoteState.linkMode) {
                            "lan" -> "⚡局域网"
                            "p2p" -> "⚡P2P"
                            else -> "直连中"
                        }
                        MiniChip(
                            label = if (liveFps > 0) "$linkTag·${liveFps}fps·$qLabel" else "$linkTag·$qLabel",
                            highlight = remoteState.p2pActive
                        ) { vm.cycleRemoteStreamQuality() }
                        MiniChip(if (isLandscape) "竖屏" else "横屏") { isLandscape = !isLandscape }
                        MiniChip("键盘", highlight = showKeyboardBar) { showKeyboardBar = !showKeyboardBar }
                        if (scale > 1.05f) {
                            MiniChip("${String.format("%.1f", scale)}x 复位") {
                                scale = 1f
                                panOffset = androidx.compose.ui.geometry.Offset.Zero
                            }
                        }
                        MiniChip("退出") { onDismiss() }
                    }
                    Surface(
                        color = Color.White.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        modifier = Modifier.v5Pressable { toolbarExpanded = !toolbarExpanded }
                    ) {
                        Text(
                            text = if (toolbarExpanded) "收起" else "操控",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            if (showKeyboardBar) {
                Surface(
                    color = Color(0xE6151820),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.18f)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Pro Desktop Hotkey Strip
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                "Ctrl+C" to listOf("ctrl", "c"),
                                "Ctrl+V" to listOf("ctrl", "v"),
                                "Ctrl+Z" to listOf("ctrl", "z"),
                                "Ctrl+S" to listOf("ctrl", "s"),
                                "Alt+Tab" to listOf("alt", "tab"),
                                "←" to listOf("left"),
                                "↑" to listOf("up"),
                                "↓" to listOf("down"),
                                "→" to listOf("right"),
                                "退格" to listOf("backspace"),
                                "Esc" to listOf("esc"),
                                "回车" to listOf("enter")
                            ).forEach { (lbl, keys) ->
                                Surface(
                                    color = Color.White.copy(alpha = 0.14f),
                                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                    modifier = Modifier.v5Pressable { vm.sendRemoteDesktopHotkey(nodeId, keys) }
                                ) {
                                    Text(
                                        lbl,
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = textInput,
                                onValueChange = { textInput = it },
                                placeholder = { Text("输入中英文并回车发送...", color = Color.White.copy(alpha = 0.55f), fontSize = 12.sp) },
                                singleLine = true,
                                shape = RoundedCornerShape(V5Tokens.Radius.md),
                                modifier = Modifier.weight(1f)
                            )
                            V5Button(
                                text = "发送",
                                onClick = {
                                    if (textInput.isNotBlank()) {
                                        vm.sendRemoteDesktopType(nodeId, textInput, pressEnter = true)
                                        textInput = ""
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
