package app.aaps.plugins.aps.openAPSAIMI.permissions

import app.aaps.core.keys.interfaces.PreferencesOwner
import app.aaps.core.keys.StringNonKey
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.permissions.ChannelSnapshot
import app.aaps.plugins.aps.permissions.SystemPermissionEvaluator
import app.aaps.plugins.aps.permissions.SystemPermissionInput
import app.aaps.plugins.aps.permissions.SystemPermissionsSummary
import app.aaps.plugins.aps.openAPSAIMI.physio.AIMIHealthConnectPermissionActivityMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.AIMIHealthConnectPermissions
import app.aaps.plugins.aps.openAPSAIMI.sos.AIMIEmergencySosPermissionActivityMTR

/**
 * Android platform adapter for [SystemPermissionEvaluator].
 * Single Source of Truth for checking permissions, monitoring notification channels,
 * tracking previously requested runtime permissions (for permanent-denial fallback),
 * and launching system settings screens safely (no `ActivityNotFoundException` crashes).
 */
object SystemPermissionsHelper {


    data class HealthConnectSnapshot(
        val available: Boolean,
        val grantedCount: Int,
        val requiredCount: Int
    )

    /**
     * Ensures the three monitored notification channels exist so the user can inspect and
     * configure them before the very first night alarm or AI report fires.
     */
    fun ensureMonitoredChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return

