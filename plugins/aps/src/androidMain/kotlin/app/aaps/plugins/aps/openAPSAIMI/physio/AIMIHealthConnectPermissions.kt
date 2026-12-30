package app.aaps.plugins.aps.openAPSAIMI.physio

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord

/**
 * 🔐 AIMI Health Connect Permissions - Central Source of Truth
 *
 * THIS is the ONLY place where Health Connect permissions are declared.
 * All components (Physio, Steps Sync, Activity Provider, BG Exporter) MUST reference this file.
 */
object AIMIHealthConnectPermissions {

    /**
     * Permissions required for Physiological Module (Sleep, HRV, HR, RHR)
     */
    val PHYSIO_REQUIRED_PERMISSIONS = setOf(
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(RestingHeartRateRecord::class)
    )

    /**
     * Permissions required for Steps & Activity Sync
     */
    val STEPS_REQUIRED_PERMISSIONS = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class)
    )

    /**
     * ALL core read permissions required by AIMI (union of Physio + Steps).
     * Optional write permissions are kept separate so users who keep BG export OFF
     * still reach 5/5 required permissions.
     */
    val ALL_REQUIRED_PERMISSIONS = (PHYSIO_REQUIRED_PERMISSIONS + STEPS_REQUIRED_PERMISSIONS)

    /**
     * Optional write permission for exporting BG readings to Health Connect.
     */
    val BG_WRITE_PERMISSION: String = HealthPermission.getWritePermission(BloodGlucoseRecord::class)

    val OPTIONAL_WRITE_PERMISSIONS: Set<String> = setOf(BG_WRITE_PERMISSION)

    /**
     * Returns required permissions plus optional write permission when enabled.
     */
    fun getRequestedPermissions(includeBgWrite: Boolean): Set<String> =
        if (includeBgWrite) ALL_REQUIRED_PERMISSIONS + OPTIONAL_WRITE_PERMISSIONS
        else ALL_REQUIRED_PERMISSIONS

    /**
     * Human-readable names for logging/UI
     */
    val PERMISSION_NAMES = mapOf(
        HealthPermission.getReadPermission(SleepSessionRecord::class) to "Sleep Sessions",
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class) to "Heart Rate Variability (HRV)",
        HealthPermission.getReadPermission(HeartRateRecord::class) to "Heart Rate",
        HealthPermission.getReadPermission(RestingHeartRateRecord::class) to "Resting Heart Rate",
        HealthPermission.getReadPermission(StepsRecord::class) to "Steps",
        BG_WRITE_PERMISSION to "Write Blood Glucose"
    )

    /**
     * Checks which required permissions are missing from a granted set
     */
    fun getMissingPermissions(grantedPermissions: Set<String>): Set<String> {
        return ALL_REQUIRED_PERMISSIONS.filter { it !in grantedPermissions }.toSet()
    }

    /**
     * Returns a human-readable summary of missing required permissions
     */
    fun getMissingPermissionsSummary(grantedPermissions: Set<String>): String {
        val missing = getMissingPermissions(grantedPermissions)
        if (missing.isEmpty()) return "All permissions granted"

        return "Missing: " + missing.mapNotNull { PERMISSION_NAMES[it] }.joinToString(", ")
    }
}
