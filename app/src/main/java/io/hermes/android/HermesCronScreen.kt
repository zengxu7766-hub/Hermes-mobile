package io.hermes.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.hermes.android.runtime.HermesCron
import io.hermes.android.runtime.HermesGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TASKS 页：Hermes 定时任务。状态卡/筛选/任务卡片均按设计稿还原；
 * 任务数据来自 ~/.hermes/cron/jobs.json，开关/立即运行调用官方 hermes cron 命令。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable internal fun HermesCronScreen(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val gateway by HermesGateway.state.collectAsStateWithLifecycle()
    var jobs by remember { mutableStateOf<List<HermesCron.Job>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) } // 0 全部 1 已启用 2 已暂停
    var toast by remember { mutableStateOf<String?>(null) }
    val configured = HermesCron.isConfigured(context)

    LaunchedEffect(attempt, configured) {
        if (!configured) { loading = false; return@LaunchedEffect }
        loading = true; error = null
        val result = withContext(Dispatchers.IO) { HermesCron.read(context) }
        jobs = result.getOrElse { emptyList() }
        error = result.exceptionOrNull()?.message
        loading = false
    }

    val enabledCount = jobs.count { jobIsEnabled(it) }
    val pausedCount = jobs.size - enabledCount
    val filtered = when (tab) {
        1 -> jobs.filter { jobIsEnabled(it) }
        2 -> jobs.filter { !jobIsEnabled(it) }
        else -> jobs
    }
    val bg = UiTokens.Semantic.BG_PAGE
    val titleColor = UiTokens.Semantic.TEXT_PRIMARY
    val muted = UiTokens.Semantic.TEXT_MUTED
    val primary = UiTokens.Semantic.PRIMARY
    val green = UiTokens.Semantic.SUCCESS

    fun toggle(job: HermesCron.Job) {
        val nowEnabled = jobIsEnabled(job)
        scope.launch {
            val (ok, _) = HermesCron.setEnabled(context, job, !nowEnabled)
            toast = if (ok) null else AppText.get(R.string.cron_toggle_failed)
            attempt++
        }
    }
    fun runNow(job: HermesCron.Job) {
        scope.launch {
            val (ok, _) = HermesCron.runNow(context, job)
            toast = AppText.get(if (ok) R.string.cron_run_ok else R.string.cron_run_failed)
            attempt++
        }
    }

    Column(modifier.fillMaxSize().background(bg)) {
        // ===== 固定标题 + 副标题 + 刷新（不随列表滚动，顶部留状态栏空间）=====
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(AppText.get(R.string.cron_title), color = titleColor,
                    fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Text(AppText.get(R.string.cron_intro), color = muted, fontSize = 12.sp)
            }
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(AppTheme.colors.surfaceElevated)
                    .clickable(enabled = !loading) { attempt++ },
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_restart), AppText.get(R.string.common_refresh),
                    Modifier.size(20.dp), tint = primary)
            }
        }

        Box(Modifier.fillMaxSize().weight(1f)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        ) {
            if (!configured) item { InfoCard(AppText.get(R.string.cron_not_configured)) }
            error?.let { err -> item { InfoCard("${AppText.get(R.string.cron_error)}: $err") } }

            // ===== 状态卡 =====
            item {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AppTheme.colors.surfaceElevated)
                        .padding(vertical = 18.dp),
                ) {
                    StatusCell(Modifier.weight(1f),
                        if (gateway.active) AppText.get(R.string.cron_scheduler_running) else AppText.get(R.string.cron_scheduler_stopped),
                        AppText.get(R.string.cron_scheduler_label),
                        dotColor = if (gateway.active) green else muted)
                    Box(Modifier.width(1.dp).height(28.dp).background(UiTokens.Semantic.TIMELINE_DIVIDER))
                    StatusCell(Modifier.weight(1f), jobs.size.toString(), AppText.get(R.string.cron_total_label))
                    Box(Modifier.width(1.dp).height(28.dp).background(UiTokens.Semantic.TIMELINE_DIVIDER))
                    StatusCell(Modifier.weight(1f),
                        java.util.TimeZone.getDefault().id, AppText.get(R.string.cron_timezone_label))
                }
            }

            // ===== 筛选标签 =====
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(0, AppText.get(R.string.cron_tab_all, jobs.size), tab) { tab = it }
                    FilterChip(1, AppText.get(R.string.cron_tab_enabled, enabledCount), tab) { tab = it }
                    FilterChip(2, AppText.get(R.string.cron_tab_paused, pausedCount), tab) { tab = it }
                }
            }

            if (configured && loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }

            // ===== 无任务（或当前筛选为空）=====
            if (configured && !loading && error == null && filtered.isEmpty()) item {
                EmptyCard(
                    title = if (tab == 0) AppText.get(R.string.cron_empty) else AppText.get(R.string.cron_empty),
                    hint = AppText.get(R.string.cron_empty_hint),
                )
            }

            // ===== 任务卡片 =====
            items(filtered, key = { it.id.ifEmpty { it.name } }) { job ->
                CronCard(job,
                    onToggle = { toggle(job) },
                    onRunNow = { runNow(job) },
                )
            }
        }

        toast?.let { msg ->
            Snackbar(Modifier.align(Alignment.BottomCenter).padding(16.dp),
                action = { TextButton(onClick = { toast = null }) { Text(AppText.get(R.string.common_refresh)) } }) {
                Text(msg)
            }
        }
        }
    }
}

