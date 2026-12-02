package com.pocketforge.capabilities.github

import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.runtime.AgentTool
import com.pocketforge.core.runtime.ToolExecutionContext
import com.pocketforge.core.runtime.ToolOutput
import com.pocketforge.core.runtime.buildToolSchema
import com.pocketforge.core.runtime.optBoolean
import com.pocketforge.core.runtime.optInt
import com.pocketforge.core.runtime.optString
import com.pocketforge.core.runtime.reqString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Full GitHub REST v3 Platform Client:
 * - Repository & Code Search
 * - Pull Request & Issue Creation / Inspection
 * - GitHub Actions Remote Workflow Dispatch & Status Polling (Cloud APK Fallback)
 * - GitHub Release Creation + Direct Phone-Compiled APK Asset Upload!
 */
class GitHubPlatformClient(
    private val vault: SecureVault,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun Request.Builder.applyGitHubHeaders(): Request.Builder {
        addHeader("Accept", "application/vnd.github+json")
        addHeader("X-GitHub-Api-Version", "2022-11-28")
        addHeader("User-Agent", "PocketForge-Android-Agent/1.0")
        vault.getSecret(SecureVault.KEY_GITHUB_PAT)?.trim()?.takeIf { it.isNotEmpty() }?.let { pat ->
            addHeader("Authorization", "Bearer $pat")
        }
        return this
    }

    suspend fun searchRepositories(query: String, limit: Int = 8): String = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://api.github.com/search/repositories?q=$encoded&sort=stars&per_page=${limit.coerceIn(1, 20)}")
            .applyGitHubHeaders()
            .get()
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) return@withContext "GitHub 搜索失败 HTTP ${resp.code}: ${raw.take(300)}"
            val items = json.parseToJsonElement(raw).jsonObject["items"]?.jsonArray.orEmpty()
            if (items.isEmpty()) return@withContext "未找到匹配 `$query` 的仓库。"
            buildString {
                appendLine("### GitHub 仓库检索结果 (`$query`)")
                items.forEachIndexed { idx, el ->
                    val o = el.jsonObject
                    val fullName = o["full_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val stars = o["stargazers_count"]?.jsonPrimitive?.intOrNull ?: 0
                    val lang = o["language"]?.jsonPrimitive?.contentOrNull ?: "N/A"
                    val desc = o["description"]?.jsonPrimitive?.contentOrNull ?: ""
                    val cloneUrl = o["clone_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    appendLine("${idx + 1}. **$fullName** (⭐ $stars | $lang)")
                    appendLine("   - 简介: $desc")
                    appendLine("   - Clone: `$cloneUrl`")
                }
            }
        }
    }

    suspend fun createIssueOrPullRequest(
        ownerRepo: String,
        isPullRequest: Boolean,
        title: String,
        body: String,
        headBranch: String = "",
        baseBranch: String = "main"
    ): String = withContext(Dispatchers.IO) {
        if (!vault.hasSecret(SecureVault.KEY_GITHUB_PAT)) {
            return@withContext "未配置 GitHub PAT 令牌，请先在「密钥保险箱」填入 GitHub Personal Access Token。"
        }
        val endpoint = if (isPullRequest) {
            "https://api.github.com/repos/$ownerRepo/pulls"
        } else {
            "https://api.github.com/repos/$ownerRepo/issues"
        }
        val payload = buildJsonObject {
            put("title", title)
            put("body", body)
            if (isPullRequest) {
                put("head", headBranch)
                put("base", baseBranch)
            }
        }
        val req = Request.Builder()
            .url(endpoint)
            .applyGitHubHeaders()
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) return@withContext "GitHub API 错误 HTTP ${resp.code}: ${raw.take(350)}"
            val obj = json.parseToJsonElement(raw).jsonObject
            val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val number = obj["number"]?.jsonPrimitive?.intOrNull ?: 0
            "成功创建 ${if (isPullRequest) "Pull Request" else "Issue"} #$number: $htmlUrl"
        }
    }

    suspend fun triggerWorkflowDispatch(
        ownerRepo: String,
        workflowFileName: String,
        gitRef: String = "main"
    ): String = withContext(Dispatchers.IO) {
        if (!vault.hasSecret(SecureVault.KEY_GITHUB_PAT)) {
            return@withContext "需要配置 GitHub PAT 才能触发 GitHub Actions 云端构建。"
        }
        val payload = buildJsonObject { put("ref", gitRef) }
        val req = Request.Builder()
            .url("https://api.github.com/repos/$ownerRepo/actions/workflows/$workflowFileName/dispatches")
            .applyGitHubHeaders()
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (resp.code in 200..204) {
                "已成功触发 `$ownerRepo` 的 GitHub Actions 工作流 `$workflowFileName` (ref=$gitRef)！"
            } else {
                "触发工作流失败 HTTP ${resp.code}: ${resp.body?.string()?.take(300)}"
            }
        }
    }

    suspend fun publishReleaseWithApk(
        ownerRepo: String,
        tagName: String,
        releaseName: String,
        notes: String,
        apkFile: File?
    ): String = withContext(Dispatchers.IO) {
        if (!vault.hasSecret(SecureVault.KEY_GITHUB_PAT)) {
            return@withContext "需要配置 GitHub PAT 才能创建 GitHub Release 并上传签名 APK。"
        }
        val payload = buildJsonObject {
            put("tag_name", tagName)
            put("name", releaseName)
            put("body", notes)
            put("draft", false)
            put("prerelease", false)
        }
        val createReq = Request.Builder()
            .url("https://api.github.com/repos/$ownerRepo/releases")
            .applyGitHubHeaders()
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        httpClient.newCall(createReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) return@withContext "创建 Release 失败 HTTP ${resp.code}: ${raw.take(350)}"
            val relObj = json.parseToJsonElement(raw).jsonObject
            val releaseId = relObj["id"]?.jsonPrimitive?.intOrNull ?: 0
            val htmlUrl = relObj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty()

            if (apkFile != null && apkFile.exists()) {
                val uploadUrl = "https://uploads.github.com/repos/$ownerRepo/releases/$releaseId/assets?name=${URLEncoder.encode(apkFile.name, "UTF-8")}"
                val uploadReq = Request.Builder()
                    .url(uploadUrl)
                    .applyGitHubHeaders()
                    .post(apkFile.asRequestBody("application/vnd.android.package-archive".toMediaType()))
                    .build()
                httpClient.newCall(uploadReq).execute().use { upResp ->
                    if (!upResp.isSuccessful) {
                        return@withContext "Release 已创建 ($htmlUrl)，但上传 APK 附件失败 HTTP ${upResp.code}"
                    }
                }
                return@withContext "已成功发布 GitHub Release `$tagName` 并上传手机端编译签名产物 `${apkFile.name}`！\n访问地址: $htmlUrl"
            }
            "已成功发布 GitHub Release `$tagName`: $htmlUrl"
        }
    }
}

