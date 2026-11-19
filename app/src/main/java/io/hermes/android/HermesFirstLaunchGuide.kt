package io.hermes.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.hermes.android.runtime.HermesInstaller

/**
 * 首启引导覆盖层（骨架 UI）。
 *
 * 空壳不含任何运行时；当 Hermes 尚未安装时显示引导，提示用户由 App 引导安装
 * Hermes 官方发行版。真实安装动作尚未接入，界面仅展示状态与官方来源，避免
 * 用户在无运行时的空壳里误以为环境已就绪。
 *
 * coverage 由 MainActivity 的 setContent 用 Box 叠加，不改动原有 ManagerScreen。
 */
@Composable
fun HermesFirstLaunchGuide(content: @Composable () -> Unit) {
    val installState by HermesInstaller.state.collectAsState()
    Box(modifier = Modifier.fillMaxSize()) {
        content()
        if (!installState.available) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Hermes", style = MaterialTheme.typography.headlineLarge)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "此版本为空壳，未内置任何运行环境。",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "首次启动需联网引导安装 Hermes 官方发行版（通用 Linux 版）。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "安装来源：hermes-agent.nousresearch.com/install.sh",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(onClick = { /* TODO: 接入最小 rootfs + install.sh 实际安装 */ }) {
                        Text("安装 Hermes（即将上线）")
                    }
                }
            }
        }
    }
}
