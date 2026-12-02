package com.pocketforge.core.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationInboxStoreTest {

    @Test
    fun filtersSelfPackageDeduplicatesAndQueriesByAppAndKeyword() {
        NotificationInboxStore.clear()
        NotificationInboxStore.record(
            packageName = "com.pocketforge.agent",
            appLabel = "PocketForge",
            title = "Self",
            text = "Should be ignored",
            postedAtMs = 1000L
        )
        NotificationInboxStore.record(
            packageName = "com.tencent.mm",
            appLabel = "微信",
            title = "张三",
            text = "明天下午两点产品评审会",
            postedAtMs = 2000L
        )
        // Duplicate burst within 3s should be ignored
        NotificationInboxStore.record(
            packageName = "com.tencent.mm",
            appLabel = "微信",
            title = "张三",
            text = "明天下午两点产品评审会",
            postedAtMs = 2500L
        )
        NotificationInboxStore.record(
            packageName = "com.android.mms",
            appLabel = "短信",
            title = "10690000",
            text = "您的登录验证码为 849201，5分钟内有效",
            postedAtMs = 5000L
        )

        assertEquals(2, NotificationInboxStore.count())

        val otpHits = NotificationInboxStore.query(keyword = "验证码")
        assertEquals(1, otpHits.size)
        assertTrue(otpHits.first().text.contains("849201"))

        val wechatHits = NotificationInboxStore.query(packageFilter = "微信")
        assertEquals(1, wechatHits.size)
        assertEquals("张三", wechatHits.first().title)

        NotificationInboxStore.clear()
        assertEquals(0, NotificationInboxStore.count())
    }
}