        if (nm.getNotificationChannel(SystemPermissionEvaluator.CHANNEL_NIGHT_CRITICAL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    SystemPermissionEvaluator.CHANNEL_NIGHT_CRITICAL,
                    context.getString(R.string.night_alarm_channel_critical_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.night_alarm_channel_critical_desc)
                    setSound(null, null)
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 900)
                    lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                }
            )
        }
        if (nm.getNotificationChannel(SystemPermissionEvaluator.CHANNEL_NIGHT_SOFT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    SystemPermissionEvaluator.CHANNEL_NIGHT_SOFT,
                    context.getString(R.string.night_alarm_channel_soft_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = context.getString(R.string.night_alarm_channel_soft_desc)
                    setShowBadge(true)
                }
            )
        }
        if (nm.getNotificationChannel(SystemPermissionEvaluator.CHANNEL_NIGHT_SILENT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    SystemPermissionEvaluator.CHANNEL_NIGHT_SILENT,
                    context.getString(R.string.night_alarm_channel_silent_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.night_alarm_channel_silent_desc)
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(true)
                    lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
                }
            )
        }
        if (nm.getNotificationChannel(SystemPermissionEvaluator.CHANNEL_AI_REPORT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    SystemPermissionEvaluator.CHANNEL_AI_REPORT,
                    context.getString(R.string.aimi_ai_report_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = context.getString(R.string.aimi_ai_report_channel_desc)
                    setShowBadge(true)
                }
            )
        }
    }

    fun evaluate(
        context: Context,
        activity: Activity? = null,
        ensureChannels: Boolean = true,
        healthConnectSnapshot: HealthConnectSnapshot? = null
    ): SystemPermissionsSummary {
        if (ensureChannels) {
            runCatching { ensureMonitoredChannels(context) }
        }
        val input = collectInput(
            context = context,
            activity = activity,
            healthConnectSnapshot = healthConnectSnapshot ?: quickHealthConnectSnapshot(context)
        )
        return SystemPermissionEvaluator.evaluate(input)
    }

    suspend fun queryHealthConnectSnapshot(context: Context): HealthConnectSnapshot {
        val required = AIMIHealthConnectPermissions.ALL_REQUIRED_PERMISSIONS
        val available = try {
            HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE
        } catch (_: Throwable) {
            false
        }
        if (!available) {
            return HealthConnectSnapshot(
                available = false,
                grantedCount = 0,
                requiredCount = required.size
            )
        }
        val granted = try {
            val client = HealthConnectClient.getOrCreate(context.applicationContext)
            client.permissionController.getGrantedPermissions()
        } catch (_: Throwable) {
            emptySet()
        }
        return HealthConnectSnapshot(
            available = true,
            grantedCount = required.count { it in granted },
            requiredCount = required.size
        )
    }

    private fun quickHealthConnectSnapshot(context: Context): HealthConnectSnapshot {
        val requiredCount = AIMIHealthConnectPermissions.ALL_REQUIRED_PERMISSIONS.size
        val available = try {
            HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE
        } catch (_: Throwable) {
            false
        }
        return HealthConnectSnapshot(
            available = available,
            grantedCount = 0,
            requiredCount = requiredCount
        )
    }

    private fun collectInput(
        context: Context,
        activity: Activity?,
        healthConnectSnapshot: HealthConnectSnapshot
    ): SystemPermissionInput {
        val nm = context.getSystemService(NotificationManager::class.java)
        val am = context.getSystemService(AlarmManager::class.java)
        val pm = context.getSystemService(PowerManager::class.java)

        val btConnect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isGranted(context, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            true
        }
        val btScan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isGranted(context, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            true
        }
        val fineLocation = isGranted(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val postNotifRuntime = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(context, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
        val areNotifEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (nm?.areNotificationsEnabled() != false)

        val cameraGranted = isGranted(context, Manifest.permission.CAMERA)
        val activityRecognitionGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            isGranted(context, Manifest.permission.ACTIVITY_RECOGNITION)
        } else {
            true
        }
        val sosFgOk = isGranted(context, Manifest.permission.SEND_SMS) &&
            isGranted(context, Manifest.permission.CALL_PHONE) &&
            isGranted(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val sosBgOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            isGranted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            true
        }

        val batteryUnrestricted = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        val exactAlarms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am?.canScheduleExactAlarms() == true
        } else {
            true
        }
        val dndGranted = nm?.isNotificationPolicyAccessGranted == true
        val fullScreenDeclared = isPermissionDeclaredInManifest(context, Manifest.permission.USE_FULL_SCREEN_INTENT)
        val canFullScreen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            nm?.canUseFullScreenIntent() == true
        } else {
            true
        }
        val overlayAllowed = Settings.canDrawOverlays(context)

        val channelIds = listOf(
            SystemPermissionEvaluator.CHANNEL_NIGHT_CRITICAL,
            SystemPermissionEvaluator.CHANNEL_NIGHT_SOFT,
            SystemPermissionEvaluator.CHANNEL_NIGHT_SILENT,
            SystemPermissionEvaluator.CHANNEL_AI_REPORT
        )
        val channelStates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            channelIds.associateWith { id ->
                val ch = nm.getNotificationChannel(id)
                ChannelSnapshot(
                    exists = ch != null,
                    importance = ch?.importance ?: 0
                )
            }
        } else {
            emptyMap()
        }

        val requestedBefore = getRequestedBefore(context)
        val rationaleMap = if (activity != null) {
            buildMap {
                val permsToCheck = buildList {
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                    add(Manifest.permission.BLUETOOTH_SCAN)
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    add(Manifest.permission.CAMERA)
                    add(Manifest.permission.ACTIVITY_RECOGNITION)
                }
                permsToCheck.forEach { perm ->
                    put(perm, ActivityCompat.shouldShowRequestPermissionRationale(activity, perm))
                }
            }
        } else {
            emptyMap()
        }

        return SystemPermissionInput(
            sdkInt = Build.VERSION.SDK_INT,
            bluetoothConnectGranted = btConnect,
            bluetoothScanGranted = btScan,
            fineLocationGranted = fineLocation,
            postNotificationsRuntimeGranted = postNotifRuntime,
            cameraGranted = cameraGranted,
            activityRecognitionGranted = activityRecognitionGranted,
            sosAllGranted = sosFgOk && sosBgOk,
            areNotificationsEnabled = areNotifEnabled,
            batteryUnrestricted = batteryUnrestricted,
            canScheduleExactAlarms = exactAlarms,
            dndPolicyGranted = dndGranted,
            fullScreenIntentDeclared = fullScreenDeclared,
            canUseFullScreenIntent = canFullScreen,
            overlayAllowed = overlayAllowed,
            healthConnectAvailable = healthConnectSnapshot.available,
            healthConnectGrantedCount = healthConnectSnapshot.grantedCount,
            healthConnectRequiredCount = healthConnectSnapshot.requiredCount,
            channelStates = channelStates,
            requestedBefore = requestedBefore,
            shouldShowRationale = rationaleMap
        )
    }

    fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun isPermissionDeclaredInManifest(context: Context, permission: String): Boolean {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            }
            info.requestedPermissions?.contains(permission) == true
        } catch (_: Exception) {
            false
        }
    }

    fun getRequestedBefore(context: Context): Set<String> =
        (context.applicationContext as PreferencesOwner).preferences.get(StringNonKey.AimiRequestedPermissions)
            .lineSequence().filter { it.isNotBlank() }.toSet()

    @Synchronized
    fun markRequested(context: Context, permissions: Collection<String>) {
        val updated = getRequestedBefore(context) + permissions
        (context.applicationContext as PreferencesOwner).preferences.put(StringNonKey.AimiRequestedPermissions, updated.sorted().joinToString("\n"))
    }

    // === Safe deep-link launchers with ActivityNotFoundException fallbacks ===

    fun openAppDetailsSettings(context: Context): Boolean =
        safeStartActivity(
            context,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
        )

    fun openNotificationSettings(context: Context): Boolean =
        safeStartActivity(
            context,
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            },
            fallback = {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            }
        )

    fun openChannelSettings(context: Context, channelId: String): Boolean {
        ensureMonitoredChannels(context)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            safeStartActivity(
                context,
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
                },
                fallback = {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                }
            )
        } else {
            openNotificationSettings(context)
        }
    }

    @SuppressLint("BatteryLife")
    fun openBatterySettings(context: Context): Boolean {
        val directRequest = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            "package:${context.packageName}".toUri()
        )
        return safeStartActivity(
            context,
            directRequest,
            fallback = { Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
            secondFallback = {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            }
        )
    }

    fun openExactAlarmSettings(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            safeStartActivity(
                context,
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri()),
                fallback = {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                }
            )
        } else {
            openAppDetailsSettings(context)
        }
    }

    fun openDndSettings(context: Context): Boolean =
        safeStartActivity(
            context,
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
            fallback = {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            }
        )

    fun openFullScreenIntentSettings(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            safeStartActivity(
                context,
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, "package:${context.packageName}".toUri()),
                fallback = {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                }
            )
        } else {
            openNotificationSettings(context)
        }
    }

    fun openOverlaySettings(context: Context): Boolean =
        safeStartActivity(
            context,
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri()),
            fallback = {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            }
        )

    fun openHealthConnectPermissions(context: Context): Boolean =
        safeStartActivity(
            context,
            Intent(context, AIMIHealthConnectPermissionActivityMTR::class.java),
            fallback = {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            }
        )

    fun openSosPermissions(context: Context): Boolean =
        safeStartActivity(
            context,
            Intent(context, AIMIEmergencySosPermissionActivityMTR::class.java),
            fallback = {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            }
        )

    private fun safeStartActivity(
        context: Context,
        intent: Intent,
        fallback: (() -> Intent)? = null,
        secondFallback: (() -> Intent)? = null
    ): Boolean {
        val addNewTask = context !is Activity
        fun tryLaunch(target: Intent): Boolean {
            if (addNewTask) target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                context.startActivity(target)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
        if (tryLaunch(intent)) return true
        if (fallback != null && tryLaunch(fallback())) return true
        if (secondFallback != null && tryLaunch(secondFallback())) return true
        return false
    }
}
