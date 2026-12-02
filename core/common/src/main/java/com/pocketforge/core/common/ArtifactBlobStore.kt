package com.pocketforge.core.common

import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Off-Context Artifact Blob Store (L0 Context Compactor).
 * Prevents large tool outputs (compiler logs, webpages, diffs, logcat) from flooding LLM tokens.
 * Offloads payloads exceeding [foldThresholdChars] to disk and returns a compact indexed summary.
 */
class ArtifactBlobStore(
    private val rootDir: File,
    private val foldThresholdChars: Int = 2_600
) {
    init {
        rootDir.mkdirs()
    }

    data class FoldedArtifact(
        val artifactId: String,
        val wasFolded: Boolean,
        val contextRepresentation: String,
        val totalLines: Int,
        val totalChars: Int
    )

    fun foldIfLarge(toolName: String, rawOutput: String): FoldedArtifact {
        val lines = rawOutput.lines()
        if (rawOutput.length <= foldThresholdChars) {
            return FoldedArtifact(
                artifactId = "",
                wasFolded = false,
                contextRepresentation = rawOutput,
                totalLines = lines.size,
                totalChars = rawOutput.length
            )
        }

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawOutput.toByteArray(Charsets.UTF_8))
            .take(6)
            .joinToString("") { String.format(Locale.US, "%02x", it) }
        val artifactId = "art_${toolName.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "_")}_$digest"
        val targetFile = File(rootDir, "$artifactId.txt")
        targetFile.writeText(rawOutput, Charsets.UTF_8)

        val headSnippet = lines.take(18).joinToString("\n") { it.take(240) }.take(1_200)
        val tailSnippet = lines.takeLast(12).joinToString("\n") { it.take(240) }.take(1_000)
        val diagnosticLines = lines.mapIndexedNotNull { index, line ->
            if (DIAGNOSTIC_REGEX.containsMatchIn(line)) "L${index + 1}: ${line.take(160)}" else null
        }.take(12)

        val summary = buildString {
            appendLine("[ARTIFACT_OFFLOADED id=$artifactId lines=${lines.size} chars=${rawOutput.length}]")
            appendLine("Use tool `artifact_read_range` (artifact_id=\"$artifactId\") or `artifact_grep` to inspect exact lines.")
            if (diagnosticLines.isNotEmpty()) {
                appendLine("--- Highlighted Diagnostics ---")
                diagnosticLines.forEach { appendLine(it) }
            }
            appendLine("--- Head (Lines 1..${minOf(18, lines.size)}) ---")
            appendLine(headSnippet)
            if (lines.size > 30) {
                appendLine("... [${lines.size - 30} lines omitted] ...")
                appendLine("--- Tail (Lines ${lines.size - 11}..${lines.size}) ---")
                appendLine(tailSnippet)
            } else if (rawOutput.length > headSnippet.length + 200) {
                appendLine("... [single/long lines truncated; tail preview below] ...")
                appendLine(rawOutput.takeLast(600))
            }
        }

        return FoldedArtifact(
            artifactId = artifactId,
            wasFolded = true,
            contextRepresentation = summary,
            totalLines = lines.size,
            totalChars = rawOutput.length
        )
    }

    fun readLineRange(artifactId: String, startLine: Int, endLine: Int): String {
        val cleanId = artifactId.replace(Regex("[^a-zA-Z0-9_\\-]"), "")
        val file = File(rootDir, "$cleanId.txt")
        if (!file.exists()) return "Artifact not found: $cleanId"
        val allLines = file.readLines(Charsets.UTF_8)
        val safeStart = startLine.coerceIn(1, maxOf(1, allLines.size))
        val safeEnd = endLine.coerceIn(safeStart, minOf(safeStart + 250, allLines.size))
        return buildString {
            appendLine("[Artifact $cleanId Lines $safeStart..$safeEnd of ${allLines.size}]")
            for (i in safeStart..safeEnd) {
                appendLine("$i | ${allLines[i - 1]}")
            }
        }
    }

    fun grepArtifact(artifactId: String, keyword: String): String {
        val cleanId = artifactId.replace(Regex("[^a-zA-Z0-9_\\-]"), "")
        val file = File(rootDir, "$cleanId.txt")
        if (!file.exists()) return "Artifact not found: $cleanId"
        val regex = runCatching { Regex(keyword, RegexOption.IGNORE_CASE) }
            .getOrElse { Regex(Regex.escape(keyword), RegexOption.IGNORE_CASE) }
        val hits = file.readLines(Charsets.UTF_8).mapIndexedNotNull { idx, line ->
            if (regex.containsMatchIn(line)) "L${idx + 1}: $line" else null
        }
        if (hits.isEmpty()) return "No matches for '$keyword' in $cleanId."
        return hits.take(50).joinToString("\n")
    }

    companion object {
        private val DIAGNOSTIC_REGEX = Regex(
            "(error:|exception|fatal|failed|unresolved|crash|caused by)",
            RegexOption.IGNORE_CASE
        )
    }
}
