package com.pocketforge.core.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.pocketforge.core.common.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * SOTA 4-Tier Hybrid Memory Engine (SQLite WAL + FTS5 BM25 + Dense Vector RRF + Temporal Graph + Procedural Skills).
 */
class HybridMemoryEngine(
    context: Context,
    private val workspace: WorkspaceManager
) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "pocketforge_hybrid_memory.db"
        private const val DB_VERSION = 2
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _statsFlow = MutableStateFlow(MemoryStats())
    val statsFlow: StateFlow<MemoryStats> = _statsFlow.asStateFlow()

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        // L0: Core Self-Managed Pinned Memory Blocks
        db.execSQL(
            """
            CREATE TABLE core_memory_blocks (
                block_key TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                content TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        // L1: Episodic Task Trajectories & Durable Checkpoints
        db.execSQL(
            """
            CREATE TABLE episodic_ledger (
                id TEXT PRIMARY KEY,
                session_id TEXT NOT NULL,
                goal TEXT NOT NULL,
                action_summary TEXT NOT NULL,
                outcome TEXT NOT NULL,
                succeeded INTEGER NOT NULL,
                tools_json TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE durable_sessions (
                session_id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                messages_json TEXT NOT NULL,
                plan_json TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                group_tag TEXT NOT NULL DEFAULT 'apk',
                pinned INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0,
                persona_id TEXT NOT NULL DEFAULT 'android_arch',
                compacted_summary TEXT NOT NULL DEFAULT '',
                saved_tokens_k REAL NOT NULL DEFAULT 0.0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS security_audit_logs (
                id TEXT PRIMARY KEY,
                tag TEXT NOT NULL,
                detail TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        // L2a: Semantic Chunks + Binary Float32 Vector Embeddings
        db.execSQL(
            """
            CREATE TABLE semantic_chunks (
                chunk_id TEXT PRIMARY KEY,
                category TEXT NOT NULL,
                title TEXT NOT NULL,
                content TEXT NOT NULL,
                embedding BLOB NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        // L2b: Full-Text Index (FTS5 with automatic FTS4 fallback for Android ROMs without fts5 module)
        try {
            db.execSQL(
                """
                CREATE VIRTUAL TABLE semantic_fts USING fts5(
                    chunk_id UNINDEXED,
                    title,
                    content,
                    tokenize = 'unicode61'
                )
                """.trimIndent()
            )
        } catch (_: Throwable) {
            db.execSQL(
                """
                CREATE VIRTUAL TABLE semantic_fts USING fts4(
                    chunk_id,
                    title,
                    content,
                    tokenize=unicode61,
                    notindexed=chunk_id
                )
                """.trimIndent()
            )
        }

        // L2c: Temporal Knowledge Graph (Zep/Graphiti style valid_from / invalid_at)
        db.execSQL(
            """
            CREATE TABLE knowledge_triples (
                id TEXT PRIMARY KEY,
                subject TEXT NOT NULL,
                predicate TEXT NOT NULL,
                object_value TEXT NOT NULL,
                confidence REAL NOT NULL,
                source TEXT NOT NULL,
                valid_from INTEGER NOT NULL,
                invalid_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_triples_sub_pred ON knowledge_triples(subject, predicate)")

        db.execSQL(
            """
            CREATE TABLE memory_meta (
                meta_key TEXT PRIMARY KEY,
                meta_value TEXT NOT NULL
            )
            """.trimIndent()
        )

        seedDefaultCoreBlocks(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            listOf(
                "ALTER TABLE durable_sessions ADD COLUMN group_tag TEXT NOT NULL DEFAULT 'apk'",
                "ALTER TABLE durable_sessions ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE durable_sessions ADD COLUMN archived INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE durable_sessions ADD COLUMN persona_id TEXT NOT NULL DEFAULT 'android_arch'",
                "ALTER TABLE durable_sessions ADD COLUMN compacted_summary TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE durable_sessions ADD COLUMN saved_tokens_k REAL NOT NULL DEFAULT 0.0",
                """
                CREATE TABLE IF NOT EXISTS security_audit_logs (
                    id TEXT PRIMARY KEY,
                    tag TEXT NOT NULL,
                    detail TEXT NOT NULL,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent()
            ).forEach { sql -> runCatching { db.execSQL(sql) } }
        }
    }

    suspend fun initializeSeedData() = withContext(Dispatchers.IO) {
        seedBuiltInProceduralSkills()
        refreshStats()
    }

    // -------------------- L0: Core Pinned Memory --------------------

    suspend fun upsertCoreBlock(key: String, title: String, content: String) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put("block_key", key)
            put("title", title)
            put("content", content)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(
            "core_memory_blocks",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        refreshStats()
    }

    suspend fun getCoreBlocks(): List<CoreMemoryBlock> = withContext(Dispatchers.IO) {
        val out = mutableListOf<CoreMemoryBlock>()
        readableDatabase.rawQuery(
            "SELECT block_key, title, content, updated_at FROM core_memory_blocks ORDER BY block_key ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += CoreMemoryBlock(
                    key = c.getString(0),
                    title = c.getString(1),
                    content = c.getString(2),
                    updatedAtMs = c.getLong(3)
                )
            }
        }
        out
    }

    // -------------------- L1: Episodic Trajectory & Durable Checkpoints --------------------

    suspend fun recordEpisode(record: EpisodicRecord) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put("id", record.id)
            put("session_id", record.sessionId)
            put("goal", record.goal)
            put("action_summary", record.actionSummary)
            put("outcome", record.outcome)
            put("succeeded", if (record.succeeded) 1 else 0)
            put("tools_json", json.encodeToString(record.toolsUsed))
            put("created_at", record.createdAtMs)
        }
        writableDatabase.insertWithOnConflict("episodic_ledger", null, values, SQLiteDatabase.CONFLICT_REPLACE)

        // Also index episode into L2 semantic memory for unified RRF recall
        storeSemanticChunk(
            category = "episode",
            title = "任务记忆: ${record.goal.take(60)}",
            content = "目标: ${record.goal}\n过程: ${record.actionSummary}\n结果(${if (record.succeeded) "成功" else "失败"}): ${record.outcome}"
        )
        refreshStats()
    }

    suspend fun getRecentEpisodes(limit: Int = 20): List<EpisodicRecord> = withContext(Dispatchers.IO) {
        val out = mutableListOf<EpisodicRecord>()
        readableDatabase.rawQuery(
            "SELECT id, session_id, goal, action_summary, outcome, succeeded, tools_json, created_at FROM episodic_ledger ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val tools = runCatching { json.decodeFromString<List<String>>(c.getString(6)) }.getOrDefault(emptyList())
                out += EpisodicRecord(
                    id = c.getString(0),
                    sessionId = c.getString(1),
                    goal = c.getString(2),
                    actionSummary = c.getString(3),
                    outcome = c.getString(4),
                    succeeded = c.getInt(5) == 1,
                    toolsUsed = tools,
                    createdAtMs = c.getLong(7)
                )
            }
        }
        out
    }

    suspend fun saveSessionCheckpoint(
        sessionId: String,
        title: String,
        messagesJson: String,
        planJson: String,
        groupTag: String = "apk",
        pinned: Boolean = false,
        archived: Boolean = false,
        personaId: String = "android_arch",
        compactedSummary: String = "",
        savedTokensK: Double = 0.0
    ) = withContext(Dispatchers.IO) {
        val existing = loadSessionRecord(sessionId)
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("title", existing?.title?.takeIf { it.startsWith("[") || it != "掌上智造会话" } ?: title)
            put("messages_json", messagesJson)
            put("plan_json", planJson)
            put("updated_at", System.currentTimeMillis())
            put("group_tag", existing?.groupTag ?: groupTag)
            put("pinned", if (existing?.pinned ?: pinned) 1 else 0)
            put("archived", if (existing?.archived ?: archived) 1 else 0)
            put("persona_id", existing?.personaId ?: personaId)
            put("compacted_summary", compactedSummary.ifBlank { existing?.compactedSummary.orEmpty() })
            put("saved_tokens_k", if (savedTokensK > 0.0) savedTokensK else (existing?.savedTokensK ?: 0.0))
        }
        writableDatabase.insertWithOnConflict("durable_sessions", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun upsertSessionRecord(record: DurableSessionRecord) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put("session_id", record.sessionId)
            put("title", record.title)
            put("messages_json", record.messagesJson)
            put("plan_json", record.planJson)
            put("updated_at", record.updatedAtMs)
            put("group_tag", record.groupTag)
            put("pinned", if (record.pinned) 1 else 0)
            put("archived", if (record.archived) 1 else 0)
            put("persona_id", record.personaId)
            put("compacted_summary", record.compactedSummary)
            put("saved_tokens_k", record.savedTokensK)
        }
        writableDatabase.insertWithOnConflict("durable_sessions", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun listSessionRecords(): List<DurableSessionRecord> = withContext(Dispatchers.IO) {
        val out = mutableListOf<DurableSessionRecord>()
        readableDatabase.rawQuery(
            """
            SELECT session_id, title, messages_json, plan_json, updated_at,
                   group_tag, pinned, archived, persona_id, compacted_summary, saved_tokens_k
            FROM durable_sessions
            ORDER BY pinned DESC, updated_at DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += DurableSessionRecord(
                    sessionId = c.getString(0),
                    title = c.getString(1),
                    messagesJson = c.getString(2),
                    planJson = c.getString(3),
                    updatedAtMs = c.getLong(4),
                    groupTag = c.getString(5) ?: "apk",
                    pinned = c.getInt(6) == 1,
                    archived = c.getInt(7) == 1,
                    personaId = c.getString(8) ?: "android_arch",
                    compactedSummary = c.getString(9) ?: "",
                    savedTokensK = c.getDouble(10)
                )
            }
        }
        out
    }

    suspend fun loadSessionRecord(sessionId: String): DurableSessionRecord? = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery(
            """
            SELECT session_id, title, messages_json, plan_json, updated_at,
                   group_tag, pinned, archived, persona_id, compacted_summary, saved_tokens_k
            FROM durable_sessions WHERE session_id = ? LIMIT 1
            """.trimIndent(),
            arrayOf(sessionId)
        ).use { c ->
            if (c.moveToFirst()) {
                DurableSessionRecord(
                    sessionId = c.getString(0),
                    title = c.getString(1),
                    messagesJson = c.getString(2),
                    planJson = c.getString(3),
                    updatedAtMs = c.getLong(4),
                    groupTag = c.getString(5) ?: "apk",
                    pinned = c.getInt(6) == 1,
                    archived = c.getInt(7) == 1,
                    personaId = c.getString(8) ?: "android_arch",
                    compactedSummary = c.getString(9) ?: "",
                    savedTokensK = c.getDouble(10)
                )
            } else null
        }
    }

    suspend fun deleteSessionRecord(sessionId: String) = withContext(Dispatchers.IO) {
        writableDatabase.delete("durable_sessions", "session_id = ?", arrayOf(sessionId))
    }

    suspend fun recordSecurityAudit(tag: String, detail: String) = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("id", UUID.randomUUID().toString())
            put("tag", tag)
            put("detail", detail)
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("security_audit_logs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun listSecurityAuditLogs(limit: Int = 30): List<SecurityAuditLogRecord> = withContext(Dispatchers.IO) {
        val out = mutableListOf<SecurityAuditLogRecord>()
        readableDatabase.rawQuery(
            "SELECT id, tag, detail, created_at FROM security_audit_logs ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out += SecurityAuditLogRecord(
                    id = c.getString(0),
                    tag = c.getString(1),
                    detail = c.getString(2),
                    createdAtMs = c.getLong(3)
                )
            }
        }
        out
    }

    suspend fun loadLatestSessionCheckpoint(): Triple<String, String, String>? = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery(
            "SELECT session_id, messages_json, plan_json FROM durable_sessions WHERE archived = 0 ORDER BY updated_at DESC LIMIT 1",
            null
        ).use { c ->
            if (c.moveToFirst()) Triple(c.getString(0), c.getString(1), c.getString(2)) else null
        }
    }

    // -------------------- L2: Semantic Vector + FTS5 Hybrid RRF & Temporal Graph --------------------

    suspend fun storeSemanticChunk(
        category: String,
        title: String,
        content: String
    ): String = withContext(Dispatchers.IO) {
        val chunkId = "chk_${UUID.randomUUID().toString().take(10)}"
        val now = System.currentTimeMillis()
        val vecBytes = LocalEmbeddingEngine.toBytes(LocalEmbeddingEngine.embed("$title\n$content"))

        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("chunk_id", chunkId)
                put("category", category)
                put("title", title)
                put("content", content)
                put("embedding", vecBytes)
                put("created_at", now)
            }
            db.insertWithOnConflict("semantic_chunks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

            val ftsCv = ContentValues().apply {
                put("chunk_id", chunkId)
                put("title", title)
                put("content", content)
            }
            db.insert("semantic_fts", null, ftsCv)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshStats()
        chunkId
    }

    suspend fun hybridSearch(query: String, topK: Int = 6): List<HybridMemoryHit> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val queryVec = LocalEmbeddingEngine.embed(query)
        val db = readableDatabase

        // 1. FTS5 BM25 ranked lookup
        val bm25Ranks = mutableMapOf<String, Int>()
        val ftsTokens = query.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .take(8)
        if (ftsTokens.isNotEmpty()) {
            val ftsQuery = ftsTokens.joinToString(" OR ") { "\"$it\"" }
            runCatching {
                db.rawQuery(
                    "SELECT chunk_id FROM semantic_fts WHERE semantic_fts MATCH ? ORDER BY bm25(semantic_fts) LIMIT 30",
                    arrayOf(ftsQuery)
                ).use { c ->
                    var r = 1
                    while (c.moveToNext()) bm25Ranks[c.getString(0)] = r++
                }
            }.recoverCatching {
                db.rawQuery(
                    "SELECT chunk_id FROM semantic_fts WHERE semantic_fts MATCH ? LIMIT 30",
                    arrayOf(ftsQuery)
                ).use { c ->
                    var r = 1
                    while (c.moveToNext()) bm25Ranks[c.getString(0)] = r++
                }
            }
        }

        // 2. Dense Vector Cosine Scan
        data class RawRow(
            val id: String,
            val category: String,
            val title: String,
            val content: String,
            val vecScore: Float,
            val createdAt: Long
        )
        val rows = ArrayList<RawRow>()
        db.rawQuery(
            "SELECT chunk_id, category, title, content, embedding, created_at FROM semantic_chunks ORDER BY created_at DESC LIMIT 800",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val vec = LocalEmbeddingEngine.fromBytes(c.getBlob(4))
                val sim = LocalEmbeddingEngine.cosineSimilarity(queryVec, vec)
                rows += RawRow(
                    id = c.getString(0),
                    category = c.getString(1),
                    title = c.getString(2),
                    content = c.getString(3),
                    vecScore = sim,
                    createdAt = c.getLong(5)
                )
            }
        }

        val vecSorted = rows.sortedByDescending { it.vecScore }
        val vecRanks = HashMap<String, Int>(vecSorted.size)
        vecSorted.forEachIndexed { idx, row ->
            if (row.vecScore > 0.05f) vecRanks[row.id] = idx + 1
        }

        // 3. RRF Fusion
        rows.mapNotNull { row ->
            val vr = vecRanks[row.id]
            val br = bm25Ranks[row.id]
            if (vr == null && br == null) return@mapNotNull null
            val rrf = LocalEmbeddingEngine.computeRrfScore(vr, br)
            HybridMemoryHit(
                chunkId = row.id,
                category = row.category,
                title = row.title,
                content = row.content,
                vectorScore = row.vecScore,
                bm25Rank = br,
                rrfScore = rrf,
                createdAtMs = row.createdAt
            )
        }.sortedByDescending { it.rrfScore }.take(topK)
    }

    /**
     * Upserts a Temporal Knowledge Graph fact.
     * If an active `(subject, predicate)` already exists with a different `objectValue`,
     * retires the old edge by setting `invalid_at = now` instead of blind overwrite!
     */
    suspend fun recordTemporalFact(
        subject: String,
        predicate: String,
        objectValue: String,
        confidence: Float = 0.95f,
        source: String = "agent_observation"
    ): TemporalTriple = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val normSub = subject.trim()
        val normPred = predicate.trim()
        val normObj = objectValue.trim()
        val db = writableDatabase

        db.beginTransaction()
        try {
            // Check existing active fact
            var identicalId: String? = null
            db.rawQuery(
                "SELECT id, object_value FROM knowledge_triples WHERE subject = ? AND predicate = ? AND invalid_at IS NULL",
                arrayOf(normSub, normPred)
            ).use { c ->
                while (c.moveToNext()) {
                    val existingId = c.getString(0)
                    val existingObj = c.getString(1)
                    if (existingObj.equals(normObj, ignoreCase = true)) {
                        identicalId = existingId
                    } else {
                        val retireCv = ContentValues().apply { put("invalid_at", now) }
                        db.update("knowledge_triples", retireCv, "id = ?", arrayOf(existingId))
                    }
                }
            }

            val tripleId = identicalId ?: "kg_${UUID.randomUUID().toString().take(10)}"
            if (identicalId == null) {
                val cv = ContentValues().apply {
                    put("id", tripleId)
                    put("subject", normSub)
                    put("predicate", normPred)
                    put("object_value", normObj)
                    put("confidence", confidence)
                    put("source", source)
                    put("valid_from", now)
                    putNull("invalid_at")
                }
                db.insert("knowledge_triples", null, cv)
            }
            db.setTransactionSuccessful()
            refreshStats()
            TemporalTriple(
                id = tripleId,
                subject = normSub,
                predicate = normPred,
                objectValue = normObj,
                confidence = confidence,
                source = source,
                validFromMs = now,
                invalidAtMs = null
            )
        } finally {
            db.endTransaction()
        }
    }

    suspend fun queryKnowledgeGraph(keyword: String = "", includeHistorical: Boolean = false): List<TemporalTriple> =
        withContext(Dispatchers.IO) {
            val out = mutableListOf<TemporalTriple>()
            val sql = buildString {
                append("SELECT id, subject, predicate, object_value, confidence, source, valid_from, invalid_at FROM knowledge_triples ")
                val clauses = mutableListOf<String>()
                if (!includeHistorical) clauses += "invalid_at IS NULL"
                if (keyword.isNotBlank()) clauses += "(subject LIKE ? OR predicate LIKE ? OR object_value LIKE ?)"
                if (clauses.isNotEmpty()) append("WHERE ").append(clauses.joinToString(" AND "))
                append(" ORDER BY valid_from DESC LIMIT 80")
            }
            val args = if (keyword.isNotBlank()) {
                val pat = "%${keyword.trim()}%"
                arrayOf(pat, pat, pat)
            } else null

            readableDatabase.rawQuery(sql, args).use { c ->
                while (c.moveToNext()) {
                    out += TemporalTriple(
                        id = c.getString(0),
                        subject = c.getString(1),
                        predicate = c.getString(2),
                        objectValue = c.getString(3),
                        confidence = c.getFloat(4),
                        source = c.getString(5),
                        validFromMs = c.getLong(6),
                        invalidAtMs = if (c.isNull(7)) null else c.getLong(7)
                    )
                }
            }
            out
        }

    // -------------------- L3: Procedural Skills (`SKILL.md` Store) --------------------

    suspend fun saveProceduralSkill(skill: ProceduralSkill) = withContext(Dispatchers.IO) {
        val dir = File(workspace.skillsDir, skill.id).apply { mkdirs() }
        val mdContent = buildString {
            appendLine("---")
            appendLine("id: ${skill.id}")
            appendLine("name: ${skill.name}")
            appendLine("description: ${skill.description}")
            appendLine("triggers: ${skill.triggers.joinToString(", ")}")
            appendLine("usage_count: ${skill.usageCount}")
            appendLine("---")
            appendLine()
            appendLine(skill.markdownBody.trim())
        }
        File(dir, "SKILL.md").writeText(mdContent, Charsets.UTF_8)
        refreshStats()
    }

    suspend fun listProceduralSkills(): List<ProceduralSkill> = withContext(Dispatchers.IO) {
        val skillFolders = workspace.skillsDir.listFiles()?.filter { it.isDirectory } ?: emptyList()
        skillFolders.mapNotNull { folder ->
            val file = File(folder, "SKILL.md")
            if (!file.exists()) return@mapNotNull null
            parseSkillMarkdown(folder.name, file.readText(Charsets.UTF_8), file.lastModified())
        }.sortedByDescending { it.updatedAtMs }
    }

    suspend fun deleteProceduralSkill(skillId: String): Boolean = withContext(Dispatchers.IO) {
        val dir = File(workspace.skillsDir, skillId)
        if (!dir.exists()) return@withContext false
        dir.deleteRecursively()
    }

    suspend fun matchRelevantSkills(userPrompt: String, limit: Int = 2): List<ProceduralSkill> {
        val lower = userPrompt.lowercase()
        val all = listProceduralSkills()
        return all.mapNotNull { skill ->
            val triggerHits = skill.triggers.count { it.isNotBlank() && lower.contains(it.lowercase()) }
            val sim = LocalEmbeddingEngine.cosineSimilarity(
                LocalEmbeddingEngine.embed(userPrompt),
                LocalEmbeddingEngine.embed("${skill.name} ${skill.description} ${skill.triggers.joinToString(" ")}")
            )
            val totalScore = triggerHits * 0.5f + sim
            if (totalScore >= 0.22f) skill to totalScore else null
        }.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    // -------------------- Sleep Consolidation & Maintenance --------------------

    suspend fun runSleepConsolidation(): String = withContext(Dispatchers.IO) {
        val db = writableDatabase
        var deduplicatedChunks = 0
        val seenHashes = HashSet<String>()
        db.rawQuery("SELECT chunk_id, title, content FROM semantic_chunks ORDER BY created_at DESC", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val sig = "${c.getString(1).trim()}|${c.getString(2).trim().take(200)}"
                if (!seenHashes.add(sig)) {
                    db.delete("semantic_chunks", "chunk_id = ?", arrayOf(id))
                    db.delete("semantic_fts", "chunk_id = ?", arrayOf(id))
                    deduplicatedChunks++
                }
            }
        }

        // Auto-distill repeated successful tool chains into L3 Procedural Skill
        val recentSuccess = getRecentEpisodes(30).filter { it.succeeded && it.toolsUsed.size >= 2 }
        var newSkillsDistilled = 0
        if (recentSuccess.size >= 2) {
            val latest = recentSuccess.first()
            val autoId = "auto_sop_${latest.toolsUsed.joinToString("_").take(24).replace(Regex("[^a-zA-Z0-9_]"), "")}"
            val existingFile = File(File(workspace.skillsDir, autoId), "SKILL.md")
            if (!existingFile.exists()) {
                saveProceduralSkill(
                    ProceduralSkill(
                        id = autoId,
                        name = "自蒸馏工作流: ${latest.goal.take(24)}",
                        description = "充电巩固期从成功任务轨迹自动提炼的可复用 SOP",
                        triggers = latest.toolsUsed.take(3),
                        markdownBody = buildString {
                            appendLine("## 适用场景")
                            appendLine("类似目标：${latest.goal}")
                            appendLine()
                            appendLine("## 标准工具链路")
                            latest.toolsUsed.forEachIndexed { idx, t -> appendLine("${idx + 1}. 调用 `$t`") }
                            appendLine()
                            appendLine("## 关键经验摘要")
                            appendLine(latest.actionSummary)
                        }
                    )
                )
                newSkillsDistilled++
            }
        }

        val now = System.currentTimeMillis()
        val metaCv = ContentValues().apply {
            put("meta_key", "last_consolidation_ms")
            put("meta_value", now.toString())
        }
        db.insertWithOnConflict("memory_meta", null, metaCv, SQLiteDatabase.CONFLICT_REPLACE)
        refreshStats()
        "记忆睡眠巩固完成：清理重复语义切片 $deduplicatedChunks 条，自动蒸馏新技能 $newSkillsDistilled 项。"
    }

    suspend fun buildSystemMemoryPrompt(userQuery: String): String {
        val coreBlocks = getCoreBlocks()
        val activeFacts = queryKnowledgeGraph(keyword = "", includeHistorical = false).take(12)
        val hybridHits = hybridSearch(userQuery, topK = 4)
        val matchedSkills = matchRelevantSkills(userQuery, limit = 2)

        return buildString {
            appendLine("<MEMORY_CONTEXT>")
            appendLine("## [L0 Core Memory Blocks]")
            for (b in coreBlocks) {
                appendLine("- **${b.title}** (`${b.key}`): ${b.content}")
            }
            if (activeFacts.isNotEmpty()) {
                appendLine("\n## [L2 Active Temporal Knowledge Graph Facts]")
                for (f in activeFacts) {
                    appendLine("- (${f.subject}) --[${f.predicate}]--> (${f.objectValue})")
                }
            }
            if (hybridHits.isNotEmpty()) {
                appendLine("\n## [L1/L2 Hybrid Recall (Vector + BM25 RRF)]")
                for (hit in hybridHits) {
                    appendLine("- [${hit.category}] **${hit.title}** (RRF=${"%.3f".format(hit.rrfScore)}): ${hit.content.take(320)}")
                }
            }
            if (matchedSkills.isNotEmpty()) {
                appendLine("\n## [L3 Matched Procedural Skills (Follow SOP)]")
                for (skill in matchedSkills) {
                    appendLine("### Skill: ${skill.name} (`${skill.id}`)")
                    appendLine(skill.markdownBody.take(900))
                }
            }
            appendLine("</MEMORY_CONTEXT>")
        }
    }

    private fun refreshStats() {
        val db = readableDatabase
        fun countSql(sql: String): Int = db.rawQuery(sql, null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        val lastCons = db.rawQuery(
            "SELECT meta_value FROM memory_meta WHERE meta_key = 'last_consolidation_ms'",
            null
        ).use { if (it.moveToFirst()) it.getString(0).toLongOrNull() ?: 0L else 0L }

        val skillCount = workspace.skillsDir.listFiles()?.count { File(it, "SKILL.md").exists() } ?: 0

        _statsFlow.value = MemoryStats(
            coreBlockCount = countSql("SELECT COUNT(*) FROM core_memory_blocks"),
            semanticChunkCount = countSql("SELECT COUNT(*) FROM semantic_chunks"),
            activeGraphTriples = countSql("SELECT COUNT(*) FROM knowledge_triples WHERE invalid_at IS NULL"),
            historicalGraphTriples = countSql("SELECT COUNT(*) FROM knowledge_triples WHERE invalid_at IS NOT NULL"),
            episodicCount = countSql("SELECT COUNT(*) FROM episodic_ledger"),
            proceduralSkillCount = skillCount,
            lastConsolidationMs = lastCons
        )
    }

    private fun seedDefaultCoreBlocks(db: SQLiteDatabase) {
        val now = System.currentTimeMillis()
        val defaults = listOf(
            Triple(
                "persona",
                "Agent 核心身份",
                "PocketForge（掌上智造）：纯 Android 原生全能工程与生产力智能体，擅长端侧无容器 APK 编译自愈、跨应用视觉操控、深度研究文档生成、硬件加速音视频剪辑与 GitHub 协同。"
            ),
            Triple(
                "user_preferences",
                "用户偏好与工程规范",
                "默认中文沟通；代码注重模块化与生产级健壮性；高危动作（如强推分支、支付确认、删除文件）必须先请求确认。"
            ),
            Triple(
                "environment",
                "本机运行环境",
                "纯 Android ART + NDK 原生运行时（无 Linux 容器），支持 16KB 页对齐 APK 构建与 ApkSigner v1/v2/v3 签名。"
            )
        )
        for ((k, t, c) in defaults) {
            val cv = ContentValues().apply {
                put("block_key", k)
                put("title", t)
                put("content", c)
                put("updated_at", now)
            }
            db.insertWithOnConflict("core_memory_blocks", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    private suspend fun seedBuiltInProceduralSkills() {
        val builtIns = listOf(
            ProceduralSkill(
                id = "apk-closed-loop-build",
                name = "端侧 APK 编译与真机崩溃闭环修复 SOP",
                description = "在手机本机从零创建 Android 项目、ECJ+D8+AXML 编译打包、签名安装并捕获异常闭环修复",
                triggers = listOf("apk", "编译", "打包", "安装", "构建应用", "build app"),
                markdownBody = """
                    1. 调用 `apk_scaffold_project` 初始化标准源码与清单结构（或使用 `workspace_write_file` 修改源码）。
                    2. 调用 `apk_compile_and_sign` 执行纯端侧流水线（AXML 二进制清单 -> R 符号生成 -> ECJ 字节码编译 -> Debug 崩溃回传探针注入 -> D8 DEX 转换 -> 16KB 对齐 -> ApkSigner v2/v3 签名）。
                    3. 若返回编译错误诊断（含文件行号），立即修改对应代码行并重新调用 `apk_compile_and_sign` 直至通过。
                    4. 编译通过后，按需调用 `apk_install_and_verify` 安装拉起目标应用并检查运行日志确保零崩溃。
                """.trimIndent()
            ),
            ProceduralSkill(
                id = "github-dev-release-flow",
                name = "GitHub 仓库研发与 APK Release 发布 SOP",
                description = "使用内置 JGit 克隆/修改仓库，创建分支提交并发起 PR 或上传编译好的 APK 到 GitHub Release",
                triggers = listOf("github", "git", "clone", "pr", "issue", "release", "仓库"),
                markdownBody = """
                    1. 先用 `github_search_repos` 或 `git_clone_repo` 获取目标代码库至本地 `repositories/`。
                    2. 修改文件前使用 `git_branch_checkout` 切换到特性分支，完成后调用 `git_status_diff` 审查变更。
                    3. 调用 `git_commit_and_push` 推送变更，并通过 `github_create_pull_request` 创建 PR 或 `github_publish_apk_release` 发布签名 APK。
                """.trimIndent()
            ),
            ProceduralSkill(
                id = "deep-research-doc-delivery",
                name = "全网深度调研与多格式专业文档交付 SOP",
                description = "并行检索多源网页、使用离屏 WebView 提取动态正文，汇总生成带结构的 PDF / Word (.docx) / Excel (.xlsx)",
                triggers = listOf("调研", "搜集", "报告", "pdf", "word", "docx", "excel", "xlsx", "文档"),
                markdownBody = """
                    1. 调用 `web_multi_search` 获取多维度权威来源链接。
                    2. 对关键页面并行调用 `web_extract_clean_markdown` 提取去广告结构化正文。
                    3. 将核心事实调用 `knowledge_graph_record` 存入时序图谱，最后调用 `doc_generate_pdf` / `doc_generate_docx` / `doc_generate_xlsx` 输出正式文档。
                """.trimIndent()
            ),
            ProceduralSkill(
                id = "gui-visual-som-navigation",
                name = "跨应用 GUI Set-of-Mark 视觉操控 SOP",
                description = "结合无障碍控件树与 SoM 数字标注截图精准操控第三方 Android 应用",
                triggers = listOf("打开微信", "点击", "跨应用", "自动操作", "手机屏幕", "无障碍"),
                markdownBody = """
                    1. 优先委派 `GUI_NAVIGATOR` 子智能体或调用 `gui_capture_som_screen` 获取带 `[#编号]` 标注的屏幕状态与控件列表。
                    2. 根据 `[#编号]` 调用 `gui_perform_node_action` 或 `gui_dispatch_gesture` 执行点击/输入/滑动。
                    3. 每次动作后必须再次检查界面变化；遇到支付、密码、删除确认页立即停止并请求用户人工接管。
                """.trimIndent()
            )
        )
        for (skill in builtIns) {
            val f = File(File(workspace.skillsDir, skill.id), "SKILL.md")
            if (!f.exists()) saveProceduralSkill(skill)
        }
    }

    private fun parseSkillMarkdown(folderId: String, raw: String, fallbackTime: Long): ProceduralSkill {
        var name = folderId
        var desc = ""
        var triggers = emptyList<String>()
        var usage = 0
        var body = raw

        if (raw.startsWith("---")) {
            val endIdx = raw.indexOf("\n---", startIndex = 3)
            if (endIdx > 0) {
                val frontmatter = raw.substring(3, endIdx).lines()
                for (line in frontmatter) {
                    val parts = line.split(":", limit = 2)
                    if (parts.size == 2) {
                        val k = parts[0].trim()
                        val v = parts[1].trim()
                        when (k) {
                            "name" -> name = v
                            "description" -> desc = v
                            "triggers" -> triggers = v.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                            "usage_count" -> usage = v.toIntOrNull() ?: 0
                        }
                    }
                }
                body = raw.substring(endIdx + 4).trim()
            }
        }
        return ProceduralSkill(
            id = folderId,
            name = name,
            description = desc,
            triggers = triggers,
            markdownBody = body,
            usageCount = usage,
            updatedAtMs = fallbackTime
        )
    }
}