@Composable private fun StatusCell(
    modifier: Modifier = Modifier, value: String, label: String, dotColor: Color? = null,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (dotColor != null) Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
            Text(value, color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(label, color = UiTokens.Semantic.TEXT_MUTED, fontSize = 11.sp)
    }
}

@Composable private fun FilterChip(index: Int, label: String, current: Int, onClick: (Int) -> Unit) {
    val selected = index == current
    Box(
        Modifier.clip(RoundedCornerShape(10.dp))
            .background(if (selected) UiTokens.Semantic.SELECTED_BG else AppTheme.colors.surfaceElevated)
            .clickable { onClick(index) }
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(label, color = if (selected) UiTokens.Semantic.PRIMARY else UiTokens.Semantic.TEXT_MUTED,
            fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable private fun InfoCard(text: String) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AppTheme.colors.surfaceElevated).padding(18.dp)) {
        Text(text, color = UiTokens.Semantic.TEXT_MUTED, fontSize = 13.sp)
    }
}

@Composable private fun EmptyCard(title: String, hint: String) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(AppTheme.colors.surfaceElevated)
            .padding(vertical = 56.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(UiTokens.Semantic.ICON_BG_BLUE),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_schedule), null, Modifier.size(32.dp), tint = UiTokens.Semantic.PRIMARY)
        }
        Text(title, color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(hint, color = UiTokens.Semantic.TEXT_MUTED, fontSize = 13.sp, lineHeight = 22.sp)
    }
}

