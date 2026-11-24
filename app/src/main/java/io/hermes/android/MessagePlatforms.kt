package io.hermes.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.hermes.android.core.*
import io.hermes.android.runtime.*
import kotlinx.coroutines.*

@Composable internal fun rememberMessagePlatforms(state: ManagerState): List<MessagePlatformStatus> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val owner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(state)
    var values by remember { mutableStateOf(MessagePlatform.entries.map { MessagePlatformStatus(it) }) }
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val reader = MessagePlatformStatusReader(context)
            while (isActive) {
                val current = latest
                val service = current.services.getValue(ServiceId.HERMES)
                values = withContext(Dispatchers.IO) {
                    reader.read(current.platformObservationNonce, service.process == ProcessState.RUNNING,
                        service.displayedProcess == ProcessState.STARTING)
                }
                delay(2000)
            }
        }
    }
    return values
}

internal val MessagePlatform.title: String get() = when (this) {
    MessagePlatform.QQ -> AppText.get(R.string.channel_name_qq)
    MessagePlatform.WECHAT -> AppText.get(R.string.channel_name_wechat)
    MessagePlatform.FEISHU -> AppText.get(R.string.channel_name_feishu)
}
internal fun MessagePlatformStatus.summary(): String {
    val status = when (state) {
    AdapterState.UNCONFIGURED -> AppText.get(R.string.platform_not_bound)
    AdapterState.DISABLED -> AppText.get(R.string.platform_disabled)
    AdapterState.STOPPED -> AppText.get(R.string.ui_stopped)
    AdapterState.STARTING -> AppText.get(R.string.platform_connecting)
    // 只检测绑定：已绑定统一显示"已绑定"，不再显示网关运行状态
    AdapterState.RUNNING -> AppText.get(R.string.platform_adapter_running)
    AdapterState.ERROR -> AppText.get(R.string.platform_error)
    AdapterState.UNKNOWN -> AppText.get(R.string.platform_unknown)
    AdapterState.UNSUPPORTED -> AppText.get(R.string.platform_update_needed)
    }
    return if (total > 0) AppText.get(R.string.platform_bound_status, status) else status
}

@Composable internal fun PlatformIcon(platform: MessagePlatform) {
    // Keep platform identities distinct without reusing protocol-client branding.
    val (bg, iconRes) = when (platform) {
        MessagePlatform.QQ -> UiTokens.Semantic.TILE_QQ to R.drawable.platform_qq
        MessagePlatform.WECHAT -> UiTokens.Semantic.TILE_WECHAT to R.drawable.ic_platform_wechat
        MessagePlatform.FEISHU -> UiTokens.Semantic.TILE_QQ to R.drawable.ic_platform_feishu
    }
    Surface(shape = MaterialTheme.shapes.medium, color = bg) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Icon(painterResource(iconRes), null, Modifier.size(28.dp), tint = Color.Unspecified)
        }
    }
}

@Composable internal fun PlatformSummaryCards(values: List<MessagePlatformStatus>, onOpen: (MessagePlatform) -> Unit, homeStyle: Boolean = false) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(AppText.get(R.string.platform_title), Modifier.padding(start = 4.dp, top = 4.dp),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            values.forEach { value ->
                val cardShape = if (homeStyle) RoundedCornerShape(18.dp) else MaterialTheme.shapes.large
                val cardModifier = Modifier.fillMaxWidth()
                    .then(if (homeStyle) Modifier.shadow(12.dp, cardShape, clip = false,
                        ambientColor = UiTokens.Semantic.HOME_CARD_SHADOW, spotColor = UiTokens.Semantic.HOME_CARD_SHADOW) else Modifier)
                Surface(onClick = { onOpen(value.platform) }, modifier = cardModifier, shape = cardShape,
                    color = if (homeStyle) UiTokens.Semantic.HOME_CARD else MaterialTheme.colorScheme.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PlatformIcon(value.platform)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(value.platform.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(value.summary(), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = when (value.state) {
                                    AdapterState.ERROR -> MaterialTheme.colorScheme.error
                                    AdapterState.RUNNING -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                })
                        }
                        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
