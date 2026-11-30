package io.hermes.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.hermes.android.core.*
import io.hermes.android.runtime.*
import kotlin.math.floor

internal enum class SettingsRoute(private val titleResource: Int) {
    ROOT(R.string.ui_settings), PROGRAMS(R.string.ui_hermes_updates), ENVIRONMENT(R.string.ui_runtime_upgrades),
    BACKUPS(R.string.ui_backup_and_restore), PORTABLE(R.string.ui_portable_backups), DIAGNOSTICS(R.string.ui_logs_and_diagnostics), BACKGROUND(R.string.ui_background_operation), BACKGROUND_ASSISTANCE(R.string.background_assistance_group), ABOUT(R.string.ui_about);
    val title: String get() = AppText.get(titleResource)

    val parent get() = when (this) { PORTABLE -> BACKUPS; BACKGROUND_ASSISTANCE -> BACKGROUND; else -> ROOT }
}
internal enum class ServiceRoute(private val titleResource: Int) { STATUS(R.string.ui_overview), CONNECTION(R.string.ui_connection_eebb5), CREDENTIALS(R.string.ui_credentials), LOGS(R.string.ui_logs_894b8), LAN(R.string.ui_connection_eebb5) ;
    val title: String get() = AppText.get(titleResource)
}
internal enum class SettingAction { VERSIONS, CHECK_UPDATE, CHECK_APP_UPDATE, ONLINE_UPDATE, APPLY_UPDATE, ROLLBACK,
    APPLY_RUNTIME, ROLLBACK_RUNTIME, CREATE_BACKUP, BACKUPS, EXPORT_PORTABLE, IMPORT_PORTABLE,
    LOGS, RUNTIME_LOGS, CLEAR_LOGS, DIAGNOSTICS, EXTENSIONS, APP_SETTINGS, BATTERY, LICENSES,
    NOTIFICATIONS, UNRESTRICTED, AUTOSTART, TASK_LOCK, BACKGROUND_HELP, ENVIRONMENT_CHECK, STORAGE_USAGE, DATA_RETENTION, LANGUAGE, PERMISSIONS }
internal enum class ActionTone { PRIMARY, ACCENT, START, STOP, RESTART, NEUTRAL }

internal fun ManagerState.canStop(id: ServiceId? = null): Boolean = busy ||
    (id?.let { listOf(services.getValue(it)) } ?: services.values).any { it.desiredRunning || it.process != ProcessState.STOPPED }

