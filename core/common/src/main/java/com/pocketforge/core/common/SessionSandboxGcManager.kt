package com.pocketforge.core.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Commercial Dual-Level Session Sandbox & Orphan Residual Garbage Collector.
 * Separates protected formal deliverables (.apk, .pdf, .docx, .xlsx, .mp4)
 * from temporary build/frame/offload residuals (.class, unaligned .dex, art_*.txt, virtual frames),
 * detects orphaned session directories, enforces TTL rules, and exports AES-256 backups.
 */
class SessionSandboxGcManager(
    private val workspace: WorkspaceManager,
    private val vault: SecureVault
) {
    companion object {
        const val GLOBAL_SHARED_SESSION_ID = "__global_shared__"
        private const val KEY_GC_RULES_JSON = "gc_lifecycle_rules_json"
        private val DELIVERABLE_EXTS = setOf("apk", "pdf", "docx", "xlsx", "pptx", "mp4", "md", "zip")
        private val RESIDUAL_EXTS = setOf("class", "dex", "tmp", "log", "raw")
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _rulesFlow = MutableStateFlow(loadPersistedRules())
    val rulesFlow: StateFlow<GcLifecycleRules> = _rulesFlow.asStateFlow()

    private val _globalStorageFlow = MutableStateFlow(GlobalStorageSummary())
    val globalStorageFlow: StateFlow<GlobalStorageSummary> = _globalStorageFlow.asStateFlow()

    fun updateRules(newRules: GcLifecycleRules) {
        _rulesFlow.value = newRules
        vault.putSecret(KEY_GC_RULES_JSON, json.encodeToString(newRules))
    }

    private fun loadPersistedRules(): GcLifecycleRules {
        val raw = vault.getSecret(KEY_GC_RULES_JSON) ?: return GcLifecycleRules()
        return runCatching { json.decodeFromString<GcLifecycleRules>(raw) }.getOrDefault(GcLifecycleRules())
    }

    fun writeSessionResidualLog(sessionId: String, fileName: String, content: String): File {
        val out = File(workspace.sessionResidualsDir(sessionId), fileName)
        out.writeText(content, Charsets.UTF_8)
        return out
    }

    fun registerSessionDeliverableCopy(sessionId: String, sourceFile: File): File {
        if (!sourceFile.exists() || !sourceFile.isFile) return sourceFile
        // Do NOT copy raw Android project source code (e.g. MainActivity.java / AndroidManifest.xml) as deliverables!
        val normalizedPath = sourceFile.absolutePath.replace('\\', '/')
        if (normalizedPath.contains("/projects/") && !sourceFile.name.endsWith(".apk", ignoreCase = true)) {
            return sourceFile
        }
        val dest = File(workspace.sessionDeliverablesDir(sessionId), sourceFile.name)
        if (sourceFile.canonicalPath != dest.canonicalPath) {
            runCatching { sourceFile.copyTo(dest, overwrite = true) }
        }
        return dest
    }

    /**
     * Enforces 50MB ring buffer on virtual display capture frames when rule is active.
     */
    fun enforceVirtualFrameRingBuffer() {
        if (!_rulesFlow.value.ringBufferVirtualFrames50M) return
        val files = workspace.virtualFramesDir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() }.orEmpty()
        var total = files.sumOf { it.length() }
        val limitBytes = 50L * 1024L * 1024L
        for (f in files) {
            if (total <= limitBytes) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    fun scanAllStorage(activeAndArchivedSessionIds: Set<String>, activeCurrentSessionId: String): GlobalStorageSummary {
        val entries = ArrayList<SandboxFileEntry>(128)
        var delivBytes = 0L
        var residBytes = 0L
        var orphanBytes = 0L

        // 1. Per-session isolated directories
        workspace.sessionsRootDir.listFiles()?.filter { it.isDirectory }?.forEach { sessDir ->
            val sid = sessDir.name
            val isOrphanSession = sid !in activeAndArchivedSessionIds
            sessDir.walkTopDown().filter { it.isFile }.forEach { f ->
                val kind = when {
                    isOrphanSession -> SandboxFileKind.ORPHAN
                    f.path.contains("residuals") -> SandboxFileKind.RESIDUAL
                    f.extension.lowercase(Locale.US) in RESIDUAL_EXTS -> SandboxFileKind.RESIDUAL
                    else -> SandboxFileKind.DELIVERABLE
                }
                val entry = SandboxFileEntry(
                    id = "${sid}_${f.name}_${f.lastModified()}",
                    sessionId = sid,
                    name = f.name,
                    absolutePath = f.absolutePath,
                    relativePath = f.relativeTo(workspace.rootDir).path.replace('\\', '/'),
                    kind = kind,
                    description = when (kind) {
                        SandboxFileKind.DELIVERABLE -> "会话正式交付产物 (受保护)"
                        SandboxFileKind.RESIDUAL -> "会话过程缓存 / 工具卸载日志"
                        SandboxFileKind.ORPHAN -> "已删或中断会话遗留孤儿碎片"
                    },
                    sizeBytes = f.length(),
                    lastModifiedMs = f.lastModified()
                )
                entries += entry
                when (kind) {
                    SandboxFileKind.DELIVERABLE -> delivBytes += f.length()
                    SandboxFileKind.RESIDUAL -> residBytes += f.length()
                    SandboxFileKind.ORPHAN -> orphanBytes += f.length()
                }
            }
        }

        // 2. Shared APK projects intermediates (NEVER stamp onto activeCurrentSessionId!)
        workspace.projectsDir.walkTopDown().filter { it.isFile }.forEach { f ->
            val isBuildIntermediate = f.path.contains("build_pocketforge") && !f.name.endsWith("-signed.apk")
            if (isBuildIntermediate) {
                entries += SandboxFileEntry(
                    id = "proj_res_${f.absolutePath.hashCode()}",
                    sessionId = GLOBAL_SHARED_SESSION_ID,
                    name = f.name,
                    absolutePath = f.absolutePath,
                    relativePath = f.relativeTo(workspace.rootDir).path.replace('\\', '/'),
                    kind = SandboxFileKind.RESIDUAL,
                    description = "APK 编译中间体 (.class / 未对齐 .dex / 临时包)",
                    sizeBytes = f.length(),
                    lastModifiedMs = f.lastModified()
                )
                residBytes += f.length()
            }
        }

        // Track deliverable filenames already owned by specific sessions/Spaces so global archive copies don't duplicate or leak!
        val sessionClaimedNames = entries
            .filter { it.kind == SandboxFileKind.DELIVERABLE }
            .map { it.name }
            .toHashSet()

        // 3. Global signed APKs, Documents & Media outputs (unclaimed/seed items stay in GLOBAL_SHARED_SESSION_ID, NEVER leaking into Spaces!)
        listOf(workspace.apkOutputDir, workspace.documentsDir, workspace.mediaOutputDir).forEach { dir ->
            dir.listFiles()?.filter { it.isFile }?.forEach { f ->
                val isTempInput = f.name.startsWith("input_")
                if (!isTempInput && f.name in sessionClaimedNames) {
                    return@forEach
                }
                val kind = if (isTempInput) SandboxFileKind.RESIDUAL else SandboxFileKind.DELIVERABLE
                entries += SandboxFileEntry(
                    id = "out_${f.absolutePath.hashCode()}",
                    sessionId = GLOBAL_SHARED_SESSION_ID,
                    name = f.name,
                    absolutePath = f.absolutePath,
                    relativePath = f.relativeTo(workspace.rootDir).path.replace('\\', '/'),
                    kind = kind,
                    description = if (isTempInput) "音视频/图像临时输入副本" else "全局作品库资产 (${f.extension.uppercase()})",
                    sizeBytes = f.length(),
                    lastModifiedMs = f.lastModified()
                )
                if (kind == SandboxFileKind.DELIVERABLE) delivBytes += f.length() else residBytes += f.length()
            }
        }

        // 4. Offloaded large tool blobs & virtual display frame dumps
        listOf(workspace.artifactsDir, workspace.virtualFramesDir).forEach { dir ->
            dir.listFiles()?.filter { it.isFile }?.forEach { f ->
                val ageDays = (System.currentTimeMillis() - f.lastModified()) / (86_400_000L)
                val kind = if (ageDays >= 7) SandboxFileKind.ORPHAN else SandboxFileKind.RESIDUAL
                entries += SandboxFileEntry(
                    id = "tmp_${f.absolutePath.hashCode()}",
                    sessionId = GLOBAL_SHARED_SESSION_ID,
                    name = f.name,
                    absolutePath = f.absolutePath,
                    relativePath = f.relativeTo(workspace.rootDir).path.replace('\\', '/'),
                    kind = kind,
                    description = if (dir == workspace.virtualFramesDir) "后台虚拟副屏截屏帧缓存" else "超长工具输出防爆窗转存文件",
                    sizeBytes = f.length(),
                    lastModifiedMs = f.lastModified()
                )
                if (kind == SandboxFileKind.ORPHAN) orphanBytes += f.length() else residBytes += f.length()
            }
        }

        val dbEstimate = (workspace.rootDir.parentFile?.parentFile?.resolve("databases")
            ?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() }) ?: (512L * 1024L)

        val summary = GlobalStorageSummary(
            deliverableBytes = delivBytes,
            sessionResidualBytes = residBytes,
            orphanBytes = orphanBytes,
            databaseBytes = dbEstimate,
            files = entries.sortedByDescending { it.lastModifiedMs }
        )
        _globalStorageFlow.value = summary
        return summary
    }

    fun summarizeSessionStorage(sessionId: String, global: GlobalStorageSummary = _globalStorageFlow.value): SessionStorageSummary {
        val mine = global.files.filter { it.sessionId == sessionId }
        val delivs = mine.filter { it.kind == SandboxFileKind.DELIVERABLE }
        val resids = mine.filter { it.kind == SandboxFileKind.RESIDUAL }
        return SessionStorageSummary(
            sessionId = sessionId,
            deliverableCount = delivs.size,
            residualCount = resids.size,
            deliverableBytes = delivs.sumOf { it.sizeBytes },
            residualBytes = resids.sumOf { it.sizeBytes }
        )
    }

    fun cleanSessionResiduals(sessionId: String): Long {
        var freed = 0L
        val resDir = workspace.sessionResidualsDir(sessionId)
        resDir.walkBottomUp().forEach { f ->
            if (f != resDir && f.isFile) {
                val len = f.length()
                if (f.delete()) freed += len
            }
        }
        // Also clean project build intermediates associated with current work
        workspace.projectsDir.walkBottomUp().forEach { f ->
            if (f.isFile && f.path.contains("build_pocketforge") && !f.name.endsWith("-signed.apk")) {
                val len = f.length()
                if (f.delete()) freed += len
            }
        }
        return freed
    }

    fun purgeAllResidualsAndOrphans(knownSessionIds: Set<String>): Long {
        val snapshot = scanAllStorage(knownSessionIds, knownSessionIds.firstOrNull().orEmpty())
        var freed = 0L
        snapshot.files.filter { it.kind == SandboxFileKind.RESIDUAL || it.kind == SandboxFileKind.ORPHAN }.forEach { entry ->
            val f = File(entry.absolutePath)
            if (f.exists() && f.isFile) {
                val len = f.length()
                if (f.delete()) freed += len
            }
        }
        // Remove empty orphan session directories
        workspace.sessionsRootDir.listFiles()?.filter { it.isDirectory && it.name !in knownSessionIds }?.forEach {
            it.deleteRecursively()
        }
        scanAllStorage(knownSessionIds, knownSessionIds.firstOrNull().orEmpty())
        return freed
    }

    fun deleteSingleFile(absolutePath: String): Boolean {
        val f = File(absolutePath)
        return f.exists() && f.delete()
    }

    /**
     * Handles the 3-option commercial session deletion policy!
     */
    fun handleSessionDeletionFiles(sessionId: String, mode: SessionDeleteMode): Long {
        val sRoot = workspace.sessionRoot(sessionId)
        return when (mode) {
            SessionDeleteMode.SMART_CLEAN -> {
                // Move deliverables into shared apk_releases / documents archive, then delete session folder & residuals
                var freed = 0L
                workspace.sessionDeliverablesDir(sessionId).listFiles()?.filter { it.isFile }?.forEach { deliv ->
                    val targetDir = if (deliv.extension.equals("apk", ignoreCase = true)) {
                        workspace.apkOutputDir
                    } else {
                        workspace.documentsDir
                    }
                    runCatching { deliv.copyTo(File(targetDir, deliv.name), overwrite = true) }
                }
                sRoot.walkBottomUp().forEach { f ->
                    if (f.isFile) freed += f.length()
                }
                sRoot.deleteRecursively()
                freed
            }
            SessionDeleteMode.SHRED_ALL -> {
                var freed = 0L
                sRoot.walkBottomUp().forEach { f ->
                    if (f.isFile) freed += f.length()
                }
                sRoot.deleteRecursively()
                freed
            }
            SessionDeleteMode.KEEP_ALL_FILES -> 0L
        }
    }

    /**
     * Creates an AES-256-GCM encrypted `.pfbackup` archive containing skills, deliverables metadata, and config JSON.
     */
    fun exportEncryptedBackupArchive(metadataJson: String, passphrase: String = "pocketforge_commercial_backup"): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val rawZipFile = File(workspace.backupsDir, "tmp_$stamp.zip")
        ZipOutputStream(rawZipFile.outputStream().buffered()).use { zos ->
            zos.putNextEntry(ZipEntry("manifest_config.json"))
            zos.write(metadataJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            workspace.skillsDir.walkTopDown().filter { it.isFile }.forEach { sf ->
                val rel = "skills/" + sf.relativeTo(workspace.skillsDir).path.replace('\\', '/')
                zos.putNextEntry(ZipEntry(rel))
                sf.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }

        val plainBytes = rawZipFile.readBytes()
        rawZipFile.delete()

        val keyBytes = ByteArray(32)
        val passBytes = passphrase.toByteArray(Charsets.UTF_8)
        for (i in keyBytes.indices) keyBytes[i] = passBytes[i % passBytes.size]
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plainBytes)

        val outBackup = File(workspace.backupsDir, "PocketForge_$stamp.pfbackup")
        outBackup.outputStream().use { fos ->
            fos.write("PFBK01".toByteArray(Charsets.US_ASCII))
            fos.write(iv)
            fos.write(encrypted)
        }
        return outBackup
    }
}
