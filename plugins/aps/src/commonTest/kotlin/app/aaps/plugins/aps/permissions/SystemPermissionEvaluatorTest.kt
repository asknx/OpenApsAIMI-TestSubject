package app.aaps.plugins.aps.permissions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemPermissionEvaluatorTest {

    private fun allGrantedInput(sdkInt: Int = 35): SystemPermissionInput = SystemPermissionInput(
        sdkInt = sdkInt,
        bluetoothConnectGranted = true,
        bluetoothScanGranted = true,
        fineLocationGranted = true,
        postNotificationsRuntimeGranted = true,
        cameraGranted = true,
        activityRecognitionGranted = true,
        sosAllGranted = true,
        areNotificationsEnabled = true,
        batteryUnrestricted = true,
        canScheduleExactAlarms = true,
        dndPolicyGranted = true,
        fullScreenIntentDeclared = true,
        canUseFullScreenIntent = true,
        overlayAllowed = true,
        healthConnectAvailable = true,
        healthConnectGrantedCount = 5,
        healthConnectRequiredCount = 5,
        channelStates = mapOf(
            SystemPermissionEvaluator.CHANNEL_NIGHT_CRITICAL to ChannelSnapshot(exists = true, importance = SystemPermissionEvaluator.IMPORTANCE_HIGH),
            SystemPermissionEvaluator.CHANNEL_NIGHT_SOFT to ChannelSnapshot(exists = true, importance = SystemPermissionEvaluator.IMPORTANCE_DEFAULT),
            SystemPermissionEvaluator.CHANNEL_NIGHT_SILENT to ChannelSnapshot(exists = true, importance = SystemPermissionEvaluator.IMPORTANCE_LOW),
            SystemPermissionEvaluator.CHANNEL_AI_REPORT to ChannelSnapshot(exists = true, importance = SystemPermissionEvaluator.IMPORTANCE_DEFAULT)
        )
    )

    @Test
    fun api35_allGranted_reportsZeroMissingRequired() {
        val summary = SystemPermissionEvaluator.evaluate(allGrantedInput(sdkInt = 35))
        assertTrue(summary.allRequiredGranted)
        assertEquals(0, summary.missingRequiredCount)
        assertEquals(0, summary.optionalMissingCount)
        assertEquals(10, summary.requiredTotal)
        assertEquals(10, summary.requiredGranted)
    }

    @Test
    fun api30_usesFineLocationForBluetooth_andDoesNotRequireExactAlarmOrFullScreen() {
        val input = allGrantedInput(sdkInt = 30).copy(
            bluetoothConnectGranted = false,
            bluetoothScanGranted = false,
            fineLocationGranted = false,
            canScheduleExactAlarms = false,
            canUseFullScreenIntent = false
        )
        val summary = SystemPermissionEvaluator.evaluate(input)
        val byKey = summary.items.associateBy { it.key }

        assertEquals(PermissionStatus.MISSING, byKey[PermissionKey.BLUETOOTH]?.status)
        assertEquals(listOf(SystemPermissionEvaluator.PERM_ACCESS_FINE_LOCATION), byKey[PermissionKey.BLUETOOTH]?.runtimePermissions)
        assertEquals(PermissionStatus.NOT_REQUIRED, byKey[PermissionKey.EXACT_ALARM]?.status)
        assertEquals(PermissionStatus.NOT_REQUIRED, byKey[PermissionKey.FULL_SCREEN_INTENT]?.status)
        assertEquals(1, summary.missingRequiredCount)
    }

    @Test
    fun api31_usesBluetoothConnectAndScan_andRequiresExactAlarm() {
        val input = allGrantedInput(sdkInt = 31).copy(
            bluetoothConnectGranted = true,
            bluetoothScanGranted = false,
            fineLocationGranted = false,
            canScheduleExactAlarms = false,
            canUseFullScreenIntent = false
        )
        val summary = SystemPermissionEvaluator.evaluate(input)
        val byKey = summary.items.associateBy { it.key }

        assertEquals(PermissionStatus.MISSING, byKey[PermissionKey.BLUETOOTH]?.status)
        assertEquals(
            listOf(SystemPermissionEvaluator.PERM_BLUETOOTH_CONNECT, SystemPermissionEvaluator.PERM_BLUETOOTH_SCAN),
            byKey[PermissionKey.BLUETOOTH]?.runtimePermissions
        )
        assertEquals(PermissionStatus.MISSING, byKey[PermissionKey.EXACT_ALARM]?.status)
        assertEquals(PermissionStatus.NOT_REQUIRED, byKey[PermissionKey.FULL_SCREEN_INTENT]?.status)
        assertEquals(2, summary.missingRequiredCount)
    }

    @Test
    fun api33_postNotificationsRequiresBothRuntimeAndAppToggle() {
        val input = allGrantedInput(sdkInt = 33).copy(
            postNotificationsRuntimeGranted = true,
            areNotificationsEnabled = false
        )
        val summary = SystemPermissionEvaluator.evaluate(input)
        val notif = summary.items.first { it.key == PermissionKey.POST_NOTIFICATIONS }

        assertEquals(PermissionStatus.MISSING, notif.status)
        // Since runtime is granted but system toggle is off, action must open Settings
        assertEquals(PermissionActionType.SPECIAL_SETTINGS, notif.actionType)
        assertEquals(1, summary.missingRequiredCount)
    }

    @Test
    fun api34_fullScreenIntentRequiredOnlyWhenDeclaredInManifest() {
        val declaredMissing = SystemPermissionEvaluator.evaluate(
            allGrantedInput(sdkInt = 34).copy(fullScreenIntentDeclared = true, canUseFullScreenIntent = false)
        )
        assertEquals(PermissionStatus.MISSING, declaredMissing.items.first { it.key == PermissionKey.FULL_SCREEN_INTENT }.status)
        assertEquals(1, declaredMissing.missingRequiredCount)

        val notDeclared = SystemPermissionEvaluator.evaluate(
            allGrantedInput(sdkInt = 34).copy(fullScreenIntentDeclared = false, canUseFullScreenIntent = false)
        )
        assertFalse(notDeclared.items.any { it.key == PermissionKey.FULL_SCREEN_INTENT })
        assertTrue(notDeclared.allRequiredGranted)
    }

    @Test
    fun channels_detectDisabledDegradedAndMissingEvenWhenNotificationsGranted() {
        val input = allGrantedInput(sdkInt = 35).copy(
            channelStates = mapOf(
                SystemPermissionEvaluator.CHANNEL_NIGHT_CRITICAL to ChannelSnapshot(exists = true, importance = SystemPermissionEvaluator.IMPORTANCE_DEFAULT),
                SystemPermissionEvaluator.CHANNEL_NIGHT_SOFT to ChannelSnapshot(exists = true, importance = SystemPermissionEvaluator.IMPORTANCE_NONE),
                SystemPermissionEvaluator.CHANNEL_NIGHT_SILENT to ChannelSnapshot(exists = true, importance = SystemPermissionEvaluator.IMPORTANCE_MIN),
                SystemPermissionEvaluator.CHANNEL_AI_REPORT to ChannelSnapshot(exists = false, importance = 0)
            )
        )
        val summary = SystemPermissionEvaluator.evaluate(input)
        val byKey = summary.items.associateBy { it.key }

        assertEquals(PermissionStatus.GRANTED, byKey[PermissionKey.POST_NOTIFICATIONS]?.status)
        assertEquals(PermissionStatus.CHANNEL_DEGRADED, byKey[PermissionKey.CHANNEL_NIGHT_CRITICAL]?.status)
        assertEquals(PermissionStatus.CHANNEL_DISABLED, byKey[PermissionKey.CHANNEL_NIGHT_SOFT]?.status)
        assertEquals(PermissionStatus.CHANNEL_DEGRADED, byKey[PermissionKey.CHANNEL_NIGHT_SILENT]?.status)
        assertEquals(PermissionStatus.NOT_CREATED, byKey[PermissionKey.CHANNEL_AI_REPORT]?.status)
        assertEquals(4, summary.missingRequiredCount)
    }

    @Test
    fun silentChannel_isGrantedAtLowImportance_andMissingWhenDisabledOrNotCreated() {
        val ok = SystemPermissionEvaluator.evaluate(allGrantedInput(sdkInt = 35))
        assertEquals(
            PermissionStatus.GRANTED,
            ok.items.first { it.key == PermissionKey.CHANNEL_NIGHT_SILENT }.status
        )

        val disabled = SystemPermissionEvaluator.evaluate(
            allGrantedInput(sdkInt = 35).copy(
                channelStates = allGrantedInput(sdkInt = 35).channelStates +
                    (SystemPermissionEvaluator.CHANNEL_NIGHT_SILENT to ChannelSnapshot(exists = true, importance = SystemPermissionEvaluator.IMPORTANCE_NONE))
            )
        )
        assertEquals(
            PermissionStatus.CHANNEL_DISABLED,
            disabled.items.first { it.key == PermissionKey.CHANNEL_NIGHT_SILENT }.status
        )
        assertEquals(1, disabled.missingRequiredCount)

        val missing = SystemPermissionEvaluator.evaluate(
            allGrantedInput(sdkInt = 35).copy(
                channelStates = allGrantedInput(sdkInt = 35).channelStates - SystemPermissionEvaluator.CHANNEL_NIGHT_SILENT
            )
        )
        assertEquals(
            PermissionStatus.NOT_CREATED,
            missing.items.first { it.key == PermissionKey.CHANNEL_NIGHT_SILENT }.status
        )
        assertEquals(1, missing.missingRequiredCount)
    }

    @Test
    fun optionalMissing_doesNotAffectRequiredCounts() {
        val input = allGrantedInput(sdkInt = 35).copy(
            cameraGranted = false,
            activityRecognitionGranted = false,
            overlayAllowed = false,
            sosAllGranted = false,
            healthConnectAvailable = true,
            healthConnectGrantedCount = 1,
            healthConnectRequiredCount = 5
        )
        val summary = SystemPermissionEvaluator.evaluate(input)

        assertTrue(summary.allRequiredGranted)
        assertEquals(0, summary.missingRequiredCount)
        assertEquals(5, summary.optionalMissingCount)
        assertEquals(PermissionStatus.OPTIONAL_MISSING, summary.items.first { it.key == PermissionKey.CAMERA }.status)
    }

    @Test
    fun healthConnectUnavailable_isNotCountedAsMissingOptional() {
        val input = allGrantedInput(sdkInt = 35).copy(
            healthConnectAvailable = false,
            healthConnectGrantedCount = 0,
            healthConnectRequiredCount = 5
        )
        val summary = SystemPermissionEvaluator.evaluate(input)
        val hc = summary.items.first { it.key == PermissionKey.HEALTH_CONNECT }

        assertEquals(PermissionStatus.UNAVAILABLE, hc.status)
        assertEquals(0, summary.optionalMissingCount)
    }

    @Test
    fun resolveRuntimeTapAction_handlesFirstTapRationaleAndPermanentDenial() {
        assertEquals(
            RuntimeTapAction.NONE,
            SystemPermissionEvaluator.resolveRuntimeTapAction(alreadyGranted = true, requestedBefore = true, shouldShowRationale = false)
        )
        assertEquals(
            RuntimeTapAction.REQUEST_DIALOG,
            SystemPermissionEvaluator.resolveRuntimeTapAction(alreadyGranted = false, requestedBefore = false, shouldShowRationale = false)
        )
        assertEquals(
            RuntimeTapAction.REQUEST_DIALOG,
            SystemPermissionEvaluator.resolveRuntimeTapAction(alreadyGranted = false, requestedBefore = true, shouldShowRationale = true)
        )
        assertEquals(
            RuntimeTapAction.OPEN_APP_SETTINGS,
            SystemPermissionEvaluator.resolveRuntimeTapAction(alreadyGranted = false, requestedBefore = true, shouldShowRationale = false)
        )
    }

    @Test
    fun resolveGroupRuntimeTapAction_opensSettingsIfAnyMissingPermPermanentlyDenied() {
        val btConnect = SystemPermissionEvaluator.PERM_BLUETOOTH_CONNECT
        val btScan = SystemPermissionEvaluator.PERM_BLUETOOTH_SCAN

        val action = SystemPermissionEvaluator.resolveGroupRuntimeTapAction(
            missingPermissions = listOf(btConnect, btScan),
            requestedBefore = setOf(btConnect, btScan),
            shouldShowRationale = { perm -> perm == btConnect } // btScan permanently denied
        )
        assertEquals(RuntimeTapAction.OPEN_APP_SETTINGS, action)
    }
}