object GitHubTools {
    fun createAll(
        gitEngine: LocalGitEngine,
        githubClient: GitHubPlatformClient
    ): List<AgentTool> = listOf(
        object : AgentTool {
            override val name = "github_search_repos"
            override val category = "GitHub"
            override val description = "搜索 GitHub 开源仓库（按 Star 排序返回简介与 Clone URL）。"
            override val parametersSchema = buildToolSchema {
                stringParam("query", "搜索关键词，如 android-agent language:kotlin", required = true)
                intParam("limit", "返回数量，默认 8")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val res = githubClient.searchRepositories(args.reqString("query"), args.optInt("limit", 8))
                return ToolOutput(true, res)
            }
        },
        object : AgentTool {
            override val name = "git_clone_or_init"
            override val category = "GitHub"
            override val description = "使用纯端侧 JGit 引擎克隆远程 GitHub 仓库或初始化本地 Git 仓库（无需系统 git 命令行）。"
            override val parametersSchema = buildToolSchema {
                stringParam("repo_name", "本地仓库目录名", required = true)
                stringParam("remote_url", "远程 HTTPS Clone URL，留空则执行 git init")
                stringParam("branch", "指定克隆分支名（可选）")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val dir = gitEngine.cloneOrInitRepository(
                    repoName = args.reqString("repo_name"),
                    remoteUrl = args.optString("remote_url").ifBlank { null },
                    branch = args.optString("branch").ifBlank { null }
                )
                return ToolOutput(true, "本地 Git 仓库就绪: ${dir.absolutePath}", generatedFilePath = dir.absolutePath)
            }
        },
        object : AgentTool {
            override val name = "git_status_diff"
            override val category = "GitHub"
            override val description = "查看本地 Git 仓库的当前分支、文件变更状态与 Unified Diff 补丁。"
            override val parametersSchema = buildToolSchema {
                stringParam("repo_name", "本地仓库目录名（位于 repositories/ 下）", required = true)
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val dir = File(context.workspace.repositoriesDir, args.reqString("repo_name"))
                if (!dir.exists()) return ToolOutput(false, "本地仓库不存在: ${dir.absolutePath}")
                return ToolOutput(true, gitEngine.statusAndDiff(dir))
            }
        },
        object : AgentTool {
            override val name = "git_branch_checkout"
            override val category = "GitHub"
            override val description = "在本地 Git 仓库创建或切换分支。"
            override val parametersSchema = buildToolSchema {
                stringParam("repo_name", "本地仓库目录名", required = true)
                stringParam("branch_name", "目标分支名", required = true)
                booleanParam("create_new", "是否新建分支，默认 true")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val dir = File(context.workspace.repositoriesDir, args.reqString("repo_name"))
                val res = gitEngine.checkoutBranch(dir, args.reqString("branch_name"), args.optBoolean("create_new", true))
                return ToolOutput(true, res)
            }
        },
        object : AgentTool {
            override val name = "git_commit_and_push"
            override val category = "GitHub"
            override val description = "暂存本地仓库所有变更并创建 Git Commit，可选直接推送至 GitHub 远端。"
            override val riskLevel = RiskLevel.MODERATE
            override val parametersSchema = buildToolSchema {
                stringParam("repo_name", "本地仓库目录名", required = true)
                stringParam("commit_message", "提交说明", required = true)
                booleanParam("push_to_remote", "是否同时执行 git push，默认 false")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val dir = File(context.workspace.repositoriesDir, args.reqString("repo_name"))
                val out = gitEngine.commitAndOptionalPush(
                    repoDir = dir,
                    message = args.reqString("commit_message"),
                    pushToRemote = args.optBoolean("push_to_remote", false)
                )
                return ToolOutput(true, out)
            }
        },
        object : AgentTool {
            override val name = "github_create_pr_or_issue"
            override val category = "GitHub"
            override val description = "在指定 GitHub 仓库创建 Pull Request 或 Issue。"
            override val riskLevel = RiskLevel.MODERATE
            override val parametersSchema = buildToolSchema {
                stringParam("owner_repo", "格式 owner/repo", required = true)
                booleanParam("is_pull_request", "true 创建 PR，false 创建 Issue", required = true)
                stringParam("title", "标题", required = true)
                stringParam("body", "Markdown 正文说明", required = true)
                stringParam("head_branch", "PR 源分支（创建 PR 时必填）")
                stringParam("base_branch", "PR 目标分支，默认 main")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val out = githubClient.createIssueOrPullRequest(
                    ownerRepo = args.reqString("owner_repo"),
                    isPullRequest = args.optBoolean("is_pull_request", false),
                    title = args.reqString("title"),
                    body = args.reqString("body"),
                    headBranch = args.optString("head_branch"),
                    baseBranch = args.optString("base_branch", "main")
                )
                return ToolOutput(true, out)
            }
        },
        object : AgentTool {
            override val name = "github_publish_apk_release"
            override val category = "GitHub"
            override val description = "创建 GitHub Release 并将手机本地编译签名的 .apk 文件作为附件直接发布上线。"
            override val riskLevel = RiskLevel.HIGH_RISK
            override val parametersSchema = buildToolSchema {
                stringParam("owner_repo", "格式 owner/repo", required = true)
                stringParam("tag_name", "版本标签，如 v1.0.0", required = true)
                stringParam("release_name", "发布标题", required = true)
                stringParam("notes", "更新日志 Markdown", required = true)
                stringParam("apk_path", "可选：要上传的签名 APK 路径")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val apkPath = args.optString("apk_path")
                val apkFile = if (apkPath.isNotBlank()) context.workspace.resolveSafePath(apkPath) else null
                val out = githubClient.publishReleaseWithApk(
                    ownerRepo = args.reqString("owner_repo"),
                    tagName = args.reqString("tag_name"),
                    releaseName = args.reqString("release_name"),
                    notes = args.reqString("notes"),
                    apkFile = apkFile
                )
                return ToolOutput(true, out)
            }
        }
    )
}
