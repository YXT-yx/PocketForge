package com.pocketforge.agent

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.ViewKanban
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pocketforge.agent.ui.CommercialModalType
import com.pocketforge.agent.ui.FullscreenSubScreen
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.design.ContextUsageIndicator
import com.pocketforge.agent.ui.design.MuseCompanionAvatar
import com.pocketforge.agent.ui.design.V5IconButton
import com.pocketforge.agent.ui.design.V5Motion
import com.pocketforge.agent.ui.design.V5PulseDot
import com.pocketforge.agent.ui.design.V5SegmentedControl
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.agent.ui.design.v5Pressable
import com.pocketforge.agent.ui.screens.AgentChatScreen
import com.pocketforge.agent.ui.screens.ApkForgeSpaceScreen
import com.pocketforge.agent.ui.screens.ApkStudioScreen
import com.pocketforge.agent.ui.screens.ArtifactGallerySpaceScreen
import com.pocketforge.agent.ui.screens.CommercialModalDispatcher
import com.pocketforge.agent.ui.screens.GitHubHubScreen
import com.pocketforge.agent.ui.screens.InAppPhantomVirtualPip
import com.pocketforge.agent.ui.screens.MediaControlScreen
import com.pocketforge.agent.ui.screens.MemoryDocsScreen
import com.pocketforge.agent.ui.screens.MuseCustomSpaceMiniApp
import com.pocketforge.agent.ui.screens.SandboxFileManagerScreen
import com.pocketforge.agent.ui.screens.SpaceBoardPanel
import com.pocketforge.agent.ui.screens.UniversalFileViewerModal
import com.pocketforge.agent.ui.screens.V5SessionDrawerSheet
import com.pocketforge.agent.ui.theme.PocketForgeTheme
import com.pocketforge.core.common.MuseSpaceRecord
import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.runtime.ContextBreakdownSnapshot
import com.pocketforge.core.runtime.LoopPhase
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val pendingShareIntentFlow = kotlinx.coroutines.flow.MutableStateFlow<Intent?>(null)

    override fun onStart() {
        super.onStart()
        (application as? PocketForgeApplication)?.container?.remoteDeviceHub?.setAppForeground(true)
    }

    override fun onStop() {
        (application as? PocketForgeApplication)?.container?.remoteDeviceHub?.setAppForeground(false)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        val appContainer = (application as PocketForgeApplication).container
        applyDebugProvisioningIntent(intent, appContainer)
        if (intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE) {
            pendingShareIntentFlow.value = Intent(intent)
            intent.action = Intent.ACTION_MAIN
        }

        setContent {
            val vm: MainViewModel = viewModel(factory = MainViewModel.Factory(appContainer))
            val uiScale by vm.uiScaleFactor.collectAsState()
            val themeMode by vm.themeMode.collectAsState()
            val incomingShare by pendingShareIntentFlow.collectAsState()

            LaunchedEffect(incomingShare) {
                val share = incomingShare ?: return@LaunchedEffect
                pendingShareIntentFlow.value = null
                if (vm.ingestSharedIntent(this@MainActivity, share)) {
                    Toast.makeText(this@MainActivity, "已接收外部分享内容，已填入输入框", Toast.LENGTH_SHORT).show()
                }
            }

            PocketForgeTheme(uiScale = uiScale, themeMode = themeMode) {
                val activeSpaceId by vm.activeSpaceId.collectAsState()
                val settingsOpen by vm.settingsOpen.collectAsState()
                val spaces by vm.spacesFlow.collectAsState()
                val busySessionIds by vm.busySessionIds.collectAsState()
                val spaceBoardOpen by vm.spaceBoardOpen.collectAsState()
                val fullscreenSub by vm.fullscreenSub.collectAsState()
                val previewPath by vm.previewingFilePath.collectAsState()
                val drawerWanted by vm.leftDrawerOpen.collectAsState()
                val loopState by vm.liveLoopState.collectAsState()
                val contextBreakdown by vm.contextBreakdownFlow.collectAsState()
                val vdState by vm.phantomScreenFlow.collectAsState()
                val activeProfile by vm.selectedProfile.collectAsState()
                val toastMsg by vm.uiToast.collectAsState()

                val scope = rememberCoroutineScope()
                val drawerState = rememberDrawerState(DrawerValue.Closed)

                LaunchedEffect(drawerWanted) {
                    if (drawerWanted && drawerState.isClosed) drawerState.open()
                    else if (!drawerWanted && drawerState.isOpen) drawerState.close()
                }
                LaunchedEffect(drawerState.currentValue) {
                    vm.toggleLeftDrawer(drawerState.isOpen)
                }

                // Clean Back Hierarchy:
                // File Viewer -> Secondary Library/Tool -> Settings -> User Space -> Sidebar
                BackHandler(
                    enabled = !previewPath.isNullOrBlank() ||
                        fullscreenSub != FullscreenSubScreen.NONE ||
                        settingsOpen ||
                        activeSpaceId != null ||
                        drawerState.isOpen
                ) {
                    when {
                        !previewPath.isNullOrBlank() -> vm.closeFilePreview()
                        fullscreenSub != FullscreenSubScreen.NONE -> vm.openFullscreenSub(FullscreenSubScreen.NONE)
                        settingsOpen -> vm.closeTrustSettings()
                        activeSpaceId != null -> vm.openSpace(null)
                        drawerState.isOpen -> scope.launch { drawerState.close() }
                    }
                }

                val isBusy = loopState.phase in setOf(
                    LoopPhase.MEMORY_RECALL,
                    LoopPhase.PLANNING,
                    LoopPhase.ACTING,
                    LoopPhase.VERIFYING,
                    LoopPhase.REFLECTING,
                    LoopPhase.COMPACTING
                )

                val isFullscreen = fullscreenSub != FullscreenSubScreen.NONE
                val usageSnapshot by vm.usageSnapshot.collectAsState()
                val currentSpace = remember(spaces, activeSpaceId) {
                    spaces.find { it.id == activeSpaceId }
                }
                val busySpaceIds = remember(spaces, busySessionIds) {
                    spaces.filter { sp ->
                        sp.boundSessionId.isNotBlank() && sp.boundSessionId in busySessionIds
                    }.map { it.id }.toSet()
                }

                val mainScale by animateFloatAsState(
                    targetValue = if (drawerState.targetValue == DrawerValue.Open) 0.97f else 1f,
                    animationSpec = V5Motion.standardSpring(),
                    label = "drawerParallaxScale"
                )
                val mainCorner by animateDpAsState(
                    targetValue = if (drawerState.targetValue == DrawerValue.Open) 22.dp else 0.dp,
                    animationSpec = V5Motion.standardSpring(),
                    label = "drawerParallaxCorner"
                )

                ModalNavigationDrawer(
                    drawerState = drawerState,
                    gesturesEnabled = !isFullscreen && !settingsOpen && previewPath.isNullOrBlank(),
                    scrimColor = Color.Black.copy(alpha = if (V5Tokens.isDark) 0.55f else 0.28f),
                    drawerContent = {
                        V5SessionDrawerSheet(
                            vm = vm,
                            onCloseDrawer = { scope.launch { drawerState.close() } }
                        )
                    }
                ) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(V5Tokens.Colors.Bg)
                            .graphicsLayer {
                                scaleX = mainScale
                                scaleY = mainScale
                                val safeCorner = mainCorner.coerceAtLeast(0.dp)
                                shape = RoundedCornerShape(safeCorner)
                                clip = safeCorner > 0.dp
                            }
                            .systemBarsPadding()
                            .imePadding()
                    ) {
                        val isWideScreen = maxWidth >= 640.dp
                        val spaceBoardWidth = minOf(380.dp, maxWidth * 0.92f)

                        Row(modifier = Modifier.fillMaxSize()) {
                            if (isWideScreen && !isFullscreen) {
                                MuseAdaptiveSideRail(
                                    activeSpaceId = activeSpaceId,
                                    settingsOpen = settingsOpen,
                                    pinnedSpaces = spaces.filter { it.pinned },
                                    busySpaceIds = busySpaceIds,
                                    onOpenChat = { vm.openSpace(null) },
                                    onOpenSpace = { vm.openSpace(it) },
                                    onOpenCreateSpace = { vm.openBlankCreateSpaceSheet() },
                                    onOpenTrust = { vm.openTrustSettings() },
                                    onToggleTheme = { vm.cycleThemeMode() }
                                )
                            }

                            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                Column(modifier = Modifier.fillMaxSize()) {
                                    if (!isFullscreen && !settingsOpen) {
                                        if (activeSpaceId != null) {
                                            MuseSpaceTopBar(
                                                space = currentSpace,
                                                isBusy = currentSpace?.boundSessionId?.let { it in busySessionIds } == true,
                                                contextBreakdown = contextBreakdown,
                                                onOpenContextStudio = { vm.openModal(CommercialModalType.CONTEXT_STUDIO) },
                                                onOpenBoard = { vm.openSpaceBoard() },
                                                onBackToChat = { vm.openSpace(null) },
                                                onTogglePin = {
                                                    currentSpace?.let { vm.togglePinSpace(it.id) }
                                                },
                                                onOpenSpacesHub = { vm.openModal(CommercialModalType.SPACES_HUB) }
                                            )
                                        } else {
                                            MuseMinimalChatTopBar(
                                                sessionTitle = loopState.sessionTitle,
                                                modelName = activeProfile.name,
                                                contextBreakdown = contextBreakdown,
                                                cacheHitPercent = if (usageSnapshot.lastCacheHitPercent > 0) usageSnapshot.lastCacheHitPercent else usageSnapshot.overallCacheHitPercent,
                                                onOpenContextStudio = { vm.openModal(CommercialModalType.CONTEXT_STUDIO) },
                                                onOpenDrawer = { scope.launch { drawerState.open() } },
                                                onOpenModelPicker = { vm.openModal(CommercialModalType.QUICK_MODEL_PICKER) },
                                                onNewSession = { vm.createNewSession() }
                                            )
                                        }
                                    }

                                    // Main Content Stage
                                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                        AnimatedContent(
                                            targetState = Triple(fullscreenSub, settingsOpen, activeSpaceId),
                                            transitionSpec = {
                                                val enteringSub = targetState.first != FullscreenSubScreen.NONE && initialState.first == FullscreenSubScreen.NONE
                                                val exitingSub = targetState.first == FullscreenSubScreen.NONE && initialState.first != FullscreenSubScreen.NONE
                                                when {
                                                    enteringSub || exitingSub -> V5Motion.containerExpandTransition()
                                                    else -> V5Motion.drillInTransition(targetState.second || targetState.third != null)
                                                }
                                            },
                                            label = "museCleanRouter"
                                        ) { (sub, isSettings, spaceId) ->
                                            when {
                                                sub == FullscreenSubScreen.ARTIFACT_GALLERY -> {
                                                    Column(Modifier.fillMaxSize()) {
                                                        MuseSimpleBackTopBar(
                                                            title = "作品库",
                                                            onBack = { vm.openFullscreenSub(FullscreenSubScreen.NONE) }
                                                        )
                                                        ArtifactGallerySpaceScreen(vm, Modifier.weight(1f).fillMaxWidth())
                                                    }
                                                }
                                                sub == FullscreenSubScreen.MEMORY_HUB -> {
                                                    Column(Modifier.fillMaxSize()) {
                                                        MuseSimpleBackTopBar(
                                                            title = "记忆与技能",
                                                            onBack = { vm.openFullscreenSub(FullscreenSubScreen.NONE) }
                                                        )
                                                        MemoryDocsScreen(
                                                            vm = vm,
                                                            modifier = Modifier.weight(1f).fillMaxWidth(),
                                                            embeddedInSpace = true
                                                        )
                                                    }
                                                }
                                                sub == FullscreenSubScreen.APK_PROJECTS -> {
                                                    BuiltInWorkbenchContainer(
                                                        vm = vm,
                                                        onBack = { vm.openFullscreenSub(FullscreenSubScreen.NONE) }
                                                    )
                                                }
                                                sub == FullscreenSubScreen.APK_IDE -> ApkStudioScreen(vm, Modifier.fillMaxSize())
                                                sub == FullscreenSubScreen.SANDBOX_FILE_MANAGER -> SandboxFileManagerScreen(vm, Modifier.fillMaxSize())
                                                sub == FullscreenSubScreen.GITHUB_STUDIO -> GitHubHubScreen(
                                                    vm = vm,
                                                    modifier = Modifier.fillMaxSize(),
                                                    embeddedInSpace = false,
                                                    onBack = { vm.openFullscreenSub(FullscreenSubScreen.NONE) }
                                                )
                                                sub == FullscreenSubScreen.DOC_READER -> MemoryDocsScreen(
                                                    vm = vm,
                                                    modifier = Modifier.fillMaxSize(),
                                                    initialSection = 3,
                                                    embeddedInSpace = false,
                                                    onBack = { vm.openFullscreenSub(FullscreenSubScreen.NONE) }
                                                )
                                                sub == FullscreenSubScreen.MEDIA_OCR_STUDIO -> MediaControlScreen(
                                                    vm = vm,
                                                    modifier = Modifier.fillMaxSize(),
                                                    forceMediaMode = true,
                                                    onBack = { vm.openFullscreenSub(FullscreenSubScreen.NONE) }
                                                )
                                                sub == FullscreenSubScreen.EXTENSION_STORE -> com.pocketforge.agent.ui.screens.ExtensionStoreScreen(
                                                    vm = vm,
                                                    onBack = { vm.openFullscreenSub(FullscreenSubScreen.NONE) },
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                                sub == FullscreenSubScreen.AUTOMATIONS -> com.pocketforge.agent.ui.screens.AutomationsScreen(
                                                    vm = vm,
                                                    onBack = { vm.openFullscreenSub(FullscreenSubScreen.NONE) },
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                                sub == FullscreenSubScreen.WEB_EXPERTS -> com.pocketforge.agent.ui.screens.WebExpertsFullScreen(
                                                    vm = vm,
                                                    onBack = { vm.openFullscreenSub(FullscreenSubScreen.NONE) },
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                                isSettings -> {
                                                    MediaControlScreen(
                                                        vm = vm,
                                                        modifier = Modifier.fillMaxSize(),
                                                        forceMediaMode = false,
                                                        onCloseSettings = { vm.closeTrustSettings() }
                                                    )
                                                }
                                                spaceId == null -> {
                                                    AgentChatScreen(vm, Modifier.fillMaxSize())
                                                }
                                                else -> {
                                                    val sp = spaces.find { it.id == spaceId }
                                                    if (sp != null) {
                                                        MuseCustomSpaceMiniApp(vm, sp, Modifier.fillMaxSize())
                                                    } else {
                                                        AgentChatScreen(vm, Modifier.fillMaxSize())
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Space-only board drawer. The chat/execution surface above
                                // is the unchanged AgentChatScreen.
                                SpaceBoardOverlay(
                                    vm = vm,
                                    open = spaceBoardOpen,
                                    space = currentSpace,
                                    boardWidth = spaceBoardWidth,
                                    onClose = { vm.closeSpaceBoard() }
                                )

                                // Virtual Display PiP ONLY appears when an app/page is actively loaded in VirtualDisplay or awaiting PIN!
                                if (((isBusy && vdState.targetPackage.isNotBlank()) || vdState.passwordPrivacyIntercepted) && activeSpaceId == null && !settingsOpen && !isFullscreen) {
                                    InAppPhantomVirtualPip(
                                        vm = vm,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(top = 88.dp)
                                    )
                                }
                            }
                        }

                        // Modal Sheets & Universal Viewer
                        CommercialModalDispatcher(vm)
                        UniversalFileViewerModal(vm)

                        // Clean Floating Pill Toast
                        AnimatedVisibility(
                            visible = toastMsg.isNotBlank(),
                            enter = slideInVertically(V5Motion.standardOffsetSpring) { -it } + fadeIn(),
                            exit = slideOutVertically(V5Motion.standardOffsetSpring) { -it } + fadeOut(),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 56.dp, start = 24.dp, end = 24.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                color = V5Tokens.Colors.Ink,
                                shadowElevation = 10.dp
                            ) {
                                Text(
                                    text = toastMsg,
                                    color = V5Tokens.Colors.OnInk,
                                    fontSize = V5Tokens.TypeSize.caption,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val appContainer = (application as PocketForgeApplication).container
        applyDebugProvisioningIntent(intent, appContainer)
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            pendingShareIntentFlow.value = Intent(intent)
            intent.action = Intent.ACTION_MAIN
        }
    }

    private fun applyDebugProvisioningIntent(intent: Intent?, appContainer: AppContainer) {
        if (!BuildConfig.DEBUG || intent == null) return
        val ocKey = intent.getStringExtra("opencode_go_key")?.trim()
        val profileId = intent.getStringExtra("active_profile_id")?.trim()
        if (!ocKey.isNullOrEmpty()) {
            appContainer.vault.putSecret(SecureVault.KEY_OPENCODE_GO_API, ocKey)
            if (!profileId.isNullOrEmpty()) {
                appContainer.vault.putSecret(SecureVault.KEY_ACTIVE_PROFILE_ID, profileId)
            }
            Toast.makeText(this, "OpenCode Go 密钥已激活", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
private fun BoxScope.SpaceBoardOverlay(
    vm: MainViewModel,
    open: Boolean,
    space: MuseSpaceRecord?,
    boardWidth: androidx.compose.ui.unit.Dp,
    onClose: () -> Unit
) {
    AnimatedVisibility(
        visible = open,
        enter = fadeIn(),
        exit = fadeOut()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.18f))
                .v5Pressable { onClose() }
        )
    }
    AnimatedVisibility(
        visible = open,
        enter = slideInHorizontally(
            animationSpec = V5Motion.standardSpring()
        ) { it } + fadeIn(),
        exit = slideOutHorizontally(
            animationSpec = V5Motion.standardSpring()
        ) { it } + fadeOut(),
        modifier = Modifier.align(Alignment.CenterEnd)
    ) {
        space?.let { sp ->
            SpaceBoardPanel(
                vm = vm,
                space = sp,
                onClose = onClose,
                modifier = Modifier
                    .fillMaxHeight()
                    .width(boardWidth)
            )
        }
    }
}

/**
 * Pure 3-Element Messaging Top Bar (Zero dashboard clutter!):
 * Left: Sidebar Menu | Center: Title + Subtle Model Switcher | Right: New Chat `+`
 */
@Composable
private fun MuseMinimalChatTopBar(
    sessionTitle: String,
    modelName: String,
    contextBreakdown: ContextBreakdownSnapshot,
    cacheHitPercent: Int,
    onOpenContextStudio: () -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenModelPicker: () -> Unit,
    onNewSession: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .padding(horizontal = V5Tokens.Space.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        V5IconButton(
            icon = Icons.Rounded.Menu,
            contentDescription = "打开菜单",
            tint = V5Tokens.Colors.TextPrimary,
            size = 38.dp,
            iconSize = 22.dp,
            onClick = onOpenDrawer
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
                .v5Pressable(onClick = onOpenModelPicker)
        ) {
            Text(
                text = sessionTitle,
                color = V5Tokens.Colors.TextPrimary,
                fontSize = V5Tokens.TypeSize.body,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = modelName,
                    color = V5Tokens.Colors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1
                )
                Icon(
                    Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = V5Tokens.Colors.TextMuted,
                    modifier = Modifier.size(13.dp)
                )
                if (cacheHitPercent > 0) {
                    Surface(
                        color = V5Tokens.Colors.Success.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = "⚡缓存 $cacheHitPercent%",
                            color = V5Tokens.Colors.Success,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            ContextUsageIndicator(
                snapshot = contextBreakdown,
                onClick = onOpenContextStudio
            )
            V5IconButton(
                icon = Icons.Rounded.Add,
                contentDescription = "新对话",
                tint = V5Tokens.Colors.TextPrimary,
                size = 38.dp,
                iconSize = 22.dp,
                onClick = onNewSession
            )
        }
    }
}

@Composable
private fun MuseSimpleBackTopBar(
    title: String,
    onBack: () -> Unit
) {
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
            modifier = Modifier.v5Pressable(onClick = onBack)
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
                    "对话",
                    color = V5Tokens.Colors.TextPrimary,
                    fontSize = V5Tokens.TypeSize.caption,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Text(
            text = title,
            color = V5Tokens.Colors.TextPrimary,
            fontSize = V5Tokens.TypeSize.title,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.width(56.dp))
    }
}

/**
 * Tucked-away Manual Developer Workbench Container (only opened when user taps "工程台" in drawer footer).
 */
@Composable
private fun BuiltInWorkbenchContainer(
    vm: MainViewModel,
    onBack: () -> Unit
) {
    var toolTab by rememberSaveable { mutableIntStateOf(0) }
    Column(modifier = Modifier.fillMaxSize().background(V5Tokens.Colors.Bg)) {
        MuseSimpleBackTopBar(title = "本地工程台", onBack = onBack)
        Box(modifier = Modifier.padding(horizontal = V5Tokens.Space.lg, vertical = 4.dp)) {
            V5SegmentedControl(
                items = listOf("安卓工程", "代码仓库", "音视频OCR"),
                selectedIndex = toolTab,
                onSelect = { toolTab = it }
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (toolTab) {
                0 -> ApkForgeSpaceScreen(vm, Modifier.fillMaxSize())
                1 -> GitHubHubScreen(vm, Modifier.fillMaxSize(), embeddedInSpace = true)
                else -> MediaControlScreen(vm, Modifier.fillMaxSize(), forceMediaMode = true)
            }
        }
    }
}

@Composable
private fun MuseSpaceTopBar(
    space: MuseSpaceRecord?,
    isBusy: Boolean,
    contextBreakdown: ContextBreakdownSnapshot,
    onOpenContextStudio: () -> Unit,
    onOpenBoard: () -> Unit,
    onBackToChat: () -> Unit,
    onTogglePin: () -> Unit,
    onOpenSpacesHub: () -> Unit
) {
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
            modifier = Modifier.v5Pressable(onClick = onBackToChat)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "回到主对话",
                    tint = V5Tokens.Colors.TextPrimary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    "对话",
                    color = V5Tokens.Colors.TextPrimary,
                    fontSize = V5Tokens.TypeSize.caption,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (isBusy) {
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
                text = space?.title ?: "空间",
                color = V5Tokens.Colors.TextPrimary,
                fontSize = V5Tokens.TypeSize.title,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val boardDone = space?.checklist?.count { it.done } ?: 0
            val boardTotal = space?.checklist?.size ?: 0
            Surface(
                color = V5Tokens.Colors.S2,
                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                modifier = Modifier.v5Pressable(onClick = onOpenBoard)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        Icons.Rounded.ViewKanban,
                        contentDescription = "打开空间看板",
                        tint = V5Tokens.Colors.Brand,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = if (boardTotal > 0) "$boardDone/$boardTotal" else "看板",
                        color = V5Tokens.Colors.TextSecondary,
                        fontSize = V5Tokens.TypeSize.caption,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            ContextUsageIndicator(
                snapshot = contextBreakdown,
                onClick = onOpenContextStudio
            )
            if (space != null) {
                V5IconButton(
                    icon = Icons.Rounded.PushPin,
                    tint = if (space.pinned) V5Tokens.Colors.Brand else V5Tokens.Colors.TextMuted,
                    containerColor = if (space.pinned) V5Tokens.Colors.BrandSoft else Color.Transparent,
                    size = 34.dp,
                    iconSize = 17.dp,
                    onClick = onTogglePin
                )
            }
            V5IconButton(
                icon = Icons.Rounded.GridView,
                tint = V5Tokens.Colors.TextSecondary,
                size = 34.dp,
                iconSize = 18.dp,
                onClick = onOpenSpacesHub
            )
        }
    }
}

@Composable
private fun MuseAdaptiveSideRail(
    activeSpaceId: String?,
    settingsOpen: Boolean,
    pinnedSpaces: List<MuseSpaceRecord>,
    busySpaceIds: Set<String>,
    onOpenChat: () -> Unit,
    onOpenSpace: (String) -> Unit,
    onOpenCreateSpace: () -> Unit,
    onOpenTrust: () -> Unit,
    onToggleTheme: () -> Unit
) {
    Surface(
        color = V5Tokens.Colors.S1,
        border = BorderStroke(0.7.dp, V5Tokens.Colors.Divider),
        modifier = Modifier.width(72.dp).fillMaxHeight()
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MuseCompanionAvatar(
                    size = 34.dp,
                    modifier = Modifier.v5Pressable(onClick = onOpenChat)
                )

                Spacer(Modifier.height(6.dp))

                val chatActive = activeSpaceId == null && !settingsOpen
                Surface(
                    color = if (chatActive) V5Tokens.Colors.BrandSoft else Color.Transparent,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .size(width = 56.dp, height = 46.dp)
                        .v5Pressable(onClick = onOpenChat)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Rounded.ChatBubbleOutline,
                            contentDescription = "对话",
                            tint = if (chatActive) V5Tokens.Colors.Brand else V5Tokens.Colors.TextSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                        Text(
                            "对话",
                            fontSize = 10.sp,
                            color = if (chatActive) V5Tokens.Colors.Brand else V5Tokens.Colors.TextSecondary,
                            fontWeight = if (chatActive) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }

                pinnedSpaces.take(5).forEach { sp ->
                    val active = activeSpaceId == sp.id && !settingsOpen
                    val busy = sp.id in busySpaceIds
                    Surface(
                        color = if (active) V5Tokens.Colors.BrandSoft else Color.Transparent,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .size(width = 56.dp, height = 46.dp)
                            .v5Pressable { onOpenSpace(sp.id) }
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            if (busy) {
                                V5PulseDot(color = V5Tokens.Colors.Brand, size = 5.dp)
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(V5Tokens.Colors.Brand)
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                sp.title.take(4),
                                fontSize = 10.sp,
                                color = if (active) V5Tokens.Colors.TextPrimary else V5Tokens.Colors.TextSecondary,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1
                            )
                        }
                    }
                }

                V5IconButton(
                    icon = Icons.Rounded.Add,
                    containerColor = V5Tokens.Colors.S2,
                    size = 34.dp,
                    iconSize = 18.dp,
                    onClick = onOpenCreateSpace
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                V5IconButton(
                    icon = if (V5Tokens.isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    size = 36.dp,
                    iconSize = 18.dp,
                    onClick = onToggleTheme
                )
                V5IconButton(
                    icon = Icons.Rounded.Shield,
                    tint = if (settingsOpen) V5Tokens.Colors.Brand else V5Tokens.Colors.TextSecondary,
                    size = 36.dp,
                    iconSize = 18.dp,
                    onClick = onOpenTrust
                )
            }
        }
    }
}
