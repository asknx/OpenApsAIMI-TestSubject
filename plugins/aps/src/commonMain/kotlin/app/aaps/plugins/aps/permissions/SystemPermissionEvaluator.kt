package app.aaps.plugins.aps.permissions

/**
 * Single Source of Truth evaluator for all Android permissions & notification channels
 * needed by AAPS, pump BLE, NightAlarmEngine, AI Reports, and optional AIMI modules.
 */
object SystemPermissionEvaluator {

    const val API_26_OREO = 26
    const val API_29_Q = 29
    const val API_31_S = 31
    const val API_33_TIRAMISU = 33
    const val API_34_UPSIDE_DOWN_CAKE = 34

    // Android NotificationManager importance constants (kept pure for KMP commonMain/commonTest)
    const val IMPORTANCE_NONE = 0
    const val IMPORTANCE_MIN = 1
    const val IMPORTANCE_LOW = 2
    const val IMPORTANCE_DEFAULT = 3
    const val IMPORTANCE_HIGH = 4

    const val PERM_BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
    const val PERM_BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
    const val PERM_ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val PERM_POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    const val PERM_CAMERA = "android.permission.CAMERA"
    const val PERM_ACTIVITY_RECOGNITION = "android.permission.ACTIVITY_RECOGNITION"

    const val CHANNEL_NIGHT_CRITICAL = "night_alarm_critical"
    const val CHANNEL_NIGHT_SOFT = "night_alarm_soft"
    const val CHANNEL_NIGHT_SILENT = "night_alarm_silent"
    const val CHANNEL_AI_REPORT = "aimi_ai_report"

    fun evaluate(input: SystemPermissionInput): SystemPermissionsSummary {
        val items = buildList {
            // === 1. Pump & Background ===
            add(evaluateBluetooth(input))
            add(
                SystemPermissionItem(
                    key = PermissionKey.BATTERY_OPTIMIZATION,
                    category = PermissionCategory.PUMP_AND_BACKGROUND,
                    required = true,
                    status = if (input.batteryUnrestricted) PermissionStatus.GRANTED else PermissionStatus.MISSING,
                    actionType = PermissionActionType.SPECIAL_SETTINGS
                )
            )
            add(evaluateExactAlarm(input))

            // === 2. Notifications & Night Alarm ===
            add(evaluatePostNotifications(input))
            add(
                SystemPermissionItem(
                    key = PermissionKey.DND_POLICY,
                    category = PermissionCategory.NOTIFICATIONS_AND_ALARM,
                    required = true,
                    status = if (input.dndPolicyGranted) PermissionStatus.GRANTED else PermissionStatus.MISSING,
                    actionType = PermissionActionType.SPECIAL_SETTINGS
                )
            )
            if (input.fullScreenIntentDeclared) {
                add(evaluateFullScreenIntent(input))
            }
            if (input.sdkInt >= API_26_OREO) {
                add(
                    evaluateChannelItem(
                        key = PermissionKey.CHANNEL_NIGHT_CRITICAL,
                        channelId = CHANNEL_NIGHT_CRITICAL,
                        required = true,
                        snapshot = input.channelStates[CHANNEL_NIGHT_CRITICAL],
                        minImportance = IMPORTANCE_HIGH
                    )
                )
                add(
                    evaluateChannelItem(
                        key = PermissionKey.CHANNEL_NIGHT_SOFT,
                        channelId = CHANNEL_NIGHT_SOFT,
                        required = true,
                        snapshot = input.channelStates[CHANNEL_NIGHT_SOFT],
                        minImportance = IMPORTANCE_DEFAULT
                    )
                )
                add(
                    evaluateChannelItem(
                        key = PermissionKey.CHANNEL_NIGHT_SILENT,
                        channelId = CHANNEL_NIGHT_SILENT,
                        required = true,
                        snapshot = input.channelStates[CHANNEL_NIGHT_SILENT],
                        minImportance = IMPORTANCE_LOW
                    )
                )
                add(
                    evaluateChannelItem(
                        key = PermissionKey.CHANNEL_AI_REPORT,
                        channelId = CHANNEL_AI_REPORT,
                        required = true,
                        snapshot = input.channelStates[CHANNEL_AI_REPORT],
                        minImportance = IMPORTANCE_DEFAULT
                    )
                )
            }

            // === 3. Optional AIMI Features ===
            add(
                SystemPermissionItem(
                    key = PermissionKey.CAMERA,
                    category = PermissionCategory.OPTIONAL_FEATURES,
                    required = false,
                    status = if (input.cameraGranted) PermissionStatus.GRANTED else PermissionStatus.OPTIONAL_MISSING,
                    actionType = PermissionActionType.RUNTIME_PERMISSION,
                    runtimePermissions = listOf(PERM_CAMERA)
                )
            )
            if (input.sdkInt >= API_29_Q) {
                add(
                    SystemPermissionItem(
                        key = PermissionKey.ACTIVITY_RECOGNITION,
                        category = PermissionCategory.OPTIONAL_FEATURES,
                        required = false,
                        status = if (input.activityRecognitionGranted) PermissionStatus.GRANTED else PermissionStatus.OPTIONAL_MISSING,
                        actionType = PermissionActionType.RUNTIME_PERMISSION,
                        runtimePermissions = listOf(PERM_ACTIVITY_RECOGNITION)
                    )
                )
            }
            add(evaluateHealthConnect(input))
            add(
                SystemPermissionItem(
                    key = PermissionKey.SYSTEM_ALERT_WINDOW,
                    category = PermissionCategory.OPTIONAL_FEATURES,
                    required = false,
                    status = if (input.overlayAllowed) PermissionStatus.GRANTED else PermissionStatus.OPTIONAL_MISSING,
                    actionType = PermissionActionType.SPECIAL_SETTINGS
                )
            )
            add(
                SystemPermissionItem(
                    key = PermissionKey.SOS_PERMISSIONS,
                    category = PermissionCategory.OPTIONAL_FEATURES,
                    required = false,
                    status = if (input.sosAllGranted) PermissionStatus.GRANTED else PermissionStatus.OPTIONAL_MISSING,
                    actionType = PermissionActionType.SOS_ACTIVITY
                )
            )
        }

        val activeRequired = items.filter { it.required && it.status != PermissionStatus.NOT_REQUIRED }
        val grantedRequired = activeRequired.count { it.status == PermissionStatus.GRANTED }
        val missingRequired = activeRequired.size - grantedRequired
        val optionalMissing = items.count { !it.required && it.status == PermissionStatus.OPTIONAL_MISSING }

        return SystemPermissionsSummary(
            requiredTotal = activeRequired.size,
            requiredGranted = grantedRequired,
            missingRequiredCount = missingRequired,
            optionalMissingCount = optionalMissing,
            items = items
        )
    }

