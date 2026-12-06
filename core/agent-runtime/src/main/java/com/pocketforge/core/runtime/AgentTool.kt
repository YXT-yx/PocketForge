package com.pocketforge.core.runtime

import com.pocketforge.core.common.ArtifactBlobStore
import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.common.WorkspaceManager
import com.pocketforge.core.llmgateway.ImageInlinePayload
import com.pocketforge.core.llmgateway.ToolSchemaSpec
import com.pocketforge.core.memory.HybridMemoryEngine
import com.pocketforge.core.memory.ProceduralSkill
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ToolExecutionContext(
    val sessionId: String,
    val currentRole: SubAgentRole,
    val workspace: WorkspaceManager,
    val artifactStore: ArtifactBlobStore,
    val memoryEngine: HybridMemoryEngine,
    val onProgressLog: (String) -> Unit = {},
    val onFileMutated: (FileEditRecord) -> Unit = {}
)

data class ToolOutput(
    val success: Boolean,
    val text: String,
    val attachedImages: List<ImageInlinePayload> = emptyList(),
    val generatedFilePath: String? = null
)

interface AgentTool {
    val name: String
    val category: String
    val description: String
    val riskLevel: RiskLevel get() = RiskLevel.SAFE
    val allowedRoles: Set<SubAgentRole> get() = SubAgentRole.entries.toSet()
    val parametersSchema: JsonObject

    suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput
}

class SchemaBuilder {
    private val properties = linkedMapOf<String, JsonObject>()
    private val requiredList = mutableListOf<String>()

    fun stringParam(name: String, description: String, required: Boolean = false, enumValues: List<String>? = null) {
        properties[name] = buildJsonObject {
            put("type", "string")
            put("description", description)
            if (!enumValues.isNullOrEmpty()) {
                put("enum", JsonArray(enumValues.map { JsonPrimitive(it) }))
            }
        }
        if (required) requiredList += name
    }

    fun intParam(name: String, description: String, required: Boolean = false) {
        properties[name] = buildJsonObject {
            put("type", "integer")
            put("description", description)
        }
        if (required) requiredList += name
    }

    fun booleanParam(name: String, description: String, required: Boolean = false) {
        properties[name] = buildJsonObject {
            put("type", "boolean")
            put("description", description)
        }
        if (required) requiredList += name
    }

    fun build(): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(properties))
        if (requiredList.isNotEmpty()) {
            put("required", buildJsonArray { requiredList.forEach { add(JsonPrimitive(it)) } })
        }
    }
}

fun buildToolSchema(block: SchemaBuilder.() -> Unit): JsonObject = SchemaBuilder().apply(block).build()

