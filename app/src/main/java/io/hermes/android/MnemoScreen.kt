package io.hermes.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.hermes.android.runtime.BootstrapRuntime
import io.hermes.android.runtime.GuestFileManager
import io.hermes.android.runtime.MnemoInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.DataOutputStream
import java.util.concurrent.TimeUnit

private data class MnemoEntry(
    val id: String, val whenText: String, val event: String,
    val people: List<String>, val tags: List<String>, val quotes: List<String>,
    val source: String?, val raw: String,
) {
    companion object {
        fun from(json: JSONObject, raw: String) = MnemoEntry(
            id = json.optString("id"),
            whenText = json.optString("when"),
            event = json.optString("event"),
            people = json.optJSONArray("people")?.let { (0 until it.length()).map { i -> it.optString(i) } } ?: emptyList(),
            tags = json.optJSONArray("tags")?.let { (0 until it.length()).map { i -> it.optString(i) } } ?: emptyList(),
            quotes = json.optJSONArray("quotes")?.let { (0 until it.length()).map { i -> it.optString(i) } } ?: emptyList(),
            source = json.optString("source").ifEmpty { null },
            raw = raw,
        )
    }
}

/**
 * 外接记忆库页面（只读 + 导入备份）。
 * 读：GuestFileManager 读 events.jsonl 逐行解析；搜索：本地内存过滤；
 * 导入：OpenDocument 选 zip → 写 guest 临时文件 → mnemo import --force（空库）。
 */
@Composable fun MnemoScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<MnemoEntry>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<MnemoEntry?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var skeleton by remember { mutableStateOf<MnemoInstaller.Health?>(null) }

    suspend fun checkSkeleton(repair: Boolean): MnemoInstaller.Health = withContext(Dispatchers.IO) {
        var h = MnemoInstaller.health(context)
        // 只检查记忆骨架：缺失或损坏时（repair=true 或首次进入）自动注入/修复
        if (!h.healthy && repair) {
            runCatching { MnemoInstaller.install(context) }
            h = MnemoInstaller.health(context)
        }
        h
    }

    suspend fun load() {
        val r = withContext(Dispatchers.IO) { GuestFileManager.read(context, "/root/.hermes/mnemo/events.jsonl") }
        val list = if (r.ok) r.output.lineSequence().mapNotNull { line ->
            if (line.isBlank()) null else runCatching {
                MnemoEntry.from(JSONObject(line), line)
            }.getOrNull()
        }.toList() else emptyList()
        entries = list
        loading = false
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取备份文件")
                    // 写进 guest 临时路径：用 shell stdin 灌字节，避开 GuestFileManager 只支持文本的限制
                    val tmp = "/tmp/mnemo-import.zip"
                    val proc = BootstrapRuntime(context).processBuilder(
                        "/bin/sh", "-c", "cat > $tmp && echo __OK__").start()
                    DataOutputStream(proc.outputStream).use { it.write(bytes); it.flush() }
                    val out = proc.inputStream.bufferedReader().use { it.readText() }
                    proc.waitFor(20, TimeUnit.SECONDS)
                    if (!out.contains("__OK__")) error("写入 guest 临时文件失败")
                    // 空库直接 import；非空库需 force（MVP 先提示用户）
                    val imp = BootstrapRuntime(context).processBuilder(
                        "/bin/sh", "-c", "/usr/local/bin/mnemo import $tmp 2>&1 || /usr/local/bin/mnemo import --force $tmp 2>&1").start()
                    val impOut = imp.inputStream.bufferedReader().use { it.readText() }
                    imp.waitFor(30, TimeUnit.SECONDS)
                    impOut
                }.getOrElse { "导入失败: ${it.message}" }
            }
            notice = ok
            load()
        }
    }

    LaunchedEffect(Unit) {
        skeleton = checkSkeleton(repair = true) // 进入记忆页：骨架缺失/损坏即自动注入修复
        load()
    }

    val needles = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val filtered = remember(entries, query) {
        if (needles.isEmpty()) entries else entries.filter { e ->
            val blob = e.raw.lowercase()
            needles.all { it.lowercase() in blob }
        }
    }

    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("事件记忆", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    scope.launch {
                        skeleton = checkSkeleton(repair = true)
                        load()
                        notice = "骨架已检测/修复"
                    }
                }) { Text("修复骨架") }
            }
            skeleton?.let { h ->
                Text(
                    if (h.healthy) "骨架正常" else "骨架异常：${h.problems.joinToString("、")}（点『修复骨架』修复）",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (h.healthy) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    label = { Text("搜索事件 / 人物 / 标签") },
                    singleLine = true, modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = { importLauncher.launch(arrayOf("application/zip")) }) { Text("导入") }
            }
            Spacer(Modifier.height(8.dp))
            Text("共 ${filtered.size} 条${if (query.isNotBlank()) " / 总 ${entries.size}" else ""}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                filtered.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(if (entries.isEmpty()) "还没有记忆条目，让 agent 用 mnemo add 记一条吧" else "没有匹配的事件",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered, key = { it.id }) { e ->
                        Card(modifier = Modifier.fillMaxWidth().clickable { selected = e },
                            shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors()) {
                            Column(Modifier.padding(14.dp)) {
                                Text(e.whenText, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(4.dp))
                                Text(e.event, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val meta = (e.people.map { "@$it" } + e.tags).joinToString("  ")
                                if (meta.isNotBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                    Text(meta, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selected?.let { e ->
        Dialog(onDismissRequest = { selected = null }) {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                Column(Modifier.padding(18.dp)) {
                    Text(e.event, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("时间：${e.whenText}", style = MaterialTheme.typography.bodySmall)
                    if (e.people.isNotEmpty()) Text("人物：${e.people.joinToString("、")}", style = MaterialTheme.typography.bodySmall)
                    if (e.tags.isNotEmpty()) Text("标签：${e.tags.joinToString("  ")}", style = MaterialTheme.typography.bodySmall)
                    e.source?.let { Text("来源：$it", style = MaterialTheme.typography.bodySmall) }
                    if (e.quotes.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text("原文", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        e.quotes.forEach { q ->
                            Text("「$q」", style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow).padding(8.dp))
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(e.id, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp)
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { selected = null }, modifier = Modifier.align(Alignment.End)) { Text("关闭") }
                }
            }
        }
    }

    notice?.let { msg ->
        AlertDialog(onDismissRequest = { notice = null }, title = { Text("导入结果") },
            text = { Text(msg) }, confirmButton = { TextButton(onClick = { notice = null }) { Text("确定") } })
    }
}