    private fun evaluateBluetooth(input: SystemPermissionInput): SystemPermissionItem {
        return if (input.sdkInt >= API_31_S) {
            val granted = input.bluetoothConnectGranted && input.bluetoothScanGranted
            SystemPermissionItem(
                key = PermissionKey.BLUETOOTH,
                category = PermissionCategory.PUMP_AND_BACKGROUND,
                required = true,
                status = if (granted) PermissionStatus.GRANTED else PermissionStatus.MISSING,
                actionType = PermissionActionType.RUNTIME_PERMISSION,
                runtimePermissions = listOf(PERM_BLUETOOTH_CONNECT, PERM_BLUETOOTH_SCAN)
            )
        } else {
            SystemPermissionItem(
                key = PermissionKey.BLUETOOTH,
                category = PermissionCategory.PUMP_AND_BACKGROUND,
                required = true,
                status = if (input.fineLocationGranted) PermissionStatus.GRANTED else PermissionStatus.MISSING,
                actionType = PermissionActionType.RUNTIME_PERMISSION,
                runtimePermissions = listOf(PERM_ACCESS_FINE_LOCATION)
            )
        }
    }

    private fun evaluateExactAlarm(input: SystemPermissionInput): SystemPermissionItem {
        val status = when {
            input.sdkInt < API_31_S -> PermissionStatus.NOT_REQUIRED
            input.canScheduleExactAlarms -> PermissionStatus.GRANTED
            else -> PermissionStatus.MISSING
        }
        return SystemPermissionItem(
            key = PermissionKey.EXACT_ALARM,
            category = PermissionCategory.PUMP_AND_BACKGROUND,
            required = true,
            status = status,
            actionType = PermissionActionType.SPECIAL_SETTINGS
        )
    }

    private fun evaluatePostNotifications(input: SystemPermissionInput): SystemPermissionItem {
        // On API 33+, check BOTH runtime POST_NOTIFICATIONS AND NotificationManagerCompat.areNotificationsEnabled().
        // On API < 33, check areNotificationsEnabled() so a globally disabled app toggle is still caught.
        val ok = if (input.sdkInt >= API_33_TIRAMISU) {
            input.postNotificationsRuntimeGranted && input.areNotificationsEnabled
        } else {
            input.areNotificationsEnabled
        }
        val actionType = if (input.sdkInt >= API_33_TIRAMISU && !input.postNotificationsRuntimeGranted) {
            PermissionActionType.RUNTIME_PERMISSION
        } else {
            PermissionActionType.SPECIAL_SETTINGS
        }
        val runtimePerms = if (actionType == PermissionActionType.RUNTIME_PERMISSION) {
            listOf(PERM_POST_NOTIFICATIONS)
        } else {
            emptyList()
        }
        return SystemPermissionItem(
            key = PermissionKey.POST_NOTIFICATIONS,
            category = PermissionCategory.NOTIFICATIONS_AND_ALARM,
            required = true,
            status = if (ok) PermissionStatus.GRANTED else PermissionStatus.MISSING,
            actionType = actionType,
            runtimePermissions = runtimePerms
        )
    }

