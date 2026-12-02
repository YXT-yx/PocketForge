package com.pocketforge.core.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DreamConsolidationTest {

    @Test
    fun parsesMarkdownFencedDreamReflectionJson() {
        val raw = """
            ```json
            {
              "summary": "提炼了调试端口事实并更新了用户偏好",
              "highlights": ["确认 MuMu 端口为 16384", "蒸馏了 R8 混淆排错经验"],
              "facts": [
                {"subject": "用户", "predicate": "调试模拟器端口", "object": "127.0.0.1:16384", "confidence": 0.98}
              ],
              "core_updates": [
                {"key": "user_profile", "title": "用户画像与偏好", "content": "偏好打磨核心能力，常用 MuMu 模拟器测试"}
              ],
              "distilled_skill": {
                "id": "r8_room_keep",
                "name": "R8 混淆排错 SOP",
                "description": "解决 Room 与 WorkManager 混淆后构造方法缺失",
                "triggers": ["R8", "WorkDatabase_Impl", "混淆"],
                "body": "## 适用场景\nRelease 包闪退 NoSuchMethodException。\n## 核心步骤\n1. 在 proguard-rules.pro 保留 RoomDatabase 子类。"
              }
            }
            ```
        """.trimIndent()

        val parsed = HybridMemoryEngine.parseDreamReflectionJson(raw)
        assertNotNull(parsed)
        assertEquals("提炼了调试端口事实并更新了用户偏好", parsed!!.summary)
        assertEquals(2, parsed.highlights.size)
        assertEquals(1, parsed.facts.size)
        assertEquals("127.0.0.1:16384", parsed.facts.first().objectValue)
        assertEquals(1, parsed.coreUpdates.size)
        assertNotNull(parsed.distilledSkill)
        assertEquals("r8_room_keep", parsed.distilledSkill!!.id)
    }

    @Test
    fun returnsNullOnMalformedOutput() {
        assertNull(HybridMemoryEngine.parseDreamReflectionJson("not json at all"))
    }
}
