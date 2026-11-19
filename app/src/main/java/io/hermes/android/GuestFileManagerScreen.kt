package io.hermes.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.hermes.android.runtime.GuestFileManager
import io.hermes.android.runtime.HermesGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 沙箱文件管理器：浏览 guest Ubuntu 内文件，点击文本文件查看/编辑。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable internal fun GuestFileManagerScreen(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var dir by remember { mutableStateOf("/root") }
    var entries by remember { mutableStateOf<List<GuestFileManager.Entry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    // 编辑器状态
    var editing by remember { mutableStateOf<GuestFileManager.Entry?>(null) }
    var text by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var editError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(dir, attempt) {
        loading = true; error = null
        val r = withContext(Dispatchers.IO) { GuestFileManager.list(context, dir) }
        entries = GuestFileManager.parseListing(r.output, dir)
        error = if (r.ok) null else r.output.ifEmpty { AppText.get(R.string.filemgr_error) }
        loading = false
    }

    if (editing != null) {
        val entry = editing!!
        // 全屏编辑器：顶部文件名 + 保存/返回，TextField 占满剩余空间
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = { editing = null }) {
                            Icon(painterResource(R.drawable.ic_back), AppText.get(R.string.ui_go_back))
                        }
                    },
                    actions = {
                        TextButton(onClick = {
                            saving = true; editError = null
                            kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                                val r = GuestFileManager.write(context, entry.path, text)
                                withContext(Dispatchers.Main) {
                                    saving = false
                                    if (r.ok) { editing = null; attempt++ }
                                    else editError = r.output.ifEmpty { AppText.get(R.string.filemgr_save_failed) }
                                }
                            }
                        }, enabled = !saving) {
                            Text(AppText.get(if (saving) R.string.filemgr_saving else R.string.filemgr_save))
                        }
                    },
                )
            }
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(
                    text, { text = it }, modifier = Modifier.fillMaxSize().weight(1f),
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace),
                    label = { Text(AppText.get(R.string.filemgr_content)) },
                )
                editError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }
        return
    }

    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (dir != "/") dir = dir.substringBeforeLast('/').ifEmpty { "/" } }) {
                Icon(painterResource(R.drawable.ic_back), AppText.get(R.string.filemgr_up))
            }
            Column(Modifier.weight(1f)) {
                Text(AppText.get(R.string.filemgr_title), style = MaterialTheme.typography.titleMedium)
                Text(dir, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { attempt++ }, enabled = !loading) {
                Icon(painterResource(R.drawable.ic_restart), AppText.get(R.string.filemgr_refresh))
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp),
            contentPadding = PaddingValues(bottom = 12.dp)) {
            items(entries, key = { it.path }) { e ->
                Row(Modifier.fillMaxWidth().clickable {
                    if (e.isDir) dir = e.path
                    else {
                        kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                            val r = GuestFileManager.read(context, e.path)
                            withContext(Dispatchers.Main) {
                                text = r.output
                                editError = if (r.ok) null else AppText.get(R.string.filemgr_read_failed)
                                editing = e
                            }
                        }
                    }
                }.padding(horizontal = 10.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(painterResource(if (e.isDir) R.drawable.ic_document else R.drawable.ic_terminal), null,
                        Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text(e.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!e.isDir) Text("${e.size} B", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}
