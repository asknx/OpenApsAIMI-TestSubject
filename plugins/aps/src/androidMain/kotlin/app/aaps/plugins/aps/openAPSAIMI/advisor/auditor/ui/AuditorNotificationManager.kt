package app.aaps.plugins.aps.openAPSAIMI.advisor.auditor.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.ui.R as CoreUiR
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.nightalarm.AuditorReportNotificationRouter
import app.aaps.plugins.aps.nightalarm.AuditorReportSource
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiProfileAdvisorActivity
import app.aaps.plugins.aps.openAPSAIMI.advisor.auditor.model.AuditorUIState
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * AIMI AI Report Notification Manager.
 *
 * Posts real Android system notifications into channel `aimi_ai_report` (IMPORTANCE_DEFAULT)
 * whenever a genuine external AI Auditor verdict or scheduled coaching report is generated.
 * Local Sentinel-only `OK_CONFIRM` decisions are filtered out by [AuditorReportNotificationRouter].
 *
 * Tapping the notification opens [AimiProfileAdvisorActivity] directly in foreground, background,
 * or cold start, and clears notification ID [NOTIFICATION_ID].
 */
@SingleIn(AppScope::class)
class AuditorNotificationManager @Inject constructor(
    private val context: Context,
    private val aapsLogger: AAPSLogger
) {
    private val router = AuditorReportNotificationRouter()

    companion object {
        const val CHANNEL_ID = AuditorReportNotificationRouter.CHANNEL_ID
        const val NOTIFICATION_ID = AuditorReportNotificationRouter.NOTIFICATION_ID
        const val EXTRA_FROM_NOTIFICATION = AuditorReportNotificationRouter.EXTRA_FROM_NOTIFICATION
    }

    init {
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.aimi_ai_report_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.aimi_ai_report_channel_desc)
            setShowBadge(true)
        }
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)
    }

    /**
     * Posts a system notification when a new AI report/verdict is produced.
     * Filtered by [AuditorReportNotificationRouter] to prevent Sentinel-only false pushes and spam.
     */
    fun showReportAvailable(
        source: AuditorReportSource,
        summary: String,
        recommendationCount: Int = 1,
        isWarning: Boolean = false,
        forceNotify: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val allowed = router.shouldPostNotification(
            source = source,
            hasContent = summary.isNotBlank() || recommendationCount > 0,
            nowMs = nowMs,
            forceNotify = forceNotify
        )
        if (!allowed) return false

        val title = context.getString(
            if (isWarning) R.string.aimi_ai_report_notif_title_warning
            else R.string.aimi_ai_report_notif_title_ready
        )
        val body = if (recommendationCount > 1) {
            context.getString(R.string.aimi_ai_report_notif_body_multi, recommendationCount)
        } else {
            context.getString(R.string.aimi_ai_report_notif_body_single)
        }
        val bigText = if (summary.isNotBlank()) "$body\n\n$summary" else body
        val colorRes = if (isWarning) app.aaps.core.ui.R.color.warning else app.aaps.core.ui.R.color.inRange

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(CoreUiR.drawable.ic_audit_monitor)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setContentIntent(createOpenReportIntent())
            .addAction(createOpenReportAction())
            .setColor(context.getColor(colorRes))
            .build()

        return try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            aapsLogger.info(LTag.NOTIFICATION, "AuditorNotificationManager: posted AI report notification (source=$source)")
            true
        } catch (e: SecurityException) {
            aapsLogger.warn(LTag.NOTIFICATION, "AuditorNotificationManager: POST_NOTIFICATIONS denied: ${e.message}")
            false
        } catch (e: Exception) {
            aapsLogger.warn(LTag.NOTIFICATION, "AuditorNotificationManager: failed to post AI report notification: ${e.message}")
            false
        }
    }

    /**
     * Backward-compatible overload for [AuditorUIState] callers.
     */
    fun showInsightAvailable(uiState: AuditorUIState): Boolean {
        if (!uiState.shouldNotify || !uiState.isActive()) return false
        return showReportAvailable(
            source = AuditorReportSource.EXTERNAL_AI_VERDICT,
            summary = uiState.statusMessage,
            recommendationCount = uiState.insightCount.coerceAtLeast(1),
            isWarning = uiState.type == AuditorUIState.StateType.WARNING
        )
    }

    fun cancelNotification() {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        } catch (e: Exception) {
            aapsLogger.warn(LTag.NOTIFICATION, "AuditorNotificationManager: cancel failed: ${e.message}")
        }
    }

    private fun createOpenReportIntent(): PendingIntent {
        val intent = Intent(context, AimiProfileAdvisorActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_FROM_NOTIFICATION, true)
        }
        return PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createOpenReportAction(): NotificationCompat.Action {
        return NotificationCompat.Action.Builder(
            CoreUiR.drawable.ic_audit_monitor,
            context.getString(R.string.aimi_ai_report_action_open),
            createOpenReportIntent()
        ).build()
    }
}
