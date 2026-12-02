package com.pocketforge.agent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.components.RichMarkdownView
import com.pocketforge.agent.ui.components.SegmentedTabRow
import com.pocketforge.agent.ui.components.StatusPill
import com.pocketforge.agent.ui.components.StudioGhostButton
import com.pocketforge.agent.ui.components.StudioPanel
import com.pocketforge.agent.ui.components.StudioPrimaryButton
import com.pocketforge.agent.ui.design.V5SegmentedControl
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.agent.ui.theme.StudioColors

@Composable
fun GitHubHubScreen(
    vm: MainViewModel,
    modifier: Modifier = Modifier,
    embeddedInSpace: Boolean = false,
    onBack: (() -> Unit)? = null
) {
    val localRepos by vm.localRepos.collectAsState()
    val consoleOut by vm.gitConsoleOutput.collectAsState()

    var subTab by rememberSaveable { mutableIntStateOf(0) }
    var searchQuery by rememberSaveable { mutableStateOf("mobile agent kotlin") }
    var repoName by rememberSaveable { mutableStateOf("pocketforge-plugin") }
    var cloneUrl by rememberSaveable { mutableStateOf("") }
    var commitMessage by rememberSaveable { mutableStateOf("feat: update from PocketForge Studio") }

    Column(modifier = modifier.fillMaxSize().background(StudioColors.BgCanvas)) {
        if (embeddedInSpace) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = V5Tokens.Space.lg, vertical = V5Tokens.Space.sm)
            ) {
                V5SegmentedControl(
                    items = listOf("开源检索", "克隆与建仓", "提交与 Diff"),
                    selectedIndex = subTab,
                    onSelect = { subTab = it }
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .background(StudioColors.BgRail)
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onBack != null) {
                        StudioGhostButton("← 返回", onClick = onBack)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text("GitHub & JGit 研发中心", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = StudioColors.TextPrimary)
                    Spacer(Modifier.width(10.dp))
                    StatusPill("本地 ${localRepos.size} 仓", StudioColors.AccentCyan)
                }
                SegmentedTabRow(
                    tabs = listOf("开源检索", "克隆/建仓", "提交/Diff"),
                    selectedIndex = subTab,
                    onSelect = { subTab = it }
                )
            }
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(StudioColors.BorderSubtle))
        }

        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
            val isWide = maxWidth >= 720.dp

            val controlCard: @Composable (Modifier) -> Unit = { mod ->
                StudioPanel(modifier = mod) {
                    when (subTab) {
                        0 -> {
                            Text("GitHub 实时趋势与源码检索", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Spacer(Modifier.height(6.dp))
                            Text("按 Star 热度检索全球开源工程并一键复制 Clone 地址。", fontSize = 12.sp, color = StudioColors.TextSecondary)
                            Spacer(Modifier.height(12.dp))
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                label = { Text("搜索关键词 (支持 language:kotlin 等语法)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(12.dp))
                            StudioPrimaryButton(
                                text = "检索 GitHub 仓库",
                                icon = Icons.Default.Search,
                                onClick = { vm.searchGitHubRepos(searchQuery) }
                            )
                        }
                        1 -> {
                            Text("纯端侧 Eclipse JGit 仓库引擎", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Spacer(Modifier.height(6.dp))
                            Text("无需系统 git 二进制，直接在应用沙箱内初始化或克隆远端仓库。", fontSize = 12.sp, color = StudioColors.TextSecondary)
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                value = repoName,
                                onValueChange = { repoName = it },
                                label = { Text("本地目录名") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = cloneUrl,
                                onValueChange = { cloneUrl = it },
                                label = { Text("HTTPS Clone URL (留空则执行 git init)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(12.dp))
                            StudioPrimaryButton(
                                text = if (cloneUrl.isBlank()) "初始化本地 Git 仓库" else "克隆远程 GitHub 仓库",
                                icon = Icons.Default.Folder,
                                onClick = { vm.cloneOrInitRepo(repoName, cloneUrl) }
                            )
                        }
                        else -> {
                            Text("分支审查、Unified Diff 与远端推送", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Spacer(Modifier.height(10.dp))
                            if (localRepos.isEmpty()) {
                                Text("当前尚无本地仓库，请先切换到「JGit 克隆/建仓」创建。", fontSize = 12.sp, color = StudioColors.TextSecondary)
                            } else {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    localRepos.forEach { repo ->
                                        Surface(
                                            onClick = { vm.inspectRepoDiff(repo) },
                                            color = StudioColors.BgElevated,
                                            shape = RoundedCornerShape(8.dp)
                                        ) {
                                            Text(
                                                repo.name,
                                                fontSize = 12.sp,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(12.dp))
                                OutlinedTextField(
                                    value = commitMessage,
                                    onValueChange = { commitMessage = it },
                                    label = { Text("Commit 提交说明") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    StudioGhostButton(
                                        text = "本地 Commit",
                                        onClick = { localRepos.firstOrNull()?.let { vm.commitRepo(it, commitMessage, false) } }
                                    )
                                    StudioPrimaryButton(
                                        text = "Commit & Push 远端",
                                        icon = Icons.Default.CloudUpload,
                                        accent = StudioColors.AccentEmerald,
                                        onClick = { localRepos.firstOrNull()?.let { vm.commitRepo(it, commitMessage, true) } }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val outputPanel: @Composable (Modifier) -> Unit = { mod ->
                StudioPanel(
                    containerColor = StudioColors.BgTerminal,
                    modifier = mod
                ) {
                    Text("VCS 实时输出与 Diff 审查视图", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = StudioColors.AccentCyan)
                    Spacer(Modifier.height(10.dp))
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        RichMarkdownView(consoleOut)
                    }
                }
            }

            if (isWide) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxSize()) {
                    controlCard(Modifier.width(360.dp).fillMaxHeight())
                    outputPanel(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
                    controlCard(Modifier.fillMaxWidth())
                    outputPanel(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}
