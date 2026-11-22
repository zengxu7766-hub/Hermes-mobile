package io.hermes.android

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.hermes.android.core.*
import io.hermes.android.runtime.*

@Composable internal fun HermesHome(state: ManagerState, network: NetworkSnapshot, resources: ResourceSnapshot,
    platforms: List<MessagePlatformStatus>, onCommand: (String) -> Unit, onOpen: (String) -> Unit,
    onDetails: () -> Unit, onLogs: () -> Unit, onPlatforms: (MessagePlatform) -> Unit, onNotice: (String, String) -> Unit,
    onSetupHermes: () -> Unit = {}, onOpenDashboard: () -> Unit = {},
    onOpenMemory: () -> Unit = {},
    onOpenPersona: () -> Unit = {},
    onOpenModel: () -> Unit = {},
    onOpenSkills: () -> Unit = {},
    gatewayState: HermesGatewayState = HermesGatewayState(),
    onStartGateway: () -> Unit = {}, onStopGateway: () -> Unit = {}, onRestartGateway: () -> Unit = {}) {
    val status = state.services.getValue(ServiceId.HERMES)
    val stop = status.desiredRunning || status.process != ProcessState.STOPPED
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ManagerStatusStrip(state, onNotice)
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    androidx.compose.foundation.Image(
                        painterResource(R.drawable.ic_power),
                        contentDescription = null,
                        modifier = Modifier.size(30.dp),
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                    Column(Modifier.weight(1f)) {
                        Text(AppText.get(R.string.home_gateway_center), style = MaterialTheme.typography.titleMedium)
                    }
                    // 状态徽标随网关状态流转（替代原 Hermes 进程徽标）
                    val gwLabel = when {
                        gatewayState.busy -> AppText.get(R.string.gateway_state_busy)
                        gatewayState.active -> AppText.get(R.string.gateway_state_running)
                        gatewayState.error != null -> AppText.get(R.string.gateway_state_error)
                        else -> AppText.get(R.string.gateway_state_stopped)
                    }
                    Surface(shape = MaterialTheme.shapes.small,
                        color = (if (gatewayState.active) Color(0xFF159B71) else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.12f)) {
                        Text(gwLabel, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (gatewayState.active) Color(0xFF159B71) else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    when {
                        !state.hermesConfigured -> AppText.get(R.string.hermes_setup_hint)
                        gatewayState.error != null -> gatewayState.error ?: ""
                        gatewayState.active -> AppText.get(R.string.gateway_state_running_hint)
                        else -> AppText.get(R.string.gateway_state_stopped_hint)
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!state.hermesConfigured) {
                    // Hermes 初始化向导：点击跳到终端，由用户运行 hermes setup 完成配置。
                    ManagerActionButton(AppText.get(R.string.hermes_setup_wizard), onSetupHermes,
                        Modifier.fillMaxWidth(), ActionTone.START, enabled = !state.busy)
                } else {
                    // 打开网页端：按需拉起 dashboard（9119）并在 WebView 中打开。
                    ManagerActionButton(AppText.get(R.string.home_dashboard), onOpenDashboard,
                        Modifier.fillMaxWidth(), enabled = !state.busy)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // 启动 hermes 网关（消息平台网关）
                        ManagerActionButton(AppText.get(R.string.hermes_start_gateway), onStartGateway,
                            Modifier.weight(1f), ActionTone.START,
                            enabled = !state.busy && !gatewayState.busy && !gatewayState.running)
                        // Ctrl+C：向网关发送 SIGINT
                        ManagerActionButton(AppText.get(R.string.hermes_stop_gateway), onStopGateway,
                            Modifier.weight(1f), ActionTone.STOP,
                            enabled = !state.busy && !gatewayState.busy && gatewayState.running)
                        // 重启网关（hermes gateway restart）
                        ManagerActionButton(AppText.get(R.string.hermes_restart_gateway), onRestartGateway,
                            Modifier.weight(1f), ActionTone.RESTART, enabled = !state.busy && !gatewayState.busy)
                    }
                }
            }
        }
        ManagerResources(resources, compact = true)
        HomeEntryCards(onOpenMemory, onOpenPersona, onOpenModel, onOpenSkills)
        PlatformSummaryCards(platforms, onPlatforms)
        if (network.state != InternetState.VALIDATED) Text(network.title + " · " + network.detail,
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 首页四个快捷入口（记忆/人设/模型配置/MCP）：当前仅 UI 占位，不绑定跳转。 */
@Composable private fun HomeEntryCards(onOpenMemory: () -> Unit, onOpenPersona: () -> Unit, onOpenModel: () -> Unit, onOpenSkills: () -> Unit) {
    val entries = listOf(
        R.drawable.ic_entry_memory to R.string.home_entry_memory,
        R.drawable.ic_entry_persona to R.string.home_entry_persona,
        R.drawable.ic_entry_model to R.string.home_entry_model,
        R.drawable.ic_entry_mcp to R.string.home_entry_mcp,
    )
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().padding(vertical = 20.dp, horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly) {
            entries.forEachIndexed { index, (icon, label) ->
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = when (index) {
                        0 -> Modifier.clickable { onOpenMemory() }
                        1 -> Modifier.clickable { onOpenPersona() }
                        2 -> Modifier.clickable { onOpenModel() }
                        3 -> Modifier.clickable { onOpenSkills() }
                        else -> Modifier
                    }) {
                    Image(painterResource(icon), contentDescription = null,
                        Modifier.size(52.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                    Text(AppText.get(label), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}
