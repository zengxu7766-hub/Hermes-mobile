package io.hermes.android

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.hermes.android.core.ProcessState
import io.hermes.android.core.ServiceId
import io.hermes.android.runtime.ManagerState
import io.hermes.android.runtime.NetworkSnapshot
import io.hermes.android.runtime.InternetState
import io.hermes.android.runtime.ResourceSnapshot
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import android.text.format.Formatter
import java.text.DateFormat
import java.util.Date

internal enum class ManagerPage(private val labelResource: Int, val icon: Int, val inBottomBar: Boolean = true) {
    HOME(R.string.ui_home, R.drawable.ic_home),
    TERMINAL(R.string.terminal_name, R.drawable.ic_terminal),
    TASKS(R.string.tasks_title, R.drawable.ic_tasks),
    WEBSITES(R.string.websites_title, R.drawable.ic_link),
    MEMORY(R.string.home_entry_memory, R.drawable.ic_entry_memory),
    // 设置页不再占底栏 tab，改由首页右上角齿轮进入；保留枚举值以复用设置页逻辑。
    SETTINGS(R.string.ui_settings, R.drawable.ic_settings, inBottomBar = false),
;
    val label: String get() = AppText.get(labelResource)
}

@Composable internal fun ManagerTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) darkColorScheme(
        primary = UiTokens.Semantic.BLUE_DARK_PRIMARY, onPrimary = UiTokens.Semantic.BLUE_DARK_ON,
        primaryContainer = UiTokens.Semantic.BLUE_DARK_CONT, onPrimaryContainer = UiTokens.Semantic.BLUE_DARK_ONCONT,
        background = UiTokens.Semantic.DARK_BG, surface = UiTokens.Semantic.DARK_BG,
        onSurface = UiTokens.Semantic.DISABLED_BG, onSurfaceVariant = UiTokens.Semantic.DARK_ON_SURFACE,
        surfaceContainer = UiTokens.Semantic.DARK_CONTAINER, surfaceContainerLow = UiTokens.Semantic.DARK_SURFACE_LOW,
        outlineVariant = UiTokens.Semantic.DARK_OUTLINE,
    ) else lightColorScheme(
        primary = UiTokens.Semantic.BLUE_600, onPrimary = Color.White,
        primaryContainer = UiTokens.Semantic.BLUE_CONT_LIGHT, onPrimaryContainer = UiTokens.Semantic.BLUE_700,
        background = UiTokens.Semantic.HOME_BG_TOP, surface = UiTokens.Semantic.HOME_BG_TOP,
        onSurface = UiTokens.Semantic.SURFACE_INK, onSurfaceVariant = UiTokens.Semantic.SURFACE_INK_ALT,
        surfaceContainer = UiTokens.Semantic.SURFACE_CONT, surfaceContainerLow = Color.White,
        outlineVariant = UiTokens.Semantic.OUTLINE_DARK,
    )
    val typography = Typography(
        headlineSmall = TextStyle(fontSize = 23.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
        titleLarge = TextStyle(fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold),
        titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 23.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
        bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 19.sp),
        labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium),
        labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp),
    )
    MaterialTheme(colorScheme = colors, typography = typography,
        shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp)),
        content = content)
}

@Composable internal fun ManagerHeader(page: ManagerPage, state: ManagerState, title: String? = null, onBack: (() -> Unit)? = null,
    onOpenSettings: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = if (onBack == null) 20.dp else 8.dp, vertical = if (onBack == null) 12.dp else 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), AppText.get(R.string.ui_go_back), Modifier.size(20.dp)) }
            if (page == ManagerPage.HOME && title == null) {
                // 首页顶栏：左图标 + 两行标题（Hermes / 运行管理 · vX），右圆形齿轮进设置。
                ManagerAppLogo(Modifier.size(30.dp))
                Column(Modifier.weight(1f)) {
                    Text("Hermes", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineSmall)
                    Text("${AppText.get(R.string.ui_manager)} · v${BuildConfig.VERSION_NAME}", maxLines = 1,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(shape = CircleShape, color = Color.White, shadowElevation = 3.dp, onClick = onOpenSettings) {
                    Icon(painterResource(R.drawable.ic_settings), AppText.get(R.string.ui_settings),
                        Modifier.padding(12.dp).size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Text(title ?: page.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = if (title == null) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge)
            }
        }
        if (state.busy) {
            Text(if (state.executing) state.phase else AppText.get(R.string.ui_preparing_runtime_tasks), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
        }
    }
}

@Composable internal fun ManagerBottomBar(page: ManagerPage, onSelect: (ManagerPage) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().navigationBarsPadding().selectableGroup()) {
                ManagerPage.entries.filter { it.inBottomBar }.forEach { destination ->
                    val active = page == destination
                    Column(Modifier.weight(1f).selectable(active, role = Role.Tab, onClick = { onSelect(destination) })
                        .padding(vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(painterResource(destination.icon), null, Modifier.size(22.dp),
                            tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(destination.label, Modifier.clearAndSetSemantics { contentDescription = AppText.get(R.string.ui_page, destination.label) },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable internal fun ManagerGlyph(icon: Int, color: Color = MaterialTheme.colorScheme.primary) {
    Box(Modifier.size(34.dp).background(color.copy(alpha = 0.09f), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(19.dp), tint = color)
    }
}

@Composable internal fun ManagerAppLogo(modifier: Modifier = Modifier.size(32.dp)) {
    Image(painterResource(R.drawable.app_logo), AppText.get(R.string.ui_app_icon), modifier.clip(MaterialTheme.shapes.small), contentScale = ContentScale.Crop)
}

@Composable internal fun ManagerServiceLogo(id: ServiceId) {
    val color = if (id == ServiceId.HERMES) UiTokens.Brand.HERMES else UiTokens.Brand.CPOLAR
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.logo_hermes),
            contentDescription = AppText.get(R.string.ui_logo, id.label), contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().padding(if (id == ServiceId.HERMES) 2.dp else 1.dp))
    }
}

@Composable internal fun ManagerNotice(title: String, text: String, error: Boolean = false, onClick: () -> Unit) {
    val color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Surface(Modifier.fillMaxWidth().clickable(onClick = onClick), shape = MaterialTheme.shapes.medium, color = color.copy(alpha = 0.07f)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(R.drawable.ic_info), null, Modifier.size(17.dp), tint = color)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelMedium, color = color)
                Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = color)
            }
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(14.dp), tint = color)
        }
    }
}

