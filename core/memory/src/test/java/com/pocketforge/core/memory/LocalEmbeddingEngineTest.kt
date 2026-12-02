package com.pocketforge.core.memory

import org.junit.Assert.assertTrue
import org.junit.Test

class LocalEmbeddingEngineTest {

    @Test
    fun `multilingual embedding ranks semantically matching Chinese and English queries higher`() {
        val queryVec = LocalEmbeddingEngine.embed("手机端无容器编译签名 APK")
        val relevantVec = LocalEmbeddingEngine.embed("纯 Android 端侧使用 ECJ 与 ApkSigner 编译并签名 APK 文件")
        val unrelatedVec = LocalEmbeddingEngine.embed("今天下午超市水果促销苹果香蕉打折")

        val simRelevant = LocalEmbeddingEngine.cosineSimilarity(queryVec, relevantVec)
        val simUnrelated = LocalEmbeddingEngine.cosineSimilarity(queryVec, unrelatedVec)

        assertTrue(
            "Relevant similarity ($simRelevant) must significantly exceed unrelated ($simUnrelated)",
            simRelevant > simUnrelated + 0.15f
        )

        val roundTrip = LocalEmbeddingEngine.fromBytes(LocalEmbeddingEngine.toBytes(queryVec))
        val selfSim = LocalEmbeddingEngine.cosineSimilarity(queryVec, roundTrip)
        assertTrue("Binary vector serialization must be lossless ($selfSim)", selfSim > 0.999f)
    }
}
