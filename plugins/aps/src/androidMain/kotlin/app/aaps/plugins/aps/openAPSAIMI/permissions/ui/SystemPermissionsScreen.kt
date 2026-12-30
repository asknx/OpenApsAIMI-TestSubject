package app.aaps.plugins.aps.openAPSAIMI.permissions.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.permissions.PermissionCategory
import app.aaps.plugins.aps.permissions.PermissionKey
import app.aaps.plugins.aps.permissions.PermissionStatus
import app.aaps.plugins.aps.permissions.SystemPermissionItem
import app.aaps.plugins.aps.permissions.SystemPermissionsSummary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SystemPermissionsScreen(
    summary: SystemPermissionsSummary,
    snackbarHostState: SnackbarHostState,
    onItemActionClick: (SystemPermissionItem) -> Unit,
    onRefreshClick: () -> Unit,
    onBackClick: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sys_perm_title)) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    IconButton(onClick = onRefreshClick) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.sys_perm_refresh)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            SummaryBanner(summary = summary)

            val grouped = summary.items.groupBy { it.category }

            grouped[PermissionCategory.PUMP_AND_BACKGROUND]?.takeIf { it.isNotEmpty() }?.let { items ->
                CategorySection(
                    title = stringResource(R.string.sys_perm_cat_pump),
                    items = items,
                    onItemActionClick = onItemActionClick
                )
            }

            grouped[PermissionCategory.NOTIFICATIONS_AND_ALARM]?.takeIf { it.isNotEmpty() }?.let { items ->
                CategorySection(
                    title = stringResource(R.string.sys_perm_cat_notifications),
                    items = items,
                    onItemActionClick = onItemActionClick
                )
            }

            grouped[PermissionCategory.OPTIONAL_FEATURES]?.takeIf { it.isNotEmpty() }?.let { items ->
                CategorySection(
                    title = stringResource(R.string.sys_perm_cat_optional),
                    items = items,
                    onItemActionClick = onItemActionClick
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SummaryBanner(summary: SystemPermissionsSummary) {
    val allOk = summary.allRequiredGranted
    val containerColor = if (allOk) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = if (allOk) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onErrorContainer
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (allOk) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(32.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (allOk) {
                        stringResource(R.string.sys_perm_summary_all_ok, summary.requiredGranted, summary.requiredTotal)
                    } else {
                        stringResource(R.string.sys_perm_summary_attention, summary.missingRequiredCount)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = contentColor
                )
                Text(
                    text = stringResource(
                        R.string.sys_perm_summary_detail,
                        summary.requiredGranted,
                        summary.requiredTotal,
                        summary.optionalMissingCount
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun CategorySection(
    title: String,
    items: List<SystemPermissionItem>,
    onItemActionClick: (SystemPermissionItem) -> Unit
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            items.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider()
                PermissionItemRow(
                    item = item,
                    onActionClick = { onItemActionClick(item) }
                )
            }
        }
    }
}

@Composable
private fun PermissionItemRow(
    item: SystemPermissionItem,
    onActionClick: () -> Unit
) {
    val (title, description) = itemTexts(item)
    val statusBadge = statusLabel(item.status)
    val isCriticalIssue = item.required && item.needsUserAction
    val isOk = item.status == PermissionStatus.GRANTED

    val icon = when {
        isOk -> Icons.Default.CheckCircle
        isCriticalIssue -> Icons.Default.Error
        item.status == PermissionStatus.OPTIONAL_MISSING -> Icons.Default.Info
        else -> Icons.Default.Info
    }
    val tint = when {
        isOk -> MaterialTheme.colorScheme.primary
        isCriticalIssue -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(22.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = statusBadge,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tint
                )
            }
        }
        if (item.needsUserAction) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = onActionClick,
                    colors = if (isCriticalIssue) {
                        ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.outlinedButtonColors()
                    }
                ) {
                    Text(actionLabel(item))
                }
            }
        }
    }
}

