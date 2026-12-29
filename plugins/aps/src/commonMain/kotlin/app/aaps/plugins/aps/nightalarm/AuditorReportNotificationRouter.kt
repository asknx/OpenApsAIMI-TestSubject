package app.aaps.plugins.aps.nightalarm

enum class AuditorReportSource {
    EXTERNAL_AI_VERDICT,
    LOCAL_SENTINEL_ONLY,
    SCHEDULED_COACHING_REPORT
}

/**
 * Pure Kotlin routing & rate-limiting gate for AI report system notifications.
 * Guarantees:
 * - Local Sentinel-only `OK_CONFIRM` decisions NEVER trigger a fake "new AI report" push.
 * - Real external AI verdicts and scheduled AI coaching reports DO trigger a notification
 *   when rate limit allows (or when [forceNotify] is set).
 */
class AuditorReportNotificationRouter(
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS
) {
    private var lastNotifiedAtMs: Long = 0L

    fun shouldPostNotification(
        source: AuditorReportSource,
        hasContent: Boolean,
        nowMs: Long,
        forceNotify: Boolean = false
    ): Boolean {
        if (!hasContent) return false
        if (source == AuditorReportSource.LOCAL_SENTINEL_ONLY) return false
        if (!forceNotify && lastNotifiedAtMs > 0L && (nowMs - lastNotifiedAtMs) < minIntervalMs) {
            return false
        }
        lastNotifiedAtMs = nowMs
        return true
    }

    fun reset() {
        lastNotifiedAtMs = 0L
    }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS = 30L * 60L * 1000L
        const val CHANNEL_ID = "aimi_ai_report"
        const val NOTIFICATION_ID = 8888
        const val EXTRA_FROM_NOTIFICATION = "FROM_NOTIFICATION"
    }
}
