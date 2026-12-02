package com.pocketforge.agent.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.design.V5Button
import com.pocketforge.agent.ui.design.V5IconButton
import com.pocketforge.agent.ui.design.V5SurfaceCard
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.agent.ui.design.v5Pressable
import com.pocketforge.core.common.MuseSpaceRecord

/**
 * Space-only workspace board.
 *
 * The Space chat/execution area reuses AgentChatScreen unchanged. This panel
 * holds the pieces a normal session does not have: goal, checklist, quick
 * actions, notes and progress.
 */
@Composable
fun SpaceBoardPanel(
    vm: MainViewModel,
    space: MuseSpaceRecord,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val done = space.checklist.count { it.done }
    val total = space.checklist.size
    val progress = if (total == 0) 0f else done.toFloat() / total.toFloat()

    var addingCheck by rememberSaveable(space.id) { mutableStateOf(false) }
    var newCheckText by rememberSaveable(space.id) { mutableStateOf("") }
    var notes by rememberSaveable(space.id) { mutableStateOf(space.notes) }

    androidx.compose.material3.Surface(
        color = V5Tokens.Colors.Bg,
        modifier = modifier.fillMaxHeight(),
        shadowElevation = 18.dp
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .background(V5Tokens.Colors.Brand, CircleShape)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "空间看板",
                        fontSize = V5Tokens.TypeSize.title,
                        fontWeight = FontWeight.SemiBold,
                        color = V5Tokens.Colors.TextPrimary
                    )
                    Text(
                        text = space.title,
                        fontSize = V5Tokens.TypeSize.micro,
                        color = V5Tokens.Colors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                V5IconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "关闭看板",
                    size = 32.dp,
                    iconSize = 17.dp,
                    onClick = onClose
                )
            }
            HorizontalDivider(thickness = 0.6.dp, color = V5Tokens.Colors.Divider)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Progress
                V5SurfaceCard(
                    color = V5Tokens.Colors.S1,
                    radius = V5Tokens.Radius.lg,
                    padding = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "空间进度",
                            fontSize = V5Tokens.TypeSize.caption,
                            color = V5Tokens.Colors.TextSecondary
                        )
                        Text(
                            text = if (total == 0) "未设置清单" else "$done / $total",
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold,
                            color = V5Tokens.Colors.Brand
                        )
                    }
                    Spacer(Modifier.height(9.dp))
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0.02f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                        color = V5Tokens.Colors.Brand,
                        trackColor = V5Tokens.Colors.S2
                    )
                }

                // Goal
                V5SurfaceCard(
                    color = V5Tokens.Colors.S1,
                    radius = V5Tokens.Radius.lg,
                    padding = PaddingValues(14.dp)
                ) {
                    Text(
                        text = "空间目标",
                        fontSize = V5Tokens.TypeSize.caption,
                        fontWeight = FontWeight.SemiBold,
                        color = V5Tokens.Colors.TextPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = space.systemGoal.ifBlank { "尚未设置空间目标" },
                        fontSize = V5Tokens.TypeSize.caption,
                        color = if (space.systemGoal.isBlank()) V5Tokens.Colors.TextMuted else V5Tokens.Colors.TextSecondary
                    )
                }

                // Checklist
                V5SurfaceCard(
                    color = V5Tokens.Colors.S1,
                    radius = V5Tokens.Radius.lg,
                    padding = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "追踪清单",
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold,
                            color = V5Tokens.Colors.TextPrimary
                        )
                        V5IconButton(
                            icon = if (addingCheck) Icons.Rounded.Close else Icons.Rounded.Add,
                            contentDescription = if (addingCheck) "取消添加" else "添加事项",
                            size = 28.dp,
                            iconSize = 15.dp,
                            onClick = { addingCheck = !addingCheck }
                        )
                    }

                    if (addingCheck) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = newCheckText,
                                onValueChange = { newCheckText = it },
                                placeholder = {
                                    Text(
                                        "输入新的追踪事项...",
                                        fontSize = V5Tokens.TypeSize.caption,
                                        color = V5Tokens.Colors.TextMuted
                                    )
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            )
                            V5Button(
                                text = "添加",
                                enabled = newCheckText.isNotBlank(),
                                onClick = {
                                    vm.addSpaceCheckItem(space.id, newCheckText)
                                    newCheckText = ""
                                    addingCheck = false
                                }
                            )
                        }
                    }

                    if (space.checklist.isEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "还没有追踪事项，点击 + 添加。",
                            fontSize = V5Tokens.TypeSize.micro,
                            color = V5Tokens.Colors.TextMuted
                        )
                    } else {
                        Spacer(Modifier.height(6.dp))
                        space.checklist.forEachIndexed { idx, item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .v5Pressable { vm.toggleSpaceCheckItem(space.id, item.id) }
                                    .padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp)
                            ) {
                                Icon(
                                    imageVector = if (item.done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                    contentDescription = null,
                                    tint = if (item.done) V5Tokens.Colors.Brand else V5Tokens.Colors.TextMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = item.text,
                                    fontSize = V5Tokens.TypeSize.caption,
                                    color = if (item.done) V5Tokens.Colors.TextMuted else V5Tokens.Colors.TextPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .v5Pressable { vm.removeSpaceCheckItem(space.id, item.id) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "删除事项",
                                        tint = V5Tokens.Colors.TextMuted,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                            if (idx < space.checklist.lastIndex) {
                                HorizontalDivider(thickness = 0.5.dp, color = V5Tokens.Colors.Divider)
                            }
                        }
                    }
                }

                // Quick actions
                if (space.quickActions.isNotEmpty()) {
                    V5SurfaceCard(
                        color = V5Tokens.Colors.S1,
                        radius = V5Tokens.Radius.lg,
                        padding = PaddingValues(14.dp)
                    ) {
                        Text(
                            text = "快捷动作",
                            fontSize = V5Tokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold,
                            color = V5Tokens.Colors.TextPrimary
                        )
                        Spacer(Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            space.quickActions.forEach { action ->
                                V5Button(
                                    text = action.label,
                                    primary = false,
                                    onClick = {
                                        vm.sendPromptInSpace(context, space, action.prompt)
                                        onClose()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                // Notes / constraints
                V5SurfaceCard(
                    color = V5Tokens.Colors.S1,
                    radius = V5Tokens.Radius.lg,
                    padding = PaddingValues(14.dp)
                ) {
                    Text(
                        text = "空间便签与约束",
                        fontSize = V5Tokens.TypeSize.caption,
                        fontWeight = FontWeight.SemiBold,
                        color = V5Tokens.Colors.TextPrimary
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = notes,
                        onValueChange = {
                            notes = it
                            vm.updateSpaceNotes(space.id, it)
                        },
                        placeholder = {
                            Text(
                                "记录长期约束、包名、签名、设备信息...",
                                fontSize = V5Tokens.TypeSize.caption,
                                color = V5Tokens.Colors.TextMuted
                            )
                        },
                        minLines = 3,
                        maxLines = 8,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
