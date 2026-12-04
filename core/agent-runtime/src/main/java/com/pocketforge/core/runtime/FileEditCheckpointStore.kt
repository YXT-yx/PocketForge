package com.pocketforge.core.runtime

import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight pre-edit file snapshot store enabling 1-tap Undo / Rollback
 * for any file created or edited by the Agent during a turn.
 */
object FileEditCheckpointStore {

    data class Snapshot(
        val id: String,
        val absolutePath: String,
        val displayPath: String,
        val existedBefore: Boolean,
        val previousContent: String?,
        val deltaSummary: String,
        val createdAtMs: Long = System.currentTimeMillis()
    )

    private const val MAX_SNAPSHOTS = 120
    private val snapshots = ConcurrentHashMap<String, Snapshot>()
    private val order = ArrayDeque<String>()

    @Synchronized
    fun captureBeforeWrite(file: File, displayPath: String, deltaSummary: String): FileEditRecord {
        val existed = file.exists() && file.isFile
        val prev = if (existed && file.length() <= 2_000_000L) {
            runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        } else null
        val id = "snap_${UUID.randomUUID().toString().take(8)}"
        snapshots[id] = Snapshot(
            id = id,
            absolutePath = file.absolutePath,
            displayPath = displayPath,
            existedBefore = existed,
            previousContent = prev,
            deltaSummary = deltaSummary
        )
        order.addLast(id)
        while (order.size > MAX_SNAPSHOTS) {
            val oldest = order.removeFirstOrNull()
            if (oldest != null) snapshots.remove(oldest)
        }
        return FileEditRecord(
            snapshotId = id,
            displayPath = displayPath,
            deltaSummary = deltaSummary
        )
    }

    fun rollback(snapshotId: String): Pair<Boolean, String> {
        val snap = snapshots[snapshotId]
            ?: return false to "快照已过期或不存在，无法回滚。"
        return runCatching {
            val file = File(snap.absolutePath)
            if (!snap.existedBefore) {
                if (file.exists()) file.delete()
                true to "已撤回新建文件 `${snap.displayPath}`"
            } else {
                val prev = snap.previousContent
                    ?: return false to "原文件过大未缓存快照内容，无法自动回滚。"
                file.parentFile?.mkdirs()
                file.writeText(prev, Charsets.UTF_8)
                true to "已恢复 `${snap.displayPath}` 至修改前状态"
            }
        }.getOrElse { e ->
            false to "回滚失败：${e.message}"
        }
    }

    fun rollbackAll(snapshotIds: List<String>): Pair<Int, String> {
        var restored = 0
        val errors = mutableListOf<String>()
        // Roll back in reverse chronological order so multi-edit turns restore exact pre-turn state
        for (id in snapshotIds.asReversed()) {
            val (ok, msg) = rollback(id)
            if (ok) restored++ else errors += msg
        }
        val summary = if (errors.isEmpty()) {
            "已一键撤回本轮 $restored 项文件修改"
        } else {
            "已撤回 $restored 项，${errors.size} 项失败：${errors.first()}"
        }
        return restored to summary
    }
}
