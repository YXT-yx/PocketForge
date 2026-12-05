package com.pocketforge.capabilities.docresearch

import com.pocketforge.core.runtime.ToolGroupRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAiExpertEngineTest {

    @Test
    fun presetsContainTenSpecialistWebAiModels() {
        val presets = WebAiExpertPresets.defaults
        assertEquals(10, presets.size)
        val ids = presets.map { it.id }.toSet()
        assertTrue("keling" in ids)
        assertTrue("jimeng" in ids)
        assertTrue("suno" in ids)
        assertTrue("kimi" in ids)
        assertTrue("perplexity" in ids)
        assertTrue("notebooklm" in ids)
        assertTrue("gamma" in ids)
        assertTrue("gemini_web" in ids)
        presets.forEach {
            assertTrue("Preset ${it.id} must use https", it.url.startsWith("https://"))
            assertTrue("Preset ${it.id} must have domain", it.domain.contains("."))
        }
    }

    @Test
    fun toolGroupRouterAutoWarmsDocGroupForWebAiExperts() {
        assertTrue(ToolGroupRouter.GROUP_DOC in ToolGroupRouter.inferGroupsFromPrompt("帮我用可灵生成一段赛博朋克视频"))
        assertTrue(ToolGroupRouter.GROUP_DOC in ToolGroupRouter.inferGroupsFromPrompt("让即梦画一张科技感海报"))
        assertTrue(ToolGroupRouter.GROUP_DOC in ToolGroupRouter.inferGroupsFromPrompt("外包给 Suno 做一首电子风 BGM"))
        assertTrue(ToolGroupRouter.GROUP_DOC in ToolGroupRouter.inferGroupsFromPrompt("打开专家工坊看看有哪些网页大模型"))
    }
}
