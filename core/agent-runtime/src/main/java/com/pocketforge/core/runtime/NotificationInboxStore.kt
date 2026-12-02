package com.pocketforge.core.runtime

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class CapturedNotificationRecord(
    val id: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postedAtMs: Long
)

/**
 * Pure-Kotlin ring-buffer store for notifications captured by Android's NotificationListenerService.
 * Self-notifications from PocketForge are filtered out to prevent feedback loops.
 */
object NotificationInboxStore {
    private const val MAX_RECORDS = 80
    private val records = CopyOnWriteArrayList<CapturedNotificationRecord>()

    @Volatile
    var isListenerConnected: Boolean = false

    fun record(
        packageName: String,
        appLabel: String,
        title: String,
        text: String,
        postedAtMs: Long = System.currentTimeMillis(),
        selfPackageName: String = "com.pocketforge.agent"
    ) {
        if (packageName.equals(selfPackageName, ignoreCase = true)) return
        val cleanTitle = title.trim()
        val cleanText = text.trim()
        if (cleanTitle.isEmpty() && cleanText.isEmpty()) return

        // Deduplicate immediate identical bursts from the same app
        val duplicate = records.firstOrNull()?.let { latest ->
            latest.packageName == packageName &&
                latest.title == cleanTitle &&
                latest.text == cleanText &&
                kotlin.math.abs(postedAtMs - latest.postedAtMs) < 3_000L
        } == true
        if (duplicate) return

        records.add(
            0,
            CapturedNotificationRecord(
                id = "${packageName}_${postedAtMs}_${records.size}",
                packageName = packageName,
                appLabel = appLabel.ifBlank { packageName },
                title = cleanTitle,
                text = cleanText,
                postedAtMs = postedAtMs
            )
        )
        while (records.size > MAX_RECORDS) {
            records.removeAt(records.lastIndex)
        }
    }

    fun query(
        limit: Int = 20,
        packageFilter: String = "",
        keyword: String = ""
    ): List<CapturedNotificationRecord> {
        val pkgLower = packageFilter.trim().lowercase()
        val kwLower = keyword.trim().lowercase()
        return records.asSequence()
            .filter { r ->
                (pkgLower.isEmpty() || r.packageName.lowercase().contains(pkgLower) || r.appLabel.lowercase().contains(pkgLower)) &&
                    (kwLower.isEmpty() || r.title.lowercase().contains(kwLower) || r.text.lowercase().contains(kwLower))
            }
            .take(limit.coerceIn(1, MAX_RECORDS))
            .toList()
    }

    fun count(): Int = records.size

    fun clear() {
        records.clear()
    }

    fun formatTimestamp(ms: Long): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ms))
}
