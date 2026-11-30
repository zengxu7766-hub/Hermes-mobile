// SPDX-License-Identifier: MIT
// Copyright (c) 2026 JunWan666
package io.hermes.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.hermes.android.runtime.HermesUpdater
import io.hermes.android.runtime.ManagerState

@Composable private fun EnvironmentVersionRow(label: String, value: String?, unavailable: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(104.dp))
        Text(
            value?.takeIf { it.isNotBlank() } ?: unavailable,
            style = MaterialTheme.typography.bodySmall,
            color = if (value.isNullOrBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable internal fun ProjectAboutDialog(state: ManagerState, onDismiss: () -> Unit, onAuthor: () -> Unit) {
    val context = LocalContext.current
    var versions by remember { mutableStateOf<HermesUpdater.EnvironmentVersions?>(null) }
    LaunchedEffect(Unit) {
        versions = HermesUpdater.detectEnvironmentVersions(context)
    }
    val unavailable = AppText.get(R.string.ui_version_unavailable)

    AlertDialog(onDismissRequest = {
        HermesUpdater.reset()
        onDismiss()
    }, title = { Text(AppText.get(R.string.ui_app_and_component_versions)) }, text = {
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ManagerAppLogo(Modifier.size(48.dp))
                Column {
                    Text(ProjectIdentity.NAME, style = MaterialTheme.typography.titleMedium)
                    Text(AppText.get(R.string.ui_version_with_value, BuildConfig.VERSION_NAME))
                }
            }
            Text(AppText.get(R.string.ui_developed_and_maintained_by, ProjectIdentity.AUTHOR))
            Text(AppText.get(R.string.ui_project_license, ProjectIdentity.LICENSE))
            Text(ProjectIdentity.COPYRIGHT, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onAuthor) { Text(AppText.get(R.string.ui_author_s_github_profile)) }
            HorizontalDivider()

            Text(AppText.get(R.string.ui_installed_components), style = MaterialTheme.typography.labelLarge)
            if (versions == null) {
                Text(AppText.get(R.string.ui_detecting_versions), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                EnvironmentVersionRow(AppText.get(R.string.ui_hermes_core), versions?.hermes, unavailable)
                EnvironmentVersionRow(AppText.get(R.string.ui_runtime_ubuntu), versions?.ubuntu, unavailable)
                EnvironmentVersionRow(AppText.get(R.string.ui_node_js), versions?.node, unavailable)
                EnvironmentVersionRow(AppText.get(R.string.ui_python), versions?.python, unavailable)
                EnvironmentVersionRow(AppText.get(R.string.ui_npm), versions?.npm, unavailable)
                EnvironmentVersionRow(AppText.get(R.string.ui_pnpm), versions?.pnpm, unavailable)
            }

            HorizontalDivider()
            Text(AppText.get(R.string.ui_third_party_projects_retain_their_authorship_licenses_and_trademarks), style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(onClick = {
        HermesUpdater.reset()
        onDismiss()
    }) { Text(AppText.get(R.string.ui_ok)) } })
}
