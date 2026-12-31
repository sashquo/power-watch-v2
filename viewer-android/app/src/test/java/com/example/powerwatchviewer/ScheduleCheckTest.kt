package com.example.powerwatchviewer

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ScheduleCheckTest {
    private val now = 1808971200000L
    private fun plan(outcome: String) = JSONObject().put("state","FRESH")
        .put("fetched_at", java.time.Instant.ofEpochMilli(now - 1000).toString())
        .put("refresh",JSONObject().put("outcome",outcome).put("retry_after_s",121))

    @Test fun aCheckRequiresBothReceiptAndFreshScope() {
        assertEquals("Графік перевірено",scheduleCheckFeedback(plan("checked"),now))
        for (bad in listOf(plan("checked").put("state","STALE"),
            plan("checked").put("source_error","provider_unavailable"),
            plan("checked").put("fetched_at","2020-01-01T00:00:00Z"))) {
            assertEquals("Не вдалося підтвердити графік",scheduleCheckFeedback(bad,now))
        }
        val legacy = plan("checked").apply { remove("refresh") }
        assertEquals("Отримано збережений графік",scheduleCheckFeedback(legacy,now))
        assertEquals("Не вдалося перевірити графік",scheduleCheckFeedback(null,now))
    }

    @Test fun attemptedDoesNotMeanRefreshed() {
        assertEquals("Нещодавно перевірено · повтор через 3 хв",scheduleCheckFeedback(plan("recent"),now))
        assertEquals("Запит уже надіслано · повтор через 3 хв",
            scheduleCheckFeedback(plan("recent").put("state","UNAVAILABLE"),now))
        assertEquals("Джерело недоступне · повтор через 3 хв",scheduleCheckFeedback(plan("failed"),now))
        assertEquals("Перевірка недоступна",scheduleCheckFeedback(plan("disabled"),now))
    }
}
