package app.aaps.plugins.aps.openAPSAIMI.physio

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import app.aaps.core.keys.BooleanKey
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.plugins.aps.R
import kotlinx.coroutines.launch

/**
 * 🔐 AIMI Health Connect Permission Request Activity
 * Shows all 5 required READ permissions with individual grant states,
 * plus optional WRITE_BLOOD_GLUCOSE when BG export is enabled.
 */
class AIMIHealthConnectPermissionActivityMTR : AppCompatActivity() {

    companion object {
        private const val TAG = "AIMI_HC_Activity"
        val REQUIRED_PERMISSIONS = AIMIHealthConnectPermissions.ALL_REQUIRED_PERMISSIONS
    }

    private val healthConnectClient by lazy {
        try {
            HealthConnectClient.getOrCreate(applicationContext)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create HC client", e)
            null
        }
    }

    private val grantedPermissionsState = mutableStateOf<Set<String>>(emptySet())
    private val sdkStatusState = mutableStateOf(HealthConnectClient.SDK_AVAILABLE)
    private val bgExportEnabledState = mutableStateOf(false)

    private val requestPermissionLauncher: ActivityResultLauncher<Set<String>> =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { grantedFromUi ->
            val client = healthConnectClient
            if (client == null) {
                grantedPermissionsState.value = grantedFromUi
                return@registerForActivityResult
            }
            lifecycleScope.launch {
                val nowGranted = try {
                    client.permissionController.getGrantedPermissions()
                } catch (e: Exception) {
                    Log.e(TAG, "Error re-checking HC permissions", e)
                    grantedFromUi
                }
                grantedPermissionsState.value = nowGranted
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshStatus()

        setContent {
            AapsTheme {
                HealthConnectPermissionScreen(
                    grantedPermissions = grantedPermissionsState.value,
                    bgExportEnabled = bgExportEnabledState.value,
                    onRequestPermissions = { requestPermissions() },
                    onOpenSettings = { openHealthConnectSettings() },
                    onBack = { finish() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        sdkStatusState.value = try {
            HealthConnectClient.getSdkStatus(this)
        } catch (_: Exception) {
            HealthConnectClient.SDK_UNAVAILABLE
        }
        bgExportEnabledState.value = PreferenceManager.getDefaultSharedPreferences(this)
            .getBoolean(BooleanKey.AimiHealthConnectWriteBgEnable.key, false)

        val client = healthConnectClient ?: return
        lifecycleScope.launch {
            try {
                grantedPermissionsState.value = client.permissionController.getGrantedPermissions()
            } catch (e: Exception) {
                Log.e(TAG, "Error checking granted permissions", e)
            }
        }
    }

    private fun requestPermissions() {
        val sdkStatus = try {
            HealthConnectClient.getSdkStatus(this)
        } catch (_: Exception) {
            HealthConnectClient.SDK_UNAVAILABLE
        }
        if (sdkStatus != HealthConnectClient.SDK_AVAILABLE) {
            if (sdkStatus == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata")))
                } catch (e: Exception) {
                    Log.e(TAG, "HC: Cannot open store", e)
                }
            } else {
                openHealthConnectSettings()
            }
            return
        }

        val toRequest = AIMIHealthConnectPermissions.getRequestedPermissions(includeBgWrite = bgExportEnabledState.value)
        try {
            requestPermissionLauncher.launch(toRequest)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch HC request", e)
            openHealthConnectSettings()
        }
    }

    private fun openHealthConnectSettings() {
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS").apply {
                putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)
            }
        } else {
            Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    })
                } catch (_: Exception) {
                }
            }
        }
    }
}

private data class PermissionItem(
    val permission: String,
    val titleRes: Int,
    val descRes: Int,
    val isOptional: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HealthConnectPermissionScreen(
    grantedPermissions: Set<String>,
    bgExportEnabled: Boolean,
    onRequestPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit
) {
    val requiredSet = AIMIHealthConnectPermissions.ALL_REQUIRED_PERMISSIONS
    val grantedRequiredCount = requiredSet.count { it in grantedPermissions }
    val totalRequiredCount = requiredSet.size
    val allGranted = grantedRequiredCount == totalRequiredCount

    val items = listOf(
        PermissionItem(
            permission = HealthPermission.getReadPermission(StepsRecord::class),
            titleRes = R.string.aimi_hc_perm_steps_title,
            descRes = R.string.aimi_hc_perm_steps_desc
        ),
        PermissionItem(
            permission = HealthPermission.getReadPermission(HeartRateRecord::class),
            titleRes = R.string.aimi_hc_perm_hr_title,
            descRes = R.string.aimi_hc_perm_hr_desc
        ),
        PermissionItem(
            permission = HealthPermission.getReadPermission(RestingHeartRateRecord::class),
            titleRes = R.string.aimi_hc_perm_rhr_title,
            descRes = R.string.aimi_hc_perm_rhr_desc
        ),
        PermissionItem(
            permission = HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
            titleRes = R.string.aimi_hc_perm_hrv_title,
            descRes = R.string.aimi_hc_perm_hrv_desc
        ),
        PermissionItem(
            permission = HealthPermission.getReadPermission(SleepSessionRecord::class),
            titleRes = R.string.aimi_hc_perm_sleep_title,
            descRes = R.string.aimi_hc_perm_sleep_desc
        ),
        PermissionItem(
            permission = AIMIHealthConnectPermissions.BG_WRITE_PERMISSION,
            titleRes = R.string.aimi_hc_perm_write_bg_title,
            descRes = R.string.aimi_hc_perm_write_bg_desc,
            isOptional = !bgExportEnabled
        )
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.aimi_hc_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.aimi_ctx_cancel))
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(4.dp))

            ElevatedCard(
                colors = CardDefaults.elevatedCardColors(
                    containerColor = if (allGranted) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        if (allGranted) Icons.Default.CheckCircle else Icons.Default.Info,
                        contentDescription = null,
                        tint = if (allGranted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(32.dp)
                    )
                    Column {
                        Text(
                            text = if (allGranted) {
                                stringResource(R.string.aimi_hc_status_all_granted, grantedRequiredCount, totalRequiredCount)
                            } else {
                                stringResource(R.string.aimi_hc_status_partial, grantedRequiredCount, totalRequiredCount)
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(
                                if (allGranted) R.string.aimi_hc_status_all_desc
                                else R.string.aimi_hc_status_partial_desc
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.aimi_hc_requested_header),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            items.forEach { item ->
                val isGranted = item.permission in grantedPermissions
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            when {
                                isGranted -> Icons.Default.CheckCircle
                                item.isOptional -> Icons.Default.RadioButtonUnchecked
                                else -> Icons.Default.Warning
                            },
                            contentDescription = null,
                            tint = when {
                                isGranted -> MaterialTheme.colorScheme.primary
                                item.isOptional -> MaterialTheme.colorScheme.onSurfaceVariant
                                else -> MaterialTheme.colorScheme.error
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(item.titleRes),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(item.descRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val badgeText = when {
                            isGranted -> stringResource(R.string.aimi_hc_badge_granted)
                            item.isOptional -> stringResource(R.string.aimi_hc_badge_optional)
                            else -> stringResource(R.string.aimi_hc_badge_missing)
                        }
                        AssistChip(
                            onClick = if (isGranted) onOpenSettings else onRequestPermissions,
                            label = { Text(badgeText, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = onRequestPermissions,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Security, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (allGranted) R.string.aimi_hc_btn_regrant else R.string.aimi_hc_btn_grant))
            }

            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Settings, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.aimi_hc_btn_open_settings))
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
