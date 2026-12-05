package com.pocketforge.agent.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.pocketforge.agent.ui.CommercialModalType
import com.pocketforge.agent.ui.FullscreenSubScreen
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.MediaExportShareHelper
import com.pocketforge.agent.ui.PreviewMediaCategory
import com.pocketforge.core.common.MuseSpaceCategory
import com.pocketforge.core.common.MuseSpaceRecord
import com.pocketforge.agent.ui.components.RichMarkdownView
import com.pocketforge.agent.ui.design.MuseCompanionAvatar
import com.pocketforge.agent.ui.design.V5Button
import com.pocketforge.agent.ui.design.V5IconButton
import com.pocketforge.agent.ui.design.V5Motion
import com.pocketforge.agent.ui.design.V5PulseDot
import com.pocketforge.agent.ui.design.V5ShimmerBar
import com.pocketforge.agent.ui.design.V5StreamingCaret
import com.pocketforge.agent.ui.design.V5SurfaceCard
import com.pocketforge.agent.ui.design.V5Tag
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.agent.ui.design.v5Pressable
import com.pocketforge.core.common.ApprovalDecision
import com.pocketforge.core.runtime.AgentUiMessage
import com.pocketforge.core.runtime.LoopPhase
import com.pocketforge.core.runtime.PendingPrompt
import com.pocketforge.core.runtime.PlanStepStatus
import com.pocketforge.core.runtime.TaskPlanStep
import com.pocketforge.core.runtime.ToolExecutionTrace
import java.io.File

/**
 * Muse Conversational Home Screen:
 * 1. Anti-AI Messaging Grammar: Warm paper/ink surface, organic user bubbles with subtle reactions,
 *    companion avatar presence, and zero bottom tab-bar clutter.
 * 2. Three-Layer Progressive Status System:
 *    - Layer 1: Single-line natural human summary ("正在为你编译并签名应用...")
 *    - Layer 2: Expandable workflow checklist + live sandbox / browser peek
 *    - Layer 3: One-tap drill-in to Deep Audit Inspector sheet for raw reasoning & tool timings
 * 3. Inline Generative UI Cards: Interactive APK Release widget, Git Diff widget, Editorial Document
 *    & Gallery Media cards, plus "Pin as a Space" prompt-to-interface flow.
 * 4. Pause-Point Guardrails: Calm, human-centric consent card when sensitive actions pause.
 */