@Composable
private fun itemTexts(item: SystemPermissionItem): Pair<String, String> {
    return when (item.key) {
        PermissionKey.BLUETOOTH ->
            stringResource(R.string.sys_perm_bt_title) to stringResource(R.string.sys_perm_bt_desc)
        PermissionKey.BATTERY_OPTIMIZATION ->
            stringResource(R.string.sys_perm_battery_title) to stringResource(R.string.sys_perm_battery_desc)
        PermissionKey.EXACT_ALARM ->
            stringResource(R.string.sys_perm_exact_alarm_title) to stringResource(R.string.sys_perm_exact_alarm_desc)
        PermissionKey.POST_NOTIFICATIONS ->
            stringResource(R.string.sys_perm_notifications_title) to stringResource(R.string.sys_perm_notifications_desc)
        PermissionKey.DND_POLICY ->
            stringResource(R.string.sys_perm_dnd_title) to stringResource(R.string.sys_perm_dnd_desc)
        PermissionKey.FULL_SCREEN_INTENT ->
            stringResource(R.string.sys_perm_fullscreen_title) to stringResource(R.string.sys_perm_fullscreen_desc)
        PermissionKey.CHANNEL_NIGHT_CRITICAL ->
            stringResource(R.string.sys_perm_ch_critical_title) to stringResource(R.string.sys_perm_ch_critical_desc)
        PermissionKey.CHANNEL_NIGHT_SOFT ->
            stringResource(R.string.sys_perm_ch_soft_title) to stringResource(R.string.sys_perm_ch_soft_desc)
        PermissionKey.CHANNEL_NIGHT_SILENT ->
            stringResource(R.string.sys_perm_ch_silent_title) to stringResource(R.string.sys_perm_ch_silent_desc)
        PermissionKey.CHANNEL_AI_REPORT ->
            stringResource(R.string.sys_perm_ch_ai_title) to stringResource(R.string.sys_perm_ch_ai_desc)
        PermissionKey.CAMERA ->
            stringResource(R.string.sys_perm_camera_title) to stringResource(R.string.sys_perm_camera_desc)
        PermissionKey.ACTIVITY_RECOGNITION ->
            stringResource(R.string.sys_perm_activity_title) to stringResource(R.string.sys_perm_activity_desc)
        PermissionKey.HEALTH_CONNECT -> {
            val desc = if (item.status == PermissionStatus.UNAVAILABLE) {
                stringResource(R.string.sys_perm_hc_unavailable)
            } else {
                stringResource(
                    R.string.sys_perm_hc_desc,
                    item.detailArg1 ?: 0,
                    item.detailArg2 ?: 0
                )
            }
            stringResource(R.string.sys_perm_hc_title) to desc
        }
        PermissionKey.SYSTEM_ALERT_WINDOW ->
            stringResource(R.string.sys_perm_overlay_title) to stringResource(R.string.sys_perm_overlay_desc)
        PermissionKey.SOS_PERMISSIONS ->
            stringResource(R.string.sys_perm_sos_title) to stringResource(R.string.sys_perm_sos_desc)
    }
}

@Composable
private fun statusLabel(status: PermissionStatus): String = when (status) {
    PermissionStatus.GRANTED -> stringResource(R.string.sys_perm_status_granted)
    PermissionStatus.MISSING -> stringResource(R.string.sys_perm_status_missing)
    PermissionStatus.CHANNEL_DISABLED -> stringResource(R.string.sys_perm_status_channel_disabled)
    PermissionStatus.CHANNEL_DEGRADED -> stringResource(R.string.sys_perm_status_channel_degraded)
    PermissionStatus.NOT_CREATED -> stringResource(R.string.sys_perm_status_not_created)
    PermissionStatus.OPTIONAL_MISSING -> stringResource(R.string.sys_perm_status_optional)
    PermissionStatus.NOT_REQUIRED -> stringResource(R.string.sys_perm_status_not_required)
    PermissionStatus.UNAVAILABLE -> stringResource(R.string.sys_perm_status_unavailable)
}

@Composable
private fun actionLabel(item: SystemPermissionItem): String = when {
    item.status == PermissionStatus.CHANNEL_DISABLED ||
        item.status == PermissionStatus.CHANNEL_DEGRADED ||
        item.status == PermissionStatus.NOT_CREATED -> stringResource(R.string.sys_perm_action_channel)
    item.key == PermissionKey.HEALTH_CONNECT || item.key == PermissionKey.SOS_PERMISSIONS ->
        stringResource(R.string.sys_perm_action_open)
    item.runtimePermissions.isNotEmpty() -> stringResource(R.string.sys_perm_action_grant)
    else -> stringResource(R.string.sys_perm_action_settings)
}
