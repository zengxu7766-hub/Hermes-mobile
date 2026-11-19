package io.hermes.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.hermes.android.runtime.HermesInstaller
import io.hermes.android.runtime.RuntimeStore
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/**
 * 首启分步向导。
 *
 * 未安装完成前，用不透明覆盖层锁住整个首页——用户无法进入主界面，
 * 必须完成 6 步安装（PREPARE / ROOTFS / EXTRACT / BOOTSTRAP / HERMES / VERIFY）。
 * 每步显示状态图标、进度与详情；失败显示错误并提供重试。
 */
@Composable
fun HermesFirstLaunchGuide(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val installState by HermesInstaller.state.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { HermesInstaller.refresh(context) }

    // 安装完成时刷新主状态：让 componentsReady/environmentInstalled 反映
    // Hermes 已装好，进首页后直接显示可用态、跳过"初始化环境"，终端可直接接入。
    LaunchedEffect(installState.available) {
        if (installState.available) {
            RuntimeStore.operationLock.withLock { RuntimeStore.refreshInstallation(context) }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        content()
        if (!installState.available) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(20.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // 引导页整体下移 50dp（原 16dp → 66dp），避免内容过于靠上
                    Spacer(Modifier.height(66.dp))
                    Text("Hermes Mobile", style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold)
                    Text("首次启动需要安装运行环境与 Hermes 核心",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(20.dp))

                    installState.steps.forEach { step ->
                        StepRow(step)
                        Spacer(Modifier.height(6.dp))
                    }

                    Spacer(Modifier.height(16.dp))
                    val currentError = installState.steps.firstOrNull { it.error != null }?.error
                    if (currentError != null) {
                        Text("错误：$currentError", color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(8.dp))
                    }

                    Button(
                        onClick = { scope.launch { runCatching { HermesInstaller.install(context) } } },
                        enabled = !installState.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (installState.busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(8.dp))
                        }
                        Text(if (installState.busy) "安装进行中…" else if (currentError != null) "重试安装" else "开始安装")
                    }

                    if (installState.log.isNotBlank()) {
                        Spacer(Modifier.height(16.dp))
                        Text("安装日志", style = MaterialTheme.typography.labelLarge)
                        Box(
                            Modifier.fillMaxWidth().height(320.dp)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(8.dp)
                        ) {
                            Text(installState.log, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.verticalScroll(rememberScrollState()))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepRow(step: HermesInstaller.StepState) {
    val (icon, color) = when {
        step.error != null -> "✗" to MaterialTheme.colorScheme.error
        step.completed -> "✓" to MaterialTheme.colorScheme.primary
        step.running -> "…" to MaterialTheme.colorScheme.secondary
        else -> "○" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(icon, color = color, style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(end = 12.dp))
        Column(Modifier.weight(1f)) {
            Text(step.step.name, style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (step.running) FontWeight.Bold else FontWeight.Normal)
            if (step.detail.isNotBlank()) {
                Text(step.detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (step.progress in 0..100) {
                LinearProgressIndicator(progress = { step.progress / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }
    }
}