@Composable
fun AgentChatScreen(
    vm: MainViewModel,
    modifier: Modifier = Modifier,
    onSendPrompt: ((android.content.Context, String) -> Unit)? = null
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val sendPrompt: (String) -> Unit = { prompt ->
        onSendPrompt?.invoke(context, prompt) ?: vm.sendPrompt(context, prompt)
    }
    val messages by vm.uiMessages.collectAsState()
    val loopState by vm.liveLoopState.collectAsState()
    val breakdown by vm.contextBreakdownFlow.collectAsState()
    val attachments by vm.pendingAttachments.collectAsState()
    val injectedDraft by vm.injectedPromptDraft.collectAsState()
    val spaces by vm.spacesFlow.collectAsState()
    val activeSpaceId by vm.activeSpaceId.collectAsState()
    val reactions by vm.messageReactions.collectAsState()
    val phantomFrame by vm.phantomFrameFlow.collectAsState()
    val phantomState by vm.phantomScreenFlow.collectAsState()
    val browserTabs by vm.browserTabsFlow.collectAsState()
    val activeWebExpertTask by vm.activeWebExpertTaskFlow.collectAsState()
    val activeWebExpertWebView by vm.activeWebExpertWebViewFlow.collectAsState()

    val pinnedSpaces = remember(spaces) { spaces.filter { it.pinned } }

    var inputText by rememberSaveable { mutableStateOf("") }
    var plusTrayExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Session-scoped persisted scroll state: preserves exact scroll offset across Settings / IDE visits
    val listState = rememberSaveable(loopState.sessionId, saver = LazyListState.Saver) {
        LazyListState()
    }
    var followBottom by rememberSaveable(loopState.sessionId) { mutableStateOf(true) }
    val isUserDragging by listState.interactionSource.collectIsDraggedAsState()

    val isNearBottom by remember(listState) {
        derivedStateOf {
            if (!listState.canScrollForward) {
                true
            } else {
                val layout = listState.layoutInfo
                val total = layout.totalItemsCount
                val lastVis = layout.visibleItemsInfo.lastOrNull()
                if (total == 0 || lastVis == null) true
                else {
                    lastVis.index >= total - 2 &&
                        (lastVis.offset + lastVis.size - layout.viewportEndOffset) <= 120
                }
            }
        }
    }

    // Immediate user-scroll lock: the instant the user scrolls manually away from bottom, stop all auto-scrolling!
    val scrollLockConnection = remember(loopState.sessionId, listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    if (available.y > 1.5f) {
                        // User scrolling up to read history -> lock immediately
                        followBottom = false
                    } else if (available.y < -1.5f) {
                        // User scrolling down: only re-enable auto-follow once reaching the actual bottom
                        followBottom = !listState.canScrollForward
                    }
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(isNearBottom, isUserDragging) {
        if (!listState.canScrollForward) {
            followBottom = true
        } else if (isUserDragging && !isNearBottom) {
            followBottom = false
        }
    }

    LaunchedEffect(injectedDraft) {
        if (injectedDraft.isNotBlank()) {
            inputText = vm.consumeInjectedDraft()
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.attachUri(context, uri)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.attachUri(context, uri)
    }

    val isBusy = loopState.phase in setOf(
        LoopPhase.MEMORY_RECALL,
        LoopPhase.PLANNING,
        LoopPhase.ACTING,
        LoopPhase.VERIFYING,
        LoopPhase.REFLECTING,
        LoopPhase.COMPACTING
    )

    // Only follow the true bottom anchor (`totalItemsCount - 1`) when `followBottom` is true and user is NOT touching!
    LaunchedEffect(messages.size, loopState.streamingAnswer.length, loopState.planSteps.size, isBusy) {
        if (followBottom && !isUserDragging) {
            val total = listState.layoutInfo.totalItemsCount
            if (total > 0) {
                listState.scrollToItem(total - 1)
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(V5Tokens.Colors.Bg)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Only show Pinned Spaces Ribbon when the user has actually created & pinned Spaces!
            if (pinnedSpaces.isNotEmpty()) {
                MusePinnedSpacesRibbon(
                    pinnedSpaces = pinnedSpaces,
                    onOpenSpace = { spec -> vm.openSpace(spec.id) },
                    onOpenAllSpaces = { vm.openModal(CommercialModalType.SPACES_HUB) },
                    onCreateSpace = { vm.openBlankCreateSpaceSheet() }
                )
            }

            // Open Conversational Thread
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .widthIn(max = 800.dp)
                        .fillMaxSize()
                        .align(Alignment.TopCenter)
                        .nestedScroll(scrollLockConnection),
                    contentPadding = PaddingValues(
                        start = V5Tokens.Space.lg,
                        end = V5Tokens.Space.lg,
                        top = V5Tokens.Space.md,
                        bottom = 112.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(22.dp)
                ) {
                    // Subtle Compacted Memory Note
                    if (breakdown.compactedSummary.isNotBlank()) {
                        item(key = "milestone_banner") {
                            Surface(
                                color = V5Tokens.Colors.S2.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .v5Pressable { vm.openModal(CommercialModalType.CONTEXT_STUDIO) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Rounded.Compress, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(15.dp))
                                    Text(
                                        "已自动整理早期对话，腾出 ${String.format("%.1f", breakdown.savedTokensK)}K 记忆空间",
                                        color = V5Tokens.Colors.TextSecondary,
                                        fontSize = V5Tokens.TypeSize.micro,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(Icons.Rounded.ChevronRight, null, tint = V5Tokens.Colors.TextMuted, modifier = Modifier.size(15.dp))
                                }
                            }
                        }
                    }

                    // Warm Muse Welcome Canvas when Thread is Empty
                    if (messages.isEmpty() && !isBusy) {
                        item(key = "muse_welcome_hero") {
                            MuseWelcomeHero(
                                onPromptClick = { prompt -> sendPrompt(prompt) },
                                onOpenCreateSpace = { vm.openBlankCreateSpaceSheet() },
                                onOpenBrowser = { vm.openModal(CommercialModalType.LIVE_BROWSER) }
                            )
                        }
                    }

                    // Conversation Turns (stable layout heights: never mount at 0px on LazyColumn recycle!)
                    itemsIndexed(messages, key = { _, m -> m.id }) { idx, msg ->
                        if (msg.isUser) {
                            val displayMsg = if (activeSpaceId != null) {
                                msg.copy(content = msg.content.replace(Regex("^\\[所属空间：.*?\\]\\n"), ""))
                            } else {
                                msg
                            }
                            MuseUserMessageBubble(
                                msg = displayMsg,
                                reaction = reactions[displayMsg.id],
                                isAcknowledged = idx < messages.lastIndex || isBusy,
                                onCopy = { copyPlainText(context, displayMsg.content); vm.showToastMessage("已复制") },
                                onReact = { emoji -> vm.toggleMessageReaction(msg.id, emoji) },
                                onTogglePin = { vm.toggleMessagePin(msg.id) },
                                onToggleExclude = { vm.toggleMessageExclude(msg.id) },
                                onFork = { vm.forkFromMessage(idx) },
                                onRewind = { vm.rewindToMessage(idx) }
                            )
                        } else {
                            MuseAssistantTurn(
                                vm = vm,
                                msg = msg,
                                reaction = reactions[msg.id],
                                onCopy = { copyPlainText(context, msg.content); vm.showToastMessage("已复制回复") },
                                onReact = { label -> vm.toggleMessageReaction(msg.id, label) },
                                onTogglePin = { vm.toggleMessagePin(msg.id) },
                                onToggleExclude = { vm.toggleMessageExclude(msg.id) },
                                onFork = { vm.forkFromMessage(idx) },
                                onRewind = { vm.rewindToMessage(idx) },
                                onOpenDeepAudit = { vm.openModal(CommercialModalType.DEEP_AUDIT_INSPECTOR) },
                                onPinAsSpace = {
                                    val turnFiles = msg.toolTraces.mapNotNull { it.generatedFilePath }.distinct()
                                    vm.openCreateSpaceFromTurn(msg.content, turnFiles)
                                }
                            )
                        }
                    }

                    // Muse Action Pause-Point Card (Human-in-the-Loop Consent)
                    loopState.pendingApproval?.let { req ->
                        item(key = "muse_pause_point") {
                            MusePausePointApprovalCard(
                                summary = req.summary,
                                toolName = req.toolName,
                                onApproveOnce = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    vm.approveOrDeny(ApprovalDecision.APPROVE_ONCE)
                                },
                                onApproveSession = { vm.approveOrDeny(ApprovalDecision.APPROVE_SESSION) },
                                onDeny = { vm.approveOrDeny(ApprovalDecision.DENY) }
                            )
                        }
                    }

                    // Muse Interactive Ask-User Decision Card (Mid-Loop Clarification)
                    loopState.pendingAskUser?.let { askReq ->
                        item(key = "muse_ask_user_${askReq.requestId}") {
                            MuseAskUserDecisionCard(
                                request = askReq,
                                onSubmit = { response ->
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    vm.resolveAskUser(response)
                                }
                            )
                        }
                    }

                    // Live Streaming Turn with Muse Three-Layer Status System
                    if (isBusy) {
                        item(key = "muse_live_turn") {
                            MuseLiveStreamingTurn(
                                phase = loopState.phase,
                                iteration = loopState.currentIteration,
                                activeTools = loopState.activeToolNames,
                                planSteps = loopState.planSteps,
                                recentTraces = loopState.recentTraces,
                                progressLog = loopState.progressLog,
                                activeSubAgents = loopState.activeSubAgents,
                                streamingThinking = loopState.streamingThinking,
                                streamingAnswer = loopState.streamingAnswer,
                                virtualBitmap = phantomFrame,
                                virtualSubtitle = phantomState.stepSubtitle,
                                browserTabCount = browserTabs.size,
                                onOpenDeepAudit = { vm.openModal(CommercialModalType.DEEP_AUDIT_INSPECTOR) },
                                onOpenVirtual = { vm.openModal(CommercialModalType.VIRTUAL_COCKPIT) },
                                onOpenBrowser = { vm.openModal(CommercialModalType.LIVE_BROWSER) }
                            )
                        }
                    }

                    // True Bottom Anchor: ensures scrolling to bottom lands BELOW tall Markdown & deliverable cards!
                    item(key = "chat_bottom_anchor") {
                        Spacer(Modifier.height(2.dp))
                    }
                }

                // Floating "Jump to Bottom" Pill when user has scrolled up reading history
                androidx.compose.animation.AnimatedVisibility(
                    visible = !isNearBottom && (messages.isNotEmpty() || isBusy),
                    enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.88f, animationSpec = V5Motion.snappySpring()),
                    exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.88f, animationSpec = V5Motion.snappySpring()),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 84.dp)
                ) {
                    Surface(
                        color = V5Tokens.Colors.S1,
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        shadowElevation = if (V5Tokens.isDark) 6.dp else 10.dp,
                        border = BorderStroke(0.9.dp, if (isBusy) V5Tokens.Colors.BrandBorder else V5Tokens.Colors.CardBorder),
                        modifier = Modifier.v5Pressable(hapticOnTap = true) {
                            followBottom = true
                            scope.launch {
                                val lastIdx = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                                listState.animateScrollToItem(lastIdx)
                            }
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (isBusy) {
                                V5PulseDot(color = V5Tokens.Colors.Brand, size = 6.dp, pulsing = true)
                            }
                            Icon(
                                imageVector = Icons.Rounded.ArrowDownward,
                                contentDescription = "回到底部",
                                tint = if (isBusy) V5Tokens.Colors.Brand else V5Tokens.Colors.TextPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (isBusy) "回到底部 · 正在生成" else "回到底部",
                                color = V5Tokens.Colors.TextPrimary,
                                fontSize = V5Tokens.TypeSize.caption,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            // Docked inside Column (below chat thread, above composer) — zero overlap with top bar, zero LazyColumn focus crash!
            activeWebExpertTask?.let { expertTask ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    MuseWebExpertLiveCard(
                        task = expertTask,
                        liveWebView = activeWebExpertWebView,
                        onOpenFullscreen = { vm.openFullscreenSub(FullscreenSubScreen.WEB_EXPERTS) },
                        onEnterTakeover = { vm.enterWebExpertHumanTakeover() },
                        onResumeTakeover = { aborted -> vm.resumeWebExpertHumanTakeover(aborted) },
                        onCopyPrompt = {
                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("Prompt", expertTask.prompt))
                            vm.showToastMessage("已复制派发 Prompt")
                        },
                        onDismiss = { vm.dismissActiveWebExpertTask() }
                    )
                }
            }
            Spacer(Modifier.height(78.dp))
        }

        // Floating Tactile Messaging Composer (Zero bottom bar obstruction!)
        MuseComposerDock(
            inputText = inputText,
            onInputChange = { inputText = it },
            isBusy = isBusy || loopState.pendingApproval != null || loopState.pendingAskUser != null,
            pendingPrompts = loopState.pendingPrompts,
            queuePaused = loopState.queuePaused,
            onRemoveQueued = { vm.removeQueuedPrompt(it) },
            onRunQueued = { vm.runQueuedPromptNow(it) },
            onResumeQueue = { vm.resumeQueuedPrompts() },
            plusTrayExpanded = plusTrayExpanded,
            onTogglePlusTray = { plusTrayExpanded = !plusTrayExpanded },
            attachments = attachments,
            onRemoveAttachment = { vm.removeAttachment(it) },
            onPickImage = {
                plusTrayExpanded = false
                imagePicker.launch("image/*")
            },
            onPickFile = {
                plusTrayExpanded = false
                filePicker.launch("*/*")
            },
            onOpenSpaces = {
                plusTrayExpanded = false
                vm.openBlankCreateSpaceSheet()
            },
            onOpenVirtual = {
                plusTrayExpanded = false
                vm.openFullscreenSub(FullscreenSubScreen.ARTIFACT_GALLERY)
            },
            onSend = {
                val prompt = inputText.trim()
                inputText = ""
                plusTrayExpanded = false
                followBottom = true
                sendPrompt(prompt)
                scope.launch {
                    val lastIdx = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                    listState.animateScrollToItem(lastIdx)
                }
            },
            onStop = { vm.emergencyStop(context) },
            modifier = Modifier
                .widthIn(max = 800.dp)
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(horizontal = V5Tokens.Space.md, vertical = 12.dp)
        )
    }
}

/**
 * Horizontal Pinned Spaces Strip (Muse Modular Mini-Apps).
 */
@Composable
private fun MusePinnedSpacesRibbon(
    pinnedSpaces: List<MuseSpaceRecord>,
    onOpenSpace: (MuseSpaceRecord) -> Unit,
    onOpenAllSpaces: () -> Unit,
    onCreateSpace: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = V5Tokens.Space.lg, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Spaces Hub Trigger Pill
        Surface(
            color = V5Tokens.Colors.S2,
            shape = RoundedCornerShape(V5Tokens.Radius.pill),
            modifier = Modifier.v5Pressable(onClick = onOpenAllSpaces)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(Icons.Rounded.GridView, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(14.dp))
                Text(
                    "空间",
                    color = V5Tokens.Colors.TextPrimary,
                    fontSize = V5Tokens.TypeSize.micro,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        pinnedSpaces.forEach { sp ->
            val accent = spaceAccentFor(sp.category)
            Surface(
                color = V5Tokens.Colors.S1,
                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                shadowElevation = if (V5Tokens.isDark) 0.dp else 0.5.dp,
                modifier = Modifier.v5Pressable { onOpenSpace(sp) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                    Text(
                        text = sp.title,
                        color = V5Tokens.Colors.TextPrimary,
                        fontSize = V5Tokens.TypeSize.micro,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }

        // Prompt-to-Space quick creation chip
        Surface(
            color = Color.Transparent,
            shape = RoundedCornerShape(V5Tokens.Radius.pill),
            border = BorderStroke(0.8.dp, V5Tokens.Colors.Divider),
            modifier = Modifier.v5Pressable(onClick = onCreateSpace)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Rounded.Add, null, tint = V5Tokens.Colors.TextSecondary, modifier = Modifier.size(13.dp))
                Text("定制空间", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.micro)
            }
        }
    }
}

/**
 * Pure Conversational Welcome Canvas (Zero dashboard bloat — instant clarity).
 */
@Composable
private fun MuseWelcomeHero(
    onPromptClick: (String) -> Unit,
    onOpenCreateSpace: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenBrowser: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 56.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        MuseCompanionAvatar(size = 56.dp)

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                "嗨，我是 Muse",
                fontSize = V5Tokens.TypeSize.hero,
                fontWeight = FontWeight.SemiBold,
                color = V5Tokens.Colors.TextPrimary,
                letterSpacing = (-0.4).sp
            )
            Text(
                "像平时聊天一样，直接告诉我你想做什么",
                fontSize = V5Tokens.TypeSize.body,
                color = V5Tokens.Colors.TextSecondary
            )
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth()
        ) {
            MuseSuggestionBubble(
                text = "帮我做一个极简番茄钟安卓 App",
                onClick = {
                    onPromptClick("帮我创建一个极简番茄钟安卓应用，直接在本机编译签名并验证。")
                }
            )
            MuseSuggestionBubble(
                text = "搜一下今天值得关注的科技进展并整理成文档",
                onClick = {
                    onPromptClick("帮我检索最新的 AI 与科技进展，提炼重点整理成一份报告。")
                }
            )
            MuseSuggestionBubble(
                text = "创建一个我的专属常驻「空间」...",
                accent = V5Tokens.Colors.Brand,
                onClick = onOpenCreateSpace
            )
        }
    }
}

