package io.hermes.android

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.hermes.android.runtime.GuestFileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 独立全屏文件编辑器 Activity：脱离文件管理器父级顶栏，避免标题重叠；imePadding 适配输入法。 */
class FileEditorActivity : LocalizedActivity() {
    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_NAME = "name"
        fun open(context: Context, path: String, name: String) {
            context.startActivity(Intent(context, FileEditorActivity::class.java)
                .putExtra(EXTRA_PATH, path).putExtra(EXTRA_NAME, name))
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH).orEmpty()
        val name = intent.getStringExtra(EXTRA_NAME) ?: path.substringAfterLast('/')
        setContent {
            ManagerTheme {
                val context = LocalContext.current
                var text by remember { mutableStateOf("") }
                var loading by remember { mutableStateOf(true) }
                var saving by remember { mutableStateOf(false) }
                var status by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()

                LaunchedEffect(path) {
                    val r = withContext(Dispatchers.IO) { GuestFileManager.read(context, path) }
                    text = r.output
                    status = if (r.ok) "" else (r.output.ifEmpty { AppText.get(R.string.filemgr_read_failed) })
                    loading = false
                }

                Scaffold(
                    modifier = Modifier.imePadding(),
                    topBar = {
                        TopAppBar(
                            title = { Text(name, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(painterResource(R.drawable.ic_back), AppText.get(R.string.ui_go_back))
                                }
                            },
                            actions = {
                                TextButton(onClick = {
                                    saving = true; status = ""
                                    scope.launch {
                                        val r = withContext(Dispatchers.IO) { GuestFileManager.write(context, path, text) }
                                        saving = false
                                        status = if (r.ok) AppText.get(R.string.filemgr_saved) else (r.output.ifEmpty { AppText.get(R.string.filemgr_save_failed) })
                                    }
                                }, enabled = !saving && !loading) {
                                    Text(AppText.get(if (saving) R.string.filemgr_saving else R.string.filemgr_save))
                                }
                            },
                        )
                    }
                ) { pad ->
                    if (loading) {
                        Box(Modifier.fillMaxSize().padding(pad), contentAlignment = androidx.compose.ui.Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        Column(Modifier.fillMaxSize().padding(pad).padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 14.dp)) {
                            TextField(
                                text, { text = it }, modifier = Modifier.fillMaxSize().weight(1f),
                                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace),
                            )
                            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall,
                                color = if (status == AppText.get(R.string.filemgr_saved)) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}
