package io.hermes.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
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
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
        listOf(UiTokens.Semantic.HOME_BG_TOP, UiTokens.Semantic.HOME_BG_BOTTOM)))) {
        HomeWaveBackdrop()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ManagerStatusStrip(state, onNotice)
            HomeCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(
                            Brush.verticalGradient(listOf(UiTokens.Semantic.HOME_POWER_FROM, UiTokens.Semantic.HOME_POWER_TO))),
                            contentAlignment = Alignment.Center) {
                            Image(painterResource(R.drawable.ic_power), contentDescription = null,
                                modifier = Modifier.size(22.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(AppText.get(R.string.home_gateway_center), style = MaterialTheme.typography.titleMedium)
                        }
                        val gwLabel = when {
                            gatewayState.busy -> AppText.get(R.string.gateway_state_busy)
                            gatewayState.active -> AppText.get(R.string.gateway_state_running)
                            gatewayState.error != null -> AppText.get(R.string.gateway_state_error)
                            else -> AppText.get(R.string.gateway_state_stopped)
                        }
                        val badgeBg = if (gatewayState.active) UiTokens.Semantic.HOME_BADGE_OK_BG
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.10f)
                        val badgeFg = if (gatewayState.active) UiTokens.Semantic.HOME_BADGE_OK_FG
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        Surface(shape = RoundedCornerShape(12.dp), color = badgeBg) {
                            Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(gwLabel, style = MaterialTheme.typography.labelSmall, color = badgeFg)
                                if (gatewayState.active) Text("✓", style = MaterialTheme.typography.labelSmall, color = badgeFg)
                            }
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
                        ManagerActionButton(AppText.get(R.string.hermes_setup_wizard), onSetupHermes,
                            Modifier.fillMaxWidth(), ActionTone.START, enabled = !state.busy)
                    } else {
                        HomeGradientButton(AppText.get(R.string.home_dashboard), onOpenDashboard,
                            Modifier.fillMaxWidth(), enabled = !state.busy)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HomeToneButton(AppText.get(R.string.hermes_start_gateway), onStartGateway,
                                Modifier.weight(1f), HomeTone.NEUTRAL,
                                enabled = !state.busy && !gatewayState.busy && !gatewayState.running)
                            HomeToneButton(AppText.get(R.string.hermes_stop_gateway), onStopGateway,
                                Modifier.weight(1f), HomeTone.STOP,
                                enabled = !state.busy && !gatewayState.busy && gatewayState.running)
                            HomeToneButton(AppText.get(R.string.hermes_restart_gateway), onRestartGateway,
                                Modifier.weight(1f), HomeTone.RESTART, enabled = !state.busy && !gatewayState.busy)
                        }
                    }
                }
            }
            ManagerResources(resources, compact = true, homeStyle = true)
            HomeEntryCards(onOpenMemory, onOpenPersona, onOpenModel, onOpenSkills)
            PlatformSummaryCards(platforms, onPlatforms, homeStyle = true)
            if (network.state != InternetState.VALIDATED) Text(network.title + " · " + network.detail,
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 首页底部柔和的水波纹理：几层半透明同心弧线，纯绘制不依赖图片素材。 */
@Composable private fun HomeWaveBackdrop() {
    val wave = UiTokens.Semantic.HOME_WAVE
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width; val h = size.height
        val baseY = h * 0.92f
        for (i in 0..3) {
            drawArc(color = wave.copy(alpha = 0.20f - i * 0.04f),
                startAngle = 200f, sweepAngle = 140f, useCenter = false,
                topLeft = Offset(-w * 0.15f + i * 12f, baseY - 90f - i * 26f),
                size = Size(w * 1.3f, 220f + i * 40f), style = Stroke(width = 10f))
        }
    }
}

/** 首页统一白色圆角柔影卡片。 */
@Composable private fun HomeCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Surface(modifier = Modifier.fillMaxWidth().shadow(12.dp, shape, clip = false,
        ambientColor = UiTokens.Semantic.HOME_CARD_SHADOW, spotColor = UiTokens.Semantic.HOME_CARD_SHADOW),
        shape = shape, color = UiTokens.Semantic.HOME_CARD) {
        Column(content = content)
    }
}

