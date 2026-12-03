package com.pocketforge.core.runtime

import com.pocketforge.core.common.ArtifactBlobStore
import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.common.WorkspaceManager
import com.pocketforge.core.llmgateway.ImageInlinePayload
import com.pocketforge.core.llmgateway.ToolSchemaSpec
import com.pocketforge.core.memory.HybridMemoryEngine
import com.pocketforge.core.memory.ProceduralSkill
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class ToolExecutionContext(
    val sessionId: String,
    val currentRole: SubAgentRole,
    val workspace: WorkspaceManager,
    val artifactStore: ArtifactBlobStore,
    val memoryEngine: HybridMemoryEngine,
    val onProgressLog: (String) -> Unit = {}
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
                file.writeText(content, Charsets.UTF_8)
                val isProjectSource = file.absolutePath.replace('\\', '/').contains("/projects/")
                return ToolOutput(
                    success = true,
                    text = "已写入文件 ${file.absolutePath} (${content.length} 字符)",
                    generatedFilePath = if (isProjectSource) null else file.absolutePath
                )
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
        }
    )
}
