package app.aaps.plugins.aps.openAPSAIMI.nightalarm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationHolder
import app.aaps.plugins.aps.R
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Manages dedicated Android system notification channels for AIMI Backup Alerts:
 * - `night_alarm_critical` (IMPORTANCE_HIGH, `setOngoing(true)`, NO swipe-mute deleteIntent,
 *   explicit ACK & Snooze actions; audio owned by [SpeakerAlarmPlayer]).
 * - `night_alarm_soft` (IMPORTANCE_DEFAULT, in-window notification for soft warnings).
 * - `night_alarm_silent` (IMPORTANCE_LOW, sound=null, vibration=false, silent local backup
 *   notification posted outside the siren schedule).
 */
@SingleIn(AppScope::class)
class NightAlarmNotificationHelper @Inject constructor(
    private val context: Context,
    private val aapsLogger: AAPSLogger,
    private val notificationHolder: () -> NotificationHolder
) {
    private val mgr: NotificationManager
        get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private var channelsReady = false

    private fun ensureChannels() {
        if (channelsReady) return
        channelsReady = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val critical = NotificationChannel(
                CHANNEL_CRITICAL,
                context.getString(R.string.night_alarm_channel_critical_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.night_alarm_channel_critical_desc)
                setSound(null, null) // Audio driven directly by SpeakerAlarmPlayer
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 900)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            }
            val soft = NotificationChannel(
                CHANNEL_SOFT,
                context.getString(R.string.night_alarm_channel_soft_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.night_alarm_channel_soft_desc)
                setShowBadge(true)
            }
            val silent = NotificationChannel(
                CHANNEL_SILENT,
                context.getString(R.string.night_alarm_channel_silent_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.night_alarm_channel_silent_desc)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(true)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            }
            mgr.createNotificationChannel(critical)
            mgr.createNotificationChannel(soft)
            mgr.createNotificationChannel(silent)
        }
    }

    fun showCriticalNotification(title: String, body: String) {
        ensureChannels()
        val notification = NotificationCompat.Builder(context, CHANNEL_CRITICAL)
            .setSmallIcon(app.aaps.core.ui.R.drawable.ic_audit_monitor)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setAutoCancel(false)
            // Intentionally NO setDeleteIntent(): swipe must NEVER silence or ACK Level 2 alarm.
            .setContentIntent(openNightAlarmSettingsIntent())
            .addAction(
                0,
                context.getString(R.string.night_alarm_action_ack),
                actionBroadcastIntent(ACTION_ACK, REQUEST_CODE_ACK)
            )
            .addAction(
                0,
                context.getString(R.string.night_alarm_action_snooze),
                actionBroadcastIntent(ACTION_SNOOZE, REQUEST_CODE_SNOOZE)
            )
            .build()

        notifySafely(NOTIFICATION_ID_CRITICAL, notification)
    }

    fun showSoftNotification(title: String, body: String) {
        ensureChannels()
        val notification = NotificationCompat.Builder(context, CHANNEL_SOFT)
            .setSmallIcon(app.aaps.core.ui.R.drawable.ic_audit_monitor)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            // Intentionally NO setDeleteIntent(): swipe is never explicit ACK.
            .setContentIntent(openNightAlarmSettingsIntent())
            .build()

        notifySafely(NOTIFICATION_ID_SOFT, notification)
    }

    /**
     * Posts a strictly silent local notification outside the siren schedule:
     * no sound, no vibration, no volume boost, no speaker routing override.
     * Preserves visible severity and failure reasons; swipe is never treated as ACK.
     */
    fun showSilentBackupNotification(title: String, body: String, showActions: Boolean) {
        ensureChannels()
        val builder = NotificationCompat.Builder(context, CHANNEL_SILENT)
            .setSmallIcon(app.aaps.core.ui.R.drawable.ic_audit_monitor)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setSilent(true)
            .setSound(null)
            .setVibrate(null)
            .setDefaults(0)
            .setOnlyAlertOnce(true)
            .setOngoing(showActions)
            .setAutoCancel(false)
            // Intentionally NO setDeleteIntent(): swipe is never explicit ACK.
            .setContentIntent(openNightAlarmSettingsIntent())

        if (showActions) {
            builder
                .addAction(
                    0,
                    context.getString(R.string.night_alarm_action_ack),
                    actionBroadcastIntent(ACTION_ACK, REQUEST_CODE_ACK)
                )
                .addAction(
                    0,
                    context.getString(R.string.night_alarm_action_snooze),
                    actionBroadcastIntent(ACTION_SNOOZE, REQUEST_CODE_SNOOZE)
                )
        }

        notifySafely(NOTIFICATION_ID_SILENT, builder.build())
    }

    fun showTestNotification() {
        ensureChannels()
        val notification = NotificationCompat.Builder(context, CHANNEL_CRITICAL)
            .setSmallIcon(app.aaps.core.ui.R.drawable.ic_audit_monitor)
            .setContentTitle(context.getString(R.string.night_alarm_test_notif_title))
            .setContentText(context.getString(R.string.night_alarm_test_notif_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(openNightAlarmSettingsIntent())
            .addAction(
                0,
                context.getString(R.string.night_alarm_test_stop),
                actionBroadcastIntent(ACTION_STOP_TEST, REQUEST_CODE_STOP_TEST)
            )
            .build()

        notifySafely(NOTIFICATION_ID_TEST, notification)
    }

    fun cancelCritical() = mgr.cancel(NOTIFICATION_ID_CRITICAL)

    fun cancelSoft() = mgr.cancel(NOTIFICATION_ID_SOFT)

    fun cancelSilent() = mgr.cancel(NOTIFICATION_ID_SILENT)

    fun cancelTest() = mgr.cancel(NOTIFICATION_ID_TEST)

    fun cancelAll() {
        cancelCritical()
        cancelSoft()
        cancelSilent()
        cancelTest()
    }

    private fun notifySafely(id: Int, notification: android.app.Notification) {
        try {
            mgr.notify(id, notification)
        } catch (e: SecurityException) {
            aapsLogger.warn(LTag.NOTIFICATION, "NightAlarmNotificationHelper: POST_NOTIFICATIONS denied for id=$id: ${e.message}")
        } catch (e: Exception) {
            aapsLogger.warn(LTag.NOTIFICATION, "NightAlarmNotificationHelper: failed to post id=$id: ${e.message}")
        }
    }

    private fun actionBroadcastIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(action).setPackage(context.packageName)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openNightAlarmSettingsIntent(): PendingIntent? {
        return try {
            val intent = Intent(context, AimiNightAlarmSettingsActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            PendingIntent.getActivity(
                context,
                REQUEST_CODE_OPEN_SETTINGS,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } catch (_: Exception) {
            notificationHolder().openAppIntent()
        }
    }

    companion object {
        const val CHANNEL_CRITICAL = "night_alarm_critical"
        const val CHANNEL_SOFT = "night_alarm_soft"
        const val CHANNEL_SILENT = "night_alarm_silent"

        const val NOTIFICATION_ID_CRITICAL = 9101
        const val NOTIFICATION_ID_SOFT = 9102
        const val NOTIFICATION_ID_TEST = 9103
        const val NOTIFICATION_ID_SILENT = 9104

        const val ACTION_ACK = "app.aaps.aimi.NIGHT_ALARM_ACK"
        const val ACTION_SNOOZE = "app.aaps.aimi.NIGHT_ALARM_SNOOZE"
        const val ACTION_STOP_TEST = "app.aaps.aimi.NIGHT_ALARM_STOP_TEST"

        private const val REQUEST_CODE_ACK = 9111
        private const val REQUEST_CODE_SNOOZE = 9112
        private const val REQUEST_CODE_STOP_TEST = 9113
        private const val REQUEST_CODE_OPEN_SETTINGS = 9114
    }
}
