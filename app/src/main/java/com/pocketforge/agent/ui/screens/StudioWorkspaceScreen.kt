package com.pocketforge.agent.ui.screens

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.pocketforge.agent.ui.FullscreenSubScreen
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.MediaExportShareHelper
import com.pocketforge.agent.ui.PreviewMediaCategory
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
import com.pocketforge.core.common.SandboxFileEntry
import com.pocketforge.core.common.SandboxFileKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Pure Single-Responsibility Space #1: 应用工坊 (`space_apk`)
 * Zero nested 4-tab switcher — strictly dedicated to Android project scaffolding,
 * direct on-device APK build & V3 signing, virtual display verification, and IDE entry.
 */
@Composable
fun ApkForgeSpaceScreen(
    vm: MainViewModel,
    modifier: Modifier = Modifier
) {
    val projects by vm.apkProjects.collectAsState()
    val isBuilding by vm.isBuildingApk.collectAsState()
    val latestBuild by vm.latestApkBuildResult.collectAsState()

    var creatorExpanded by rememberSaveable { mutableStateOf(false) }
    var newProjName by rememberSaveable { mutableStateOf("") }
    var newProjFeature by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(V5Tokens.Colors.Bg)
            .padding(horizontal = V5Tokens.Space.lg),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 860.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = V5Tokens.Space.sm, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.md)
        ) {
            // Top Summary & New Project Trigger
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "本机托管工程 (${projects.size})",
                    color = V5Tokens.Colors.TextSecondary,
                    fontSize = V5Tokens.TypeSize.caption,
                    fontWeight = FontWeight.Medium
                )
                V5Button(
                    text = if (creatorExpanded) "收起向导" else "新建工程",
                    icon = Icons.Rounded.Add,
                    primary = !creatorExpanded,
                    onClick = { creatorExpanded = !creatorExpanded }
                )
            }

            // Collapsible Inline Project Creator
            AnimatedVisibility(
                visible = creatorExpanded,
                enter = expandVertically(V5Motion.standardSpring()) + fadeIn(),
                exit = shrinkVertically(V5Motion.standardSpring()) + fadeOut()
            ) {
                V5SurfaceCard(color = V5Tokens.Colors.S1, radius = V5Tokens.Radius.lg) {
                    Text("创建端侧 Android 工程脚手架", fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.body)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = newProjName,
                        onValueChange = { newProjName = it },
                        label = { Text("工程英文名（如 HabitTracker）") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = newProjFeature,
                        onValueChange = { newProjFeature = it },
                        label = { Text("核心界面描述（如 极简打卡番茄钟）") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(12.dp))
                    V5Button(
                        text = "生成工程并打开源码",
                        enabled = newProjName.isNotBlank(),
                        onClick = {
                            val cleanName = newProjName.trim().replace(Regex("[^a-zA-Z0-9_]"), "").ifBlank { "MyApp" }
                            val pkg = "com.pocketforge.${cleanName.lowercase()}"
                            vm.createNewApkProject(cleanName, pkg, cleanName, newProjFeature.ifBlank { "智能体端侧原生应用" })
                            creatorExpanded = false
                            newProjName = ""
                            newProjFeature = ""
                            vm.openFullscreenSub(FullscreenSubScreen.APK_IDE)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Latest Build Result Banner inside APK Space
            latestBuild?.let { res ->
                V5SurfaceCard(
                    color = V5Tokens.Colors.S1,
                    selected = res.success,
                    radius = V5Tokens.Radius.lg,
                    padding = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (res.success) "最新编译通过 · ${res.projectName}" else "编译异常 · ${res.projectName}",
                                color = if (res.success) V5Tokens.Colors.SpaceApk else V5Tokens.Colors.Danger,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = V5Tokens.TypeSize.body
                            )
                            Text(
                                text = res.signedApkPath?.let { File(it).name } ?: res.summaryReport.lines().firstOrNull().orEmpty(),
                                color = V5Tokens.Colors.TextSecondary,
                                fontSize = V5Tokens.TypeSize.micro,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (res.success && res.signedApkPath != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                V5Button(
                                    text = "安装",
                                    primary = false,
                                    onClick = { vm.installBuiltApk(res.signedApkPath!!, res.packageName) }
                                )
                                V5Button(
                                    text = "虚拟屏实测",
                                    icon = Icons.Rounded.Smartphone,
                                    onClick = { vm.launchBuiltApkInVirtualScreen(res.packageName, res.projectName, res.signedApkPath) }
                                )
                            }
                        }
                    }
                }
            }

            // Dedicated Android Project Cards
            projects.forEach { proj ->
                V5SurfaceCard(
                    color = V5Tokens.Colors.S1,
                    radius = V5Tokens.Radius.lg,
                    onClick = {
                        vm.loadProjectFiles(proj)
                        vm.openFullscreenSub(FullscreenSubScreen.APK_IDE)
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                            Text(proj.name, fontWeight = FontWeight.SemiBold, fontSize = V5Tokens.TypeSize.title)
                            Text(
                                "端侧免容器直编 · 16KB 对齐 V3 签名",
                                color = V5Tokens.Colors.TextSecondary,
                                fontSize = V5Tokens.TypeSize.micro
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        V5Button(
                            text = if (isBuilding) "编译中..." else "直编签名",
                            enabled = !isBuilding,
                            primary = false,
                            onClick = { vm.buildAndSignProject(proj, andLaunchInVirtualScreen = false) },
                            modifier = Modifier.weight(1f)
                        )
                        V5Button(
                            text = "源码 IDE",
                            icon = Icons.Rounded.Code,
                            onClick = {
                                vm.loadProjectFiles(proj)
                                vm.openFullscreenSub(FullscreenSubScreen.APK_IDE)
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Pure Single-Responsibility Space #2: 作品画廊 (`space_files`)
 * Zero nested APK/Git tabs — strictly dedicated to deliverables with clean category filters!
 */
@Composable
fun ArtifactGallerySpaceScreen(
    vm: MainViewModel,
    modifier: Modifier = Modifier
) {
    val globalStorage by vm.globalStorageFlow.collectAsState()
    var filterIdx by rememberSaveable { mutableIntStateOf(0) }

    val deliverables = remember(globalStorage.files, filterIdx) {
        val base = globalStorage.files.filter { it.kind == SandboxFileKind.DELIVERABLE }
        when (filterIdx) {
            1 -> base.filter {
                val c = MediaExportShareHelper.classifyFile(File(it.absolutePath))
                c == PreviewMediaCategory.IMAGE || c == PreviewMediaCategory.VIDEO
            }
            2 -> base.filter {
                val c = MediaExportShareHelper.classifyFile(File(it.absolutePath))
                c in setOf(PreviewMediaCategory.PDF, PreviewMediaCategory.WORD, PreviewMediaCategory.EXCEL, PreviewMediaCategory.PPT, PreviewMediaCategory.TEXT_CODE)
            }
            3 -> base.filter {
                MediaExportShareHelper.classifyFile(File(it.absolutePath)) == PreviewMediaCategory.APK
            }
            else -> base
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(V5Tokens.Colors.Bg)
            .padding(horizontal = V5Tokens.Space.lg),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 860.dp)
                .fillMaxSize()
        ) {
            Spacer(Modifier.height(V5Tokens.Space.sm))
            V5SegmentedControl(
                items = listOf("全部作品", "图像视频", "文档报告", "安装包"),
                selectedIndex = filterIdx,
                onSelect = { filterIdx = it }
            )
            Spacer(Modifier.height(V5Tokens.Space.lg))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.lg)
            ) {
                V5GalleryAndDocumentsBody(vm, deliverables, globalStorage.reclaimableMb)
            }
        }
    }
}

/**
 * Backwards-compatible router bridge.
 */
@Composable
fun StudioWorkspaceScreen(
    vm: MainViewModel,
    modifier: Modifier = Modifier,
    initialSection: Int = 0
) {
    if (initialSection == 1) {
        ArtifactGallerySpaceScreen(vm, modifier)
    } else {
        ApkForgeSpaceScreen(vm, modifier)
    }
}

@Composable
private fun V5GalleryAndDocumentsBody(
    vm: MainViewModel,
    deliverables: List<SandboxFileEntry>,
    reclaimableMb: Double
) {
    val context = LocalContext.current
    val mediaItems = deliverables.filter {
        val cat = MediaExportShareHelper.classifyFile(File(it.absolutePath))
        cat == PreviewMediaCategory.IMAGE || cat == PreviewMediaCategory.VIDEO
    }
    val docItems = deliverables.filterNot { it in mediaItems }

    if (reclaimableMb > 0.05) {
        V5SurfaceCard(
            color = V5Tokens.Colors.S1,
            radius = V5Tokens.Radius.lg,
            padding = PaddingValues(V5Tokens.Space.md)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "可清理临时缓存 ${String.format("%.1f", reclaimableMb)} MB",
                        color = V5Tokens.Colors.Warning,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = V5Tokens.TypeSize.body
                    )
                    Text(
                        "包含编译中间体与历史日志，正式作品不受影响",
                        color = V5Tokens.Colors.TextSecondary,
                        fontSize = V5Tokens.TypeSize.caption
                    )
                }
                V5Button(
                    text = "清理",
                    icon = Icons.Rounded.CleaningServices,
                    onClick = { vm.purgeAllResidualsGlobal() }
                )
            }
        }
    }

    if (deliverables.isEmpty()) {
        V5SurfaceCard(color = V5Tokens.Colors.S1, radius = V5Tokens.Radius.lg) {
            Text("当前分类下暂无作品", fontWeight = FontWeight.Medium, fontSize = V5Tokens.TypeSize.body)
            Text("在对话或空间中生成的图片、视频、文档与签名 APK 将自动陈列于此。", color = V5Tokens.Colors.TextSecondary, fontSize = V5Tokens.TypeSize.caption)
        }
        return
    }

    if (mediaItems.isNotEmpty()) {
        Text("视觉作品 (${mediaItems.size})", color = V5Tokens.Colors.TextMuted, fontSize = V5Tokens.TypeSize.micro, fontWeight = FontWeight.SemiBold)
        mediaItems.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(V5Tokens.Space.md)
            ) {
                pair.forEach { entry ->
                    MediaGridCard(
                        entry = entry,
                        onClick = { vm.openFilePreview(entry.absolutePath) },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (pair.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }

    if (docItems.isNotEmpty()) {
        V5SettingsGroup(title = "文档与安装包 (${docItems.size})") {
            docItems.take(25).forEachIndexed { idx, f ->
                val fileObj = File(f.absolutePath)
                val cat = MediaExportShareHelper.classifyFile(fileObj)
                val icon = when (cat) {
                    PreviewMediaCategory.PDF -> Icons.Rounded.PictureAsPdf
                    PreviewMediaCategory.EXCEL -> Icons.Rounded.TableChart
                    PreviewMediaCategory.APK -> Icons.Rounded.Smartphone
                    else -> Icons.Rounded.Description
                }
                V5SettingsRow(
                    icon = icon,
                    title = f.name,
                    subtitle = "${cat.badge} · ${formatSizeReadable(f.sizeBytes)}",
                    showDivider = idx < minOf(24, docItems.lastIndex),
                    trailingContent = {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            V5IconButton(
                                icon = Icons.Rounded.Download,
                                size = 30.dp,
                                iconSize = 16.dp,
                                containerColor = V5Tokens.Colors.S2,
                                onClick = {
                                    vm.showToastMessage(MediaExportShareHelper.exportToPublicGalleryOrDownloads(context, fileObj))
                                }
                            )
                            V5IconButton(
                                icon = Icons.Rounded.DeleteOutline,
                                size = 30.dp,
                                iconSize = 16.dp,
                                tint = V5Tokens.Colors.Danger,
                                containerColor = V5Tokens.Colors.S2,
                                onClick = { vm.deleteSingleSandboxFile(f.absolutePath) }
                            )
                        }
                    },
                    onClick = { vm.openFilePreview(f.absolutePath) }
                )
            }
        }
    }
}

@Composable
private fun MediaGridCard(
    entry: SandboxFileEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val file = remember(entry.absolutePath) { File(entry.absolutePath) }
    val isVideo = MediaExportShareHelper.classifyFile(file) == PreviewMediaCategory.VIDEO
    var videoThumb by remember(entry.absolutePath) { mutableStateOf<Bitmap?>(null) }
    var durationLabel by remember(entry.absolutePath) { mutableStateOf("") }

    if (isVideo) {
        LaunchedEffect(entry.absolutePath) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val retriever = MediaMetadataRetriever()
                    retriever.setDataSource(entry.absolutePath)
                    val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    durationLabel = String.format("%02d:%02d", (durMs / 1000) / 60, (durMs / 1000) % 60)
                    videoThumb = retriever.getFrameAtTime(0L)
                    retriever.release()
                }
            }
        }
    }

    V5SurfaceCard(
        color = V5Tokens.Colors.S1,
        radius = V5Tokens.Radius.lg,
        padding = PaddingValues(0.dp),
        onClick = onClick,
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp)
                .background(V5Tokens.Colors.S2),
            contentAlignment = Alignment.Center
        ) {
            if (isVideo) {
                videoThumb?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = entry.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.6f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(20.dp))
                }
                if (durationLabel.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.68f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(durationLabel, color = Color.White, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            } else {
                AsyncImage(
                    model = file,
                    contentDescription = entry.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Column(modifier = Modifier.padding(V5Tokens.Space.md)) {
            Text(
                text = entry.name,
                color = V5Tokens.Colors.TextPrimary,
                fontSize = V5Tokens.TypeSize.caption,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = formatSizeReadable(entry.sizeBytes),
                color = V5Tokens.Colors.TextSecondary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

/**
 * Fullscreen Storage & Lifecycle GC Screen (reachable from Drawer Footer & Settings)
 */
@Composable
fun SandboxFileManagerScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val globalStorage by vm.globalStorageFlow.collectAsState()
    val rules by vm.gcRulesFlow.collectAsState()

    Column(modifier = modifier.fillMaxSize().background(V5Tokens.Colors.Bg)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = V5Tokens.Space.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.v5Pressable { vm.openFullscreenSub(FullscreenSubScreen.NONE) }
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = V5Tokens.Colors.TextPrimary, modifier = Modifier.size(20.dp))
                Text("存储空间管理", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)
            }
            if (globalStorage.reclaimableMb > 0.05) {
                V5Tag(
                    text = "可清 ${String.format("%.1f", globalStorage.reclaimableMb)} MB",
                    color = V5Tokens.Colors.Warning,
                    containerColor = V5Tokens.Colors.WarningSoft
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(V5Tokens.Space.lg),
            verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.lg)
        ) {
            val delivs = globalStorage.files.filter { it.kind == SandboxFileKind.DELIVERABLE }
            V5GalleryAndDocumentsBody(vm, delivs, globalStorage.reclaimableMb)

            V5SettingsGroup(title = "自动垃圾回收规则") {
                V5SettingsRow(
                    icon = Icons.Rounded.CleaningServices,
                    title = "APK 签名后自动清理中间体",
                    subtitle = "编译完成后立即移除临时 .class 与未对齐 .dex",
                    trailingContent = {
                        Switch(
                            checked = rules.autoCleanDexAfterSign,
                            onCheckedChange = { vm.updateGcRules(rules.copy(autoCleanDexAfterSign = it)) }
                        )
                    }
                )
                V5SettingsRow(
                    icon = Icons.Rounded.Smartphone,
                    title = "虚拟副屏截屏环形缓冲",
                    subtitle = "限制离屏帧缓存上限为 50 MB 循环覆盖",
                    showDivider = false,
                    trailingContent = {
                        Switch(
                            checked = rules.ringBufferVirtualFrames50M,
                            onCheckedChange = { vm.updateGcRules(rules.copy(ringBufferVirtualFrames50M = it)) }
                        )
                    }
                )
            }
        }
    }
}