fun JsonObject.reqString(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

fun JsonObject.optString(key: String, default: String = ""): String =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { default } ?: default

fun JsonObject.optInt(key: String, default: Int): Int =
    (this[key] as? JsonPrimitive)?.intOrNull ?: default

fun JsonObject.optBoolean(key: String, default: Boolean): Boolean =
    (this[key] as? JsonPrimitive)?.booleanOrNull ?: default

class ToolRegistry {
    private val tools = ConcurrentHashMap<String, AgentTool>()

    fun register(tool: AgentTool) {
        tools[tool.name] = tool
    }

    fun registerAll(items: Iterable<AgentTool>) {
        items.forEach { register(it) }
    }

    fun removeByPrefix(prefix: String) {
        tools.keys.filter { it.startsWith(prefix) }.forEach { tools.remove(it) }
    }

    fun get(name: String): AgentTool? = tools[name]

    /**
     * Creates an independent registry containing the same tool instances.
     * Session runtimes use this so their orchestration tools (plan/delegate)
     * close over the correct runtime instead of overwriting each other.
     */
    fun copy(): ToolRegistry = ToolRegistry().also { clone ->
        tools.forEach { (name, tool) -> clone.tools[name] = tool }
    }

    fun listAll(): List<AgentTool> = tools.values.sortedBy { it.name }

    fun schemasForRole(role: SubAgentRole): List<ToolSchemaSpec> =
        tools.values
            .filter { role in it.allowedRoles }
            .sortedBy { it.name }
            .map { ToolSchemaSpec(it.name, it.description, it.parametersSchema) }

    /**
     * Prompt-Cache-friendly Deferred Tool Schemas:
     * Always includes core high-frequency tools + any groups activated in this session,
     * deterministically sorted by name to maximize cloud KV-cache prefix hits.
     */
    fun schemasForRoleWithGroups(
        role: SubAgentRole,
        activatedGroups: Set<String>
    ): List<ToolSchemaSpec> =
        tools.values
            .filter { tool ->
                role in tool.allowedRoles &&
                    (ToolGroupRouter.groupOf(tool) == ToolGroupRouter.GROUP_CORE ||
                        ToolGroupRouter.groupOf(tool) in activatedGroups)
            }
            .sortedBy { it.name }
            .map { ToolSchemaSpec(it.name, it.description, it.parametersSchema) }

    /**
     * Builds a compact 1-line-per-group catalog of currently deferred (not yet loaded) tool groups
     * so the LLM knows what specialized capabilities can be unlocked on demand via `tool_activate_group`.
     */
    fun buildDeferredCatalogHint(activatedGroups: Set<String>): String {
        val deferredByGroup = tools.values
            .groupBy { ToolGroupRouter.groupOf(it) }
            .filterKeys { it != ToolGroupRouter.GROUP_CORE && it !in activatedGroups }
            .toSortedMap()
        if (deferredByGroup.isEmpty()) return ""
        return buildString {
            appendLine("<DEFERRED_TOOL_GROUPS>")
            appendLine("以下垂直能力组默认折叠以降低延迟与 Token 消耗；如任务需要，请调用 `tool_activate_group(groups=[...])` 按需解锁完整工具：")
            for ((group, list) in deferredByGroup) {
                val label = ToolGroupRouter.groupDescription(group)
                val sample = list.sortedBy { it.name }.take(4).joinToString(", ") { it.name }
                appendLine("- `$group` ($label，共 ${list.size} 个工具，如 $sample)")
            }
            append("</DEFERRED_TOOL_GROUPS>")
        }
    }
}

/**
 * Classifies 58+ AgentTools into a small always-on Core group + on-demand vertical groups,
 * plus safe read-only concurrency detection and zero-turn prompt auto-warming.
 */
object ToolGroupRouter {
    const val GROUP_CORE = "core"
    const val GROUP_REMOTE = "remote_desktop"
    const val GROUP_APK = "apk_builder"
    const val GROUP_GUI = "gui_automator"
    const val GROUP_DOC = "doc_research"
    const val GROUP_GITHUB = "github_vcs"
    const val GROUP_MEDIA = "media_studio"
    const val GROUP_DEVICE = "device_os"
    const val GROUP_MCP = "mcp_external"

    private val CORE_TOOL_NAMES = setOf(
        "plan_update_checklist",
        "ask_user_question",
        "tool_activate_group",
        "delegate_subagent",
        "workspace_list_files",
        "workspace_read_file",
        "workspace_write_file",
        "workspace_edit_file",
        "workspace_delete_file",
        "workspace_move_file",
        "workspace_copy_file",
        "workspace_mkdir",
        "workspace_zip_archive",
        "workspace_grep_search",
        "http_request_and_download",
        "core_memory_upsert",
        "memory_hybrid_search",
        "knowledge_graph_record",
        "skill_save_sop",
        "artifact_read_range",
        "artifact_grep",
        "web_multi_search",
        "web_extract_clean_markdown",
        "web_expert_list",
        "local_web_server_start",
        "local_web_server_stop",
        "local_web_server_list",
        "phone_fs_list",
        "device_phone_status",
        "system_privilege_status"
    )

    private val READ_ONLY_CONCURRENT_TOOLS = setOf(
        "web_multi_search",
        "web_extract_clean_markdown",
        "web_expert_list",
        "workspace_list_files",
        "workspace_read_file",
        "workspace_grep_search",
        "artifact_read_range",
        "artifact_grep",
        "memory_hybrid_search",
        "system_privilege_status",
        "device_read_notifications",
        "device_clipboard_read",
        "doc_parse_any",
        "image_offline_ocr",
        "video_inspect_and_keyframes",
        "apk_read_target_crashes",
        "git_status_diff",
        "github_search_repos",
        "remote_list_nodes",
        "remote_desktop_screenshot",
        "remote_file_read",
        "remote_grep_search",
        "tool_activate_group"
    )

    fun isConcurrencySafe(tool: AgentTool): Boolean =
        tool.riskLevel == RiskLevel.SAFE && tool.name in READ_ONLY_CONCURRENT_TOOLS

    fun groupOf(tool: AgentTool): String {
        val n = tool.name.lowercase()
        if (n in CORE_TOOL_NAMES) return GROUP_CORE
        return when {
            n.startsWith("mcp_") -> GROUP_MCP
            n.startsWith("remote_") -> GROUP_REMOTE
            n.startsWith("apk_") -> GROUP_APK
            n.startsWith("gui_") || n.startsWith("phantom_") || n.startsWith("privileged_") || n.startsWith("accessibility_") -> GROUP_GUI
            n.startsWith("doc_") || n.startsWith("browser_") || n.startsWith("web_") -> GROUP_DOC
            n.startsWith("github_") || n.startsWith("git_") -> GROUP_GITHUB
            n.startsWith("media_") || n.startsWith("image_") || n.startsWith("audio_") || n.startsWith("video_") || n.startsWith("ocr_") -> GROUP_MEDIA
            n.startsWith("device_") || n.startsWith("phone_fs_") || n.startsWith("automation_") -> GROUP_DEVICE
            else -> GROUP_CORE
        }
    }

    fun groupDescription(group: String): String = when (group) {
        GROUP_REMOTE -> "远程电脑/云端节点桌面操控与命令"
        GROUP_APK -> "端侧 Android APK 创建、编译与安装"
        GROUP_GUI -> "本机无障碍自动操控、离屏虚拟屏与特权 Shell"
        GROUP_DOC -> "PPTX/PDF/DOCX 文档生成与协同浏览器"
        GROUP_GITHUB -> "GitHub 仓库检索、Issue/PR 与 Git 版本控制"
        GROUP_MEDIA -> "图片/音视频生成与媒体处理"
        GROUP_DEVICE -> "手机真实本地文件管理、相册/通讯录/日历、硬件控制与通知"
        GROUP_MCP -> "外部挂载的 MCP 扩展工具"
        else -> "核心基础工具"
    }

    /**
     * Zero-turn auto-warm: pre-activates matching vertical groups when the user's prompt
     * explicitly mentions those capabilities, avoiding an extra activation round-trip.
     */
    fun inferGroupsFromPrompt(prompt: String): Set<String> {
        val low = prompt.lowercase()
        val out = linkedSetOf<String>()
        if (Regex("电脑|远程|windows|home-pc|cloud-linux|云端服务器|桌面").containsMatchIn(low)) out += GROUP_REMOTE
        if (Regex("apk|编译|打包|安卓应用|android\\s*app|安装到手机|造一个app|写个app").containsMatchIn(low)) out += GROUP_APK
        if (Regex("打开|点击|帮我操作|接管|无障碍|虚拟屏|adb|shizuku|shell|截屏|屏幕|微信|抖音|淘宝|美团|支付宝|高德|滴滴|设置|应用").containsMatchIn(low)) out += GROUP_GUI
        if (Regex("ppt|pptx|pdf|docx|word|幻灯片|演示文稿|报告|浏览器|网页|可灵|即梦|suno|kimi|豆包|perplexity|notebooklm|gamma|gemini|专家工坊|外包给").containsMatchIn(low)) out += GROUP_DOC
        if (Regex("github|git|仓库|repo|pull request|issue|commit|push|分支").containsMatchIn(low)) out += GROUP_GITHUB
        if (Regex("图片|画一张|生成图|音频|视频|海报|ocr|识别文字|配音|解说|短视频|剪辑|字幕|bgm|成片|做个视频|出个视频|出视频").containsMatchIn(low)) out += GROUP_MEDIA
        if (Regex("文件|下载|sdcard|相册|照片|截图|通讯录|联系人|音量|手电筒|存储|闹钟|时钟|通知|日程|日历|提醒|电量|设备信息|定时|每天|每小时|自动巡检|自动化任务|手机").containsMatchIn(low)) out += GROUP_DEVICE
        if (low.contains("mcp")) out += GROUP_MCP
        return out
    }
}

/**
 * Built-in Core Workspace, Artifact Inspection, and 4-Tier Memory Self-Management Tools.
 */
object BuiltInCoreTools {
    fun createAll(): List<AgentTool> = listOf(
        object : AgentTool {
            override val name = "core_memory_upsert"
            override val category = "Memory"
            override val description = "更新 L0 常驻核心记忆块（如用户偏好、活跃项目摘要、长期约束），跨会话永久生效。"
            override val parametersSchema = buildToolSchema {
                stringParam("key", "记忆块唯一键，例如 user_preferences 或 active_project", required = true)
                stringParam("title", "记忆块标题", required = true)
                stringParam("content", "精炼的核心记忆内容", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val key = args.reqString("key")
                val title = args.optString("title", key)
                val content = args.reqString("content")
                context.memoryEngine.upsertCoreBlock(key, title, content)
                return ToolOutput(true, "已更新 L0 核心记忆块 [$key]: $title")
            }
        },
        object : AgentTool {
            override val name = "memory_hybrid_search"
            override val category = "Memory"
            override val description = "检索 L1/L2 混合长期记忆（端侧稠密向量 + FTS5 BM25 + RRF 重排）与时序知识图谱。"
            override val parametersSchema = buildToolSchema {
                stringParam("query", "检索关键词或自然语言问题", required = true)
                intParam("top_k", "返回条数，默认 6")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val query = args.reqString("query")
                val topK = args.optInt("top_k", 6).coerceIn(1, 20)
                val hits = context.memoryEngine.hybridSearch(query, topK)
                val facts = context.memoryEngine.queryKnowledgeGraph(query, includeHistorical = false).take(8)
                val text = buildString {
                    appendLine("### 混合记忆检索结果 (Query: $query)")
                    if (facts.isNotEmpty()) {
                        appendLine("#### 时序知识图谱事实：")
                        facts.forEach { appendLine("- (${it.subject}) -[${it.predicate}]-> (${it.objectValue})") }
                    }
                    if (hits.isNotEmpty()) {
                        appendLine("#### 语义与情景切片：")
                        hits.forEach {
                            appendLine("- [${it.category}] **${it.title}** (RRF=${"%.3f".format(it.rrfScore)}): ${it.content}")
                        }
                    }
                    if (facts.isEmpty() && hits.isEmpty()) appendLine("未检索到匹配记忆。")
                }
                return ToolOutput(true, text)
            }
        },
        object : AgentTool {
            override val name = "knowledge_graph_record"
            override val category = "Memory"
            override val description = "向 L2 时序知识图谱写入结构化事实三元组 (subject, predicate, object)。若存在旧冲突值会自动打上失效时间戳。"
            override val parametersSchema = buildToolSchema {
                stringParam("subject", "主体实体，如 用户 / 项目PocketForge", required = true)
                stringParam("predicate", "关系谓词，如 偏好架构 / 默认包名 / GitHub账号", required = true)
                stringParam("object_value", "客体值", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val triple = context.memoryEngine.recordTemporalFact(
                    subject = args.reqString("subject"),
                    predicate = args.reqString("predicate"),
                    objectValue = args.reqString("object_value")
                )
                return ToolOutput(true, "已记录时序图谱事实: (${triple.subject}) -[${triple.predicate}]-> (${triple.objectValue})")
            }
        },
        object : AgentTool {
            override val name = "skill_save_sop"
            override val category = "Memory"
            override val description = "将成功解决复杂问题的步骤沉淀为 L3 程序性技能 (SKILL.md)，供后续同类任务直接复用。"
            override val parametersSchema = buildToolSchema {
                stringParam("id", "技能英文短横线ID，如 wechat-bill-export", required = true)
                stringParam("name", "技能中文名称", required = true)
                stringParam("description", "技能适用场景简述", required = true)
                stringParam("triggers", "逗号分隔的触发词", required = true)
                stringParam("markdown_body", "详细的标准操作流程 Markdown", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val id = args.reqString("id").replace(Regex("[^a-zA-Z0-9_\\-]"), "-")
                val skill = ProceduralSkill(
                    id = id,
                    name = args.reqString("name"),
                    description = args.reqString("description"),
                    triggers = args.optString("triggers").split(",").map { it.trim() }.filter { it.isNotEmpty() },
                    markdownBody = args.reqString("markdown_body")
                )
                context.memoryEngine.saveProceduralSkill(skill)
                return ToolOutput(true, "已保存 L3 程序性技能: ${skill.name} (skills/$id/SKILL.md)")
            }
        },
        object : AgentTool {
            override val name = "artifact_read_range"
            override val category = "Workspace"
            override val description = "按行号区间精确读取被自动折叠的大体积工具输出 (Artifact Blob)。"
            override val parametersSchema = buildToolSchema {
                stringParam("artifact_id", "折叠摘要中提供的 artifact_id", required = true)
                intParam("start_line", "起始行号 (从1开始)", required = true)
                intParam("end_line", "结束行号", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val out = context.artifactStore.readLineRange(
                    artifactId = args.reqString("artifact_id"),
                    startLine = args.optInt("start_line", 1),
                    endLine = args.optInt("end_line", 120)
                )
                return ToolOutput(true, out)
            }
        },
        object : AgentTool {
            override val name = "artifact_grep"
            override val category = "Workspace"
            override val description = "在被自动折叠的大体积工具输出 (Artifact Blob) 中按关键词或正则表达式精准搜索匹配行，无需逐页翻阅。"
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchema = buildToolSchema {
                stringParam("artifact_id", "折叠摘要中提供的 artifact_id", required = true)
                stringParam("query", "搜索关键词或正则表达式（忽略大小写）", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val artifactId = args.reqString("artifact_id")
                val query = args.optString("query").ifEmpty { args.optString("keyword") }
                if (artifactId.isEmpty() || query.isEmpty()) {
                    return ToolOutput(false, "检索失败：请同时提供 artifact_id 与 query。")
                }
                val out = context.artifactStore.grepArtifact(artifactId, query)
                return ToolOutput(!out.startsWith("Artifact not found:"), out)
            }
        },
        object : AgentTool {
            override val name = "workspace_list_files"
            override val category = "Workspace"
            override val description = "列出端侧工作区指定目录下的文件与子目录结构。"
            override val parametersSchema = buildToolSchema {
                stringParam("path", "相对工作区路径（留空表示根目录）")
                intParam("max_depth", "递归深度，默认 3")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val target = context.workspace.resolveSafePath(args.optString("path", "."))
                if (!target.exists()) return ToolOutput(false, "路径不存在: ${target.absolutePath}")
                val depth = args.optInt("max_depth", 3).coerceIn(1, 6)
                val entries = target.walkTopDown().maxDepth(depth).take(200).map { f ->
                    val rel = f.relativeToOrSelf(context.workspace.rootDir).path.replace('\\', '/')
                    if (f.isDirectory) "[DIR]  $rel/" else "[FILE] $rel (${f.length()} B)"
                }.toList()
                return ToolOutput(true, entries.joinToString("\n"))
            }
        },
        object : AgentTool {
            override val name = "workspace_read_file"
            override val category = "Workspace"
            override val description = "读取端侧工作区内的代码、配置或文本文件内容。"
            override val parametersSchema = buildToolSchema {
                stringParam("path", "相对工作区或绝对文件路径", required = true)
                intParam("start_line", "起始行号，默认 1")
                intParam("end_line", "结束行号，默认 250")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val file = context.workspace.resolveSafePath(args.reqString("path"))
                if (!file.exists() || !file.isFile) return ToolOutput(false, "文件不存在: ${file.absolutePath}")
                val lines = file.readLines(Charsets.UTF_8)
                val s = args.optInt("start_line", 1).coerceIn(1, maxOf(1, lines.size))
                val e = args.optInt("end_line", 250).coerceIn(s, minOf(s + 400, lines.size))
                val body = buildString {
                    appendLine("[File: ${file.absolutePath} | Lines $s..$e of ${lines.size}]")
                    for (i in s..e) appendLine("$i | ${lines[i - 1]}")
                }
                return ToolOutput(true, body)
            }
        },
        object : AgentTool {
            override val name = "workspace_write_file"
            override val category = "Workspace"
            override val description = "在端侧工作区内创建或覆写代码、脚本、Markdown 或配置文件。"
            override val riskLevel = RiskLevel.MODERATE
            override val parametersSchema = buildToolSchema {
                stringParam("path", "相对工作区路径，如 projects/DemoApp/src/MainActivity.java", required = true)
                stringParam("content", "完整文件内容", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val rawRel = args.reqString("path").trim()
                val file: File = if (
                    !File(rawRel).isAbsolute &&
                    !rawRel.startsWith("projects/") &&
                    !rawRel.startsWith("repositories/") &&
                    !rawRel.startsWith("skills/") &&
                    !rawRel.startsWith("sessions/")
                ) {
                    // Scope standalone written files (notes, markdown, scripts, html) strictly to the active Session/Space sandbox!
                    File(context.workspace.sessionDeliverablesDir(context.sessionId), rawRel.removePrefix("./"))
                } else {
                    context.workspace.resolveSafePath(rawRel)
                }
                file.parentFile?.mkdirs()
                val content = args.reqString("content")
                val existed = file.exists()
                val snap = FileEditCheckpointStore.captureBeforeWrite(
                    file = file,
                    displayPath = rawRel,
                    deltaSummary = if (existed) "覆写 (${content.lines().size} 行)" else "新建 (${content.lines().size} 行)"
                )
                file.writeText(content, Charsets.UTF_8)
                context.onFileMutated(snap)
                val isProjectSource = file.absolutePath.replace('\\', '/').contains("/projects/")
                return ToolOutput(
                    success = true,
                    text = "已写入文件 ${file.absolutePath} (${content.length} 字符)",
                    generatedFilePath = if (isProjectSource) null else file.absolutePath
                )
            }
        },
        object : AgentTool {
            override val name = "workspace_edit_file"
            override val category = "Workspace"
            override val description = "对已有代码或文本文件执行精准局部替换（无需重写整个文件）。target 必须与文件原文完全匹配（含缩进）；如果文件中出现多次请提供更多上下文行。"
            override val riskLevel = RiskLevel.MODERATE
            override val parametersSchema = buildToolSchema {
                stringParam("path", "相对工作区路径，如 projects/DemoApp/src/MainActivity.java", required = true)
                stringParam("target", "待替换的原始精确文本块（含缩进与换行）", required = true)
                stringParam("replacement", "替换后的新文本块（留空表示删除 target）", required = true)
                booleanParam("replace_all", "是否替换全部匹配项，默认 false（仅唯一匹配时替换以防误伤）")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val rawRel = args.reqString("path").trim()
                val file = resolveExistingWorkspaceFile(rawRel, context)
                if (!file.exists() || !file.isFile) {
                    return ToolOutput(false, "编辑失败：文件不存在 ($rawRel)。如需新建文件请使用 workspace_write_file。")
                }
                val target = (args["target"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val replacement = (args["replacement"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val replaceAll = args.optBoolean("replace_all", false)
                if (target.isEmpty()) {
                    return ToolOutput(false, "编辑失败：target 不能为空。")
                }
                val original = file.readText(Charsets.UTF_8)
                val normalizedOrig = original.replace("\r\n", "\n")
                val normalizedTarget = target.replace("\r\n", "\n")
                val normalizedRepl = replacement.replace("\r\n", "\n")

                var matchCount = 0
                var searchFrom = 0
                var firstMatchIdx = -1
                while (true) {
                    val idx = normalizedOrig.indexOf(normalizedTarget, searchFrom)
                    if (idx < 0) break
                    if (firstMatchIdx < 0) firstMatchIdx = idx
                    matchCount++
                    searchFrom = idx + normalizedTarget.length
                }
                if (matchCount == 0) {
                    return ToolOutput(
                        false,
                        "编辑失败：在 `$rawRel` 中未找到完全匹配的 target 块。请先用 workspace_read_file 核对精确行内容与缩进后再修改。"
                    )
                }
                if (matchCount > 1 && !replaceAll) {
                    return ToolOutput(
                        false,
                        "编辑失败：target 在 `$rawRel` 中出现了 $matchCount 次。请补充前后 1-2 行上下文使其唯一，或显式传 replace_all=true。"
                    )
                }
                val updated = if (replaceAll) {
                    normalizedOrig.replace(normalizedTarget, normalizedRepl)
                } else {
                    normalizedOrig.substring(0, firstMatchIdx) +
                        normalizedRepl +
                        normalizedOrig.substring(firstMatchIdx + normalizedTarget.length)
                }
                val startLine = normalizedOrig.substring(0, firstMatchIdx).count { it == '\n' } + 1
                val deltaLines = normalizedRepl.count { it == '\n' } - normalizedTarget.count { it == '\n' }
                val deltaStr = if (deltaLines >= 0) "+$deltaLines" else "$deltaLines"
                val snap = FileEditCheckpointStore.captureBeforeWrite(
                    file = file,
                    displayPath = rawRel,
                    deltaSummary = "第 $startLine 行 ($deltaStr 行)"
                )
                file.writeText(updated, Charsets.UTF_8)
                context.onFileMutated(snap)
                return ToolOutput(
                    success = true,
                    text = "已精准修改 `$rawRel`（第 $startLine 行起，替换 $matchCount 处，行数变化 $deltaStr 行）"
                )
            }
        },
        object : AgentTool {
            override val name = "workspace_delete_file"
            override val category = "Workspace"
            override val description = "删除工作区内的文件或目录（默认安全移入 `_trash/` 回收站可随时恢复；传 permanent=true 彻底删除）。"
            override val riskLevel = RiskLevel.MODERATE
            override val parametersSchema = buildToolSchema {
                stringParam("path", "待删除的相对工作区路径（文件或目录）", required = true)
                booleanParam("permanent", "是否彻底删除（跳过 _trash 回收站），默认 false（安全移入 _trash）")
                booleanParam("recursive", "当目标是非空目录时是否递归删除，默认 true")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val rawRel = args.reqString("path").trim()
                if (rawRel.isEmpty() || rawRel == "." || rawRel == "/") {
                    return ToolOutput(false, "拒绝删除工作区根目录。")
                }
                val file = resolveExistingWorkspaceFile(rawRel, context)
                if (!file.exists()) {
                    return ToolOutput(false, "删除失败：路径不存在 ($rawRel)")
                }
                if (file.canonicalFile == context.workspace.rootDir.canonicalFile) {
                    return ToolOutput(false, "拒绝删除工作区根目录。")
                }
                val permanent = args.optBoolean("permanent", false)
                val recursive = args.optBoolean("recursive", true)

                if (file.isFile) {
                    val snap = FileEditCheckpointStore.captureBeforeWrite(
                        file = file,
                        displayPath = rawRel,
                        deltaSummary = if (permanent) "彻底删除" else "移入回收站"
                    )
                    context.onFileMutated(snap)
                }

                if (!permanent) {
                    val trashDir = File(context.workspace.rootDir, "_trash").apply { mkdirs() }
                    val safeName = "${System.currentTimeMillis()}_${file.name}"
                    val dest = File(trashDir, safeName)
                    val moved = file.renameTo(dest) || runCatching {
                        if (file.isDirectory) file.copyRecursively(dest, overwrite = true) else file.copyTo(dest, overwrite = true)
                        file.deleteRecursively()
                    }.getOrDefault(false)
                    return if (moved) {
                        ToolOutput(true, "已安全移入回收站：`$rawRel` -> `_trash/$safeName`（可随时恢复）")
                    } else {
                        ToolOutput(false, "移入回收站失败：$rawRel")
                    }
                }

                val deleted = if (file.isDirectory) {
                    if (!recursive && (file.list()?.isNotEmpty() == true)) {
                        return ToolOutput(false, "目录非空，请传 recursive=true 后重试：$rawRel")
                    }
                    file.deleteRecursively()
                } else {
                    file.delete()
                }
                return if (deleted) {
                    ToolOutput(true, "已彻底删除：`$rawRel`")
                } else {
                    ToolOutput(false, "删除失败：$rawRel")
                }
            }
        },
        object : AgentTool {
            override val name = "workspace_move_file"
            override val category = "Workspace"
            override val description = "移动或重命名工作区内的文件/目录（自动创建目标父目录，支持跨目录整理与归档）。"
            override val riskLevel = RiskLevel.MODERATE
            override val parametersSchema = buildToolSchema {
                stringParam("source_path", "源相对工作区路径", required = true)
                stringParam("dest_path", "目标相对工作区路径", required = true)
                booleanParam("overwrite", "目标已存在时是否覆盖，默认 false")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val srcRel = args.reqString("source_path").trim()
                val dstRel = args.reqString("dest_path").trim()
                val overwrite = args.optBoolean("overwrite", false)
                val src = resolveExistingWorkspaceFile(srcRel, context)
                if (!src.exists()) return ToolOutput(false, "移动失败：源路径不存在 ($srcRel)")
                val dst = context.workspace.resolveSafePath(dstRel)
                if (dst.exists() && !overwrite) {
                    return ToolOutput(false, "移动失败：目标已存在 ($dstRel)，如需覆盖请传 overwrite=true")
                }
                dst.parentFile?.mkdirs()
                if (dst.exists() && overwrite) dst.deleteRecursively()
                val ok = src.renameTo(dst) || runCatching {
                    if (src.isDirectory) src.copyRecursively(dst, overwrite = true) else src.copyTo(dst, overwrite = true)
                    src.deleteRecursively()
                }.getOrDefault(false)
                return if (ok) {
                    ToolOutput(true, "已移动/重命名：`$srcRel` -> `$dstRel`")
                } else {
                    ToolOutput(false, "移动失败：`$srcRel` -> `$dstRel`")
                }
            }
        },
        object : AgentTool {
            override val name = "workspace_mkdir"
            override val category = "Workspace"
            override val description = "在工作区内创建目录（支持多级嵌套目录）。"
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchema = buildToolSchema {
                stringParam("path", "要创建的相对工作区目录路径，如 projects/Demo/_archive", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val rel = args.reqString("path").trim()
                if (rel.isEmpty()) return ToolOutput(false, "目录路径不能为空")
                val dir = context.workspace.resolveSafePath(rel)
                if (dir.exists()) return ToolOutput(true, "目录已存在：`$rel`")
                return if (dir.mkdirs()) {
                    ToolOutput(true, "已创建目录：`$rel`")
                } else {
                    ToolOutput(false, "创建目录失败：`$rel`")
                }
            }
        },
        object : AgentTool {
            override val name = "workspace_copy_file"
            override val category = "Workspace"
            override val description = "复制工作区内的文件或目录到目标路径（自动创建父目录，保留源文件）。"
            override val riskLevel = RiskLevel.MODERATE
            override val parametersSchema = buildToolSchema {
                stringParam("source_path", "源相对工作区路径（文件或目录）", required = true)
                stringParam("dest_path", "目标相对工作区路径", required = true)
                booleanParam("overwrite", "目标已存在时是否覆盖，默认 false")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val srcRel = args.reqString("source_path").trim()
                val dstRel = args.reqString("dest_path").trim()
                val overwrite = args.optBoolean("overwrite", false)
                val src = resolveExistingWorkspaceFile(srcRel, context)
                if (!src.exists()) return ToolOutput(false, "复制失败：源路径不存在 ($srcRel)")
                val dst = context.workspace.resolveSafePath(dstRel)
                if (dst.exists() && !overwrite) {
                    return ToolOutput(false, "复制失败：目标已存在 ($dstRel)，如需覆盖请传 overwrite=true")
                }
                dst.parentFile?.mkdirs()
                val ok = runCatching {
                    if (src.isDirectory) {
                        src.copyRecursively(dst, overwrite = overwrite)
                    } else {
                        src.copyTo(dst, overwrite = overwrite)
                        true
                    }
                }.getOrDefault(false)
                return if (ok) {
                    ToolOutput(true, "已复制：`$srcRel` -> `$dstRel`")
                } else {
                    ToolOutput(false, "复制失败：`$srcRel` -> `$dstRel`")
                }
            }
        },
        object : AgentTool {
            override val name = "workspace_zip_archive"
            override val category = "Workspace"
            override val description = "压缩打包工作区文件/目录为 .zip 归档，或将 .zip 压缩包安全解压到指定目录（内置 Zip-Slip 越界防护）。"
            override val riskLevel = RiskLevel.MODERATE
            override val parametersSchema = buildToolSchema {
                stringParam("action", "操作类型：compress（打包压缩）或 extract（解压）", required = true, enumValues = listOf("compress", "extract"))
                stringParam("archive_path", "zip 压缩包的相对工作区路径，如 deliverables/bundle.zip", required = true)
                stringParam("source_paths", "compress 模式下待打包的源路径，多个路径用 `|` 分隔，如 reports/a.pdf|assets/logo.png")
                stringParam("dest_dir", "extract 模式下的解压目标目录相对路径，如 unpacked/pkg")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val action = args.reqString("action").lowercase()
                val archiveRel = args.reqString("archive_path").trim()
                if (archiveRel.isEmpty()) return ToolOutput(false, "archive_path 不能为空")

                return when (action) {
                    "compress" -> {
                        val rawSources = args.reqString("source_paths")
                            .split("|", "\n")
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                        if (rawSources.isEmpty()) {
                            return ToolOutput(false, "compress 模式需提供 source_paths（可用 | 分隔多个文件或目录）")
                        }
                        val archiveFile = context.workspace.resolveSafePath(archiveRel)
                        archiveFile.parentFile?.mkdirs()
                        var entryCount = 0
                        val err = runCatching {
                            ZipOutputStream(BufferedOutputStream(FileOutputStream(archiveFile))).use { zos ->
                                fun addFile(file: File, entryName: String) {
                                    if (file.canonicalFile == archiveFile.canonicalFile) return
                                    if (file.isDirectory) {
                                        val children = file.listFiles().orEmpty().sortedBy { it.name }
                                        if (children.isEmpty()) {
                                            zos.putNextEntry(ZipEntry("${entryName.trimEnd('/')}/"))
                                            zos.closeEntry()
                                        } else {
                                            children.forEach { child ->
                                                addFile(child, "${entryName.trimEnd('/')}/${child.name}")
                                            }
                                        }
                                    } else if (file.isFile) {
                                        zos.putNextEntry(ZipEntry(entryName.replace('\\', '/')))
                                        BufferedInputStream(FileInputStream(file)).use { it.copyTo(zos) }
                                        zos.closeEntry()
                                        entryCount++
                                    }
                                }
                                for (srcRel in rawSources) {
                                    val src = resolveExistingWorkspaceFile(srcRel, context)
                                    if (!src.exists()) throw IllegalArgumentException("源路径不存在: $srcRel")
                                    addFile(src, src.name)
                                }
                            }
                        }.exceptionOrNull()
                        if (err != null) {
                            ToolOutput(false, "压缩失败：${err.message}")
                        } else {
                            ToolOutput(
                                success = true,
                                text = "已打包压缩 `$archiveRel`（共 $entryCount 个文件，大小 ${archiveFile.length()} 字节）",
                                generatedFilePath = archiveFile.absolutePath
                            )
                        }
                    }

                    "extract" -> {
                        val archiveFile = resolveExistingWorkspaceFile(archiveRel, context)
                        if (!archiveFile.exists() || !archiveFile.isFile) {
                            return ToolOutput(false, "解压失败：压缩包不存在 ($archiveRel)")
                        }
                        val destRel = args.optString("dest_dir", archiveFile.nameWithoutExtension)
                        val destDir = context.workspace.resolveSafePath(destRel).apply { mkdirs() }
                        val canonicalDest = destDir.canonicalPath + File.separator
                        var extracted = 0
                        val err = runCatching {
                            ZipInputStream(BufferedInputStream(FileInputStream(archiveFile))).use { zis ->
                                var entry = zis.nextEntry
                                while (entry != null) {
                                    val outFile = File(destDir, entry.name)
                                    val outCanon = outFile.canonicalPath
                                    if (!outCanon.startsWith(canonicalDest) && outCanon != destDir.canonicalPath) {
                                        throw SecurityException("拦截 Zip-Slip 越界路径: ${entry.name}")
                                    }
                                    if (entry.isDirectory) {
                                        outFile.mkdirs()
                                    } else {
                                        outFile.parentFile?.mkdirs()
                                        BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                                            zis.copyTo(bos)
                                        }
                                        extracted++
                                    }
                                    zis.closeEntry()
                                    entry = zis.nextEntry
                                }
                            }
                        }.exceptionOrNull()
                        if (err != null) {
                            ToolOutput(false, "解压失败：${err.message}")
                        } else {
                            ToolOutput(true, "已安全解压 `$archiveRel` -> `$destRel`（共解压 $extracted 个文件）")
                        }
                    }

                    else -> ToolOutput(false, "不支持的 action：$action，仅支持 compress 或 extract。")
                }
            }
        },
        object : AgentTool {
            override val name = "http_request_and_download"
            override val category = "Network"
            override val description = "发起直接 HTTP/HTTPS 请求（GET/POST/PUT/DELETE 调用 REST JSON API 或 Webhook），或将远程图片、音频/BGM、ZIP 等二进制文件直接下载保存到工作区。"
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchema = buildToolSchema {
                stringParam("url", "完整的 http:// 或 https:// URL", required = true)
                stringParam("method", "HTTP 方法，默认 GET", enumValues = listOf("GET", "POST", "PUT", "DELETE", "HEAD"))
                stringParam("headers_json", "可选：JSON 对象格式的自定义请求头，例如 {\"Authorization\":\"Bearer ...\"}")
                stringParam("body", "可选：POST/PUT 请求体文本（通常为 JSON 字符串）")
                stringParam("save_to_path", "可选：若指定相对工作区路径（如 assets/bgm.mp3），则以二进制流直接下载保存文件并返回大小与路径")
                intParam("timeout_sec", "超时秒数，默认 30（上限 120）")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val urlStr = args.reqString("url")
                if (!urlStr.startsWith("http://") && !urlStr.startsWith("https://")) {
                    return ToolOutput(false, "URL 必须以 http:// 或 https:// 开头")
                }
                val method = args.optString("method", "GET").uppercase()
                val headersRaw = args.optString("headers_json")
                val body = (args["body"] as? JsonPrimitive)?.contentOrNull
                val saveToPath = args.optString("save_to_path")
                val timeoutMs = args.optInt("timeout_sec", 30).coerceIn(3, 120) * 1000

                val customHeaders = mutableMapOf<String, String>()
                if (headersRaw.isNotEmpty()) {
                    runCatching {
                        val obj = Json.parseToJsonElement(headersRaw).jsonObject
                        obj.forEach { (k, v) ->
                            customHeaders[k] = v.jsonPrimitive.content
                        }
                    }.onFailure {
                        return ToolOutput(false, "headers_json 解析失败：${it.message}")
                    }
                }

                return runCatching {
                    var currentUrl = urlStr
                    var conn: HttpURLConnection? = null
                    var statusCode = 0
                    for (redirectHop in 0..4) {
                        val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                            requestMethod = method
                            connectTimeout = timeoutMs
                            readTimeout = timeoutMs
                            instanceFollowRedirects = false
                            setRequestProperty("User-Agent", "PocketForge-Agent/2.0")
                            customHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                            if (body != null && method in setOf("POST", "PUT", "DELETE")) {
                                doOutput = true
                                if (customHeaders.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                                }
                                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                            }
                        }
                        statusCode = c.responseCode
                        if (statusCode in setOf(301, 302, 303, 307, 308)) {
                            val loc = c.getHeaderField("Location")
                            c.disconnect()
                            if (loc.isNullOrBlank()) {
                                conn = c
                                break
                            }
                            currentUrl = URL(URL(currentUrl), loc).toString()
                            continue
                        }
                        conn = c
                        break
                    }
                    val finalConn = conn ?: return ToolOutput(false, "HTTP 连接未能建立")
                    try {
                        val contentType = finalConn.contentType ?: "application/octet-stream"
                        val stream = if (statusCode in 200..299) finalConn.inputStream else (finalConn.errorStream ?: finalConn.inputStream)
                        if (saveToPath.isNotEmpty() && statusCode in 200..299) {
                            val outFile = context.workspace.resolveSafePath(saveToPath)
                            outFile.parentFile?.mkdirs()
                            var totalBytes = 0L
                            stream.use { input ->
                                BufferedOutputStream(FileOutputStream(outFile)).use { output ->
                                    val buf = ByteArray(16 * 1024)
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        output.write(buf, 0, n)
                                        totalBytes += n
                                    }
                                }
                            }
                            ToolOutput(
                                success = true,
                                text = "HTTP $statusCode 下载成功：`$saveToPath` (${totalBytes} 字节, Content-Type: $contentType)",
                                generatedFilePath = outFile.absolutePath
                            )
                        } else {
                            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                            val clipped = if (text.length > 16_000) text.take(16_000) + "\n...[响应过长已截断，共 ${text.length} 字符]" else text
                            ToolOutput(
                                success = statusCode in 200..299,
                                text = "HTTP $statusCode ($contentType)\n$clipped"
                            )
                        }
                    } finally {
                        finalConn.disconnect()
                    }
                }.getOrElse { e ->
                    ToolOutput(false, "HTTP 请求失败：${e.message ?: e::class.java.simpleName}")
                }
            }
        },
        object : AgentTool {
            override val name = "workspace_grep_search"
            override val category = "Workspace"
            override val description = "跨文件极速搜索工作区内的代码符号、报错关键字或正则模式，直接返回 `文件路径:行号 | 内容`，适合先定位再局部阅读。"
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchema = buildToolSchema {
                stringParam("query", "要搜索的关键字或正则表达式", required = true)
                stringParam("path_prefix", "可选：限定搜索子目录，如 projects/DemoApp", required = false)
                intParam("max_results", "最大返回条数，默认 40（上限 100）")
                booleanParam("regex", "是否按正则匹配，默认 false（大小写不敏感子串搜索）")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val query = args.reqString("query")
                if (query.isEmpty()) return ToolOutput(false, "搜索失败：query 不能为空。")
                val prefix = args.optString("path_prefix", "").trim()
                val maxResults = args.optInt("max_results", 40).coerceIn(1, 100)
                val useRegex = args.optBoolean("regex", false)
                val compiledRegex = if (useRegex) {
                    runCatching { Regex(query, RegexOption.IGNORE_CASE) }.getOrElse {
                        return ToolOutput(false, "正则表达式无效：${it.message}")
                    }
                } else null

                val rootDir = if (prefix.isNotEmpty()) {
                    context.workspace.resolveSafePath(prefix)
                } else {
                    context.workspace.rootDir
                }
                if (!rootDir.exists()) return ToolOutput(false, "搜索目录不存在：$prefix")

                val skipDirs = setOf(".git", "build", "node_modules", ".gradle", "bin", "artifacts")
                val binaryExts = setOf("png", "jpg", "jpeg", "webp", "apk", "jar", "dex", "so", "zip", "pdf", "pptx", "docx", "mp3", "mp4")
                val hits = mutableListOf<String>()
                val baseAbs = context.workspace.rootDir.absolutePath.replace('\\', '/').trimEnd('/')

                fun walk(dir: File) {
                    if (hits.size >= maxResults) return
                    val children = dir.listFiles() ?: return
                    for (f in children.sortedBy { it.name }) {
                        if (hits.size >= maxResults) return
                        if (f.isDirectory) {
                            if (f.name in skipDirs) continue
                            walk(f)
                        } else if (f.isFile && f.length() <= 1_500_000L) {
                            val ext = f.extension.lowercase()
                            if (ext in binaryExts) continue
                            val relPath = f.absolutePath.replace('\\', '/').removePrefix("$baseAbs/")
                            runCatching {
                                f.useLines(Charsets.UTF_8) { seq ->
                                    var lineNo = 0
                                    for (line in seq) {
                                        lineNo++
                                        val matched = if (compiledRegex != null) {
                                            compiledRegex.containsMatchIn(line)
                                        } else {
                                            line.contains(query, ignoreCase = true)
                                        }
                                        if (matched) {
                                            hits += "$relPath:$lineNo | ${line.trim().take(160)}"
                                            if (hits.size >= maxResults) break
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                walk(rootDir)
                if (hits.isEmpty()) {
                    return ToolOutput(true, "未在 `${prefix.ifEmpty { "工作区" }}` 中搜到匹配 `$query` 的内容。")
                }
                val suffix = if (hits.size >= maxResults) "\n...（已达上限 $maxResults 条，可缩小 path_prefix 或关键词）" else ""
                return ToolOutput(true, "共命中 ${hits.size} 处：\n" + hits.joinToString("\n") + suffix)
            }
        },
        object : AgentTool {
            override val name = "ask_user_question"
            override val category = "Interaction"
            override val description = "在执行中途遇到关键需求歧义、互斥架构方案或缺少用户偏好时，弹出移动端交互式选择卡片向用户确认（支持单选、多选、推荐项与自定义补充）。提交后任务无缝续跑。简单细节或可自查事项请勿打扰用户。"
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchema: JsonObject = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("title", buildJsonObject {
                        put("type", "string")
                        put("description", "卡片标题（4~12字），如「确认实现方向」")
                    })
                    put("context_note", buildJsonObject {
                        put("type", "string")
                        put("description", "一句话背景说明，告诉用户为何需要做这个决策")
                    })
                    put("questions", buildJsonObject {
                        put("type", "array")
                        put("description", "1~4 个结构化问题")
                        put("items", buildJsonObject {
                            put("type", "object")
                            put("properties", buildJsonObject {
                                put("question", buildJsonObject {
                                    put("type", "string")
                                    put("description", "清晰简洁的问题描述")
                                })
                                put("multi_select", buildJsonObject {
                                    put("type", "boolean")
                                    put("description", "是否允许多选，默认 false")
                                })
                                put("allow_custom", buildJsonObject {
                                    put("type", "boolean")
                                    put("description", "是否允许用户自由补充输入，默认 true")
                                })
                                put("options", buildJsonObject {
                                    put("type", "array")
                                    put("description", "2~5 个选项，请将推荐项置顶并标记 recommended=true")
                                    put("items", buildJsonObject {
                                        put("type", "object")
                                        put("properties", buildJsonObject {
                                            put("label", buildJsonObject {
                                                put("type", "string")
                                                put("description", "简短选项名（2~14字）")
                                            })
                                            put("description", buildJsonObject {
                                                put("type", "string")
                                                put("description", "该选项的一句话利弊或效果说明")
                                            })
                                            put("recommended", buildJsonObject {
                                                put("type", "boolean")
                                                put("description", "是否为 AI 推荐方案")
                                            })
                                        })
                                        put("required", buildJsonArray { add(JsonPrimitive("label")) })
                                    })
                                })
                            })
                            put("required", buildJsonArray {
                                add(JsonPrimitive("question"))
                                add(JsonPrimitive("options"))
                            })
                        })
                    })
                })
                put("required", buildJsonArray { add(JsonPrimitive("questions")) })
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                // Handled directly by SessionAgentRuntime for mid-loop coroutine suspension.
                return ToolOutput(false, "ask_user_question 需在交互式会话运行时中执行。")
            }
        },
        object : AgentTool {
            override val name = "tool_activate_group"
            override val category = "Orchestration"
            override val description = "按需解锁垂直能力组的完整工具 Schema（如 remote_desktop / apk_builder / gui_automator / doc_research / github_vcs / media_studio / device_os / mcp_external）。解锁后本会话持续生效。"
            override val riskLevel = RiskLevel.SAFE
            override val parametersSchema: JsonObject = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("groups", buildJsonObject {
                        put("type", "array")
                        put("description", "要解锁的工具组 ID 列表，例如 [\"doc_research\", \"github_vcs\"]")
                        put("items", buildJsonObject { put("type", "string") })
                    })
                })
                put("required", buildJsonArray { add(JsonPrimitive("groups")) })
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                // Handled directly by SessionAgentRuntime to mutate session activatedToolGroups.
                return ToolOutput(false, "tool_activate_group 需在会话运行时中执行。")
            }
        }
    )

    private fun resolveExistingWorkspaceFile(rawRel: String, context: ToolExecutionContext): File {
        val direct = context.workspace.resolveSafePath(rawRel)
        if (direct.exists()) return direct
        if (!File(rawRel).isAbsolute) {
            val inSession = File(context.workspace.sessionDeliverablesDir(context.sessionId), rawRel.removePrefix("./"))
            if (inSession.exists()) return inSession
        }
        return direct
    }
}