@Composable internal fun ManagerActionButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    tone: ActionTone = ActionTone.PRIMARY, enabled: Boolean = true, description: String = label) {
    val dark = ThemeState.isDark
    val accent = when (tone) {
        ActionTone.START, ActionTone.ACCENT -> if (dark) UiTokens.Semantic.GREEN_BTN_LIGHT_2 else UiTokens.Semantic.GREEN_BTN
        ActionTone.STOP -> if (dark) UiTokens.Semantic.STOP_RED_LIGHT else UiTokens.Semantic.STOP_RED
        ActionTone.RESTART -> if (dark) UiTokens.Semantic.RESTART_AMBER else UiTokens.Semantic.RESTART_AMBER_DARK
        else -> MaterialTheme.colorScheme.primary
    }
    val colors = when (tone) {
        ActionTone.PRIMARY -> ButtonDefaults.buttonColors()
        ActionTone.ACCENT -> ButtonDefaults.buttonColors(containerColor = accent,
            contentColor = if (dark) UiTokens.Semantic.GREEN_ON else Color.White)
        ActionTone.NEUTRAL -> ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface)
        else -> ButtonDefaults.buttonColors(containerColor = accent.copy(alpha = if (dark) .18f else .10f)
            .compositeOver(MaterialTheme.colorScheme.surfaceContainerLow), contentColor = accent)
    }
    Button(onClick, modifier.heightIn(min = 44.dp).semantics { contentDescription = description }, enabled = enabled,
        colors = colors, shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal data class ManagerMenuItem(val title: String, val icon: Int, val subtitle: String? = null,
    val enabled: Boolean = true, val badge: (@Composable () -> Unit)? = null, val onClick: () -> Unit)

/** A continuous menu: section labels sit outside a shared card, with dividers inside. */
@Composable internal fun GroupedManagerMenu(groups: List<Pair<String, List<ManagerMenuItem>>>, modifier: Modifier = Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        groups.forEach { (title, items) ->
            ManagerSection(title, padded = false) {
                items.forEachIndexed { index, item ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = item.enabled, onClick = item.onClick)
                        .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ManagerGlyph(item.icon, if (item.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(item.title, style = MaterialTheme.typography.bodyMedium)
                            item.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        item.badge?.invoke()
                        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (index < items.lastIndex) HorizontalDivider(Modifier.padding(start = 60.dp), color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

/** Fixed pages with a bounded number of rows. Small windows use pages instead of scrolling. */
@Composable internal fun FixedManagerMenu(items: List<ManagerMenuItem>, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val columns = if (maxWidth >= 600.dp) 2 else 1
        val rowHeight = if (LocalDensity.current.fontScale > 1.2f) 82.dp else 70.dp
        val rowsWithoutPager = floor(maxHeight / (rowHeight + 8.dp)).toInt().coerceAtLeast(1)
        val allFit = items.size <= rowsWithoutPager * columns
        val rows = if (allFit) rowsWithoutPager else floor((maxHeight - 56.dp) / (rowHeight + 8.dp)).toInt().coerceAtLeast(1)
        val pageSize = rows * columns
        val pages = ((items.size + pageSize - 1) / pageSize).coerceAtLeast(1)
        var selectedPage by rememberSaveable(items.map { it.title }.joinToString()) { mutableIntStateOf(0) }
        val current = selectedPage.coerceIn(0, pages - 1)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.drop(current * pageSize).take(pageSize).chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { item ->
                        Surface(Modifier.weight(1f).fillMaxHeight(), shape = MaterialTheme.shapes.medium,
                            color = UiTokens.Semantic.CARD_SURFACE) {
                            Row(Modifier.fillMaxSize().clickable(enabled = item.enabled, onClick = item.onClick).padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                ManagerGlyph(item.icon, if (item.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(item.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        color = if (item.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                                    item.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                }
                                item.badge?.invoke()
                                Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Spacer(Modifier.weight(1f))
            if (pages > 1) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ManagerActionButton(AppText.get(R.string.ui_previous), { selectedPage = current - 1 }, tone = ActionTone.NEUTRAL, enabled = current > 0)
                Text("${current + 1} / $pages", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                ManagerActionButton(AppText.get(R.string.ui_next), { selectedPage = current + 1 }, tone = ActionTone.NEUTRAL, enabled = current + 1 < pages)
            }
        }
    }
}

@Composable internal fun ManagerStatusStrip(state: ManagerState, onNotice: (String, String) -> Unit) {
    LaunchedEffect(state.notice) {
        state.notice?.let { notice ->
            kotlinx.coroutines.delay(6000)
            RuntimeStore.dismissNotice(notice)
        }
    }
    val storageWarning = state.storageSpace.warning
    val text = state.error ?: storageWarning ?: state.notice ?: return
    val error = state.error != null || storageWarning != null
    val problem = state.currentProblem()
    val color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Surface(Modifier.fillMaxWidth().clickable {
        onNotice(if (state.error != null) problem?.title ?: AppText.get(R.string.ui_operation_incomplete) else if (storageWarning != null) state.storageSpace.pressure.title else AppText.get(R.string.ui_operation_notice),
            if (state.error == null && storageWarning != null) "$text\n\n${StorageSpace.HELP}" else text)
    },
        color = color.copy(alpha = .08f), shape = MaterialTheme.shapes.small) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_info), null, Modifier.size(16.dp), tint = color)
            Text(problem?.title?.let { "$it · ${AppText.get(R.string.problem_tap_for_help)}" } ?: text,
                Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = color)
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(14.dp), tint = color)
        }
    }
}

@Composable internal fun FixedManagerSettings(route: SettingsRoute, state: ManagerState, onNavigate: (SettingsRoute) -> Unit,
    onAction: (SettingAction) -> Unit, onNotice: (String, String) -> Unit,
    backupCount: Int = 0,
    ) {
    val context = LocalContext.current
    if (route == SettingsRoute.BACKGROUND || route == SettingsRoute.BACKGROUND_ASSISTANCE) {
        Column(Modifier.fillMaxSize().semantics { contentDescription = AppText.get(R.string.ui_settings_content) },
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ManagerStatusStrip(state, onNotice)
            if (route == SettingsRoute.BACKGROUND) BackgroundSettings(Modifier.weight(1f), onAction,
                onAssistance = { onNavigate(SettingsRoute.BACKGROUND_ASSISTANCE) })
            else Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { BackgroundAssistance() }
        }
        return
    }
    fun action(title: String, icon: Int, subtitle: String? = null, enabled: Boolean = true, action: SettingAction) =
        ManagerMenuItem(title, icon, subtitle, enabled) { onAction(action) }
    fun destination(title: String, icon: Int, subtitle: String, destination: SettingsRoute) =
        ManagerMenuItem(title, icon, subtitle) { onNavigate(destination) }
    val ready = state.componentsReady && !state.busy
    val items = when (route) {
        SettingsRoute.ROOT -> {
            // Hermes 更新徽标：复用 PROGRAMS 页三态（未检查 / 有更新带版本号 / 无更新）。
            val rootCheck = HermesUpdater.loadCheckResult(context)
            val rootHermesBadge: @Composable () -> Unit = {
                val text = when {
                    rootCheck.at == 0L -> AppText.get(R.string.upstream_update_not_checked)
                    rootCheck.available -> {
                        val version = rootCheck.version
                        if (version.isNullOrBlank()) AppText.get(R.string.upstream_pending_update)
                        else AppText.get(R.string.upstream_pending_update_versioned, version)
                    }
                    else -> AppText.get(R.string.upstream_no_update)
                }
                Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            listOf(
                // 运行与权限（3 项，原样保留）
                action(AppText.get(R.string.ui_extensions), R.drawable.ic_settings, AppText.get(R.string.ui_ssh_terminal_and_other_optional_features), action = SettingAction.EXTENSIONS),
                destination(AppText.get(R.string.ui_background_operation), R.drawable.ic_battery, AppText.get(R.string.ui_permissions_auto_start_and_battery_management), SettingsRoute.BACKGROUND),
                action(AppText.get(R.string.permissions_title), R.drawable.ic_settings, AppText.get(R.string.permissions_subtitle), action = SettingAction.PERMISSIONS),
                // 更新（3 项：软件 / Hermes 核心 / 运行环境）
                action(AppText.get(R.string.ui_check_for_updates), R.drawable.ic_update, AppText.get(R.string.ui_app_apk_updates_and_installation), true, SettingAction.CHECK_APP_UPDATE).copy(
                    badge = { Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }),
                destination(AppText.get(R.string.ui_hermes_updates), R.drawable.ic_update, AppText.get(R.string.ui_release_notes_maintenance_packages_and_rollback), SettingsRoute.PROGRAMS).copy(badge = rootHermesBadge),
                destination(AppText.get(R.string.ui_runtime_upgrades), R.drawable.ic_restart, AppText.get(R.string.ui_qq_python_and_underlying_dependencies), SettingsRoute.ENVIRONMENT),
                // 数据与维护（2 项）
                destination(AppText.get(R.string.ui_backup_and_restore), R.drawable.ic_backup, AppText.get(R.string.ui_local_snapshots_portable_backups_and_limits), SettingsRoute.BACKUPS),
                destination(AppText.get(R.string.ui_logs_and_diagnostics), R.drawable.ic_logs, AppText.get(R.string.ui_runtime_logs_and_diagnostic_exports), SettingsRoute.DIAGNOSTICS),
                // 通用（1 项：语言）
                action(AppText.get(R.string.language_title), R.drawable.ic_settings, AppText.get(R.string.language_subtitle), action = SettingAction.LANGUAGE),
            )
        }
        SettingsRoute.PROGRAMS -> {
            // 「查看待安装更新」副标题随最近一次检查结果三态显示：未检查 / 有更新（带版本号）/ 无更新。
            val savedCheck = HermesUpdater.loadCheckResult(context)
            val pendingSubtitle = when {
                savedCheck.at == 0L -> AppText.get(R.string.upstream_update_not_checked)
                savedCheck.available -> {
                    val version = savedCheck.version
                    if (version.isNullOrBlank()) AppText.get(R.string.upstream_pending_update)
                    else AppText.get(R.string.upstream_pending_update_versioned, version)
                }
                else -> AppText.get(R.string.upstream_no_update)
            }
            listOf(
            action(AppText.get(R.string.ui_check_hermes_updates), R.drawable.ic_update, AppText.get(R.string.upstream_check_hint), ready, SettingAction.CHECK_UPDATE),
            action(AppText.get(R.string.ui_view_prepared_update), R.drawable.ic_update, pendingSubtitle, ready, SettingAction.APPLY_UPDATE),
            action(AppText.get(R.string.ui_roll_back_hermes), R.drawable.ic_restart, state.rollback?.let { AppText.get(R.string.ui_restore_version, it.version) } ?: AppText.get(R.string.ui_no_program_rollback_available), state.rollback != null && !state.busy, SettingAction.ROLLBACK),
            )
        }
        SettingsRoute.ENVIRONMENT -> listOf(
            action(AppText.get(R.string.ui_environment_check_and_repair), R.drawable.ic_settings, AppText.get(R.string.ui_distinguish_runtime_issues_from_webui_configuration_issues), !state.busy, SettingAction.ENVIRONMENT_CHECK),
            action(AppText.get(R.string.ui_upgrade_bundled_runtime), R.drawable.ic_update, state.runtimeUpdate?.name ?: AppText.get(R.string.ui_runtime_matches_the_bundled_resources), state.runtimeUpdate != null && !state.busy, SettingAction.APPLY_RUNTIME),
            action(AppText.get(R.string.ui_roll_back_the_entire_runtime), R.drawable.ic_restart, if (state.runtimeRollback == null) AppText.get(R.string.ui_no_runtime_rollback_available) else AppText.get(R.string.ui_restore_the_previous_runtime_and_its_data), state.runtimeRollback != null && !state.busy, SettingAction.ROLLBACK_RUNTIME))
        SettingsRoute.BACKUPS -> listOf(
            action(AppText.get(R.string.ui_create_local_backup), R.drawable.ic_backup, AppText.get(R.string.ui_includes_qq_sessions_services_resume_afterward), ready, SettingAction.CREATE_BACKUP),
            action(AppText.get(R.string.ui_manage_backups, backupCount), R.drawable.ic_document, AppText.get(R.string.ui_view_restore_and_delete_local_backups), action = SettingAction.BACKUPS),
            action(AppText.get(R.string.ui_export_portable_backup), R.drawable.ic_export, AppText.get(R.string.ui_save_configuration_and_data_to_a_file), ready, SettingAction.EXPORT_PORTABLE),
            action(AppText.get(R.string.ui_import_portable_backup), R.drawable.ic_import, AppText.get(R.string.ui_select_a_zip_and_review_what_will_be_restored), ready, SettingAction.IMPORT_PORTABLE),
            action(AppText.get(R.string.ui_data_and_uninstallation), R.drawable.ic_info, AppText.get(R.string.ui_save_backups_outside_the_app_before_uninstalling), action = SettingAction.DATA_RETENTION))
        SettingsRoute.PORTABLE -> listOf(
            action(AppText.get(R.string.ui_export_portable_backup), R.drawable.ic_export, AppText.get(R.string.ui_save_configuration_and_data_to_a_file), ready, SettingAction.EXPORT_PORTABLE),
            action(AppText.get(R.string.ui_import_portable_backup), R.drawable.ic_import, AppText.get(R.string.ui_select_a_zip_and_review_what_will_be_restored), ready, SettingAction.IMPORT_PORTABLE))
        SettingsRoute.DIAGNOSTICS -> listOf(
            action(AppText.get(R.string.ui_storage_usage), R.drawable.ic_backup, AppText.get(R.string.ui_view_data_cache_and_backup_sizes), action = SettingAction.STORAGE_USAGE),
            action(AppText.get(R.string.ui_manager_logs), R.drawable.ic_logs, AppText.get(R.string.ui_service_controls_updates_and_backup_events), action = SettingAction.LOGS),
            action(AppText.get(R.string.ui_runtime_logs), R.drawable.ic_logs, AppText.get(R.string.ui_initialization_and_runtime_maintenance), action = SettingAction.RUNTIME_LOGS),
            action(AppText.get(R.string.ui_export_diagnostics), R.drawable.ic_export, AppText.get(R.string.ui_device_information_status_and_redacted_logs), !state.busy, SettingAction.DIAGNOSTICS))
        SettingsRoute.BACKGROUND, SettingsRoute.BACKGROUND_ASSISTANCE -> emptyList() // Rendered above with live permission statuses.
        // 「应用信息」：三个更新职能已上提至 ROOT「更新」分组，此处仅保留版本与许可。
        SettingsRoute.ABOUT -> listOf(
            action(AppText.get(R.string.ui_app_and_component_versions), R.drawable.ic_info, BuildConfig.VERSION_NAME, action = SettingAction.VERSIONS),
            action(AppText.get(R.string.ui_third_party_licenses), R.drawable.ic_document, AppText.get(R.string.ui_open_source_licenses_and_source_materials), action = SettingAction.LICENSES))
    }
    Column(Modifier.fillMaxSize().semantics { contentDescription = AppText.get(R.string.ui_settings_content) }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ManagerStatusStrip(state, onNotice)
        val groups = if (route == SettingsRoute.ROOT) listOf(
            AppText.get(R.string.group_runtime) to listOf(items[0], items[1], items[2]),
            AppText.get(R.string.group_update) to listOf(items[3], items[4], items[5]),
            AppText.get(R.string.group_data) to listOf(items[6], items[7]),
            AppText.get(R.string.group_general) to listOf(items[8]))
        else listOf(route.title to items)
        GroupedManagerMenu(groups, Modifier.weight(1f))
        if (route == SettingsRoute.ROOT) Text("${ProjectIdentity.AUTHOR} · v${BuildConfig.VERSION_NAME}", Modifier.fillMaxWidth().clickable { onNavigate(SettingsRoute.ABOUT) },
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
