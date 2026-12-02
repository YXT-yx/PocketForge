package com.pocketforge.agent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.components.SegmentedTabRow
import com.pocketforge.agent.ui.components.StatusPill
import com.pocketforge.agent.ui.components.StudioGhostButton
import com.pocketforge.agent.ui.components.StudioPanel
import com.pocketforge.agent.ui.components.StudioPrimaryButton
import com.pocketforge.agent.ui.components.highlightSyntaxCode
import com.pocketforge.agent.ui.theme.StudioColors
import java.io.File

/**
 * PocketForge APK Studio V2 — Split-Pane Mobile Android IDE with Syntax Coloring,
 * Line Number Gutter, 5-Stage Pipeline Stepper, and Real-Time Crash Probe Console.
 */
@Composable
fun ApkStudioScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val projects by vm.apkProjects.collectAsState()
    val projectFiles by vm.activeProjectFiles.collectAsState()
    val editingFile by vm.editingFile.collectAsState()
    val editingContent by vm.editingContent.collectAsState()
    val isBuilding by vm.isBuildingApk.collectAsState()
    val buildResult by vm.latestApkBuildResult.collectAsState()
    val buildLogs by vm.buildLogs.collectAsState()
    val crashes by vm.crashEvents.collectAsState()

    var selectedProjIndex by remember { mutableIntStateOf(0) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var portraitSubTab by rememberSaveable { mutableIntStateOf(0) }

    val activeProject = projects.getOrNull(selectedProjIndex.coerceIn(0, maxOf(0, projects.size - 1)))

    Column(modifier = modifier.fillMaxSize().background(StudioColors.BgCanvas)) {
        // 1. Compact IDE Top Action Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .background(StudioColors.BgRail)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StudioGhostButton(
                text = "← 返回",
                onClick = { vm.openFullscreenSub(com.pocketforge.agent.ui.FullscreenSubScreen.NONE) }
            )
            Spacer(Modifier.width(10.dp))
            Text(
                "APK 端侧编译 IDE",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = StudioColors.TextPrimary
            )
            Spacer(Modifier.width(12.dp))

            // Project Switcher Pills
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                projects.forEachIndexed { idx, proj ->
                    val selected = idx == selectedProjIndex
                    Surface(
                        onClick = {
                            selectedProjIndex = idx
                            vm.loadProjectFiles(proj)
                        },
                        color = if (selected) StudioColors.BgElevated else StudioColors.BgSurface,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(
                            1.dp,
                            if (selected) StudioColors.AccentCyan else StudioColors.BorderSubtle
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Folder,
                                null,
                                tint = if (selected) StudioColors.AccentCyan else StudioColors.TextMuted,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                proj.name,
                                fontSize = 12.sp,
                                color = if (selected) StudioColors.TextPrimary else StudioColors.TextSecondary
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(8.dp))
            StudioGhostButton(
                text = "新建",
                icon = Icons.Default.Add,
                onClick = { showCreateDialog = true }
            )
            Spacer(Modifier.width(6.dp))
            StudioGhostButton(
                text = "保存",
                icon = Icons.Default.Save,
                onClick = { vm.saveEditorFile() }
            )
            Spacer(Modifier.width(8.dp))
            StudioPrimaryButton(
                text = if (isBuilding) "编译中..." else "编译签名",
                icon = Icons.Default.PlayArrow,
                enabled = !isBuilding && activeProject != null,
                onClick = { activeProject?.let { vm.buildAndSignProject(it) } }
            )
            Spacer(Modifier.width(6.dp))
            StudioPrimaryButton(
                text = "虚拟屏压测",
                accent = StudioColors.AccentEmerald,
                enabled = !isBuilding && activeProject != null,
                onClick = { activeProject?.let { vm.buildAndSignProject(it, andLaunchInVirtualScreen = true) } }
            )

            val signedPath = buildResult?.signedApkPath
            val builtPkg = buildResult?.packageName.orEmpty()
            if (buildResult?.success == true && signedPath != null) {
                Spacer(Modifier.width(8.dp))
                StudioPrimaryButton(
                    text = "安装验收",
                    icon = Icons.Default.InstallMobile,
                    accent = StudioColors.AccentEmerald,
                    onClick = { vm.installBuiltApk(signedPath, builtPkg) }
                )
            }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(StudioColors.BorderSubtle))

        if (isBuilding) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = StudioColors.AccentCyan,
                trackColor = StudioColors.BgRail
            )
        }

        // 2. Adaptive Split-Pane IDE Workspace
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val isWide = maxWidth >= 720.dp

            if (isWide) {
                Row(modifier = Modifier.fillMaxSize()) {
                    // Left File Tree & Pipeline Sidebar (230.dp)
                    Column(
                        modifier = Modifier
                            .width(230.dp)
                            .fillMaxHeight()
                            .background(StudioColors.BgRail)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("工程源码树", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextMuted)
                        Column(
                            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            projectFiles.forEach { file ->
                                FileTreeItem(
                                    file = file,
                                    isSelected = editingFile?.absolutePath == file.absolutePath,
                                    onClick = { vm.openFileInEditor(file) }
                                )
                            }
                        }

                        // 5-Stage Pipeline Status Card
                        PipelineStageChecklist(
                            completedStages = buildResult?.stagesCompleted.orEmpty(),
                            durationMs = buildResult?.durationMs ?: 0L
                        )
                    }

                    Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(StudioColors.BorderSubtle))

                    // Right Main Code Editor + Bottom Terminal Dock
                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        SyntaxLineNumberEditor(
                            fileName = editingFile?.name ?: "未选择文件",
                            code = editingContent,
                            onCodeChange = { vm.updateEditorContent(it) },
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(StudioColors.BorderSubtle))
                        IdeTerminalDock(
                            buildLogs = buildLogs,
                            summary = buildResult?.summaryReport,
                            isSuccess = buildResult?.success,
                            crashes = crashes.map { "[${it.packageName}] ${it.stackTrace}" },
                            modifier = Modifier.fillMaxWidth().height(165.dp)
                        )
                    }
                }
            } else {
                // Portrait Mode: Clean Segmented IDE Tabs
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SegmentedTabRow(
                            tabs = listOf("源码编辑器", "流水线与终端", "崩溃探针"),
                            selectedIndex = portraitSubTab,
                            onSelect = { portraitSubTab = it }
                        )
                    }
                    when (portraitSubTab) {
                        0 -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                projectFiles.forEach { file ->
                                    FileTreeItem(
                                        file = file,
                                        isSelected = editingFile?.absolutePath == file.absolutePath,
                                        onClick = { vm.openFileInEditor(file) }
                                    )
                                }
                            }
                            SyntaxLineNumberEditor(
                                fileName = editingFile?.name ?: "",
                                code = editingContent,
                                onCodeChange = { vm.updateEditorContent(it) },
                                modifier = Modifier.weight(1f).fillMaxWidth()
                            )
                        }
                        1 -> {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                PipelineStageChecklist(
                                    completedStages = buildResult?.stagesCompleted.orEmpty(),
                                    durationMs = buildResult?.durationMs ?: 0L
                                )
                                IdeTerminalDock(
                                    buildLogs = buildLogs,
                                    summary = buildResult?.summaryReport,
                                    isSuccess = buildResult?.success,
                                    crashes = emptyList(),
                                    modifier = Modifier.weight(1f).fillMaxWidth()
                                )
                            }
                        }
                        2 -> {
                            StudioPanel(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                                Text("免 Root 崩溃回传探针 (PocketForgeCrashProbe)", fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(8.dp))
                                if (crashes.isEmpty()) {
                                    Text("监听就绪：目标 Debug APK 启动或运行异常将实时回传至此。", color = StudioColors.TextSecondary, fontSize = 13.sp)
                                } else {
                                    crashes.forEach { ev ->
                                        Text(ev.stackTrace, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = StudioColors.AccentRose)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        var name by remember { mutableStateOf("FocusTimerPro") }
        var pkg by remember { mutableStateOf("com.pocketforge.focustimer") }
        var title by remember { mutableStateOf("极光专注时钟") }
        var feature by remember { mutableStateOf("番茄钟倒计时与每日任务统计") }

        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            containerColor = StudioColors.BgElevated,
            title = { Text("新建端侧 Android 原生工程", color = StudioColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("工程目录名") }, singleLine = true)
                    OutlinedTextField(value = pkg, onValueChange = { pkg = it }, label = { Text("应用包名 (Package)") }, singleLine = true)
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("桌面名称") }, singleLine = true)
                    OutlinedTextField(value = feature, onValueChange = { feature = it }, label = { Text("功能特性描述") }, singleLine = true)
                }
            },
            confirmButton = {
                StudioPrimaryButton(
                    text = "创建工程",
                    onClick = {
                        vm.createNewApkProject(name, pkg, title, feature)
                        selectedProjIndex = 0
                        showCreateDialog = false
                    }
                )
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text("取消", color = StudioColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun FileTreeItem(file: File, isSelected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(7.dp))
            .background(if (isSelected) StudioColors.BgElevated else StudioColors.BgRail)
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Default.Description,
            null,
            tint = if (isSelected) StudioColors.AccentCyan else StudioColors.TextMuted,
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            file.name,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            color = if (isSelected) StudioColors.TextPrimary else StudioColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PipelineStageChecklist(completedStages: List<String>, durationMs: Long) {
    val stages = listOf(
        "AXML" to "1. AXML 二进制清单",
        "PROBE" to "2. 崩溃探针自动注入",
        "ECJ" to "3. ECJ 字节码编译",
        "D8" to "4. Google D8 转 DEX",
        "APKSIGNER" to "5. 16KB 对齐 & V3 签名"
    )
    StudioPanel(
        containerColor = StudioColors.BgSurface,
        contentPadding = PaddingValues(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("5 阶无容器管线", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextSecondary)
            if (durationMs > 0) {
                StatusPill("${durationMs}ms", StudioColors.AccentEmerald)
            }
        }
        Spacer(Modifier.height(8.dp))
        stages.forEach { (key, label) ->
            val hit = completedStages.any { it.contains(key, ignoreCase = true) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 2.dp)
            ) {
                Icon(
                    Icons.Default.CheckCircle,
                    null,
                    tint = if (hit) StudioColors.AccentEmerald else StudioColors.TextMuted.copy(alpha = 0.4f),
                    modifier = Modifier.size(13.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    label,
                    fontSize = 11.sp,
                    color = if (hit) StudioColors.TextPrimary else StudioColors.TextMuted
                )
            }
        }
    }
}

@Composable
private fun SyntaxLineNumberEditor(
    fileName: String,
    code: String,
    onCodeChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val vScroll = rememberScrollState()
    val lineCount = maxOf(1, code.count { it == '\n' } + 1)
    val syntaxTransformation = remember {
        VisualTransformation { text ->
            TransformedText(highlightSyntaxCode(text.text), OffsetMapping.Identity)
        }
    }

    Column(modifier = modifier.background(StudioColors.BgCanvas)) {
        // Editor Tab Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .background(StudioColors.BgSurface)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                fileName,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = StudioColors.AccentCyan,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "$lineCount lines · UTF-8",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = StudioColors.TextMuted
            )
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(StudioColors.BorderSubtle))

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(vScroll)
                .padding(vertical = 10.dp)
        ) {
            // Line Number Gutter
            Column(
                modifier = Modifier
                    .width(46.dp)
                    .padding(end = 10.dp),
                horizontalAlignment = Alignment.End
            ) {
                for (ln in 1..lineCount) {
                    Text(
                        text = ln.toString(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = StudioColors.TextMuted
                    )
                }
            }

            Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(StudioColors.BorderSubtle))

            BasicTextField(
                value = code,
                onValueChange = onCodeChange,
                visualTransformation = syntaxTransformation,
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    color = StudioColors.TextPrimary
                ),
                cursorBrush = SolidColor(StudioColors.AccentCyan),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
            )
        }
    }
}

