package app.aaps.plugins.aps.nightalarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuditorReportNotificationRouterTest {

    private val t0 = 1_700_000_000_000L
    private val minMs = 60_000L

    @Test
    fun sentinelOnlyOkConfirm_neverPostsNotification() {
        val router = AuditorReportNotificationRouter()
        assertFalse(
            router.shouldPostNotification(
                source = AuditorReportSource.LOCAL_SENTINEL_ONLY,
                hasContent = true,
                nowMs = t0,
                forceNotify = true
            )
        )
    }

    @Test
    fun externalAiVerdict_postsAndRespectsRateLimit() {
        val router = AuditorReportNotificationRouter(minIntervalMs = 30 * minMs)
        assertTrue(router.shouldPostNotification(AuditorReportSource.EXTERNAL_AI_VERDICT, true, t0))
        // Within 30 min window -> suppressed
        assertFalse(router.shouldPostNotification(AuditorReportSource.EXTERNAL_AI_VERDICT, true, t0 + 10 * minMs))
        // Force notify overrides rate limit
        assertTrue(router.shouldPostNotification(AuditorReportSource.EXTERNAL_AI_VERDICT, true, t0 + 11 * minMs, forceNotify = true))
        // After 30 min from last notify -> allowed
        assertTrue(router.shouldPostNotification(AuditorReportSource.SCHEDULED_COACHING_REPORT, true, t0 + 42 * minMs))
    }

    @Test
    fun emptyContent_neverPostsNotification() {
        val router = AuditorReportNotificationRouter()
        assertFalse(router.shouldPostNotification(AuditorReportSource.EXTERNAL_AI_VERDICT, false, t0))
    }

    @Test
    fun routingConstants_matchExpectedContract() {
        assertEquals("aimi_ai_report", AuditorReportNotificationRouter.CHANNEL_ID)
        assertEquals(8888, AuditorReportNotificationRouter.NOTIFICATION_ID)
        assertEquals("FROM_NOTIFICATION", AuditorReportNotificationRouter.EXTRA_FROM_NOTIFICATION)
    }
}