@Composable
private fun MuseSuggestionBubble(
    text: String,
    accent: Color = V5Tokens.Colors.TextPrimary,
    onClick: () -> Unit
) {
    Surface(
        color = V5Tokens.Colors.S1,
        shape = RoundedCornerShape(V5Tokens.Radius.pill),
        border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
        shadowElevation = if (V5Tokens.isDark) 0.dp else 0.5.dp,
        modifier = Modifier
            .fillMaxWidth()
            .v5Pressable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = text,
                color = accent,
                fontSize = V5Tokens.TypeSize.body,
                fontWeight = FontWeight.Normal,
                modifier = Modifier.weight(1f)
            )
            Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = V5Tokens.Colors.TextMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * User Messaging Bubble (Warm Stone S2 with subtle companion acknowledgment & reactions).
 */
@Composable
private fun MuseUserMessageBubble(
    msg: AgentUiMessage,
    reaction: String?,
    isAcknowledged: Boolean,
    onCopy: () -> Unit,
    onReact: (String) -> Unit,
    onTogglePin: () -> Unit,
    onToggleExclude: () -> Unit,
    onFork: () -> Unit,
    onRewind: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End
    ) {
        Box {
            Surface(
                color = V5Tokens.Colors.S2,
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp),
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .alpha(if (msg.excludedFromContext) 0.48f else 1f)
                    .v5Pressable(onLongClick = { menuExpanded = true }, onClick = {})
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        text = msg.content,
                        color = V5Tokens.Colors.TextPrimary,
                        fontSize = V5Tokens.TypeSize.body,
                        lineHeight = 22.sp
                    )
                    if (msg.attachments.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            msg.attachments.forEach { att ->
                                V5Tag(att.name.take(18), color = V5Tokens.Colors.Brand, containerColor = V5Tokens.Colors.S1)
                            }
                        }
                    }
                }
            }

            TurnContextMenu(
                expanded = menuExpanded,
                pinned = msg.pinnedInContext,
                excluded = msg.excludedFromContext,
                onDismiss = { menuExpanded = false },
                onCopy = onCopy,
                onReact = onReact,
                onTogglePin = onTogglePin,
                onToggleExclude = onToggleExclude,
                onFork = onFork,
                onRewind = onRewind
            )
        }

        // Subtle Messaging Micro-Interaction Row (Agent receipt / user reaction / pin state)
        if (isAcknowledged || reaction != null || msg.pinnedInContext || msg.excludedFromContext) {
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(end = 4.dp)
            ) {
                if (reaction != null) {
                    Surface(
                        color = V5Tokens.Colors.BrandSoft,
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        modifier = Modifier.v5Pressable { onReact(reaction) }
                    ) {
                        Text(
                            text = reaction,
                            color = V5Tokens.Colors.Brand,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                if (msg.pinnedInContext) {
                    Icon(Icons.Rounded.PushPin, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(11.dp))
                }
                if (msg.excludedFromContext) {
                    Text("已省流折叠", color = V5Tokens.Colors.TextMuted, fontSize = 10.5.sp)
                } else if (isAcknowledged) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Icon(Icons.Rounded.Check, null, tint = V5Tokens.Colors.TextMuted, modifier = Modifier.size(11.dp))
                        Text("已读", color = V5Tokens.Colors.TextMuted, fontSize = 10.5.sp)
                    }
                }
            }
        }
    }
}

/**
 * Muse Assistant Turn:
 * - Warm Companion Avatar + Friendly sender label
 * - Muse Three-Layer Progressive Status Pill (Layer 1 -> Layer 2 -> Layer 3 Deep Audit)
 * - Clean Editorial Markdown
 * - Inline Generative UI Widgets (APK Card, Git Card, Media/Doc Cards, Pin-as-Space chip)
 */
