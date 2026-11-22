package io.hermes.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.hermes.android.device.DeviceAccessibility
import io.hermes.android.device.DeviceBridge
import io.hermes.android.device.DeviceBridgeService

@Composable
internal fun PermissionsPage(
    batteryExempt: Boolean,
    onBack: () -> Unit, onBatterySettings: () -> Unit,
    onAccessibilitySettings: () -> Unit,
    onStorageSettings: () -> Unit,
    storageGranted: Boolean,
    locationGranted: Boolean,
    onLocationSettings: () -> Unit,
) {
    val context = LocalContext.current
    var deviceConfirm by remember { mutableStateOf(false) }
    val bridgeState by DeviceBridge.state.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(painterResource(R.drawable.ic_back), AppText.get(R.string.ui_back), Modifier.size(20.dp))
                }
                Text(AppText.get(R.string.permissions_title), style = MaterialTheme.typography.titleLarge)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
                .padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ManagerSection(AppText.get(R.string.group_normal_permissions), padded = false) {
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            PermissionStatusRow(
                                title = AppText.get(R.string.perm_location_title),
                                detail = AppText.get(R.string.perm_location_detail),
                                granted = locationGranted,
                                onClick = onLocationSettings,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            PermissionStatusRow(
                                title = AppText.get(R.string.perm_storage_title),
                                detail = AppText.get(R.string.perm_storage_hint),
                                granted = storageGranted,
                                onClick = onStorageSettings,
                            )
                        }
                    }
                }
                ManagerSection(AppText.get(R.string.group_background), padded = false) {
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            PermissionStatusRow(
                                title = AppText.get(R.string.debug_battery_title),
                                detail = AppText.get(R.string.debug_battery_detail),
                                granted = batteryExempt,
                                onClick = onBatterySettings,
                            )
                        }
                    }
                }
                ManagerSection(AppText.get(R.string.group_device_bridge), padded = false) {
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            DeviceToggle(AppText.get(R.string.device_access_title), AppText.get(R.string.device_access_private),
                                bridgeState.enabled, true) {
                                if (it) deviceConfirm = true else DeviceBridgeService.setEnabled(context, false)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            DeviceToggle(AppText.get(R.string.device_access_screen), AppText.get(R.string.device_access_screen_detail),
                                bridgeState.screen, bridgeState.enabled && DeviceAccessibility.instance != null) {
                                DeviceBridge.permissions(screen = it)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            DeviceToggle(AppText.get(R.string.device_access_control), AppText.get(R.string.device_access_control_detail),
                                bridgeState.control, bridgeState.enabled && DeviceAccessibility.instance != null) {
                                DeviceBridge.permissions(control = it)
                            }
                            if (bridgeState.enabled) Text(AppText.get(R.string.device_access_requests, bridgeState.requests),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 10.dp))
                        }
                    }
                    Surface(Modifier.fillMaxWidth().padding(top = 10.dp), shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        ManagerSettingsRow(AppText.get(R.string.device_accessibility_title), R.drawable.ic_settings,
                            AppText.get(if (DeviceAccessibility.instance != null) R.string.device_accessibility_on else R.string.device_accessibility_detail),
                            divider = false, onClick = onAccessibilitySettings)
                    }
                }
            }
        }
    }
    if (deviceConfirm) AlertDialog(onDismissRequest = { deviceConfirm = false },
        title = { Text(AppText.get(R.string.device_access_title)) },
        text = { Text(AppText.get(R.string.device_access_confirm)) },
        confirmButton = { TextButton(onClick = {
            deviceConfirm = false; DeviceBridgeService.setEnabled(context, true)
        }) { Text(AppText.get(R.string.ui_ok)) } },
        dismissButton = { TextButton(onClick = { deviceConfirm = false }) { Text(AppText.get(R.string.ui_cancel)) } })
}


/** 设备访问开关行：标题+描述在左，右侧 Switch。 */
@Composable
private fun DeviceToggle(title: String, detail: String, checked: Boolean, enabled: Boolean, changed: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = changed, enabled = enabled)
    }
}

/** 示例图样式：标题+描述在左，右侧状态标签，整行可点击跳系统设置。 */
@Composable
private fun PermissionStatusRow(title: String, detail: String, granted: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Surface(shape = MaterialTheme.shapes.small,
            color = if (granted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
            Text(AppText.get(if (granted) R.string.perm_granted else R.string.perm_not_granted),
                Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
