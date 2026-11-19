package io.hermes.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.hermes.android.runtime.HermesCron
import io.hermes.android.runtime.HermesGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * TASKS 页：只读预览 Hermes 定时任务（~/.hermes/cron/jobs.json）。
 * 创建/修改仍由终端的 hermes cron 命令完成，点"在终端管理"跳到终端页。
 */
@Composable internal fun HermesCronScreen(modifier: Modifier = Modifier, onManageInTerminal: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val gateway by HermesGateway.state.collectAsStateWithLifecycle()
    var jobs by remember { mutableStateOf<List<HermesCron.Job>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    val configured = HermesCron.isConfigured(context)

    LaunchedEffect(attempt, configured) {
        if (!configured) { loading = false; return@LaunchedEffect }
        loading = true; error = null
        val result = withContext(Dispatchers.IO) { HermesCron.read(context) }
        jobs = result.getOrElse { emptyList() }
        error = result.exceptionOrNull()?.message
        loading = false
    }

    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(AppText.get(R.string.cron_title), style = MaterialTheme.typography.titleMedium)
                    Text(AppText.get(R.string.cron_intro), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { attempt++ }, enabled = !loading) {
                    Icon(painterResource(R.drawable.ic_restart), AppText.get(R.string.cron_refresh))
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ManagerActionButton(AppText.get(R.string.cron_manage), onManageInTerminal,
                    Modifier.weight(1f), tone = ActionTone.NEUTRAL)
            }
        }
        if (!configured) item {
            InfoCard(AppText.get(R.string.cron_not_configured))
        }
        error?.let { err -> item {
            InfoCard("${AppText.get(R.string.cron_error)}: $err")
        } }
        if (configured && loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (configured && !loading && jobs.isEmpty() && error == null) item {
            InfoCard(AppText.get(R.string.cron_empty) + "\n" + AppText.get(R.string.cron_empty_hint))
        }
        items(jobs, key = { it.id.ifEmpty { it.name } }) { job -> CronCard(job) }
    }
}

@Composable private fun InfoCard(text: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Text(text, Modifier.fillMaxWidth().padding(18.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun CronCard(job: HermesCron.Job) {
    val enabled = job.enabled || job.state.equals("enabled", true) || job.state.equals("active", true)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(job.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val stateLabel = AppText.get(if (enabled) R.string.cron_state_enabled else R.string.cron_state_disabled)
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                    Text(stateLabel, Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
            if (job.schedule.isNotEmpty()) Text(job.schedule, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary)
            if (job.prompt.isNotEmpty()) Text(job.prompt, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            val meta = buildList {
                if (job.nextRunAt.isNotEmpty()) add(AppText.get(R.string.cron_next_run, job.nextRunAt))
                if (job.pinned) add(AppText.get(R.string.cron_pinned))
            }
            if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