@Composable
private fun IdeTerminalDock(
    buildLogs: List<String>,
    summary: String?,
    isSuccess: Boolean?,
    crashes: List<String>,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.background(StudioColors.BgTerminal)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .background(StudioColors.BgRail)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            when (isSuccess) {
                                true -> StudioColors.AccentEmerald
                                false -> StudioColors.AccentRose
                                null -> StudioColors.AccentCyan
                            }
                        )
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    "BUILD OUTPUT & TELEMETRY CONSOLE",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = StudioColors.TextSecondary
                )
            }
            Text(
                if (crashes.isEmpty()) "CrashProbe: 0 异常" else "CrashProbe: ${crashes.size} 条堆栈",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                color = if (crashes.isEmpty()) StudioColors.AccentEmerald else StudioColors.AccentRose
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (buildLogs.isEmpty() && summary == null) {
                Text(
                    "$ 就绪：点击顶部「编译签名 APK」，将在端侧纯 JVM/ART 环境毫秒级完成构建与 V1/V2/V3 密码学签名。",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = StudioColors.TextMuted
                )
            }
            buildLogs.forEach { ln ->
                Text(ln, fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, color = StudioColors.TextSecondary)
            }
            if (!summary.isNullOrBlank()) {
                Text(
                    summary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    color = if (isSuccess == true) StudioColors.AccentEmerald else StudioColors.AccentRose,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            crashes.forEach { cr ->
                Text(cr, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = StudioColors.AccentRose)
            }
        }
    }
}
