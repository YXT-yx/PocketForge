package com.pocketforge.core.common

import android.content.Context
import java.io.File

/**
 * Unified commercial workspace layout inside Android app sandbox storage.
 * Supports per-session isolated sandboxes (`sessions/<sessionId>/deliverables` vs `residuals`)
 * plus global build, repo, document, media, skill, and encrypted backup roots.
 */
class WorkspaceManager(baseDir: File) {

    constructor(context: Context) : this(File(context.filesDir, "pocketforge_workspace"))

    val rootDir: File = baseDir.apply { mkdirs() }
    val sessionsRootDir: File = File(rootDir, "sessions").apply { mkdirs() }
    val projectsDir: File = File(rootDir, "projects").apply { mkdirs() }
    val repositoriesDir: File = File(rootDir, "repositories").apply { mkdirs() }
    val documentsDir: File = File(rootDir, "documents").apply { mkdirs() }
    val mediaOutputDir: File = File(rootDir, "media_outputs").apply { mkdirs() }
    val apkOutputDir: File = File(rootDir, "apk_releases").apply { mkdirs() }
    val artifactsDir: File = File(rootDir, "artifacts").apply { mkdirs() }
    val virtualFramesDir: File = File(rootDir, "virtual_frames").apply { mkdirs() }
    val backupsDir: File = File(rootDir, "backups").apply { mkdirs() }
    val skillsDir: File = File(rootDir, "skills").apply { mkdirs() }
    val keystoreDir: File = File(rootDir, "keystores").apply { mkdirs() }
    val mavenCacheDir: File = File(rootDir, "maven_cache").apply { mkdirs() }

    fun sessionRoot(sessionId: String): File {
        val clean = sessionId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        return File(sessionsRootDir, clean).apply { mkdirs() }
    }

    fun sessionDeliverablesDir(sessionId: String): File =
        File(sessionRoot(sessionId), "deliverables").apply { mkdirs() }

    fun sessionResidualsDir(sessionId: String): File =
        File(sessionRoot(sessionId), "residuals").apply { mkdirs() }

    fun resolveSafePath(relativeOrAbsPath: String): File {
        val candidate = File(relativeOrAbsPath)
        if (candidate.isAbsolute) return candidate
        return File(rootDir, relativeOrAbsPath).canonicalFile
    }
}
