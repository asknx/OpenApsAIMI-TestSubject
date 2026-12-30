package app.aaps.plugins.aps.permissions

enum class PermissionCategory {
    PUMP_AND_BACKGROUND,
    NOTIFICATIONS_AND_ALARM,
    OPTIONAL_FEATURES
}

enum class PermissionStatus {
    GRANTED,
    MISSING,
    CHANNEL_DISABLED,
    CHANNEL_DEGRADED,
    NOT_CREATED,
    OPTIONAL_MISSING,
    NOT_REQUIRED,
    UNAVAILABLE
}

enum class PermissionActionType {
    RUNTIME_PERMISSION,
    SPECIAL_SETTINGS,
    CHANNEL_SETTINGS,
    HEALTH_CONNECT,
    SOS_ACTIVITY
}

enum class PermissionKey {
    BLUETOOTH,
    BATTERY_OPTIMIZATION,
    EXACT_ALARM,
    POST_NOTIFICATIONS,
    DND_POLICY,
    FULL_SCREEN_INTENT,
    CHANNEL_NIGHT_CRITICAL,
    CHANNEL_NIGHT_SOFT,
    CHANNEL_NIGHT_SILENT,
    CHANNEL_AI_REPORT,
    CAMERA,
    ACTIVITY_RECOGNITION,
    HEALTH_CONNECT,
    SYSTEM_ALERT_WINDOW,
    SOS_PERMISSIONS
}

enum class RuntimeTapAction {
    NONE,
    REQUEST_DIALOG,
    OPEN_APP_SETTINGS
}

data class ChannelSnapshot(
    val exists: Boolean,
    val importance: Int
)

/**
 * Pure platform snapshot passed into [SystemPermissionEvaluator].
 * Keeps all API-level branching and status rules unit-testable in `commonTest`.
 */
data class SystemPermissionInput(
    val sdkInt: Int,
    // Runtime flags
    val bluetoothConnectGranted: Boolean,
    val bluetoothScanGranted: Boolean,
    val fineLocationGranted: Boolean,
    val postNotificationsRuntimeGranted: Boolean,
    val cameraGranted: Boolean,
    val activityRecognitionGranted: Boolean,
    val sosAllGranted: Boolean,
    // System/special flags
    val areNotificationsEnabled: Boolean,
    val batteryUnrestricted: Boolean,
    val canScheduleExactAlarms: Boolean,
    val dndPolicyGranted: Boolean,
    val fullScreenIntentDeclared: Boolean = true,
    val canUseFullScreenIntent: Boolean,
    val overlayAllowed: Boolean,
    // Health Connect
    val healthConnectAvailable: Boolean,
    val healthConnectGrantedCount: Int,
    val healthConnectRequiredCount: Int,
    // Monitored notification channels: channelId -> snapshot
    val channelStates: Map<String, ChannelSnapshot>,
    // Track whether a runtime permission was previously requested to detect permanent denial
    val requestedBefore: Set<String> = emptySet(),
    val shouldShowRationale: Map<String, Boolean> = emptyMap()
)

data class SystemPermissionItem(
    val key: PermissionKey,
    val category: PermissionCategory,
    val required: Boolean,
    val status: PermissionStatus,
    val actionType: PermissionActionType,
    val channelId: String? = null,
    val runtimePermissions: List<String> = emptyList(),
    val detailArg1: Int? = null,
    val detailArg2: Int? = null
) {
    val isOk: Boolean
        get() = status == PermissionStatus.GRANTED ||
            status == PermissionStatus.NOT_REQUIRED ||
            status == PermissionStatus.UNAVAILABLE

    val needsUserAction: Boolean
        get() = when (status) {
            PermissionStatus.MISSING,
            PermissionStatus.CHANNEL_DISABLED,
            PermissionStatus.CHANNEL_DEGRADED,
            PermissionStatus.NOT_CREATED,
            PermissionStatus.OPTIONAL_MISSING -> true
            PermissionStatus.GRANTED,
            PermissionStatus.NOT_REQUIRED,
            PermissionStatus.UNAVAILABLE -> false
        }
}

data class SystemPermissionsSummary(
    val requiredTotal: Int,
    val requiredGranted: Int,
    val missingRequiredCount: Int,
    val optionalMissingCount: Int,
    val items: List<SystemPermissionItem>
) {
    val allRequiredGranted: Boolean
        get() = missingRequiredCount == 0
}
