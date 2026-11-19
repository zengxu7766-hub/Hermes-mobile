// SPDX-License-Identifier: MIT
// Copyright (c) 2026 JunWan666
package io.hermes.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.hermes.android.runtime.HermesUpdater
import io.hermes.android.runtime.ManagerState
import kotlinx.coroutines.launch

@Composable internal fun ProjectAboutDialog(state: ManagerState, onDismiss: () -> Unit, onAuthor: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val updateState by HermesUpdater.state.collectAsState()
    val installed = HermesUpdater.installedVersions(context)

    AlertDialog(onDismissRequest = {
        HermesUpdater.reset()
        onDismiss()
    }, title = { Text(AppText.get(R.string.ui_app_and_component_versions)) }, text = {
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ManagerAppLogo(Modifier.size(48.dp))
                Column {
                    Text(ProjectIdentity.NAME, style = MaterialTheme.typography.titleMedium)
                    Text(AppText.get(R.string.ui_version_18ab8, BuildConfig.VERSION_NAME))
                }
            }
            Text(AppText.get(R.string.ui_developed_and_maintained_by, ProjectIdentity.AUTHOR))
            Text(AppText.get(R.string.ui_project_license, ProjectIdentity.LICENSE))
            Text(ProjectIdentity.COPYRIGHT, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onAuthor) { Text(AppText.get(R.string.ui_author_s_github_profile)) }
            HorizontalDivider()

            Text("已安装组件", style = MaterialTheme.typography.labelLarge)
            installed.forEach { (component, version) ->
                Text("$component: $version", style = MaterialTheme.typography.bodySmall)
            }

            HorizontalDivider()
            Text("应用内更新", style = MaterialTheme.typography.labelLarge)
            Text("更新 Hermes 核心会保留配置、技能与记忆；运行环境更新需重新下载镜像。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            Button(
                onClick = { scope.launch { runCatching { HermesUpdater.updateHermes(context) } } },
                enabled = !updateState.busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (updateState.busy && updateState.kind == "hermes") "正在更新 Hermes…" else "更新 Hermes 核心")
            }

            if (updateState.detail.isNotBlank() || updateState.error != null) {
                Text(
                    updateState.error?.let { "错误：$it" } ?: updateState.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (updateState.error != null) MaterialTheme.colorScheme.error
                            else if (updateState.success) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (updateState.log.isNotBlank()) {
                Box(Modifier.fillMaxWidth().height(120.dp)
                    .verticalScroll(rememberScrollState())) {
                    Text(updateState.log, style = MaterialTheme.typography.bodySmall)
                }
            }

            Text(AppText.get(R.string.ui_third_party_projects_retain_their_authorship_licenses_and_trademarks), style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(onClick = {
        HermesUpdater.reset()
        onDismiss()
    }) { Text(AppText.get(R.string.ui_ok)) } })
}
