package com.pocketforge.agent.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.design.MuseCompanionAvatar
import com.pocketforge.agent.ui.design.V5ShimmerBar
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.core.common.MuseSpaceRecord

/**
 * Space host.
 *
 * The conversation/execution surface is exactly the normal AgentChatScreen.
 * The Space-only board lives in [SpaceBoardPanel] and is opened from the top bar.
 */
@Composable
fun MuseCustomSpaceMiniApp(
    vm: MainViewModel,
    space: MuseSpaceRecord,
    modifier: Modifier = Modifier
) {
    val loopState by vm.liveLoopState.collectAsState()
    val isBoundSessionReady = loopState.sessionId == space.boundSessionId

    if (!isBoundSessionReady) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(V5Tokens.Colors.Bg),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 360.dp)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                MuseCompanionAvatar(size = 38.dp, isThinking = true)
                Text(
                    text = "正在进入「${space.title}」空间...",
                    color = V5Tokens.Colors.TextPrimary,
                    fontSize = V5Tokens.TypeSize.body,
                    fontWeight = FontWeight.Medium
                )
                V5ShimmerBar(modifier = Modifier.fillMaxWidth(0.72f).height(12.dp))
            }
        }
    } else {
        AgentChatScreen(
            vm = vm,
            modifier = modifier,
            onSendPrompt = { context, prompt ->
                vm.sendPromptInSpace(context, space, prompt)
            }
        )
    }
}