    private fun evaluateFullScreenIntent(input: SystemPermissionInput): SystemPermissionItem {
        val status = when {
            input.sdkInt < API_34_UPSIDE_DOWN_CAKE -> PermissionStatus.NOT_REQUIRED
            input.canUseFullScreenIntent -> PermissionStatus.GRANTED
            else -> PermissionStatus.MISSING
        }
        return SystemPermissionItem(
            key = PermissionKey.FULL_SCREEN_INTENT,
            category = PermissionCategory.NOTIFICATIONS_AND_ALARM,
            required = true,
            status = status,
            actionType = PermissionActionType.SPECIAL_SETTINGS
        )
    }

    fun evaluateChannelStatus(
        snapshot: ChannelSnapshot?,
        minImportance: Int
    ): PermissionStatus {
        if (snapshot == null || !snapshot.exists) return PermissionStatus.NOT_CREATED
        if (snapshot.importance == IMPORTANCE_NONE) return PermissionStatus.CHANNEL_DISABLED
        if (snapshot.importance < minImportance) return PermissionStatus.CHANNEL_DEGRADED
        return PermissionStatus.GRANTED
    }

    private fun evaluateChannelItem(
        key: PermissionKey,
        channelId: String,
        required: Boolean,
        snapshot: ChannelSnapshot?,
        minImportance: Int
    ): SystemPermissionItem {
        return SystemPermissionItem(
            key = key,
            category = PermissionCategory.NOTIFICATIONS_AND_ALARM,
            required = required,
            status = evaluateChannelStatus(snapshot, minImportance),
            actionType = PermissionActionType.CHANNEL_SETTINGS,
            channelId = channelId
        )
    }

    private fun evaluateHealthConnect(input: SystemPermissionInput): SystemPermissionItem {
        val status = when {
            !input.healthConnectAvailable -> PermissionStatus.UNAVAILABLE
            input.healthConnectRequiredCount > 0 && input.healthConnectGrantedCount >= input.healthConnectRequiredCount ->
                PermissionStatus.GRANTED
            else -> PermissionStatus.OPTIONAL_MISSING
        }
        return SystemPermissionItem(
            key = PermissionKey.HEALTH_CONNECT,
            category = PermissionCategory.OPTIONAL_FEATURES,
            required = false,
            status = status,
            actionType = PermissionActionType.HEALTH_CONNECT,
            detailArg1 = input.healthConnectGrantedCount,
            detailArg2 = input.healthConnectRequiredCount
        )
    }

    /**
     * Determines what tapping a runtime permission button should do:
     * - If already granted -> NONE
     * - If requested before and system will no longer show rationale -> OPEN_APP_SETTINGS
     *   (prevents silent dead-button behavior after "Don't ask again" / permanent denial)
     * - Otherwise -> REQUEST_DIALOG
     */
    fun resolveRuntimeTapAction(
        alreadyGranted: Boolean,
        requestedBefore: Boolean,
        shouldShowRationale: Boolean
    ): RuntimeTapAction {
        if (alreadyGranted) return RuntimeTapAction.NONE
        if (requestedBefore && !shouldShowRationale) return RuntimeTapAction.OPEN_APP_SETTINGS
        return RuntimeTapAction.REQUEST_DIALOG
    }

    /**
     * Group-level variant for multi-permission rows (e.g. BLUETOOTH_CONNECT + BLUETOOTH_SCAN).
     */
    fun resolveGroupRuntimeTapAction(
        missingPermissions: List<String>,
        requestedBefore: Set<String>,
        shouldShowRationale: (String) -> Boolean
    ): RuntimeTapAction {
        if (missingPermissions.isEmpty()) return RuntimeTapAction.NONE
        val anyPermanentlyDenied = missingPermissions.any { perm ->
            perm in requestedBefore && !shouldShowRationale(perm)
        }
        return if (anyPermanentlyDenied) {
            RuntimeTapAction.OPEN_APP_SETTINGS
        } else {
            RuntimeTapAction.REQUEST_DIALOG
        }
    }
}
