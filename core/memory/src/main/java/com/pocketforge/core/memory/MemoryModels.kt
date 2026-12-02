package com.pocketforge.core.memory

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class CoreMemoryBlock(
    val key: String,
    val title: String,
    val content: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class EpisodicRecord(
    val id: String = UUID.randomUUID().toString(),
    val sessionId: String,
    val goal: String,
    val actionSummary: String,
    val outcome: String,
    val succeeded: Boolean,
    val toolsUsed: List<String>,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class DurableSessionRecord(
    val sessionId: String,
    val title: String,
    val groupTag: String = "apk",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val personaId: String = "android_arch",
    val compactedSummary: String = "",
    val savedTokensK: Double = 0.0,
    val messagesJson: String = "[]",
    val planJson: String = "[]",
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class SecurityAuditLogRecord(
    val id: String = UUID.randomUUID().toString(),
    val tag: String,
    val detail: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class TemporalTriple(
    val id: String = UUID.randomUUID().toString(),
    val subject: String,
    val predicate: String,
    val objectValue: String,
    val confidence: Float = 0.95f,
    val source: String = "agent_observation",
    val validFromMs: Long = System.currentTimeMillis(),
    val invalidAtMs: Long? = null
) {
    val isActive: Boolean get() = invalidAtMs == null
}

@Serializable
data class HybridMemoryHit(
    val chunkId: String,
    val category: String,
    val title: String,
    val content: String,
    val vectorScore: Float,
    val bm25Rank: Int?,
    val rrfScore: Float,
    val createdAtMs: Long
)

@Serializable
data class ProceduralSkill(
    val id: String,
    val name: String,
    val description: String,
    val triggers: List<String>,
    val markdownBody: String,
    val usageCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class SemanticChunkRecord(
    val chunkId: String,
    val category: String,
    val title: String,
    val content: String,
    val vectorDim: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class DreamJournalEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val summary: String,
    val mergedClusters: Int = 0,
    val factsUpserted: Int = 0,
    val factsRetired: Int = 0,
    val coreBlocksUpdated: Int = 0,
    val skillsDistilled: Int = 0,
    val prunedNoise: Int = 0,
    val usedLlm: Boolean = false,
    val highlights: List<String> = emptyList()
)

@Serializable
data class MemoryStats(
    val coreBlockCount: Int = 0,
    val semanticChunkCount: Int = 0,
    val activeGraphTriples: Int = 0,
    val historicalGraphTriples: Int = 0,
    val episodicCount: Int = 0,
    val proceduralSkillCount: Int = 0,
    val lastConsolidationMs: Long = 0L
)