@Composable
private fun MuseAssistantTurn(
    vm: MainViewModel,
    msg: AgentUiMessage,
    reaction: String?,
    onCopy: () -> Unit,
    onReact: (String) -> Unit,
    onTogglePin: () -> Unit,
    onToggleExclude: () -> Unit,
    onFork: () -> Unit,
    onRewind: () -> Unit,
    onOpenDeepAudit: () -> Unit,
    onPinAsSpace: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (msg.excludedFromContext) 0.48f else 1f)
                .v5Pressable(onLongClick = { menuExpanded = true }, onClick = {}),
            verticalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            // Companion Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MuseCompanionAvatar(size = 24.dp)
                Text(
                    text = msg.modelUsedBadge.ifBlank { "Muse · 掌上智造" },
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.caption,
                    fontWeight = FontWeight.Medium
                )
                if (msg.pinnedInContext) {
                    Icon(Icons.Rounded.PushPin, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(12.dp))
                }
                if (msg.excludedFromContext) {
                    V5Tag("已移出上下文")
                }
            }

            // Three-Layer Progressive Status System (Completed Turn)
            if (msg.toolTraces.isNotEmpty() || msg.thinking.isNotBlank()) {
                MuseThreeLayerCompletedStatus(
                    traces = msg.toolTraces,
                    hasReasoning = msg.thinking.isNotBlank(),
                    offloadedNote = msg.offloadedLogNote,
                    onOpenDeepAudit = onOpenDeepAudit,
                    onOpenFiles = { vm.openModal(CommercialModalType.SESSION_FILES) }
                )
            }

            // Editorial Markdown Response
            RichMarkdownView(
                markdown = msg.content,
                modifier = Modifier.fillMaxWidth()
            )

            // Generative UI Inline Micro-Widgets
            MuseGenerativeUiWidgets(
                vm = vm,
                msg = msg,
                onPinAsSpace = onPinAsSpace
            )

            // Subtle Reaction & Quick Action Strip
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (reaction != null) {
                    Surface(
                        color = V5Tokens.Colors.BrandSoft,
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        modifier = Modifier.v5Pressable { onReact(reaction) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.Favorite, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(11.dp))
                            Text(reaction, color = V5Tokens.Colors.Brand, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                } else {
                    Surface(
                        color = Color.Transparent,
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        modifier = Modifier.v5Pressable { onReact("有帮助") }
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.ThumbUp, null, tint = V5Tokens.Colors.TextMuted, modifier = Modifier.size(13.dp))
                            Text("有帮助", color = V5Tokens.Colors.TextMuted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        TurnContextMenu(
            expanded = menuExpanded,
            pinned = msg.pinnedInContext,
            excluded = msg.excludedFromContext,
            onDismiss = { menuExpanded = false },
            onCopy = onCopy,
            onReact = onReact,
            onTogglePin = onTogglePin,
            onToggleExclude = onToggleExclude,
            onFork = onFork,
            onRewind = onRewind
        )
    }
}

/**
 * Muse Three-Layer Progressive Status System (Completed State):
 * - Layer 1: Warm 1-line human summary ("已完成 3 项步骤 · 1.8s")
 * - Layer 2: Expandable clean human-readable process list
 * - Layer 3: One-tap button to open Deep Audit Inspector (raw reasoning + technical traces)
 */
@Composable
private fun MuseThreeLayerCompletedStatus(
    traces: List<ToolExecutionTrace>,
    hasReasoning: Boolean,
    offloadedNote: String,
    onOpenDeepAudit: () -> Unit,
    onOpenFiles: () -> Unit
) {
    var layer2Expanded by remember { mutableStateOf(false) }
    val totalSec = String.format("%.1f", traces.sumOf { it.durationMs } / 1000.0)
    val chevronRot by animateFloatAsState(
        targetValue = if (layer2Expanded) 90f else 0f,
        animationSpec = V5Motion.snappyFloatSpring,
        label = "museStatusChevron"
    )

    val summaryText = when {
        traces.isEmpty() && hasReasoning -> "已完成思考推演"
        traces.size == 1 -> "${humanizeToolName(traces.first().toolName)} · ${totalSec}s"
        else -> "已完成 ${traces.size} 步协同操作 · ${totalSec}s"
    }

    Surface(
        color = V5Tokens.Colors.S1,
        shape = RoundedCornerShape(V5Tokens.Radius.md),
        border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = V5Motion.standardSpring())
    ) {
        Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
            // LAYER 1: The Essentials (Natural Human Summary)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .v5Pressable { layer2Expanded = !layer2Expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = V5Tokens.Colors.Success,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = summaryText,
                    color = V5Tokens.Colors.TextPrimary,
                    fontSize = V5Tokens.TypeSize.caption,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (layer2Expanded) "收起" else "展开过程",
                    color = V5Tokens.Colors.TextMuted,
                    fontSize = V5Tokens.TypeSize.micro
                )
                Icon(
                    Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = V5Tokens.Colors.TextMuted,
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { rotationZ = chevronRot }
                )
            }

            // LAYER 2: The Process (Readable Workflow Steps)
            AnimatedVisibility(
                visible = layer2Expanded,
                enter = expandVertically(V5Motion.standardSpring()) + fadeIn(),
                exit = shrinkVertically(V5Motion.standardSpring()) + fadeOut()
            ) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(thickness = 0.6.dp, color = V5Tokens.Colors.Divider)

                    traces.forEach { tr ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (tr.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = if (tr.success) V5Tokens.Colors.Success else V5Tokens.Colors.Danger,
                                modifier = Modifier.size(14.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = humanizeToolName(tr.toolName),
                                    color = V5Tokens.Colors.TextPrimary,
                                    fontSize = V5Tokens.TypeSize.caption,
                                    fontWeight = FontWeight.Medium
                                )
                                val previewLine = tr.outputPreview.lines().firstOrNull { it.isNotBlank() }.orEmpty()
                                if (previewLine.isNotBlank()) {
                                    Text(
                                        text = previewLine,
                                        color = V5Tokens.Colors.TextSecondary,
                                        fontSize = V5Tokens.TypeSize.micro,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Text(
                                text = "${tr.durationMs}ms",
                                color = V5Tokens.Colors.TextMuted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    if (offloadedNote.isNotBlank()) {
                        Text(
                            text = offloadedNote,
                            color = V5Tokens.Colors.Brand,
                            fontSize = V5Tokens.TypeSize.micro,
                            modifier = Modifier.v5Pressable(onClick = onOpenFiles)
                        )
                    }

                    // LAYER 3 ENTRY: Deep Technical Audit Drawer
                    Surface(
                        color = V5Tokens.Colors.S2,
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        modifier = Modifier
                            .fillMaxWidth()
                            .v5Pressable(onClick = onOpenDeepAudit)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Rounded.Terminal, null, tint = V5Tokens.Colors.TextSecondary, modifier = Modifier.size(14.dp))
                                Text(
                                    "查看底层推理与技术审计日志（第 3 层）",
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.micro,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            Icon(Icons.Rounded.ChevronRight, null, tint = V5Tokens.Colors.TextMuted, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Muse Three-Layer Progressive Status System (Live Streaming State):
 * - Layer 1: Warm breathing companion pill with plain-language live summary
 * - Layer 2: Expandable live checklist + real-time Virtual Screen / Browser peek
 * - Layer 3: Deep Audit Inspector trigger
 */
@Composable
private fun MuseLiveStreamingTurn(
    phase: LoopPhase,
    iteration: Int,
    activeTools: List<String>,
    planSteps: List<TaskPlanStep>,
    recentTraces: List<ToolExecutionTrace>,
    progressLog: List<String>,
    activeSubAgents: List<com.pocketforge.core.runtime.SubAgentLiveStatus>,
    streamingThinking: String,
    streamingAnswer: String,
    virtualBitmap: android.graphics.Bitmap?,
    virtualSubtitle: String,
    browserTabCount: Int,
    onOpenDeepAudit: () -> Unit,
    onOpenVirtual: () -> Unit,
    onOpenBrowser: () -> Unit
) {
    var layer2Expanded by remember { mutableStateOf(false) }

    val humanLiveHeadline = when {
        activeTools.isNotEmpty() -> "${humanizeToolName(activeTools.first())}..."
        phase == LoopPhase.MEMORY_RECALL -> "正在翻阅相关记忆与偏好..."
        phase == LoopPhase.PLANNING -> "正在构思最佳执行方案..."
        phase == LoopPhase.VERIFYING -> "正在核验交付结果..."
        phase == LoopPhase.COMPACTING -> "正在整理对话上下文..."
        else -> "${phase.label}..."
    }
    val planDone = planSteps.count { it.status == PlanStepStatus.DONE }
    val planProgress = if (planSteps.isNotEmpty()) " · 计划 $planDone/${planSteps.size}" else ""

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MuseCompanionAvatar(size = 24.dp, isThinking = true)
            Text(
                text = "Muse 正在协同",
                color = V5Tokens.Colors.TextSecondary,
                fontSize = V5Tokens.TypeSize.caption,
                fontWeight = FontWeight.Medium
            )
        }

        // Progressive Three-Layer Live Status Card
        Surface(
            color = V5Tokens.Colors.S1,
            shape = RoundedCornerShape(V5Tokens.Radius.lg),
            border = BorderStroke(1.dp, V5Tokens.Colors.BrandBorder.copy(alpha = 0.45f)),
            shadowElevation = if (V5Tokens.isDark) 0.dp else 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = V5Motion.standardSpring())
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // LAYER 1: Plain-language Live Summary
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .v5Pressable { layer2Expanded = !layer2Expanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    V5PulseDot(color = V5Tokens.Colors.Brand, size = 8.dp, pulsing = true)
                    Text(
                        text = humanLiveHeadline,
                        color = V5Tokens.Colors.TextPrimary,
                        fontSize = V5Tokens.TypeSize.body,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    V5Tag(
                        text = buildString {
                            append(if (layer2Expanded) "收起" else "第 ${iteration.coerceAtLeast(1)} 步")
                            append(planProgress)
                            if (!layer2Expanded) append(" ▾")
                        },
                        color = V5Tokens.Colors.Brand,
                        containerColor = V5Tokens.Colors.BrandSoft
                    )
                }

                // LAYER 2: Expandable Active Workflow & Live Sandbox Peek
                AnimatedVisibility(
                    visible = layer2Expanded,
                    enter = expandVertically(V5Motion.standardSpring()) + fadeIn(),
                    exit = shrinkVertically(V5Motion.standardSpring()) + fadeOut()
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        HorizontalDivider(thickness = 0.6.dp, color = V5Tokens.Colors.Divider)

                        if (planSteps.isNotEmpty()) {
                            planSteps.take(5).forEach { step ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    val col = when (step.status) {
                                        PlanStepStatus.DONE -> V5Tokens.Colors.Success
                                        PlanStepStatus.IN_PROGRESS -> V5Tokens.Colors.Brand
                                        PlanStepStatus.BLOCKED -> V5Tokens.Colors.Warning
                                        PlanStepStatus.FAILED -> V5Tokens.Colors.Danger
                                        PlanStepStatus.PENDING -> V5Tokens.Colors.TextMuted
                                    }
                                    V5PulseDot(color = col, size = 6.dp, pulsing = step.status == PlanStepStatus.IN_PROGRESS)
                                    Text(
                                        text = step.title,
                                        color = when (step.status) {
                                            PlanStepStatus.PENDING -> V5Tokens.Colors.TextMuted
                                            PlanStepStatus.BLOCKED -> V5Tokens.Colors.Warning
                                            else -> V5Tokens.Colors.TextPrimary
                                        },
                                        fontSize = V5Tokens.TypeSize.caption,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        } else if (recentTraces.isNotEmpty()) {
                            recentTraces.takeLast(3).forEach { tr ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Rounded.CheckCircle, null, tint = V5Tokens.Colors.Success, modifier = Modifier.size(13.dp))
                                    Text(
                                        text = humanizeToolName(tr.toolName),
                                        color = V5Tokens.Colors.TextSecondary,
                                        fontSize = V5Tokens.TypeSize.caption,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text("${tr.durationMs}ms", color = V5Tokens.Colors.TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }

                        // Live Sandbox & Browser Quick Peek Strip
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Surface(
                                color = V5Tokens.Colors.S2,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f).v5Pressable(onClick = onOpenVirtual)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (virtualBitmap != null) {
                                        Image(
                                            bitmap = virtualBitmap.asImageBitmap(),
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(28.dp).clip(RoundedCornerShape(6.dp))
                                        )
                                    } else {
                                        Icon(Icons.Rounded.Smartphone, null, tint = V5Tokens.Colors.SpaceApk, modifier = Modifier.size(18.dp))
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("后台虚拟屏", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = V5Tokens.Colors.TextPrimary)
                                        Text(virtualSubtitle, fontSize = 10.5.sp, color = V5Tokens.Colors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }

                            Surface(
                                color = V5Tokens.Colors.S2,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f).v5Pressable(onClick = onOpenBrowser)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Rounded.Language, null, tint = V5Tokens.Colors.SpaceGit, modifier = Modifier.size(18.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("协同浏览器", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = V5Tokens.Colors.TextPrimary)
                                        Text("$browserTabCount 个活动页面", fontSize = 10.5.sp, color = V5Tokens.Colors.TextSecondary)
                                    }
                                }
                            }
                        }

                        // LAYER 3 Trigger
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .v5Pressable(onClick = onOpenDeepAudit)
                                .padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (streamingThinking.isNotBlank()) {
                                    "推理流：${streamingThinking.lines().lastOrNull { it.isNotBlank() }.orEmpty().take(36)}"
                                } else {
                                    "打开深度推理与工具瀑布流审计"
                                },
                                color = V5Tokens.Colors.TextMuted,
                                fontSize = V5Tokens.TypeSize.micro,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(Icons.Rounded.ChevronRight, null, tint = V5Tokens.Colors.TextMuted, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }
        }

        // Swarm Deck: Industry-Leading Parallel Sub-Agent Collaboration Card (isolated thinking per agent!)
        if (activeSubAgents.isNotEmpty()) {
            MuseSwarmDeckCard(subAgents = activeSubAgents, isLive = true)
        }

        // Live Stage Narration Feed (transparent intermediate updates between tool steps!)
        if (progressLog.isNotEmpty()) {
            Surface(
                color = V5Tokens.Colors.S2.copy(alpha = 0.7f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    progressLog.takeLast(4).forEachIndexed { idx, note ->
                        val isLatest = idx == progressLog.takeLast(4).lastIndex
                        Text(
                            text = "• $note",
                            color = if (isLatest) V5Tokens.Colors.TextPrimary else V5Tokens.Colors.TextSecondary,
                            fontSize = V5Tokens.TypeSize.micro,
                            fontWeight = if (isLatest) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Streaming Editorial Answer
        if (streamingAnswer.isBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 2.dp)) {
                V5ShimmerBar(modifier = Modifier.fillMaxWidth(0.82f).height(13.dp))
                V5ShimmerBar(modifier = Modifier.fillMaxWidth(0.56f).height(13.dp))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RichMarkdownView(streamingAnswer)
                V5StreamingCaret()
            }
        }
    }
}

/**
 * Industry-Leading Mobile "Swarm Deck" — Parallel Multi-Agent Collaboration Card.
 * Displays each concurrent sub-agent in its own swimlane card with independent model badge,
 * live elapsed timer, isolated 1-line thinking preview, and a tap-to-inspect drawer for its
 * dedicated thinking stream and tool call history.
 */
@Composable
private fun MuseWebExpertLiveCard(
    task: com.pocketforge.capabilities.docresearch.WebExpertTaskSession,
    liveWebView: android.webkit.WebView?,
    onOpenFullscreen: () -> Unit,
    onEnterTakeover: () -> Unit,
    onResumeTakeover: (Boolean) -> Unit,
    onCopyPrompt: () -> Unit,
    onDismiss: () -> Unit
) {
    var expanded by remember(task.taskId) { mutableStateOf(false) }
    val stageText = when (task.stage) {
        "CONNECTING" -> "连接中"
        "VERIFYING" -> "验签中"
        "INJECTING" -> "派发中"
        "STREAMING" -> "流式接收"
        "DONE" -> "已完成"
        "NEED_HUMAN" -> "需接管"
        else -> "协作中"
    }
    val elapsedSec = ((task.updatedAtMs - task.startedAtMs).coerceAtLeast(0L) / 1000.0)
    val borderColor = when {
        task.needHumanAction -> V5Tokens.Colors.Warning
        task.isRunning -> V5Tokens.Colors.Brand
        else -> V5Tokens.Colors.Success
    }
    val bgColor = if (task.needHumanAction) V5Tokens.Colors.WarningSoft else V5Tokens.Colors.S1

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.9.dp, borderColor.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Left: compact status + preview + slim inline actions
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (task.isRunning) {
                            V5PulseDot(color = V5Tokens.Colors.Brand, size = 7.dp)
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(
                                        if (task.needHumanAction) V5Tokens.Colors.Warning else V5Tokens.Colors.Success,
                                        CircleShape
                                    )
                            )
                        }
                        Text(
                            task.expertName,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = V5Tokens.Colors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            stageText,
                            fontSize = 10.sp,
                            color = if (task.needHumanAction) V5Tokens.Colors.Warning else V5Tokens.Colors.Brand,
                            modifier = Modifier
                                .background(
                                    if (task.needHumanAction) V5Tokens.Colors.WarningSoft else V5Tokens.Colors.BrandSoft,
                                    RoundedCornerShape(V5Tokens.Radius.pill)
                                )
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                        Text(
                            "${"%.1f".format(elapsedSec)}s",
                            fontSize = 10.sp,
                            color = V5Tokens.Colors.TextSecondary
                        )
                    }

                    Text(
                        task.livePreviewText.ifBlank { task.status },
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = if (task.needHumanAction) V5Tokens.Colors.Warning else V5Tokens.Colors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (liveWebView != null) {
                            Surface(
                                color = if (task.needHumanAction) V5Tokens.Colors.Brand else V5Tokens.Colors.S2,
                                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                modifier = Modifier.v5Pressable {
                                    if (!expanded) {
                                        onEnterTakeover()
                                        expanded = true
                                    } else {
                                        expanded = false
                                        onResumeTakeover(false)
                                    }
                                }
                            ) {
                                Text(
                                    if (expanded) "收起画面" else if (task.needHumanAction) "展开验证" else "展开画面",
                                    fontSize = 10.sp,
                                    fontWeight = if (task.needHumanAction) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (task.needHumanAction) Color.White else V5Tokens.Colors.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Surface(
                            color = if (task.needHumanAction) V5Tokens.Colors.Brand else V5Tokens.Colors.S2,
                            shape = RoundedCornerShape(V5Tokens.Radius.pill),
                            modifier = Modifier.v5Pressable(onClick = onOpenFullscreen)
                        ) {
                            Text(
                                if (task.needHumanAction) "全屏接管" else "全屏",
                                fontSize = 10.sp,
                                fontWeight = if (task.needHumanAction) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (task.needHumanAction) Color.White else V5Tokens.Colors.TextPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Surface(
                            color = V5Tokens.Colors.S2,
                            shape = RoundedCornerShape(V5Tokens.Radius.pill),
                            modifier = Modifier.v5Pressable(onClick = onCopyPrompt)
                        ) {
                            Text(
                                "复制词",
                                fontSize = 10.sp,
                                color = V5Tokens.Colors.TextPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Text(
                            "关闭",
                            fontSize = 10.sp,
                            color = V5Tokens.Colors.TextSecondary,
                            modifier = Modifier
                                .padding(start = 2.dp)
                                .v5Pressable(onClick = onDismiss)
                        )
                    }
                }

                // Right: true GPU-proportional 192x96dp mini-PiP (tap thumbnail to enter 100% full-screen takeover!)
                if (liveWebView != null && !expanded) {
                    Surface(
                        color = V5Tokens.Colors.Bg,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(0.6.dp, if (task.needHumanAction) V5Tokens.Colors.Warning else V5Tokens.Colors.CardBorder),
                        modifier = Modifier
                            .width(192.dp)
                            .height(96.dp)
                            .v5Pressable {
                                onEnterTakeover()
                                expanded = true
                            }
                    ) {
                        ProportionalLiveWebViewHost(
                            webView = liveWebView,
                            virtualWidthDp = 960,
                            virtualHeightDp = 480,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // True 100% Full-Screen Interactive Overlay hosting the EXACT SAME liveWebView!
            // Zero clipping of CAPTCHA text/grids, zero Compose touch interception, pauses timeout clock cleanly!
            if (liveWebView != null && expanded) {
                androidx.compose.ui.window.Dialog(
                    onDismissRequest = {
                        expanded = false
                        onResumeTakeover(false)
                    },
                    properties = androidx.compose.ui.window.DialogProperties(
                        usePlatformDefaultWidth = false,
                        decorFitsSystemWindows = true
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(V5Tokens.Colors.Bg)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(V5Tokens.Colors.S1)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    color = V5Tokens.Colors.S2,
                                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                    modifier = Modifier.v5Pressable {
                                        expanded = false
                                        onResumeTakeover(false)
                                    }
                                ) {
                                    Text(
                                        "← 收回小窗",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = V5Tokens.Colors.TextPrimary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                                Text(
                                    "${task.expertName} · 计时已暂停",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = V5Tokens.Colors.TextPrimary
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(
                                    color = V5Tokens.Colors.S2,
                                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                    modifier = Modifier.v5Pressable {
                                        expanded = false
                                        onResumeTakeover(true)
                                    }
                                ) {
                                    Text(
                                        "放弃",
                                        fontSize = 11.sp,
                                        color = V5Tokens.Colors.Danger,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                                Surface(
                                    color = V5Tokens.Colors.S2,
                                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                    modifier = Modifier.v5Pressable(onClick = onCopyPrompt)
                                ) {
                                    Text(
                                        "复制词",
                                        fontSize = 11.sp,
                                        color = V5Tokens.Colors.TextPrimary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                                Surface(
                                    color = V5Tokens.Colors.Brand,
                                    shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                    modifier = Modifier.v5Pressable {
                                        expanded = false
                                        onResumeTakeover(false)
                                    }
                                ) {
                                    Text(
                                        "完成操作并继续",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        ) {
                            androidx.compose.runtime.key(liveWebView) {
                                androidx.compose.ui.viewinterop.AndroidView(
                                    factory = {
                                        (liveWebView.parent as? android.view.ViewGroup)?.removeView(liveWebView)
                                        liveWebView.scaleX = 1f
                                        liveWebView.scaleY = 1f
                                        liveWebView.translationX = 0f
                                        liveWebView.translationY = 0f
                                        liveWebView.setInitialScale(0)
                                        liveWebView.isFocusable = true
                                        liveWebView.isFocusableInTouchMode = true
                                        liveWebView.setOnTouchListener { v, _ ->
                                            v.parent?.requestDisallowInterceptTouchEvent(true)
                                            false
                                        }
                                        liveWebView.layoutParams = android.view.ViewGroup.LayoutParams(
                                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                            android.view.ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                        liveWebView
                                    },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Hosts a live WebView at a full desktop virtual size (e.g. 960x480dp) and scales it down
 * proportionally on the GPU via scaleX/scaleY to fit any miniature PiP container cleanly —
 * completely immune to <meta name="viewport" content="width=device-width, initial-scale=1">!
 */
@Composable
private fun ProportionalLiveWebViewHost(
    webView: android.webkit.WebView,
    virtualWidthDp: Int,
    virtualHeightDp: Int,
    modifier: Modifier = Modifier
) {
    androidx.compose.runtime.key(webView, virtualWidthDp) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                object : android.widget.FrameLayout(ctx) {
                    private val density = ctx.resources.displayMetrics.density
                    private val vWidthPx = (virtualWidthDp * density).toInt().coerceAtLeast(640)
                    private val vHeightPx = (virtualHeightDp * density).toInt().coerceAtLeast(360)

                    init {
                        clipChildren = true
                        clipToPadding = true
                        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
                        addView(webView, LayoutParams(vWidthPx, vHeightPx))
                    }

                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        val w = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
                        val h = MeasureSpec.getSize(heightMeasureSpec).coerceAtLeast(1)
                        setMeasuredDimension(w, h)
                        if (childCount > 0) {
                            getChildAt(0).measure(
                                MeasureSpec.makeMeasureSpec(vWidthPx, MeasureSpec.EXACTLY),
                                MeasureSpec.makeMeasureSpec(vHeightPx, MeasureSpec.EXACTLY)
                            )
                        }
                    }

                    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                        val cw = (right - left).coerceAtLeast(1)
                        val ch = (bottom - top).coerceAtLeast(1)
                        if (childCount > 0) {
                            val child = getChildAt(0)
                            child.layout(0, 0, vWidthPx, vHeightPx)
                            val scale = minOf(cw.toFloat() / vWidthPx, ch.toFloat() / vHeightPx)
                            child.pivotX = 0f
                            child.pivotY = 0f
                            child.scaleX = scale
                            child.scaleY = scale
                            child.translationX = ((cw - vWidthPx * scale) / 2f).coerceAtLeast(0f)
                            child.translationY = ((ch - vHeightPx * scale) / 2f).coerceAtLeast(0f)
                        }
                    }
                }
            },
            modifier = modifier
        )
    }
}

@Composable
private fun MuseSwarmDeckCard(
    subAgents: List<com.pocketforge.core.runtime.SubAgentLiveStatus>,
    isLive: Boolean
) {
    var selectedAgentId by remember(subAgents.firstOrNull()?.id) {
        mutableStateOf<String?>(if (isLive && subAgents.size == 1) subAgents.first().id else null)
    }
    val runningCount = subAgents.count { it.running }
    val doneCount = subAgents.count { !it.running && !it.failed }

    Surface(
        color = V5Tokens.Colors.S1,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            0.9.dp,
            if (isLive && runningCount > 0) V5Tokens.Colors.BrandBorder else V5Tokens.Colors.CardBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = V5Motion.standardSpring())
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    V5PulseDot(
                        color = if (runningCount > 0) V5Tokens.Colors.Brand else V5Tokens.Colors.Success,
                        size = 7.dp,
                        pulsing = runningCount > 0
                    )
                    Text(
                        text = if (runningCount > 0) "多智能体并行协作" else "多智能体协作回溯",
                        color = V5Tokens.Colors.TextPrimary,
                        fontSize = V5Tokens.TypeSize.caption,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = if (runningCount > 0) "$runningCount 运行中 · $doneCount 已完成" else "共 ${subAgents.size} 位专家",
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = 11.sp
                )
            }

            // Horizontal Swimlane Cards (1-hand tappable)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                subAgents.forEach { sa ->
                    val isSelected = selectedAgentId == sa.id
                    val accent = when {
                        sa.failed -> V5Tokens.Colors.Danger
                        sa.running -> V5Tokens.Colors.Brand
                        else -> V5Tokens.Colors.Success
                    }
                    val lastThought = sa.thinkingText.lines().lastOrNull { it.isNotBlank() }.orEmpty().trim()
                    val elapsedSec = if (sa.durationMs > 0L) {
                        String.format("%.1fs", sa.durationMs / 1000.0)
                    } else if (sa.running) {
                        String.format("%.1fs", ((System.currentTimeMillis() - sa.startedAtMs).coerceAtLeast(100L)) / 1000.0)
                    } else ""

                    Surface(
                        color = if (isSelected) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.S2,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            width = if (isSelected) 1.3.dp else 0.8.dp,
                            color = if (isSelected) accent else V5Tokens.Colors.CardBorder
                        ),
                        modifier = Modifier
                            .widthIn(min = 156.dp, max = 215.dp)
                            .v5Pressable(hapticOnTap = true) {
                                selectedAgentId = if (isSelected) null else sa.id
                            }
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    V5PulseDot(color = accent, size = 6.dp, pulsing = sa.running)
                                    Text(
                                        text = sa.roleBadge,
                                        color = V5Tokens.Colors.TextPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                                if (sa.modelBadge.isNotBlank()) {
                                    Surface(
                                        color = V5Tokens.Colors.S1,
                                        shape = RoundedCornerShape(999.dp)
                                    ) {
                                        Text(
                                            text = sa.modelBadge,
                                            color = V5Tokens.Colors.TextSecondary,
                                            fontSize = 9.5.sp,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                            Text(
                                text = if (elapsedSec.isNotBlank()) "${sa.status} · $elapsedSec" else sa.status,
                                color = accent,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = lastThought.ifBlank { sa.taskTitle },
                                color = V5Tokens.Colors.TextMuted,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Dedicated Isolated Inspector Drawer for the selected sub-agent
            val selectedAgent = subAgents.firstOrNull { it.id == selectedAgentId }
            if (selectedAgent != null) {
                Surface(
                    color = V5Tokens.Colors.S2,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "任务简报：${selectedAgent.taskTitle}",
                            color = V5Tokens.Colors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (selectedAgent.toolCalls.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                selectedAgent.toolCalls.distinct().take(8).forEach { toolName ->
                                    Surface(
                                        color = V5Tokens.Colors.S1,
                                        shape = RoundedCornerShape(6.dp)
                                    ) {
                                        Text(
                                            text = toolName,
                                            color = V5Tokens.Colors.TextSecondary,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                        if (selectedAgent.thinkingText.isNotBlank()) {
                            Text(
                                text = selectedAgent.thinkingText.takeLast(900),
                                color = V5Tokens.Colors.TextSecondary,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Text(
                                text = if (selectedAgent.running) "正在独立推理与调用工具..." else "该子智能体已完成交付（无额外思考文本）。",
                                color = V5Tokens.Colors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Inline Generative UI Micro-Widgets:
 * Dynamically assembles interactive APK Build Cards, Git Diff Cards, Editorial Document/Media Cards,
 * and a "Pin as a Space" action right inside the chat flow!
 */
@Composable
private fun MuseGenerativeUiWidgets(
    vm: MainViewModel,
    msg: AgentUiMessage,
    onPinAsSpace: () -> Unit
) {
    val context = LocalContext.current
    val generatedFiles = remember(msg.toolTraces) {
        msg.toolTraces
            .mapNotNull { it.generatedFilePath }
            .distinct()
            .map { File(it) }
            .filter { it.exists() }
    }
    val hasGitActivity = remember(msg.toolTraces) {
        msg.toolTraces.any { it.toolName.contains("git", ignoreCase = true) }
    }

    if (generatedFiles.isEmpty() && msg.modifiedFiles.isEmpty() && msg.subAgentSnapshots.isEmpty() && !hasGitActivity && msg.toolTraces.size < 2) return

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        // -1. Completed Swarm Deck Collapsible Strip (review each sub-agent's independent thinking)
        if (msg.subAgentSnapshots.isNotEmpty()) {
            var expandSwarm by remember(msg.id) { mutableStateOf(false) }
            val totalSec = String.format("%.1f", (msg.subAgentSnapshots.maxOfOrNull { it.durationMs } ?: 0L) / 1000.0)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    color = V5Tokens.Colors.S1,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .v5Pressable(hapticOnTap = true) { expandSwarm = !expandSwarm }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "🤝 ${msg.subAgentSnapshots.size} 个子智能体并行协作交付 · ${totalSec}s",
                            color = V5Tokens.Colors.TextPrimary,
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = if (expandSwarm) "收起" else "回看思考",
                            color = V5Tokens.Colors.Brand,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                AnimatedVisibility(visible = expandSwarm) {
                    MuseSwarmDeckCard(subAgents = msg.subAgentSnapshots, isLive = false)
                }
            }
        }

        // 0. File Edit Checkpoint & 1-Tap Rollback Card
        if (msg.modifiedFiles.isNotEmpty()) {
            val allRolledBack = msg.modifiedFiles.all { it.rolledBack }
            Surface(
                color = V5Tokens.Colors.S1,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "本轮文件修改 (${msg.modifiedFiles.size} 处快照)",
                            color = V5Tokens.Colors.TextPrimary,
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (allRolledBack) {
                            Text(
                                text = "已撤回",
                                color = V5Tokens.Colors.TextMuted,
                                fontSize = 11.sp
                            )
                        } else {
                            Surface(
                                color = V5Tokens.Colors.WarningSoft,
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier.v5Pressable(hapticOnTap = true) {
                                    vm.rollbackTurnFileEdits(msg.id)
                                }
                            ) {
                                Text(
                                    text = "一键撤回修改",
                                    color = V5Tokens.Colors.Warning,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                    msg.modifiedFiles.take(5).forEach { rec ->
                        Text(
                            text = "• ${rec.displayPath}  ${rec.deltaSummary}",
                            color = if (rec.rolledBack) V5Tokens.Colors.TextMuted else V5Tokens.Colors.TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 1. Rich Deliverable Micro-Apps (APK / Images / Video / Docs)
        generatedFiles.forEach { file ->
            val cat = MediaExportShareHelper.classifyFile(file)
            when (cat) {
                PreviewMediaCategory.APK -> {
                    MuseInlineApkReleaseWidget(
                        file = file,
                        onInstall = { vm.installBuiltApk(file.absolutePath, "") },
                        onVirtualVerify = {
                            val cleanLabel = file.nameWithoutExtension.removeSuffix("-signed")
                            vm.launchBuiltApkInVirtualScreen("", cleanLabel, file.absolutePath)
                        },
                        onOpenIde = { vm.openFullscreenSub(FullscreenSubScreen.APK_IDE) }
                    )
                }

                PreviewMediaCategory.IMAGE -> {
                    MuseInlineImageGalleryWidget(
                        file = file,
                        onPreview = { vm.openFilePreview(file.absolutePath) },
                        onSaveGallery = {
                            vm.showToastMessage(MediaExportShareHelper.exportToPublicGalleryOrDownloads(context, file))
                        }
                    )
                }

                else -> {
                    MuseInlineDocumentWidget(
                        file = file,
                        category = cat,
                        onPreview = { vm.openFilePreview(file.absolutePath) },
                        onShare = {
                            vm.showToastMessage(MediaExportShareHelper.shareFileViaSystemSheet(context, file))
                        }
                    )
                }
            }
        }

        // 2. Git Repository Generative Widget
        if (hasGitActivity) {
            V5SurfaceCard(
                color = V5Tokens.Colors.S1,
                radius = V5Tokens.Radius.lg,
                padding = PaddingValues(14.dp),
                onClick = { vm.openFullscreenSub(FullscreenSubScreen.GITHUB_STUDIO) }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(V5Tokens.Colors.SpaceGit.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.AccountTree, null, tint = V5Tokens.Colors.SpaceGit, modifier = Modifier.size(20.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("代码仓库变更已就绪", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                        Text("点击审查红绿 Diff 与分支提交记录", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.micro)
                    }
                    V5Button(
                        text = "查看 Diff",
                        primary = false,
                        onClick = { vm.openFullscreenSub(FullscreenSubScreen.GITHUB_STUDIO) }
                    )
                }
            }
        }

        // 3. Prompt-to-Space Generative Suggestion Chip (Muse Signature Feature)
        if (msg.toolTraces.size >= 2 || generatedFiles.isNotEmpty()) {
            Surface(
                color = V5Tokens.Colors.S2.copy(alpha = 0.75f),
                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                modifier = Modifier.v5Pressable(onClick = onPinAsSpace)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, tint = V5Tokens.Colors.Brand, modifier = Modifier.size(13.dp))
                    Text(
                        "将这项工作流固定为常驻「空间」",
                        color = V5Tokens.Colors.TextSecondary,
                        fontSize = V5Tokens.TypeSize.micro,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun MuseInlineApkReleaseWidget(
    file: File,
    onInstall: () -> Unit,
    onVirtualVerify: () -> Unit,
    onOpenIde: () -> Unit
) {
    V5SurfaceCard(
        color = V5Tokens.Colors.S1,
        radius = V5Tokens.Radius.lg,
        padding = PaddingValues(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(V5Tokens.Colors.SpaceApk.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Android, null, tint = V5Tokens.Colors.SpaceApk, modifier = Modifier.size(24.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = file.name,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = V5Tokens.TypeSize.body,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    V5Tag("V3 已签名", color = V5Tokens.Colors.SpaceApk, containerColor = V5Tokens.Colors.SpaceApk.copy(alpha = 0.14f))
                }
                Text(
                    text = "${formatSizeReadable(file.length())} · 端侧直编安装包",
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.micro
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            V5Button(
                text = "本机安装",
                onClick = onInstall,
                modifier = Modifier.weight(1f)
            )
            V5Button(
                text = "虚拟屏自测",
                primary = false,
                icon = Icons.Rounded.Smartphone,
                onClick = onVirtualVerify,
                modifier = Modifier.weight(1.1f)
            )
            V5IconButton(
                icon = Icons.Rounded.Code,
                containerColor = V5Tokens.Colors.S2,
                size = 38.dp,
                onClick = onOpenIde
            )
        }
    }
}

@Composable
private fun MuseInlineImageGalleryWidget(
    file: File,
    onPreview: () -> Unit,
    onSaveGallery: () -> Unit
) {
    V5SurfaceCard(
        color = V5Tokens.Colors.S1,
        radius = V5Tokens.Radius.lg,
        padding = PaddingValues(8.dp),
        onClick = onPreview,
        modifier = Modifier.fillMaxWidth()
    ) {
        AsyncImage(
            model = file,
            contentDescription = file.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
                .clip(RoundedCornerShape(16.dp))
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(file.name, fontSize = V5Tokens.TypeSize.caption, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(formatSizeReadable(file.length()), fontSize = 11.sp, color = V5Tokens.Colors.TextMuted)
            }
            V5IconButton(
                icon = Icons.Rounded.Download,
                containerColor = V5Tokens.Colors.S2,
                size = 32.dp,
                iconSize = 16.dp,
                onClick = onSaveGallery
            )
        }
    }
}

@Composable
private fun MuseInlineDocumentWidget(
    file: File,
    category: PreviewMediaCategory,
    onPreview: () -> Unit,
    onShare: () -> Unit
) {
    val accent = when (category) {
        PreviewMediaCategory.PDF -> V5Tokens.Colors.Danger
        PreviewMediaCategory.EXCEL -> V5Tokens.Colors.SpaceApk
        PreviewMediaCategory.VIDEO -> V5Tokens.Colors.SpaceMedia
        else -> V5Tokens.Colors.SpaceGit
    }
    val icon = when (category) {
        PreviewMediaCategory.PDF -> Icons.Rounded.PictureAsPdf
        PreviewMediaCategory.EXCEL -> Icons.Rounded.TableChart
        PreviewMediaCategory.VIDEO -> Icons.Rounded.PlayArrow
        else -> Icons.Rounded.Description
    }

    V5SurfaceCard(
        color = V5Tokens.Colors.S1,
        radius = V5Tokens.Radius.lg,
        padding = PaddingValues(14.dp),
        onClick = onPreview,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.13f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(20.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.name,
                    color = V5Tokens.Colors.TextPrimary,
                    fontSize = V5Tokens.TypeSize.body,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${category.badge} · ${formatSizeReadable(file.length())} · 点击阅读",
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.micro
                )
            }
            V5Button(text = "分享", primary = false, onClick = onShare)
        }
    }
}

/**
 * Muse Trust & Guardrail Pause-Point Card.
 */
@Composable
private fun MusePausePointApprovalCard(
    summary: String,
    toolName: String,
    onApproveOnce: () -> Unit,
    onApproveSession: () -> Unit,
    onDeny: () -> Unit
) {
    V5SurfaceCard(
        color = V5Tokens.Colors.S1,
        radius = V5Tokens.Radius.lg,
        selected = true,
        padding = PaddingValues(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(V5Tokens.Colors.WarningSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Shield, null, tint = V5Tokens.Colors.Warning, modifier = Modifier.size(18.dp))
            }
            Column {
                Text("在继续之前，需要你的确认", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.title)
                Text("Muse 已在关键步骤暂停，等待你的许可", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.micro)
            }
        }
        Spacer(Modifier.height(12.dp))
        Surface(
            color = V5Tokens.Colors.S2,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(summary, color = V5Tokens.Colors.TextPrimary, fontSize = V5Tokens.TypeSize.body)
                Text("动作标识：$toolName", fontFamily = FontFamily.Monospace, color = V5Tokens.Colors.TextMuted, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            V5Button(
                text = "允许这一次",
                onClick = onApproveOnce,
                modifier = Modifier.weight(1.1f)
            )
            V5Button(
                text = "本对话信任",
                primary = false,
                onClick = onApproveSession,
                modifier = Modifier.weight(1f)
            )
            V5Button(
                text = "取消",
                danger = true,
                onClick = onDeny,
                modifier = Modifier.weight(0.75f)
            )
        }
    }
}

/**
 * Industry-leading Mobile-First Interactive Ask-User Decision Card.
 * Supports 1~4 stepped questions, single/multi-select, AI recommended badges,
 * optional custom free-text input, 1-tap "Use Recommended", and skip.
 */
@Composable
private fun MuseAskUserDecisionCard(
    request: com.pocketforge.core.runtime.AskUserRequest,
    onSubmit: (com.pocketforge.core.runtime.AskUserResponse) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val questions = request.questions
    if (questions.isEmpty()) return

    var stepIndex by remember(request.requestId) { mutableStateOf(0) }
    val selectedMap = remember(request.requestId) {
        mutableStateMapOf<String, List<String>>()
    }
    val customTextMap = remember(request.requestId) {
        mutableStateMapOf<String, String>()
    }

    val safeIdx = stepIndex.coerceIn(0, questions.lastIndex)
    val currentQ = questions[safeIdx]
    val selectedForCurrent = selectedMap[currentQ.id].orEmpty()
    val customForCurrent = customTextMap[currentQ.id].orEmpty()
    val hasAnsweredCurrent = selectedForCurrent.isNotEmpty() || customForCurrent.isNotBlank()

    fun buildResponse(useRecommendedDefaults: Boolean, cancelled: Boolean): com.pocketforge.core.runtime.AskUserResponse {
        if (cancelled) {
            return com.pocketforge.core.runtime.AskUserResponse(
                requestId = request.requestId,
                cancelled = true
            )
        }
        val answers = questions.map { q ->
            if (useRecommendedDefaults) {
                val rec = q.options.firstOrNull { it.recommended } ?: q.options.firstOrNull()
                com.pocketforge.core.runtime.AskUserAnswerItem(
                    questionId = q.id,
                    question = q.question,
                    selectedOptions = listOfNotNull(rec?.label),
                    customText = ""
                )
            } else {
                val picked = selectedMap[q.id].orEmpty()
                val custom = customTextMap[q.id].orEmpty().trim()
                val fallback = if (picked.isEmpty() && custom.isBlank()) {
                    listOfNotNull((q.options.firstOrNull { it.recommended } ?: q.options.firstOrNull())?.label)
                } else picked
                com.pocketforge.core.runtime.AskUserAnswerItem(
                    questionId = q.id,
                    question = q.question,
                    selectedOptions = fallback,
                    customText = custom
                )
            }
        }
        return com.pocketforge.core.runtime.AskUserResponse(
            requestId = request.requestId,
            cancelled = false,
            usedRecommendedDefaults = useRecommendedDefaults,
            answers = answers
        )
    }

    V5SurfaceCard(
        color = V5Tokens.Colors.S1,
        radius = V5Tokens.Radius.lg,
        selected = true,
        padding = PaddingValues(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = V5Motion.standardSpring())
    ) {
        // Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(V5Tokens.Colors.BrandSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = V5Tokens.Colors.Brand,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = request.title,
                    color = V5Tokens.Colors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = V5Tokens.TypeSize.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (request.contextNote.isNotBlank()) {
                    Text(
                        text = request.contextNote,
                        color = V5Tokens.Colors.TextSecondary,
                        fontSize = V5Tokens.TypeSize.micro,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (questions.size > 1) {
                Surface(
                    color = V5Tokens.Colors.BrandSoft,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = "${safeIdx + 1} / ${questions.size}",
                        color = V5Tokens.Colors.Brand,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                    )
                }
            }
        }

        if (questions.size > 1) {
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { (safeIdx + 1).toFloat() / questions.size.toFloat() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = V5Tokens.Colors.Brand,
                trackColor = V5Tokens.Colors.S2
            )
        }

        Spacer(Modifier.height(12.dp))

        // Question Prompt + Mode Tag
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = currentQ.question,
                color = V5Tokens.Colors.TextPrimary,
                fontSize = V5Tokens.TypeSize.body,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Surface(
                color = V5Tokens.Colors.S2,
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = if (currentQ.multiSelect) "可多选" else "单选",
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Tactile Option Cards
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            currentQ.options.forEach { opt ->
                val isSelected = opt.label in selectedForCurrent
                Surface(
                    color = if (isSelected) V5Tokens.Colors.BrandSoft else V5Tokens.Colors.S2,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        width = if (isSelected) 1.4.dp else 0.8.dp,
                        color = if (isSelected) V5Tokens.Colors.Brand else V5Tokens.Colors.CardBorder
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .v5Pressable(hapticOnTap = true) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (currentQ.multiSelect) {
                                val next = selectedForCurrent.toMutableList()
                                if (opt.label in next) next.remove(opt.label) else next.add(opt.label)
                                selectedMap[currentQ.id] = next
                            } else {
                                selectedMap[currentQ.id] = listOf(opt.label)
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Selection Indicator (Radio / Checkbox)
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(if (currentQ.multiSelect) RoundedCornerShape(5.dp) else CircleShape)
                                .background(if (isSelected) V5Tokens.Colors.Brand else Color.Transparent)
                                .border(
                                    width = 1.5.dp,
                                    color = if (isSelected) V5Tokens.Colors.Brand else V5Tokens.Colors.TextMuted,
                                    shape = if (currentQ.multiSelect) RoundedCornerShape(5.dp) else CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = opt.label,
                                    color = V5Tokens.Colors.TextPrimary,
                                    fontSize = V5Tokens.TypeSize.body,
                                    fontWeight = if (isSelected || opt.recommended) FontWeight.SemiBold else FontWeight.Medium
                                )
                                if (opt.recommended) {
                                    Surface(
                                        color = V5Tokens.Colors.Success.copy(alpha = 0.16f),
                                        shape = RoundedCornerShape(999.dp)
                                    ) {
                                        Text(
                                            text = "推荐",
                                            color = V5Tokens.Colors.Success,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                            if (opt.description.isNotBlank()) {
                                Text(
                                    text = opt.description,
                                    color = V5Tokens.Colors.TextSecondary,
                                    fontSize = V5Tokens.TypeSize.micro,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // Optional Free-Text Custom Input
        if (currentQ.allowCustomInput) {
            Spacer(Modifier.height(10.dp))
            Surface(
                color = V5Tokens.Colors.S2,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                BasicTextField(
                    value = customForCurrent,
                    onValueChange = { customTextMap[currentQ.id] = it },
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = V5Tokens.Colors.TextPrimary,
                        fontSize = V5Tokens.TypeSize.caption
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    decorationBox = { inner ->
                        if (customForCurrent.isEmpty()) {
                            Text(
                                text = "其他要求或补充说明（可选）...",
                                color = V5Tokens.Colors.TextMuted,
                                fontSize = V5Tokens.TypeSize.caption
                            )
                        }
                        inner()
                    }
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Action Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (safeIdx > 0) {
                V5Button(
                    text = "上一题",
                    primary = false,
                    onClick = { stepIndex = (safeIdx - 1).coerceAtLeast(0) },
                    modifier = Modifier.weight(0.85f)
                )
            } else {
                V5Button(
                    text = "按推荐继续",
                    primary = false,
                    onClick = { onSubmit(buildResponse(useRecommendedDefaults = true, cancelled = false)) },
                    modifier = Modifier.weight(1f)
                )
            }

            if (safeIdx < questions.lastIndex) {
                V5Button(
                    text = "下一题 (${safeIdx + 2}/${questions.size})",
                    onClick = { stepIndex = safeIdx + 1 },
                    modifier = Modifier.weight(1.2f)
                )
            } else {
                V5Button(
                    text = if (hasAnsweredCurrent) "确认并继续" else "按默认继续",
                    onClick = { onSubmit(buildResponse(useRecommendedDefaults = false, cancelled = false)) },
                    modifier = Modifier.weight(1.2f)
                )
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Text(
                text = "跳过本次提问",
                color = V5Tokens.Colors.TextMuted,
                fontSize = 11.sp,
                modifier = Modifier
                    .v5Pressable { onSubmit(buildResponse(useRecommendedDefaults = false, cancelled = true)) }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
    }
}

/**
 * Floating Muse Pill Composer Dock.
 */
@Composable
private fun MuseComposerDock(
    inputText: String,
    onInputChange: (String) -> Unit,
    isBusy: Boolean,
    pendingPrompts: List<PendingPrompt>,
    queuePaused: Boolean,
    onRemoveQueued: (String) -> Unit,
    onRunQueued: (String) -> Unit,
    onResumeQueue: () -> Unit,
    plusTrayExpanded: Boolean,
    onTogglePlusTray: () -> Unit,
    attachments: List<com.pocketforge.core.common.AttachmentItem>,
    onRemoveAttachment: (String) -> Unit,
    onPickImage: () -> Unit,
    onPickFile: () -> Unit,
    onOpenSpaces: () -> Unit,
    onOpenVirtual: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Expandable `+` Tray
        AnimatedVisibility(
            visible = plusTrayExpanded,
            enter = expandVertically(V5Motion.standardSpring()) + fadeIn(),
            exit = shrinkVertically(V5Motion.standardSpring()) + fadeOut()
        ) {
            Surface(
                color = V5Tokens.Colors.S1,
                shape = RoundedCornerShape(V5Tokens.Radius.xl),
                shadowElevation = if (V5Tokens.isDark) 4.dp else 10.dp,
                border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp, horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceAround
                ) {
                    ComposerTrayAction(Icons.Rounded.Image, "发图片", V5Tokens.Colors.SpaceMedia, onPickImage)
                    ComposerTrayAction(Icons.Rounded.Description, "发文件", V5Tokens.Colors.SpaceGit, onPickFile)
                    ComposerTrayAction(Icons.Rounded.AutoAwesome, "建空间", V5Tokens.Colors.Brand, onOpenSpaces)
                    ComposerTrayAction(Icons.Rounded.GridView, "作品库", V5Tokens.Colors.SpaceApk, onOpenVirtual)
                }
            }
        }

        // Queued follow-up tasks: sending while busy appends here instead of cancelling the run.
        if (pendingPrompts.isNotEmpty()) {
            Surface(
                color = V5Tokens.Colors.S1,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    0.8.dp,
                    if (queuePaused) V5Tokens.Colors.Warning else V5Tokens.Colors.BrandBorder
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (queuePaused) {
                                "已暂停 · ${pendingPrompts.size} 条待执行"
                            } else {
                                "排队中 · ${pendingPrompts.size} 条 · 点击插入并打断"
                            },
                            color = if (queuePaused) V5Tokens.Colors.Warning else V5Tokens.Colors.TextPrimary,
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (queuePaused) {
                            V5Button(
                                text = "继续队列",
                                onClick = onResumeQueue
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        pendingPrompts.forEach { item ->
                            Surface(
                                color = V5Tokens.Colors.S2,
                                shape = RoundedCornerShape(V5Tokens.Radius.pill),
                                border = BorderStroke(0.7.dp, V5Tokens.Colors.CardBorder),
                                modifier = Modifier.v5Pressable { onRunQueued(item.id) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.ArrowUpward,
                                        contentDescription = "插入并打断当前任务",
                                        tint = V5Tokens.Colors.Brand,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = item.prompt.take(28),
                                        color = V5Tokens.Colors.TextPrimary,
                                        fontSize = V5Tokens.TypeSize.micro,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    V5IconButton(
                                        icon = Icons.Rounded.Close,
                                        size = 20.dp,
                                        iconSize = 12.dp,
                                        onClick = { onRemoveQueued(item.id) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Pending Attachments
        if (attachments.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                attachments.forEach { att ->
                    Surface(
                        color = V5Tokens.Colors.S1,
                        shape = RoundedCornerShape(V5Tokens.Radius.pill),
                        border = BorderStroke(0.8.dp, V5Tokens.Colors.CardBorder)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(att.name.take(18), fontSize = V5Tokens.TypeSize.micro, color = V5Tokens.Colors.TextPrimary)
                            V5IconButton(
                                icon = Icons.Rounded.Close,
                                size = 18.dp,
                                iconSize = 12.dp,
                                onClick = { onRemoveAttachment(att.id) }
                            )
                        }
                    }
                }
            }
        }

        // Tactile Pill Input Bar
        Surface(
            color = V5Tokens.Colors.S1,
            shape = RoundedCornerShape(28.dp),
            shadowElevation = if (V5Tokens.isDark) 4.dp else 8.dp,
            border = BorderStroke(0.9.dp, V5Tokens.Colors.CardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val plusRotation by animateFloatAsState(
                    targetValue = if (plusTrayExpanded) 45f else 0f,
                    animationSpec = V5Motion.snappyFloatSpring,
                    label = "plusRot"
                )
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(V5Tokens.Colors.S2)
                        .graphicsLayer { rotationZ = plusRotation }
                        .v5Pressable(onClick = onTogglePlusTray),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "更多", tint = V5Tokens.Colors.TextPrimary, modifier = Modifier.size(20.dp))
                }

                Box(modifier = Modifier.weight(1f).padding(vertical = 6.dp)) {
                    if (inputText.isEmpty()) {
                        Text(
                            text = "像发消息一样告诉 Muse...",
                            color = V5Tokens.Colors.TextMuted,
                            fontSize = V5Tokens.TypeSize.body
                        )
                    }
                    BasicTextField(
                        value = inputText,
                        onValueChange = onInputChange,
                        textStyle = TextStyle(
                            color = V5Tokens.Colors.TextPrimary,
                            fontSize = V5Tokens.TypeSize.body,
                            lineHeight = 21.sp
                        ),
                        cursorBrush = SolidColor(V5Tokens.Colors.Brand),
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Send / enqueue while running, plus an explicit Stop control.
                val canSend = inputText.isNotBlank() || attachments.isNotEmpty()
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isBusy) {
                        if (canSend) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(V5Tokens.Colors.Ink)
                                    .v5Pressable(hapticOnTap = true, onClick = onSend),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Rounded.ArrowUpward,
                                    contentDescription = "加入队列",
                                    tint = V5Tokens.Colors.OnInk,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(V5Tokens.Colors.DangerSoft)
                                .v5Pressable(hapticOnTap = true, onClick = onStop),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = "停止", tint = V5Tokens.Colors.Danger, modifier = Modifier.size(18.dp))
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(if (canSend) V5Tokens.Colors.Ink else V5Tokens.Colors.S2)
                                .v5Pressable(enabled = canSend, hapticOnTap = true, onClick = onSend),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.ArrowUpward,
                                contentDescription = "发送",
                                tint = if (canSend) V5Tokens.Colors.OnInk else V5Tokens.Colors.TextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TurnContextMenu(
    expanded: Boolean,
    pinned: Boolean,
    excluded: Boolean,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onReact: (String) -> Unit,
    onTogglePin: () -> Unit,
    onToggleExclude: () -> Unit,
    onFork: () -> Unit,
    onRewind: () -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = V5Tokens.Colors.S1
    ) {
        DropdownMenuItem(
            text = { Text("标记「灵感收藏」", fontSize = V5Tokens.TypeSize.body) },
            onClick = { onDismiss(); onReact("灵感收藏") }
        )
        DropdownMenuItem(
            text = { Text("复制文字", fontSize = V5Tokens.TypeSize.body) },
            onClick = { onDismiss(); onCopy() }
        )
        DropdownMenuItem(
            text = { Text(if (pinned) "取消记忆锁定" else "锁定在当前记忆", fontSize = V5Tokens.TypeSize.body) },
            onClick = { onDismiss(); onTogglePin() }
        )
        DropdownMenuItem(
            text = { Text(if (excluded) "恢复纳入上下文" else "折叠省流", fontSize = V5Tokens.TypeSize.body) },
            onClick = { onDismiss(); onToggleExclude() }
        )
        DropdownMenuItem(
            text = { Text("从这里开启分支对话", fontSize = V5Tokens.TypeSize.body) },
            onClick = { onDismiss(); onFork() }
        )
        DropdownMenuItem(
            text = { Text("回退到这一步", fontSize = V5Tokens.TypeSize.body) },
            onClick = { onDismiss(); onRewind() }
        )
    }
}

@Composable
private fun ComposerTrayAction(
    icon: ImageVector,
    label: String,
    accent: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.v5Pressable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(accent.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = accent, modifier = Modifier.size(21.dp))
        }
        Text(label, color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.micro)
    }
}

fun spaceAccentFor(cat: MuseSpaceCategory): Color = when (cat) {
    MuseSpaceCategory.APK_FORGE -> V5Tokens.Colors.SpaceApk
    MuseSpaceCategory.GIT_HUB -> V5Tokens.Colors.SpaceGit
    MuseSpaceCategory.MEMORY_GARDEN -> V5Tokens.Colors.SpaceMemory
    MuseSpaceCategory.MEDIA_DESK -> V5Tokens.Colors.SpaceMedia
    MuseSpaceCategory.ARTIFACT_GALLERY -> V5Tokens.Colors.SpaceFiles
    MuseSpaceCategory.CUSTOM_MINI_APP -> V5Tokens.Colors.Brand
}

fun humanizeToolName(rawToolName: String): String {
    val lower = rawToolName.lowercase()
    return when {
        "apk" in lower && ("build" in lower || "compile" in lower || "sign" in lower) -> "编译并签名 Android 应用"
        "apk" in lower || "project" in lower -> "准备 Android 工程文件"
        "virtual" in lower || "phantom" in lower || "gui" in lower -> "在后台虚拟屏执行交互核验"
        "browser" in lower || "web" in lower || "search" in lower -> "查阅网页并提炼关键资料"
        "git" in lower -> "同步本地代码仓库与变更"
        "doc" in lower || "pdf" in lower || "ppt" in lower || "xlsx" in lower -> "排版并导出正式文档"
        "memory" in lower || "graph" in lower || "skill" in lower -> "检索并更新认知记忆"
        "media" in lower || "video" in lower || "ocr" in lower -> "处理音视频与文字识别"
        "file" in lower || "write" in lower || "read" in lower -> "读写工作区文件"
        else -> "执行步骤 · $rawToolName"
    }
}

private fun copyPlainText(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Muse PocketForge", text))
}