/** 全 App 统一卡片：60% 冷灰雾填充 + 柔灰细边 + 蓝灰柔影，对齐 DSH 模式（偏灰不泛白）。 */
@Composable internal fun AppCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Surface(modifier.shadow(20.dp, shape, clip = false,
        ambientColor = UiTokens.Semantic.HOME_CARD_SHADOW, spotColor = UiTokens.Semantic.HOME_CARD_SHADOW),
        shape = shape, color = UiTokens.Semantic.HOME_CARD,
        border = BorderStroke(1.dp, UiTokens.Semantic.HOME_CARD_BORDER),
        shadowElevation = 0.dp, tonalElevation = 0.dp) {
        Column(content = content)
    }
}

@Composable internal fun ManagerSection(title: String, padded: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        AppCard(Modifier.fillMaxWidth()) {
            Column(if (padded) Modifier.padding(16.dp) else Modifier,
                verticalArrangement = Arrangement.spacedBy(if (padded) 10.dp else 0.dp), content = content)
        }
    }
}

@Composable internal fun ManagerSettingsRow(title: String, icon: Int, subtitle: String? = null, value: String? = null,
    enabled: Boolean = true, divider: Boolean = true, onClick: () -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ManagerGlyph(icon, if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            value?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (divider) HorizontalDivider(Modifier.padding(start = 60.dp), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable internal fun ManagerProcessBadge(process: ProcessState) {
    val color = when (process) {
        ProcessState.RUNNING -> if (isSystemInDarkTheme()) UiTokens.Semantic.GREEN_BTN_LIGHT_1 else UiTokens.Semantic.SUCCESS_DARK
        ProcessState.CRASHED -> MaterialTheme.colorScheme.error
        ProcessState.STARTING, ProcessState.STOPPING -> UiTokens.Semantic.PROCESS_TRANSITION
        ProcessState.STOPPED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = RoundedCornerShape(6.dp), color = color.copy(alpha = 0.09f)) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.size(5.dp).background(color, RoundedCornerShape(5.dp)))
            Text(when (process) {
                ProcessState.STOPPED -> AppText.get(R.string.ui_stopped); ProcessState.STARTING -> AppText.get(R.string.ui_starting); ProcessState.RUNNING -> AppText.get(R.string.ui_running)
                ProcessState.STOPPING -> AppText.get(R.string.ui_stopping); ProcessState.CRASHED -> AppText.get(R.string.ui_crashed)
            }, style = MaterialTheme.typography.labelSmall, color = color)
        }
    }
}

@Composable internal fun ManagerResources(snapshot: ResourceSnapshot, compact: Boolean = false) {
    val context = LocalContext.current
    var details by remember { mutableStateOf(false) }
    fun size(bytes: Long?) = bytes?.let { Formatter.formatShortFileSize(context, it) } ?: "—"
    val memory = snapshot.memory
    val amount = memory.totalKiB ?: memory.partialKiB
    val cardShape = RoundedCornerShape(16.dp)
    val cardModifier = Modifier.fillMaxWidth().clickable { details = true }
        .shadow(20.dp, cardShape, clip = false,
            ambientColor = UiTokens.Semantic.HOME_CARD_SHADOW, spotColor = UiTokens.Semantic.HOME_CARD_SHADOW)
    Surface(cardModifier, shape = cardShape, color = UiTokens.Semantic.HOME_CARD,
        border = BorderStroke(1.dp, UiTokens.Semantic.HOME_CARD_BORDER)) {
        Column(Modifier.padding(if (compact) 12.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(AppText.get(R.string.ui_app_memory), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(size(amount?.let { it * 1024 }), style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(AppText.get(R.string.ui_device_ram), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(size(snapshot.physicalMemoryBytes), style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(AppText.get(R.string.ui_app_share), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(snapshot.memoryPercent?.let { String.format(AppText.locale, "%.1f%%", it) } ?: "—",
                        style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge)
                }
            }
            val status = when {
                snapshot.checkedAtMillis == null -> AppText.get(R.string.ui_reading_resource_usage)
                memory.complete -> AppText.get(R.string.ui_measured_processes, memory.measured)
                memory.partialKiB != null -> AppText.get(R.string.ui_partial_processes, memory.measured, memory.observed)
                else -> AppText.get(R.string.ui_memory_usage_unavailable)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(status, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                snapshot.checkedAtMillis?.takeIf { !compact }?.let {
                    Text(DateFormat.getTimeInstance(DateFormat.SHORT, AppText.locale).format(Date(it)), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(painterResource(R.drawable.ic_info), AppText.get(R.string.ui_about_resource_usage), Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (details) AlertDialog(onDismissRequest = { details = false }, title = { Text(AppText.get(R.string.ui_about_resource_usage)) }, text = {
        Text(AppText.get(R.string.ui_app_memory_is_the_total_pss_of_the_manager))
    }, confirmButton = { TextButton(onClick = { details = false }) { Text(AppText.get(R.string.ui_ok)) } })
}
