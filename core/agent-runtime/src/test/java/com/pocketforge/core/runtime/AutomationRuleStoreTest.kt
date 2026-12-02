package com.pocketforge.core.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime

class AutomationRuleStoreTest {

    @Test
    fun persistsUpsertToggleRunRecordAndDelete() {
        val tempDir = Files.createTempDirectory("pf_auto_store_test").toFile()
        try {
            val file = File(tempDir, "automations/rules.json")
            val store = AutomationRuleStore(file)

            val saved = store.upsertRule(
                AutomationRule(
                    id = "auto_1",
                    name = "每日早报",
                    prompt = "总结今日 AI 热点",
                    intervalMinutes = 5L, // should clamp to 15L for WorkManager
                    useDailyTime = true,
                    dailyHour = 8,
                    dailyMinute = 30
                )
            )
            assertEquals(15L, saved.intervalMinutes)
            assertEquals("每天 08:30", AutomationRuleStore.formatScheduleLabel(saved))

            store.recordRunResult("auto_1", "✅ 执行成功", "今日要点：...")
            val reloaded = AutomationRuleStore(file).getRule("auto_1")
            assertNotNull(reloaded)
            assertEquals(1, reloaded!!.runCount)
            assertEquals("✅ 执行成功", reloaded.lastStatus)
            assertTrue(reloaded.lastResultPreview.contains("今日要点"))

            store.setRuleEnabled("auto_1", false)
            assertFalse(store.getRule("auto_1")!!.enabled)

            store.deleteRule("auto_1")
            assertNull(store.getRule("auto_1"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun computesDailyInitialDelayForSameDayAndNextDay() {
        val zone = ZoneId.of("Asia/Shanghai")
        val morningNow = ZonedDateTime.of(2026, 12, 2, 7, 30, 0, 0, zone).toInstant().toEpochMilli()
        val delaySameDay = AutomationRuleStore.computeInitialDelayMinutes(morningNow, 8, 30, zone)
        assertEquals(60L, delaySameDay)

        val eveningNow = ZonedDateTime.of(2026, 12, 2, 21, 0, 0, 0, zone).toInstant().toEpochMilli()
        val delayNextDay = AutomationRuleStore.computeInitialDelayMinutes(eveningNow, 8, 30, zone)
        assertEquals(11L * 60L + 30L, delayNextDay)
    }
}
