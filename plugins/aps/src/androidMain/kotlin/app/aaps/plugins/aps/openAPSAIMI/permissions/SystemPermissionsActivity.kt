package app.aaps.plugins.aps.openAPSAIMI.permissions

import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.openAPSAIMI.permissions.ui.SystemPermissionsScreen
import app.aaps.plugins.aps.permissions.PermissionActionType
import app.aaps.plugins.aps.permissions.PermissionKey
import app.aaps.plugins.aps.permissions.RuntimeTapAction
import app.aaps.plugins.aps.permissions.SystemPermissionEvaluator
import app.aaps.plugins.aps.permissions.SystemPermissionItem
import app.aaps.plugins.aps.permissions.SystemPermissionsSummary
import kotlinx.coroutines.launch

/**
 * Unified Compose M3 "System Permissions" hub showing all permissions and notification
 * channels required by AAPS, pump BLE, NightAlarmEngine, AI reports, and optional AIMI modules.
 */
class SystemPermissionsActivity : AppCompatActivity() {

    private val summaryState = mutableStateOf<SystemPermissionsSummary?>(null)
    private var lastHcSnapshot: SystemPermissionsHelper.HealthConnectSnapshot? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        summaryState.value = SystemPermissionsHelper.evaluate(
            context = this,
            activity = this,
            ensureChannels = true,
            healthConnectSnapshot = lastHcSnapshot
        )

        setContent {
            AapsTheme {
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                var summary by remember {
                    mutableStateOf(
                        summaryState.value ?: SystemPermissionsHelper.evaluate(this, this)
                    )
                }

                fun refreshAll() {
                    summary = SystemPermissionsHelper.evaluate(
                        context = this@SystemPermissionsActivity,
                        activity = this@SystemPermissionsActivity,
                        ensureChannels = true,
                        healthConnectSnapshot = lastHcSnapshot
                    )
                    summaryState.value = summary
                    scope.launch {
                        val hc = SystemPermissionsHelper.queryHealthConnectSnapshot(this@SystemPermissionsActivity)
                        lastHcSnapshot = hc
                        summary = SystemPermissionsHelper.evaluate(
                            context = this@SystemPermissionsActivity,
                            activity = this@SystemPermissionsActivity,
                            ensureChannels = false,
                            healthConnectSnapshot = hc
                        )
                        summaryState.value = summary
                    }
                }

                val runtimeLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { result ->
                    val permanentlyDenied = result.entries.any { (perm, granted) ->
                        !granted && !ActivityCompat.shouldShowRequestPermissionRationale(this@SystemPermissionsActivity, perm)
                    }
                    refreshAll()
                    if (permanentlyDenied) {
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                getString(R.string.sys_perm_permanently_denied_hint)
                            )
                        }
                    }
                }

                LaunchedEffect(Unit) {
                    refreshAll()
                }

                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                    refreshAll()
                }

                fun handleItemAction(item: SystemPermissionItem) {
                    when (item.actionType) {
                        PermissionActionType.RUNTIME_PERMISSION -> {
                            val missing = item.runtimePermissions.filter { perm ->
                                !SystemPermissionsHelper.isGranted(this@SystemPermissionsActivity, perm)
                            }
                            if (missing.isEmpty()) {
                                // e.g., POST_NOTIFICATIONS runtime granted, but system app toggle is off
                                if (item.key == PermissionKey.POST_NOTIFICATIONS) {
                                    SystemPermissionsHelper.openNotificationSettings(this@SystemPermissionsActivity)
                                }
                                return
                            }
                            val requestedBefore = SystemPermissionsHelper.getRequestedBefore(this@SystemPermissionsActivity)
                            val action = SystemPermissionEvaluator.resolveGroupRuntimeTapAction(
                                missingPermissions = missing,
                                requestedBefore = requestedBefore,
                                shouldShowRationale = { perm ->
                                    ActivityCompat.shouldShowRequestPermissionRationale(this@SystemPermissionsActivity, perm)
                                }
                            )
                            when (action) {
                                RuntimeTapAction.REQUEST_DIALOG -> {
                                    SystemPermissionsHelper.markRequested(this@SystemPermissionsActivity, missing)
                                    runtimeLauncher.launch(missing.toTypedArray())
                                }
                                RuntimeTapAction.OPEN_APP_SETTINGS -> {
                                    scope.launch {
                                        snackbarHostState.showSnackbar(
                                            getString(R.string.sys_perm_opening_settings_hint)
                                        )
                                    }
                                    if (item.key == PermissionKey.POST_NOTIFICATIONS) {
                                        SystemPermissionsHelper.openNotificationSettings(this@SystemPermissionsActivity)
                                    } else {
                                        SystemPermissionsHelper.openAppDetailsSettings(this@SystemPermissionsActivity)
                                    }
                                }
                                RuntimeTapAction.NONE -> Unit
                            }
                        }

                        PermissionActionType.SPECIAL_SETTINGS -> {
                            when (item.key) {
                                PermissionKey.BATTERY_OPTIMIZATION ->
                                    SystemPermissionsHelper.openBatterySettings(this@SystemPermissionsActivity)
                                PermissionKey.EXACT_ALARM ->
                                    SystemPermissionsHelper.openExactAlarmSettings(this@SystemPermissionsActivity)
                                PermissionKey.POST_NOTIFICATIONS ->
                                    SystemPermissionsHelper.openNotificationSettings(this@SystemPermissionsActivity)
                                PermissionKey.DND_POLICY ->
                                    SystemPermissionsHelper.openDndSettings(this@SystemPermissionsActivity)
                                PermissionKey.FULL_SCREEN_INTENT ->
                                    SystemPermissionsHelper.openFullScreenIntentSettings(this@SystemPermissionsActivity)
                                PermissionKey.SYSTEM_ALERT_WINDOW ->
                                    SystemPermissionsHelper.openOverlaySettings(this@SystemPermissionsActivity)
                                else ->
                                    SystemPermissionsHelper.openAppDetailsSettings(this@SystemPermissionsActivity)
                            }
                        }

                        PermissionActionType.CHANNEL_SETTINGS -> {
                            val chId = item.channelId
                            if (chId != null) {
                                SystemPermissionsHelper.openChannelSettings(this@SystemPermissionsActivity, chId)
                            } else {
                                SystemPermissionsHelper.openNotificationSettings(this@SystemPermissionsActivity)
                            }
                        }

                        PermissionActionType.HEALTH_CONNECT ->
                            SystemPermissionsHelper.openHealthConnectPermissions(this@SystemPermissionsActivity)

                        PermissionActionType.SOS_ACTIVITY ->
                            SystemPermissionsHelper.openSosPermissions(this@SystemPermissionsActivity)
                    }
                }

                SystemPermissionsScreen(
                    summary = summary,
                    snackbarHostState = snackbarHostState,
                    onItemActionClick = ::handleItemAction,
                    onRefreshClick = ::refreshAll,
                    onBackClick = { finish() }
                )
            }
        }
    }
}
