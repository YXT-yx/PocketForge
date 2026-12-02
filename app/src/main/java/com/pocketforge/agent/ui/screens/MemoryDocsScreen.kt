package com.pocketforge.agent.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pocketforge.agent.ui.MainViewModel
import com.pocketforge.agent.ui.design.V5Button
import com.pocketforge.agent.ui.design.V5Motion
import com.pocketforge.agent.ui.design.V5SegmentedControl
import com.pocketforge.agent.ui.design.V5SettingsGroup
import com.pocketforge.agent.ui.design.V5SettingsRow
import com.pocketforge.agent.ui.design.V5SurfaceCard
import com.pocketforge.agent.ui.design.V5Tokens
import com.pocketforge.agent.ui.design.v5Pressable
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * V5 Tab 3: 记忆星图与 MCP
 * - Full-width pinch-zoomable & pannable Memory Star Canvas with ambient node drift
 * - Grouped clean lists below: 事实 / 技能 / MCP / 文档导出
 */
@Composable
fun MemoryDocsScreen(
    vm: MainViewModel,
    modifier: Modifier = Modifier,
    initialSection: Int = 0,
    embeddedInSpace: Boolean = false,
    onBack: (() -> Unit)? = null
) {
    val triples by vm.graphTriples.collectAsState()
    val skills by vm.skills.collectAsState()
    val mcpServers by vm.mcpServers.collectAsState()
    val searchHits by vm.memorySearchHits.collectAsState()
    val semanticChunks by vm.semanticChunks.collectAsState()
    val dreamJournal by vm.dreamJournal.collectAsState()
    val isDreaming by vm.isDreaming.collectAsState()

    var activeSection by rememberSaveable { mutableIntStateOf(initialSection) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var mcpName by rememberSaveable { mutableStateOf("") }
    var mcpUrl by rememberSaveable { mutableStateOf("") }

    var docTitle by rememberSaveable { mutableStateOf("2026 移动端智能体架构评测报告") }
    var docBody by rememberSaveable {
        mutableStateOf(
            """
            ```kpi
            端侧构建耗时 | 538 ms | 16KB 对齐
            帧渲染中位值 | 5.0 ms | 60fps 丝滑
            混合记忆检索 | 1.4 ms | RRF 重排
            ```

            > [!IMPORTANT] 核心结论
            > 端侧自主智能体通过 **离屏虚拟屏** 与 `APKSig V3` 原生管线实现零打扰闭环交付。

            # 一、核心模块实测矩阵

            | 模块 | 核心方案 | 实测指标 |
            | --- | --- | --- |
            | APK 造物工坊 | AXML + D8 + V3 签名 | 538 ms |
            | 离屏副屏领航 | VirtualDisplay 隔离 | 0 次抢屏 |
            | 上下文压缩舱 | 里程碑归档 + L2 向量 | 节省 78% |

            ```chart
            type: bar
            title: 各子智能体首字响应延迟
            unit: ms
            主控大脑 | 238
            工程编码 | 310
            视觉领航 | 190
            压缩专员 | 145
            ```
            """.trimIndent()
        )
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
            if (!embeddedInSpace) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onBack != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.v5Pressable(onClick = onBack)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = V5Tokens.Colors.TextPrimary, modifier = Modifier.size(20.dp))
                            Text("文档导出", fontSize = V5Tokens.TypeSize.title, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Text("记忆花园", fontSize = V5Tokens.TypeSize.display, fontWeight = FontWeight.SemiBold)
                    }
                    V5Button(
                        text = if (isDreaming) "正在做梦..." else "做梦整理",
                        icon = Icons.Rounded.NightsStay,
                        primary = false,
                        enabled = !isDreaming,
                        onClick = { vm.triggerSleepConsolidationNow() }
                    )
                }
                Spacer(Modifier.height(V5Tokens.Space.md))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                V5SegmentedControl(
                    items = listOf("事实图谱", "技能包", "MCP服务", "导出"),
                    selectedIndex = activeSection,
                    onSelect = { activeSection = it },
                    modifier = Modifier.weight(1f)
                )
                if (embeddedInSpace) {
                    V5Button(
                        text = if (isDreaming) "整理中..." else "做梦",
                        icon = Icons.Rounded.NightsStay,
                        primary = false,
                        enabled = !isDreaming,
                        onClick = { vm.triggerSleepConsolidationNow() }
                    )
                }
            }
            Spacer(Modifier.height(V5Tokens.Space.lg))

            AnimatedContent(
                targetState = activeSection,
                transitionSpec = { V5Motion.tabSwitchTransition(targetState >= initialState) },
                label = "memorySection",
                modifier = Modifier.weight(1f)
            ) { seg ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 80.dp),
                    verticalArrangement = Arrangement.spacedBy(V5Tokens.Space.lg)
                ) {
                    when (seg) {
                        0 -> {
                            ZoomableFloatingStarCanvas(
                                onSelectNode = { label, prompt -> vm.injectMemoryNodeToStage(label, prompt) }
                            )

                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = {
                                    searchQuery = it
                                    vm.runMemoryHybridSearch(it)
                                },
                                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = V5Tokens.Colors.TextMuted, modifier = Modifier.size(18.dp)) },
                                placeholder = { Text("检索长期语义记忆与时序事实", fontSize = V5Tokens.TypeSize.caption) },
                                singleLine = true,
                                shape = RoundedCornerShape(V5Tokens.Radius.md),
                                modifier = Modifier.fillMaxWidth()
                            )

                            val latestDream = dreamJournal.firstOrNull()
                            V5SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.NightsStay,
                                                contentDescription = null,
                                                tint = V5Tokens.Colors.Brand,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                "梦境整理引擎 (Dream Consolidation)",
                                                fontSize = V5Tokens.TypeSize.body,
                                                fontWeight = FontWeight.SemiBold,
                                                color = V5Tokens.Colors.TextPrimary
                                            )
                                        }
                                        Text(
                                            text = when {
                                                isDreaming -> "反思中..."
                                                latestDream == null -> "待首次做梦"
                                                latestDream.usedLlm -> "AI 深度反思"
                                                else -> "离线向量聚类"
                                            },
                                            fontSize = V5Tokens.TypeSize.caption,
                                            color = V5Tokens.Colors.Brand,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                    if (latestDream != null) {
                                        Text(
                                            text = latestDream.summary,
                                            fontSize = V5Tokens.TypeSize.caption,
                                            color = V5Tokens.Colors.TextSecondary
                                        )
                                        Text(
                                            text = "聚类合并 ${latestDream.mergedClusters} · 提炼事实 ${latestDream.factsUpserted}（退役旧事实 ${latestDream.factsRetired}）· 刷新画像 ${latestDream.coreBlocksUpdated} · 蒸馏技能 ${latestDream.skillsDistilled}",
                                            fontSize = V5Tokens.TypeSize.caption,
                                            color = V5Tokens.Colors.TextMuted
                                        )
                                        latestDream.highlights.take(3).forEach { hl ->
                                            Text(
                                                text = "• $hl",
                                                fontSize = V5Tokens.TypeSize.caption,
                                                color = V5Tokens.Colors.TextPrimary
                                            )
                                        }
                                    } else {
                                        Text(
                                            text = "充电闲时每 12 小时自动运行，或点击右上角「做梦整理」立即用 2048 维语义聚类 + 大模型反思整理近期记忆、淘汰冲突旧事实并蒸馏经验。",
                                            fontSize = V5Tokens.TypeSize.caption,
                                            color = V5Tokens.Colors.TextSecondary
                                        )
                                    }
                                }
                            }

                            if (searchHits.isNotEmpty()) {
                                V5SettingsGroup(title = "RRF 混合检索命中") {
                                    searchHits.forEachIndexed { idx, hit ->
                                        V5SettingsRow(
                                            icon = Icons.Rounded.Hub,
                                            title = hit.title,
                                            subtitle = hit.content.take(120),
                                            trailingContent = {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(
                                                        String.format("%.2f", hit.rrfScore),
                                                        fontSize = V5Tokens.TypeSize.caption,
                                                        color = V5Tokens.Colors.TextMuted
                                                    )
                                                    IconButton(onClick = { vm.deleteSemanticChunk(hit.chunkId) }) {
                                                        Icon(
                                                            Icons.Rounded.DeleteOutline,
                                                            contentDescription = "删除记忆",
                                                            tint = V5Tokens.Colors.TextMuted,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                            },
                                            showDivider = idx < searchHits.lastIndex
                                        )
                                    }
                                }
                            }

                            V5SettingsGroup(title = "时序知识图谱 (${triples.size})") {
                                triples.take(15).forEachIndexed { idx, t ->
                                    V5SettingsRow(
                                        icon = Icons.Rounded.Hub,
                                        title = "${t.subject} · ${t.predicate}",
                                        subtitle = t.objectValue,
                                        iconTint = if (t.isActive) V5Tokens.Colors.Brand else V5Tokens.Colors.TextMuted,
                                        trailingContent = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    if (t.isActive) "生效" else "已退役",
                                                    fontSize = V5Tokens.TypeSize.caption,
                                                    color = if (t.isActive) V5Tokens.Colors.Brand else V5Tokens.Colors.TextMuted
                                                )
                                                IconButton(onClick = { vm.deleteKnowledgeTriple(t.id) }) {
                                                    Icon(
                                                        Icons.Rounded.DeleteOutline,
                                                        contentDescription = "删除事实",
                                                        tint = V5Tokens.Colors.TextMuted,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        },
                                        showDivider = idx < minOf(14, triples.lastIndex)
                                    )
                                }
                            }

                            if (semanticChunks.isNotEmpty()) {
                                V5SettingsGroup(title = "语义记忆库 (${semanticChunks.size})") {
                                    semanticChunks.take(20).forEachIndexed { idx, chunk ->
                                        V5SettingsRow(
                                            icon = Icons.Rounded.Description,
                                            title = chunk.title,
                                            subtitle = "[${chunk.category} · ${chunk.vectorDim}d] ${chunk.content.take(96)}",
                                            trailingContent = {
                                                IconButton(onClick = { vm.deleteSemanticChunk(chunk.chunkId) }) {
                                                    Icon(
                                                        Icons.Rounded.DeleteOutline,
                                                        contentDescription = "删除语义记忆",
                                                        tint = V5Tokens.Colors.TextMuted,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            },
                                            showDivider = idx < minOf(19, semanticChunks.lastIndex)
                                        )
                                    }
                                }
                            }
                        }

                        1 -> {
                            V5SettingsGroup(title = "程序性技能 SKILL.md (${skills.size})") {
                                skills.forEachIndexed { idx, sk ->
                                    V5SettingsRow(
                                        icon = Icons.Rounded.Bolt,
                                        title = sk.name,
                                        subtitle = sk.description,
                                        trailingText = "${sk.usageCount}次",
                                        showDivider = idx < skills.lastIndex,
                                        onClick = { vm.injectMemoryNodeToStage(sk.name, "执行技能 SOP：${sk.name}") }
                                    )
                                }
                            }
                            V5Button(
                                text = "将最新虚拟副屏轨迹录为新技能",
                                onClick = { vm.recordVirtualTrajectoryAsSkill() },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        2 -> {
                            V5SettingsGroup(title = "已连接 MCP 服务 (${mcpServers.size})") {
                                mcpServers.forEachIndexed { idx, ms ->
                                    V5SettingsRow(
                                        icon = Icons.Rounded.Extension,
                                        title = ms.name,
                                        subtitle = "${ms.transport} · ${ms.toolCount} 项工具",
                                        showDivider = idx < mcpServers.lastIndex,
                                        trailingContent = {
                                            Switch(checked = ms.enabled, onCheckedChange = { vm.toggleMcpServer(ms.id) })
                                        }
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = mcpName,
                                    onValueChange = { mcpName = it },
                                    placeholder = { Text("服务名", fontSize = V5Tokens.TypeSize.caption) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(V5Tokens.Radius.md),
                                    modifier = Modifier.weight(0.9f)
                                )
                                OutlinedTextField(
                                    value = mcpUrl,
                                    onValueChange = { mcpUrl = it },
                                    placeholder = { Text("SSE / HTTP 地址", fontSize = V5Tokens.TypeSize.caption) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(V5Tokens.Radius.md),
                                    modifier = Modifier.weight(1.2f)
                                )
                                V5Button("添加", onClick = {
                                    vm.addSampleMcpServer(mcpName, mcpUrl)
                                    mcpName = ""; mcpUrl = ""
                                })
                            }
                        }

                        else -> {
                            OutlinedTextField(
                                value = docTitle,
                                onValueChange = { docTitle = it },
                                label = { Text("文档标题") },
                                singleLine = true,
                                shape = RoundedCornerShape(V5Tokens.Radius.md),
                                modifier = Modifier.fillMaxWidth()
                            )
            OutlinedTextField(
                value = docBody,
                onValueChange = { docBody = it },
                label = { Text("Markdown / --- 分页幻灯片 / 竖线表格") },
                minLines = 5,
                maxLines = 8,
                shape = RoundedCornerShape(V5Tokens.Radius.md),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                V5Button("导出 PPT", icon = Icons.Rounded.Description, onClick = { vm.exportQuickDocument("pptx", docTitle, docBody) }, modifier = Modifier.weight(1f))
                V5Button("导出 PDF", icon = Icons.Rounded.Description, primary = false, onClick = { vm.exportQuickDocument("pdf", docTitle, docBody) }, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                V5Button("导出 Word", icon = Icons.Rounded.Description, primary = false, onClick = { vm.exportQuickDocument("docx", docTitle, docBody) }, modifier = Modifier.weight(1f))
                V5Button("导出 Excel", icon = Icons.Rounded.Description, primary = false, onClick = { vm.exportQuickDocument("xlsx", docTitle, docBody) }, modifier = Modifier.weight(1f))
            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomableFloatingStarCanvas(onSelectNode: (String, String) -> Unit) {
    data class StarDef(val rx: Float, val ry: Float, val r: Float, val label: String, val prompt: String, val phase: Float)
    val stars = remember {
        listOf(
            StarDef(0.50f, 0.50f, 22f, "核心偏好", "结合我的端侧架构与偏好约束", 0f),
            StarDef(0.20f, 0.28f, 15f, "分角色路由", "使用六角色子智能体模型路由", 1.2f),
            StarDef(0.80f, 0.26f, 15f, "离屏虚拟屏", "在后台虚拟副屏中静默执行", 2.4f),
            StarDef(0.24f, 0.76f, 15f, "里程碑归档", "检索会话归档的里程碑上下文", 3.6f),
            StarDef(0.78f, 0.74f, 15f, "自动垃圾回收", "签名完成后自动清理中间缓存", 4.8f)
        )
    }

    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val inf = rememberInfiniteTransition(label = "starDrift")
    val phaseAnim by inf.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(tween(7000, easing = LinearEasing), RepeatMode.Restart),
        label = "driftAngle"
    )

    val isDark = V5Tokens.isDark
    val textPaint = remember(isDark) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor(if (isDark) "#F3F0EA" else "#1A1917")
            textSize = 26f
            textAlign = android.graphics.Paint.Align.CENTER
        }
    }

    V5SurfaceCard(
        color = V5Tokens.Colors.S1,
        radius = V5Tokens.Radius.lg,
        padding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, panChange, zoom, _ ->
                        scale = (scale * zoom).coerceIn(0.8f, 2.5f)
                        pan += panChange
                    }
                }
                .pointerInput(scale, pan) {
                    detectTapGestures { tap ->
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val hit = stars.firstOrNull { st ->
                            val bx = (st.rx * size.width - cx) * scale + cx + pan.x
                            val by = (st.ry * size.height - cy) * scale + cy + pan.y
                            hypot(tap.x - bx, tap.y - by) <= st.r * scale * 2.4f
                        }
                        if (hit != null) onSelectNode(hit.label, hit.prompt)
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f

            fun posOf(s: StarDef): Offset {
                val dx = if (s.phase == 0f) 0f else cos(phaseAnim + s.phase) * 6f
                val dy = if (s.phase == 0f) 0f else sin(phaseAnim + s.phase) * 6f
                val x = (s.rx * w + dx - cx) * scale + cx + pan.x
                val y = (s.ry * h + dy - cy) * scale + cy + pan.y
                return Offset(x, y)
            }

            val nodePalette = listOf(
                V5Tokens.Colors.Brand,
                V5Tokens.Colors.SpaceApk,
                V5Tokens.Colors.SpaceGit,
                V5Tokens.Colors.SpaceMemory,
                V5Tokens.Colors.SpaceMedia
            )

            val rootPos = posOf(stars.first())
            stars.drop(1).forEach { s ->
                drawLine(
                    color = V5Tokens.Colors.Brand.copy(alpha = 0.24f),
                    start = rootPos,
                    end = posOf(s),
                    strokeWidth = 2f
                )
            }

            stars.forEachIndexed { idx, s ->
                val p = posOf(s)
                val dotCol = nodePalette[idx % nodePalette.size]
                drawCircle(
                    color = dotCol.copy(alpha = 0.16f),
                    radius = s.r * scale * 1.65f,
                    center = p
                )
                drawCircle(
                    color = dotCol,
                    radius = s.r * scale,
                    center = p
                )
                drawContext.canvas.nativeCanvas.drawText(
                    s.label,
                    p.x,
                    p.y + s.r * scale + 28f,
                    textPaint
                )
            }
        }
    }
}
