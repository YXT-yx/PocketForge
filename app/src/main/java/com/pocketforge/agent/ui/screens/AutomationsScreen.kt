package com.pocketforge.agent.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.components.RichMarkdownView
import com.pocketforge.agent.ui.design.V5Button
import com.pocketforge.agent.ui.design.V5IconButton
import com.pocketforge.agent.ui.design.V5SegmentedControl
import com.pocketforge.agent.ui.design.V5SurfaceCard
import com.pocketforge.agent.ui.design.V5Tag
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.core.runtime.AutomationRule
import com.pocketforge.core.runtime.AutomationRuleStore
import com.pocketforge.core.runtime.AutomationTemplates
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Scheduled Automations Screen backed by Android WorkManager.
 * Allows creating recurring background Agent tasks, 1-tap templates,
 * immediate dry-run testing, and viewing last run summaries.
 */
@Composable
fun AutomationsScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val rules by vm.automationRulesFlow.collectAsState()

    var newName by rememberSaveable { mutableStateOf("") }
    var newPrompt by rememberSaveable { mutableStateOf("") }
    // 0=每1小时, 1=每6小时, 2=每12小时, 3=每天08:30
    var schedulePresetIdx by rememberSaveable { mutableIntStateOf(3) }
    var viewingRule by remember { mutableStateOf<AutomationRule?>(null) }

    val enabledCount = rules.count { it.enabled }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(V5Tokens.Colors.Bg)
    ) {
        // Header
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
                    text = "定时自动化任务",
                    color = V5Tokens.Colors.TextPrimary,
                    fontSize = V5Tokens.TypeSize.title,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "运行中 $enabledCount / ${rules.size} 条 · 后台 WorkManager 持久排程并推送通知",
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.caption
                )
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(V5Tokens.Space.md),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Section 1: Create Custom Rule
            item {
                V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(14.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "新建定时任务",
                            color = V5Tokens.Colors.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = V5Tokens.TypeSize.body
                        )
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text("任务名称（如：每日 AI 早报）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newPrompt,
                            onValueChange = { newPrompt = it },
                            label = { Text("定时执行的指令 Prompt") },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        V5SegmentedControl(
                            items = listOf("每1h", "每6h", "每12h", "每天8:30"),
                            selectedIndex = schedulePresetIdx,
                            onSelect = { schedulePresetIdx = it },
                            modifier = Modifier.fillMaxWidth()
                        )
                        V5Button(
                            text = "创建并启用定时排程",
                            icon = Icons.Rounded.Add,
                            enabled = newPrompt.isNotBlank(),
                            onClick = {
                                val (intervalMin, useDaily, hour, minute) = when (schedulePresetIdx) {
                                    0 -> listOf(60L, false, 8, 30)
                                    1 -> listOf(360L, false, 8, 30)
                                    2 -> listOf(720L, false, 8, 30)
                                    else -> listOf(1440L, true, 8, 30)
                                }
                                vm.addAutomationRule(
                                    context = context,
                                    name = newName.ifBlank { "定时任务" },
                                    prompt = newPrompt,
                                    intervalMinutes = intervalMin as Long,
                                    useDailyTime = useDaily as Boolean,
                                    dailyHour = hour as Int,
                                    dailyMinute = minute as Int
                                )
                                newName = ""
                                newPrompt = ""
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // Section 2: Quick 1-Tap Templates
            item {
                Text(
                    text = "一键添加常用自动化模板",
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.caption,
                    fontWeight = FontWeight.SemiBold
                )
            }
            items(AutomationTemplates.presets, key = { it.id }) { tpl ->
                V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = V5Tokens.Colors.Brand,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tpl.name,
                                color = V5Tokens.Colors.TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = V5Tokens.TypeSize.body
                            )
                            Text(
                                text = tpl.summary,
                                color = V5Tokens.Colors.TextSecondary,
                                fontSize = V5Tokens.TypeSize.caption
                            )
                        }
                        V5Button(
                            text = "添加",
                            primary = false,
                            onClick = {
                                vm.addAutomationRule(
                                    context = context,
                                    name = tpl.name,
                                    prompt = tpl.prompt,
                                    intervalMinutes = tpl.intervalMinutes,
                                    useDailyTime = tpl.useDailyTime,
                                    dailyHour = tpl.dailyHour,
                                    dailyMinute = tpl.dailyMinute
                                )
                            }
                        )
                    }
                }
            }

            // Section 3: Active Scheduled Rules
            item {
                Text(
                    text = "我的定时任务 (${rules.size})",
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.caption,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (rules.isEmpty()) {
                item {
                    V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(16.dp)) {
                        Text(
                            text = "还没有定时自动化任务。可以从上方一键添加模板，或自定义一条周期指令，完成后自动推送通知并写入长期记忆。",
                            color = V5Tokens.Colors.TextSecondary,
                            fontSize = V5Tokens.TypeSize.caption
                        )
                    }
                }
            } else {
                items(rules, key = { it.id }) { rule ->
                    val scheduleLabel = AutomationRuleStore.formatScheduleLabel(rule)
                    val lastRunLabel = if (rule.lastRunAtMs > 0L) {
                        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(rule.lastRunAtMs))
                    } else "尚未运行"

                    V5SurfaceCard(color = V5Tokens.Colors.S1, padding = PaddingValues(14.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = rule.name,
                                    color = V5Tokens.Colors.TextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = V5Tokens.TypeSize.body,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                V5Tag(
                                    text = scheduleLabel,
                                    color = V5Tokens.Colors.Brand,
                                    containerColor = V5Tokens.Colors.BrandSoft
                                )
                                Switch(
                                    checked = rule.enabled,
                                    onCheckedChange = { vm.toggleAutomationRule(context, rule.id, it) }
                                )
                            }
                            Text(
                                text = rule.prompt,
                                color = V5Tokens.Colors.TextSecondary,
                                fontSize = V5Tokens.TypeSize.caption,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "状态：${rule.lastStatus} · 上次：$lastRunLabel · 累计 ${rule.runCount} 次",
                                color = V5Tokens.Colors.TextSecondary,
                                fontSize = V5Tokens.TypeSize.caption
                            )
                            if (rule.lastResultPreview.isNotBlank()) {
                                V5SurfaceCard(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewingRule = rule },
                                    color = V5Tokens.Colors.S2,
                                    padding = PaddingValues(10.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            text = rule.lastResultPreview,
                                            color = V5Tokens.Colors.TextPrimary,
                                            fontSize = V5Tokens.TypeSize.caption,
                                            maxLines = 6,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "点击展开全文 (${rule.lastResultPreview.length} 字)",
                                                color = V5Tokens.Colors.Brand,
                                                fontSize = V5Tokens.TypeSize.micro,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Spacer(Modifier.size(4.dp))
                                            Icon(
                                                imageVector = Icons.Rounded.OpenInFull,
                                                contentDescription = "展开全文",
                                                tint = V5Tokens.Colors.Brand,
                                                modifier = Modifier.size(13.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (rule.lastResultPreview.isNotBlank()) {
                                    V5Button(
                                        text = "查看全文",
                                        icon = Icons.Rounded.OpenInFull,
                                        primary = false,
                                        onClick = { viewingRule = rule }
                                    )
                                    Spacer(Modifier.size(8.dp))
                                }
                                V5Button(
                                    text = "立即试跑",
                                    icon = Icons.Rounded.PlayArrow,
                                    primary = false,
                                    onClick = { vm.runAutomationRuleNow(context, rule.id) }
                                )
                                Spacer(Modifier.size(8.dp))
                                V5IconButton(
                                    icon = Icons.Rounded.DeleteOutline,
                                    tint = V5Tokens.Colors.Danger,
                                    contentDescription = "删除定时任务",
                                    onClick = { vm.deleteAutomationRule(context, rule.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    viewingRule?.let { rule ->
        val runTimeLabel = if (rule.lastRunAtMs > 0L) {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(rule.lastRunAtMs))
        } else "尚未运行"
        Dialog(
            onDismissRequest = { viewingRule = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            V5SurfaceCard(
                modifier = Modifier
                    .fillMaxWidth(0.94f)
                    .fillMaxHeight(0.84f),
                color = V5Tokens.Colors.S1,
                padding = PaddingValues(16.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = rule.name,
                                color = V5Tokens.Colors.TextPrimary,
                                fontSize = V5Tokens.TypeSize.title,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${rule.lastStatus} · $runTimeLabel · ${rule.lastResultPreview.length} 字",
                                color = V5Tokens.Colors.TextSecondary,
                                fontSize = V5Tokens.TypeSize.micro
                            )
                        }
                        V5IconButton(
                            icon = Icons.Rounded.ContentCopy,
                            contentDescription = "复制全文",
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText(rule.name, rule.lastResultPreview))
                                Toast.makeText(context, "已复制完整内容", Toast.LENGTH_SHORT).show()
                            }
                        )
                        V5IconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            onClick = { viewingRule = null }
                        )
                    }
                    HorizontalDivider(color = V5Tokens.Colors.CardBorder)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                    ) {
                        SelectionContainer {
                            RichMarkdownView(
                                markdown = rule.lastResultPreview,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }
}