/** 首页主按钮：蓝紫渐变、带柔和投影。 */
@Composable private fun HomeGradientButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val shape = RoundedCornerShape(14.dp)
    Box(modifier.heightIn(min = 46.dp).clip(shape)
        .then(if (enabled) Modifier.shadow(8.dp, shape, clip = false,
            ambientColor = UiTokens.Semantic.HOME_PRIMARY_TO) else Modifier)
        .background(if (enabled) Brush.horizontalGradient(
            listOf(UiTokens.Semantic.HOME_PRIMARY_FROM, UiTokens.Semantic.HOME_PRIMARY_TO))
            else Brush.verticalGradient(listOf(UiTokens.Semantic.HOME_BTN_DISABLED, UiTokens.Semantic.HOME_BTN_DISABLED)))
        .clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = if (enabled) UiTokens.Semantic.WHITE else UiTokens.Semantic.HOME_BTN_DISABLED_FG)
    }
}

private enum class HomeTone { NEUTRAL, STOP, RESTART }

/** 首页三态操作按钮：启动浅灰、停止粉红、重启米黄（禁用态自动弱化）。 */
@Composable private fun HomeToneButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    tone: HomeTone, enabled: Boolean = true) {
    val shape = RoundedCornerShape(12.dp)
    val bg = when (tone) {
        HomeTone.NEUTRAL -> UiTokens.Semantic.HOME_BTN_DISABLED to UiTokens.Semantic.HOME_BTN_DISABLED_FG
        HomeTone.STOP -> UiTokens.Semantic.HOME_BTN_STOP_BG to UiTokens.Semantic.HOME_BTN_STOP_FG
        HomeTone.RESTART -> UiTokens.Semantic.HOME_BTN_RESTART_BG to UiTokens.Semantic.HOME_BTN_RESTART_FG
    }
    Box(modifier.heightIn(min = 46.dp).clip(shape)
        .background(bg.first.copy(alpha = if (enabled) 1f else 0.6f))
        .clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelLarge,
            color = bg.second.copy(alpha = if (enabled) 1f else 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 首页四个快捷入口：现有 PNG 图标外套圆角方形柔和渐变底。 */
@Composable private fun HomeEntryCards(onOpenMemory: () -> Unit, onOpenPersona: () -> Unit, onOpenModel: () -> Unit, onOpenSkills: () -> Unit) {
    val entries = listOf(
        Triple(R.drawable.ic_entry_memory, R.string.home_entry_memory, UiTokens.Semantic.HOME_TILE_PURPLE_TOP to UiTokens.Semantic.HOME_TILE_PURPLE_BOT),
        Triple(R.drawable.ic_entry_persona, R.string.home_entry_persona, UiTokens.Semantic.HOME_TILE_ORANGE_TOP to UiTokens.Semantic.HOME_TILE_ORANGE_BOT),
        Triple(R.drawable.ic_entry_model, R.string.home_entry_model, UiTokens.Semantic.HOME_TILE_BLUE_TOP to UiTokens.Semantic.HOME_TILE_BLUE_BOT),
        Triple(R.drawable.ic_entry_mcp, R.string.home_entry_mcp, UiTokens.Semantic.HOME_TILE_GREEN_TOP to UiTokens.Semantic.HOME_TILE_GREEN_BOT),
    )
    HomeCard {
        Row(Modifier.fillMaxWidth().padding(vertical = 20.dp, horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly) {
            entries.forEachIndexed { index, (icon, label, grad) ->
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = when (index) {
                        0 -> Modifier.clickable { onOpenMemory() }
                        1 -> Modifier.clickable { onOpenPersona() }
                        2 -> Modifier.clickable { onOpenModel() }
                        3 -> Modifier.clickable { onOpenSkills() }
                        else -> Modifier
                    }) {
                    Box(Modifier.size(60.dp).clip(RoundedCornerShape(18.dp)).background(
                        Brush.verticalGradient(listOf(grad.first, grad.second))), contentAlignment = Alignment.Center) {
                        Image(painterResource(icon), contentDescription = null,
                            Modifier.size(40.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                    }
                    Text(AppText.get(label), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}
