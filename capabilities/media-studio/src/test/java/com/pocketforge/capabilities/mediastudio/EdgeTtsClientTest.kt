package com.pocketforge.capabilities.mediastudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeTtsClientTest {

    @Test
    fun resolvesChineseAndEnglishVoiceAliasesAndFormatsSrt() {
        assertEquals("zh-CN-XiaoxiaoNeural", EdgeTtsClient.resolveVoiceName("xiaoxiao"))
        assertEquals("zh-CN-YunjianNeural", EdgeTtsClient.resolveVoiceName("yunjian"))
        assertEquals("en-US-JennyNeural", EdgeTtsClient.resolveVoiceName("jenny"))
        assertEquals("zh-CN-XiaoxiaoNeural", EdgeTtsClient.resolveVoiceName(""))

        val cues = EdgeTtsClient.buildSentenceCues("第一句介绍。第二句讲解！第三句总结。", emptyList(), 6000L)
        assertEquals(3, cues.size)
        assertEquals(0L, cues.first().startMs)
        assertEquals(6000L, cues.last().endMs)

        val srt = EdgeTtsClient.formatSrt(cues)
        assertTrue(srt.contains("00:00:00,000 -->"))
        assertTrue(srt.contains("第一句介绍"))
        assertTrue(srt.contains("第三句总结"))
    }
}