@Composable private fun CronCard(
    job: HermesCron.Job, onToggle: () -> Unit, onRunNow: () -> Unit,
) {
    val enabled = jobIsEnabled(job)
    val kind = scheduleKind(job.schedule)
    val upcoming = HermesCron.upcomingFromCron(job.schedule, 3)
    val daysLeft = daysUntil(job.nextRunAt)

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(AppTheme.colors.surfaceElevated).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 头部：图标 + 名称 + 开关
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(UiTokens.Semantic.ICON_BG_BLUE),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_schedule), null, Modifier.size(22.dp), tint = UiTokens.Semantic.PRIMARY)
            }
            Column(Modifier.weight(1f)) {
                Text(job.name, color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(AppText.get(R.string.cron_task_kind, kind), color = UiTokens.Semantic.TEXT_MUTED, fontSize = 11.sp)
            }
            Switch(checked = enabled, onCheckedChange = { onToggle() })
        }

        // 排程与说明
        Text(job.schedule.ifEmpty { AppText.get(R.string.cron_unknown_version) },
            color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        if (job.prompt.isNotEmpty()) Text(job.prompt, color = UiTokens.Semantic.TEXT_MUTED, fontSize = 12.sp,
            maxLines = 3, overflow = TextOverflow.Ellipsis)

        HorizontalDivider(color = UiTokens.Semantic.DIVIDER_ALT)

        // 下次运行
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(painterResource(R.drawable.ic_schedule), null, Modifier.size(14.dp), tint = UiTokens.Semantic.TEXT_MUTED)
            Text(
                if (job.nextRunAt.isEmpty()) AppText.get(R.string.cron_unknown_version)
                else AppText.get(R.string.cron_next_run, job.nextRunAt),
                color = UiTokens.Semantic.TEXT_MUTED, fontSize = 12.sp, modifier = Modifier.weight(1f),
            )
            if (daysLeft != null && daysLeft >= 0) {
                Text(AppText.get(R.string.cron_days_later, daysLeft), color = UiTokens.Semantic.PRIMARY,
                    fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }

        // 立即运行按钮（右下角）
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Box(
                Modifier.clip(RoundedCornerShape(10.dp)).background(UiTokens.Semantic.ICON_BG_BLUE)
                    .clickable(onClick = onRunNow)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("▶", color = UiTokens.Semantic.PRIMARY, fontSize = 11.sp)
                    Text(AppText.get(R.string.cron_run_now), color = UiTokens.Semantic.PRIMARY,
                        fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        // 即将执行
        if (upcoming.isNotEmpty()) {
            HorizontalDivider(color = UiTokens.Semantic.DIVIDER_ALT)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(AppText.get(R.string.cron_upcoming), color = UiTokens.Semantic.TEXT_PRIMARY,
                    fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(AppText.get(R.string.cron_by_cron), color = UiTokens.Semantic.TEXT_MUTED, fontSize = 11.sp)
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(UiTokens.Semantic.NEUTRAL_50)
                .padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                upcoming.forEachIndexed { index, time ->
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape)
                            .background(if (index == 0) UiTokens.Semantic.PRIMARY else UiTokens.Semantic.TIMELINE_PENDING))
                        val datePart = time.substringBefore(' ')
                        val timePart = time.substringAfter(' ')
                        Text(datePart, color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 12.sp,
                            modifier = Modifier.weight(1f))
                        Text(timePart, color = UiTokens.Semantic.TEXT_MUTED, fontSize = 12.sp)
                        if (index == 0 && daysLeft != null) Text("$daysLeft 天",
                            color = UiTokens.Semantic.PRIMARY, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        // 运行记录
        HorizontalDivider(color = UiTokens.Semantic.DIVIDER_ALT)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(AppText.get(R.string.cron_run_history), color = UiTokens.Semantic.TEXT_PRIMARY,
                fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(AppText.get(R.string.cron_all), color = UiTokens.Semantic.PRIMARY, fontSize = 11.sp)
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppTheme.colors.surfaceElevated)
                .padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (job.lastRunAt.isEmpty()) {
                Text("！", color = UiTokens.Semantic.TIMELINE_PENDING, fontSize = 18.sp)
                Text(AppText.get(R.string.cron_waiting_first), color = UiTokens.Semantic.TEXT_MUTED, fontSize = 12.sp)
                Text("${job.nextRunAt} · ${AppText.get(R.string.cron_waiting_hint)}",
                    color = UiTokens.Semantic.TEXT_TERTIARY, fontSize = 10.sp)
            } else {
                Text("${AppText.get(R.string.cron_last_run)} ${job.lastRunAt}",
                    color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 12.sp)
                Text(job.lastStatus.ifEmpty { "-" }, color = UiTokens.Semantic.TEXT_MUTED, fontSize = 11.sp)
            }
        }
    }
}

/** 统一的启停判断：scheduled/active/enabled 都算启用（paused 才是暂停）。 */
private fun jobIsEnabled(job: HermesCron.Job): Boolean =
    job.enabled || job.state.equals("enabled", true) ||
        job.state.equals("scheduled", true) || job.state.equals("active", true)

/** 把 cron 表达式翻译成人类可读的周期描述。 */
private fun scheduleKind(expr: String): String = when {
    expr.isEmpty() -> "Cron"
    expr.matches(Regex("\\S+ \\S+ \\* \\* \\*")) -> AppText.get(R.string.cron_schedule_daily)
    expr.matches(Regex("\\S+ \\S+ \\* \\* 1-5")) -> AppText.get(R.string.cron_schedule_weekdays)
    expr.matches(Regex("\\S+ \\S+ \\* \\* \\d+")) -> AppText.get(R.string.cron_schedule_weekly)
    expr.matches(Regex("\\S+ \\S+ \\d+ \\* \\*")) -> AppText.get(R.string.cron_schedule_monthly)
    expr.matches(Regex("0 \\* \\* \\* \\*")) -> AppText.get(R.string.cron_schedule_hourly)
    else -> "Cron"
}

/** 从「M月d日 HH:mm」或 ISO 串里粗略算出距今天数。 */
private fun daysUntil(next: String): Int? {
    if (next.isEmpty()) return null
    val match = Regex("(\\d+)月(\\d+)日").find(next) ?: return null
    val month = match.groupValues[1].toIntOrNull() ?: return null
    val day = match.groupValues[2].toIntOrNull() ?: return null
    val cal = java.util.Calendar.getInstance()
    val target = cal.clone() as java.util.Calendar
    target.set(java.util.Calendar.MONTH, month - 1)
    target.set(java.util.Calendar.DAY_OF_MONTH, day)
    val today = java.util.Calendar.getInstance()
    return ((target.timeInMillis - today.timeInMillis) / 86400000).toInt() + 1
}
