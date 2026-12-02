package com.pocketforge.capabilities.github

import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.common.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Pure On-Device Git Engine powered by Eclipse JGit (Zero Linux `git` CLI required!).
 */
class LocalGitEngine(
    private val workspace: WorkspaceManager,
    private val vault: SecureVault
) {
    private fun credentialsProvider(): UsernamePasswordCredentialsProvider? {
        val pat = vault.getSecret(SecureVault.KEY_GITHUB_PAT)?.trim()
        return if (!pat.isNullOrEmpty()) {
            UsernamePasswordCredentialsProvider("x-access-token", pat)
        } else null
    }

    suspend fun cloneOrInitRepository(
        repoName: String,
        remoteUrl: String? = null,
        branch: String? = null
    ): File = withContext(Dispatchers.IO) {
        val safeName = repoName.replace(Regex("[^a-zA-Z0-9_.\\-]"), "_")
        val targetDir = File(workspace.repositoriesDir, safeName)

        if (remoteUrl.isNullOrBlank()) {
            targetDir.mkdirs()
            Git.init().setDirectory(targetDir).call().close()
            return@withContext targetDir
        }

        if (File(targetDir, ".git").exists()) {
            Git.open(targetDir).use { git ->
                val pullCmd = git.pull()
                credentialsProvider()?.let { pullCmd.setCredentialsProvider(it) }
                runCatching { pullCmd.call() }
            }
            return@withContext targetDir
        }

        targetDir.deleteRecursively()
        val cloneCmd = Git.cloneRepository()
            .setURI(remoteUrl)
            .setDirectory(targetDir)
            .setCloneAllBranches(false)
        if (!branch.isNullOrBlank()) cloneCmd.setBranch(branch)
        credentialsProvider()?.let { cloneCmd.setCredentialsProvider(it) }
        cloneCmd.call().close()
        targetDir
    }

    suspend fun statusAndDiff(repoDir: File): String = withContext(Dispatchers.IO) {
        Git.open(repoDir).use { git ->
            val status = git.status().call()
            val diffOut = ByteArrayOutputStream()
            DiffFormatter(diffOut).use { df ->
                df.setRepository(git.repository)
                val diffs = git.diff().call()
                diffs.take(25).forEach { df.format(it) }
            }
            buildString {
                appendLine("### 本地仓库状态: `${repoDir.name}` (分支: `${git.repository.branch}`)")
                appendLine("- 新增未跟踪: ${status.untracked.size} | 已修改: ${status.modified.size} | 已暂存: ${status.added.size + status.changed.size}")
                if (status.modified.isNotEmpty()) appendLine("- 修改文件: ${status.modified.joinToString()}")
                if (status.untracked.isNotEmpty()) appendLine("- 新增文件: ${status.untracked.take(15).joinToString()}")
                val patch = diffOut.toString(Charsets.UTF_8.name())
                if (patch.isNotBlank()) {
                    appendLine("\n```diff")
                    appendLine(patch.take(3_500))
                    appendLine("```")
                }
            }
        }
    }

    suspend fun checkoutBranch(repoDir: File, branchName: String, createNew: Boolean): String =
        withContext(Dispatchers.IO) {
            Git.open(repoDir).use { git ->
                git.checkout()
                    .setCreateBranch(createNew)
                    .setName(branchName)
                    .call()
                "已切换到分支 `$branchName` (createNew=$createNew)"
            }
        }

    suspend fun commitAndOptionalPush(
        repoDir: File,
        message: String,
        authorName: String = "PocketForge Agent",
        authorEmail: String = "agent@pocketforge.local",
        pushToRemote: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        Git.open(repoDir).use { git ->
            git.add().addFilepattern(".").call()
            val commit = git.commit()
                .setMessage(message)
                .setAuthor(authorName, authorEmail)
                .setCommitter(authorName, authorEmail)
                .call()
            val shortSha = commit.name.take(8)
            if (!pushToRemote) {
                return@use "已完成本地 Git 提交 `$shortSha`: $message"
            }
            val creds = credentialsProvider()
                ?: return@use "已完成本地提交 `$shortSha`，但未配置 GitHub Personal Access Token，无法推送远端。"
            val pushRes = git.push().setCredentialsProvider(creds).call()
            val pushSummary = pushRes.flatMap { it.remoteUpdates }.joinToString { "${it.remoteName}:${it.status}" }
            "已提交 `$shortSha` 并推送至远端 ($pushSummary)"
        }
    }

    suspend fun listLocalRepos(): List<File> = withContext(Dispatchers.IO) {
        workspace.repositoriesDir.listFiles()
            ?.filter { it.isDirectory && File(it, ".git").exists() }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }
}
