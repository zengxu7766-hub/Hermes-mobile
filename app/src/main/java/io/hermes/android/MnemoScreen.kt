package io.hermes.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import io.hermes.android.R
import io.hermes.android.runtime.BootstrapRuntime
import io.hermes.android.runtime.GuestFileManager
import io.hermes.android.runtime.MnemoInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
            whenText = if (json.isNull("when") || json.optString("when").isEmpty())
                "(时间待修正)" else json.optString("when"),
            event = json.optString("event"),
            people = json.optJSONArray("people")?.let { (0 until it.length()).map { i -> it.optString(i) } } ?: emptyList(),
            tags = json.optJSONArray("tags")?.let { (0 until it.length()).map { i -> it.optString(i) } } ?: emptyList(),
            quotes = json.optJSONArray("quotes")?.let { (0 until it.length()).map { i -> it.optString(i) } } ?: emptyList(),
            source = json.optString("source").ifEmpty { null },
            raw = raw,
        )
    }
}

private data class TaxonomyState(
    val cats: List<String>, val people: List<String>,
    val dimsBlock: String, val aliasesBlock: String,
)

/** P2：单条结构化 notice（P1 CLI 产出 {code,level,message} 到 stderr）。 */
private data class MnemoNotice(val code: String, val level: String, val message: String)

/** P2：一个已选结构条件（展示为可移除 chip，并转化为 CLI 位置 token）。 */
private data class FilterChipItem(val dim: String, val value: String) {
    val token: String get() = "$dim:$value"
    val label: String get() = "$dim:$value"
}

/** P2：维度补全候选（值 + 计数）。 */
private data class FacetItem(val value: String, val count: Int)

/** P2：从 stderr 解析 notice 行（mnemo notice: {...}）；mode 行忽略。 */
private fun parseNotices(stderr: String): List<MnemoNotice> {
    return stderr.lineSequence().mapNotNull { line ->
        val payload = line.removePrefix("mnemo notice:").trim()
        if (!payload.startsWith("{")) return@mapNotNull null
        runCatching {
            val o = org.json.JSONObject(payload)
            MnemoNotice(
                o.optString("code"),
                o.optString("level").ifEmpty { "warn" },
                o.optString("message"),
            )
        }.getOrNull()
    }.toList()
}

/** P2：从查询文本解析出 `维度:值` 结构 token（用于 chips 展示 + 传 CLI）。
 *  规则与 CLI 方案 A 一致：`|` 保留在值内表示 OR，`:` 只拆第一个。
 *  纯关键词（无冒号）不进 chips。
 */
private fun parseFilterTokens(input: String): List<FilterChipItem> {
    val out = mutableListOf<FilterChipItem>()
    input.split(Regex("\\s+")).filter { it.contains(":") }.forEach { tok ->
        val i = tok.indexOf(':')
        if (i > 0) {
            val dim = tok.substring(0, i)
            val value = tok.substring(i + 1)
            if (value.isNotBlank()) out.add(FilterChipItem(dim, value))
        }
    }
    return out
}

/** 外接记忆库页面：列表/搜索/详情/导入 + 勾选式骨架修复 + 语义检索安装卸载 + 词表页。 */
@Composable fun MnemoScreen(modifier: Modifier = Modifier, showTaxonomy: Boolean = false, onTaxonomyChange: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<MnemoEntry>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<MnemoEntry?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var dataLoaded by remember { mutableStateOf(false) } // 条目是否已按需读入内存（首次搜索时读一次）
    var health by remember { mutableStateOf<MnemoInstaller.Health?>(null) }
    var checked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var semanticOn by remember { mutableStateOf(false) }          // 用户当前选择：是否语义检索
    var semanticAvailable by remember { mutableStateOf(false) }   // 环境是否装好语义（checkSemantic 结果）
    var searchMode by remember { mutableStateOf("keyword") } // CLI 实际使用的通道（semantic/keyword）
    var busy by remember { mutableStateOf(false) }
    // 词表页开关由 MainActivity 提升，便于隐藏全局顶栏/底栏
    var confirmUninstall by remember { mutableStateOf(false) }
    // P2：结构化 notice 列表（内联渲染）、已选过滤 chips、动态分面、双空态
    var notices by remember { mutableStateOf<List<MnemoNotice>>(emptyList()) }
    var facets by remember { mutableStateOf<List<FacetItem>>(emptyList()) }
    var emptyKind by remember { mutableStateOf("idle") } // idle / filtered
    var timeChip by remember { mutableStateOf("") }        // today / week / month
    var showDimensionHelp by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }   // 高级设置展开/收起

    suspend fun checkHealth() = withContext(Dispatchers.IO) { MnemoInstaller.health(context) }

    /** P2：基于当前结果集统计各维度值出现次数，取前 12 项按 count 降序。 */
    fun buildFacets(items: List<MnemoEntry>): List<FacetItem> {
        val counter = mutableMapOf<String, Int>()
        items.forEach { e ->
            (e.tags + e.people.map { "@$it" }).forEach { t ->
                counter[t] = (counter[t] ?: 0) + 1
            }
        }
        return counter.entries.sortedByDescending { it.value }.take(12)
            .map { FacetItem(it.key, it.value) }
    }

    /**
     * P2：统一走 CLI 检索。结构条件以位置 token 传给 CLI（方案 A 无引号语义：
     * `维度:值` / `值1|值2` / `|` OR，CLI 不解析引号，仅 shell 层防管道）。
     * stderr 同时解析 `mnemo mode:` 与实际 notice（{code,level,message}）。
     */
    suspend fun load() {
        val list = withContext(Dispatchers.IO) {
            val q = query.trim()
            // U1：含冒号的「维度:值」token 必须走 CLI 位置参数才有结构过滤（--q 只做关键词相似度）。
            // 无引号语义：按空白拆 token，逐个单引号包裹防 shell 注入与 | 管道。
            val tokens = q.split(Regex("\\s+")).filter { it.isNotBlank() }
            val coordTokens = tokens.filter { it.contains(":") }
            val kwTokens = tokens.filter { !it.contains(":") }
            fun shq(t: String) = "'" + t.replace("'", "'\\''") + "'"
            val posArgs = if (coordTokens.isNotEmpty()) coordTokens.joinToString(" ") { shq(it) } else ""
            val kwText = kwTokens.joinToString(" ")
            val safe = kwText.replace("'", "'\\''")
            val sem = if (semanticOn) " --semantic" else ""
            // Kotlin 侧算日期（避免 raw string 的 $ 模板插值坑），拼成 shell 字面量
            val today = java.time.LocalDate.now()
            val dateFmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")
            val timeArgs = when (timeChip) {
                "today" -> " --from ${today.format(dateFmt)}T00:00:00 --to ${today.format(dateFmt)}T23:59:59"
                "week" -> " --from ${today.minusDays(7).format(dateFmt)}T00:00:00"
                "month" -> " --from ${today.minusDays(30).format(dateFmt)}T00:00:00"
                else -> ""
            }
            val errFile = "/tmp/mnemo-err-P2"
            val cmd = "/usr/local/bin/mnemo search $posArgs --q '$safe'$sem$timeArgs --k 200 2>$errFile"
            runCatching {
                val proc = BootstrapRuntime(context).processBuilder("/bin/sh", "-c", cmd).start()
                val out = proc.inputStream.bufferedReader().use { it.readText() }
                proc.waitFor(30, TimeUnit.SECONDS)
                val errTxt = runCatching {
                    BootstrapRuntime(context).processBuilder("/bin/sh", "-c", "cat $errFile 2>/dev/null; rm -f $errFile").start()
                        .inputStream.bufferedReader().use { it.readText() }
                }.getOrDefault("")
                searchMode = if (errTxt.contains("mode: semantic")) "semantic" else "keyword"
                val parsedNotices = parseNotices(errTxt)
                // 语义模式下坐标 token 只当文本相似度、无法精确过滤：提示切关键词引擎（追加，不被 CLI notice 覆盖）
                notices = if (semanticOn && coordTokens.isNotEmpty()) {
                    parsedNotices + MnemoNotice("SEMANTIC_COORD_HINT", "info",
                        AppText.get(R.string.mnemo_semantic_coord_hint))
                } else parsedNotices
                emptyKind = if (errTxt.contains("EMPTY_FILTERED")) "filtered" else "idle"
                val parsed = out.lineSequence().mapNotNull { line ->
                    if (line.isBlank()) null else runCatching { MnemoEntry.from(JSONObject(line), line) }.getOrNull()
                }.toList()
                // 动态分面：对当前结果按维度值计数（UI 侧基于已返回候选统计，不重查 CLI）
                facets = buildFacets(parsed)
                parsed
            }.getOrElse {
                searchMode = "keyword"
                notices = listOf(MnemoNotice("UI_ERROR", "error", it.message ?: "unknown"))
                emptyKind = "filtered"
                emptyList()
            }
        }
        entries = list
        dataLoaded = true
        loading = false
    }

    suspend fun checkSemanticOnce(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val p = BootstrapRuntime(context).processBuilder(
                "/bin/sh", "-c",
                "/root/.hermes/mnemo/venv/bin/python /root/.hermes/mnemo/mnemo.py status 2>/dev/null").start()
            val out = p.inputStream.bufferedReader().use { it.readText() }
            p.waitFor(20, TimeUnit.SECONDS)
            out.contains("\"semantic\": true") || out.contains("\"semantic\":true")
        }.getOrDefault(false)
    }

    // U2：页面返回/停留期间 guest 可能瞬时未就绪，失败静默重试一次再判未安装，避免状态标签闪错。
    suspend fun checkSemantic(): Boolean {
        if (checkSemanticOnce()) return true
        delay(400)
        return checkSemanticOnce()
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error(AppText.get(R.string.mnemo_import_read_failed))
                    val tmp = "/tmp/mnemo-import.zip"
                    val proc = BootstrapRuntime(context).processBuilder(
                        "/bin/sh", "-c", "cat > $tmp && echo __OK__").start()
                    DataOutputStream(proc.outputStream).use { it.write(bytes); it.flush() }
                    val out = proc.inputStream.bufferedReader().use { it.readText() }
                    proc.waitFor(20, TimeUnit.SECONDS)
                    if (!out.contains("__OK__")) error(AppText.get(R.string.mnemo_import_write_failed))
                    val imp = BootstrapRuntime(context).processBuilder(
                        "/bin/sh", "-c", "/usr/local/bin/mnemo import $tmp 2>&1 || /usr/local/bin/mnemo import --force $tmp 2>&1").start()
                    val impOut = imp.inputStream.bufferedReader().use { it.readText() }
                    imp.waitFor(30, TimeUnit.SECONDS)
                    impOut
                }.getOrElse { context.getString(R.string.mnemo_import_fail, it.message) }
            }
            notice = ok
            if (dataLoaded) load() // 已加载过才刷新缓存；未搜索过不读文件
        }
    }

    // SAF 导出：CLI 生成 zip 到临时路径，再把字节写到用户选中的文档位置（与导入对称）。
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    // guest 内生成 zip 后 base64 输出到 stdout，宿主解码写 SAF——避免 host/guest 的 /tmp 不同步。
                    val tmp = "/tmp/mnemo-export.zip"
                    val cmd = "/usr/local/bin/mnemo export --out $tmp >/dev/null 2>&1 && base64 -w0 $tmp"
                    val proc = BootstrapRuntime(context).processBuilder("/bin/sh", "-c", cmd).start()
                    val out = proc.inputStream.bufferedReader().use { it.readText() }
                    proc.waitFor(30, TimeUnit.SECONDS)
                    val b64 = out.trim()
                    if (b64.isEmpty() || b64.length < 100) error(AppText.get(R.string.mnemo_export_fail, b64.take(80)))
                    val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        ?: error("open output stream failed")
                    AppText.get(R.string.mnemo_export_done)
                }.getOrElse { AppText.get(R.string.mnemo_export_fail, it.message ?: "unknown") }
            }
            notice = msg
        }
    }

    LaunchedEffect(Unit) {
        health = checkHealth() // 进入页只检查，不自动修复
        semanticAvailable = checkSemantic()
        semanticOn = semanticAvailable
        // 进页不加载条目：只有用户搜索时才按需读取，避免条目多了进页就卡
    }

    // P1-6：搜索词或通道变化时走 CLI 重新检索；250ms 防抖避免逐字触发。
    LaunchedEffect(query, semanticOn) {
        if (query.isNotBlank()) {
            delay(250)
            loading = true
            load()
        } else {
            dataLoaded = false
            entries = emptyList()
        }
    }

    // CLI 已完成检索/排序/过滤，UI 直接展示，不再做内存子串过滤。
    val filtered = entries

    Box(modifier.fillMaxSize().background(UiTokens.backgroundBrush())) {
        HomeWaveBackdrop()
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(AppText.get(R.string.mnemo_title), style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { onTaxonomyChange(true) }) { Text(AppText.get(R.string.mnemo_taxonomy_open)) }
            }

            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    label = { Text(AppText.get(R.string.mnemo_search_hint)) },
                    singleLine = true, modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = { importLauncher.launch(arrayOf("application/zip")) }) {
                    Text(AppText.get(R.string.mnemo_import))
                }
                Spacer(Modifier.width(6.dp))
                Button(onClick = { exportLauncher.launch("mnemo-backup.zip") }) {
                    Text(AppText.get(R.string.mnemo_export))
                }
            }
            Spacer(Modifier.height(6.dp))
            // P2：语法糖提示（`维度:值` / `|` OR），点开展开说明；维度值补全基于词表
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = semanticOn,
                    onClick = { semanticOn = !semanticOn },
                    enabled = semanticAvailable,
                    label = { Text(AppText.get(R.string.mnemo_semantic_search)) },
                )
                Spacer(Modifier.width(6.dp))
                AssistChip(onClick = { showDimensionHelp = !showDimensionHelp },
                    label = { Text(AppText.get(R.string.mnemo_syntax_hint)) })
            }
            if (showDimensionHelp) {
                Text(AppText.get(R.string.mnemo_syntax_help), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
            // P2：时间快捷 chip（today/week/month），再点取消
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(AppText.get(R.string.mnemo_time_quick), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                listOf("today" to R.string.mnemo_time_today, "week" to R.string.mnemo_time_week,
                    "month" to R.string.mnemo_time_month).forEach { (key, label) ->
                    FilterChip(selected = timeChip == key, onClick = {
                        timeChip = if (timeChip == key) "" else key
                        if (dataLoaded) { loading = true; scope.launch { load() } }
                    }, label = { Text(AppText.get(label)) })
                    Spacer(Modifier.width(4.dp))
                }
            }
            // 高级设置：语义检索安装/卸载 + 骨架检查，默认收起
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth().clickable { showAdvanced = !showAdvanced }
                .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(AppText.get(R.string.mnemo_advanced_settings), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(if (showAdvanced) "▴" else "▾", style = MaterialTheme.typography.titleMedium)
            }
            if (showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // 语义检索卡
            AppCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(AppText.get(R.string.mnemo_semantic_title), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(if (semanticOn) AppText.get(R.string.mnemo_semantic_on) else AppText.get(R.string.mnemo_semantic_off),
                            color = if (semanticOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelLarge)
                    }
                    if (!busy) {
                        Text(AppText.get(R.string.mnemo_semantic_install_hint),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp))
                        Row(modifier = Modifier.padding(top = 8.dp)) {
                            if (!semanticOn) {
                                Button(onClick = {
                                    scope.launch {
                                        busy = true
                                        val msg = withContext(Dispatchers.IO) { installSemantic(context) }
                                        semanticAvailable = checkSemantic()
                                        semanticOn = semanticAvailable
                                        notice = msg
                                        busy = false
                                    }
                                }) { Text(AppText.get(R.string.mnemo_semantic_install)) }
                            } else {
                                OutlinedButton(onClick = { confirmUninstall = true }) {
                                    Text(AppText.get(R.string.mnemo_semantic_uninstall))
                                }
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(if (semanticOn) AppText.get(R.string.mnemo_semantic_uninstalling)
                                 else AppText.get(R.string.mnemo_semantic_installing))
                        }
                    }
                }
            }


            // 健康检查卡（勾选式）
            AppCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(AppText.get(R.string.mnemo_health_title), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            scope.launch { health = checkHealth(); checked = emptySet() }
                        }) { Text(AppText.get(R.string.mnemo_health_check)) }
                    }
                    val h = health
                    if (h == null || h.ok) {
                        Text(AppText.get(R.string.mnemo_health_ok), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary)
                    } else {
                        Text(AppText.get(R.string.mnemo_health_hint), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        h.issues.forEach { issue ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = checked.contains(issue.id),
                                    onCheckedChange = { on ->
                                        checked = if (on) checked + issue.id else checked - issue.id
                                    },
                                    enabled = issue.autoFixable,
                                    modifier = Modifier.size(36.dp),
                                )
                                Text(issue.label, style = MaterialTheme.typography.bodySmall,
                                    color = if (issue.autoFixable) MaterialTheme.colorScheme.onSurface
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f))
                                Text(
                                    if (!issue.autoFixable) AppText.get(R.string.mnemo_nofix)
                                    else when (issue.severity) {
                                        MnemoInstaller.Severity.MISSING -> AppText.get(R.string.mnemo_severity_missing)
                                        MnemoInstaller.Severity.DAMAGED -> AppText.get(R.string.mnemo_severity_damaged)
                                        else -> AppText.get(R.string.mnemo_severity_info)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Button(onClick = {
                            scope.launch {
                                if (checked.isEmpty()) {
                                    notice = context.getString(R.string.mnemo_health_no_fix)
                                } else {
                                    withContext(Dispatchers.IO) { MnemoInstaller.installSelected(context, checked) }
                                    health = checkHealth()
                                    checked = emptySet()
                                    notice = context.getString(R.string.mnemo_health_done)
                                }
                            }
                        }, enabled = checked.isNotEmpty()) {
                            Text(AppText.get(R.string.mnemo_health_repair))
                        }
                    }
                }
            }

                }
            }
            // P2：已选过滤 chips（从 query 解析 `维度:值`），点×移除后重新检索
            val chips = parseFilterTokens(query)
            if (chips.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    chips.forEach { f ->
                        FilterChip(selected = true, onClick = {
                            query = query.replace(f.token, "").replace(Regex("\\s+"), " ").trim()
                            if (dataLoaded) { loading = true; scope.launch { load() } }
                        }, label = { Text(f.label) }, trailingIcon = {
                            Text("×", fontWeight = FontWeight.Bold)
                        })
                        Spacer(Modifier.width(4.dp))
                    }
                }
            }
            // P2：notice 内联提示条（替代弹窗），含 EMPTY_FILTERED 的「移除坐标」动作
            notices.forEach { n ->
                if (n.code == "EMPTY_FILTERED") return@forEach
                Card(modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(n.message, style = MaterialTheme.typography.bodySmall,
                            color = if (n.level == "error") MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { notices = notices.filter { it !== n } }) { Text("×") }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (query.isBlank()) {
                // EMPTY_IDLE：未搜索提示
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(AppText.get(R.string.mnemo_search_prompt), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Text(AppText.get(R.string.mnemo_count_filtered, filtered.size, entries.size) +
                     " · " + AppText.get(if (searchMode == "semantic") R.string.mnemo_mode_semantic else R.string.mnemo_mode_keyword),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                when {
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    filtered.isEmpty() && emptyKind == "filtered" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(AppText.get(R.string.mnemo_empty_filtered), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = {
                                // 移除坐标：清掉所有 `维度:值` token，只留关键词重新检索
                                query = query.split(Regex("\\s+")).filter { !it.contains(":") }.joinToString(" ")
                                if (dataLoaded) { loading = true; scope.launch { load() } }
                            }) { Text(AppText.get(R.string.mnemo_remove_coords)) }
                        }
                    }
                    filtered.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(AppText.get(R.string.mnemo_no_match), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> {
                        // P2：动态分面 chips（值 + 命中数），点击把该值作为关键词加入查询
                        if (facets.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(facets) { f ->
                                    AssistChip(onClick = {
                                        query = (query + " " + f.value).trim()
                                        if (dataLoaded) { loading = true; scope.launch { load() } }
                                    }, label = { Text(f.value + " (" + f.count + ")") })
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(filtered, key = { it.id }) { e ->
                                AppCard(Modifier.fillMaxWidth().clickable { selected = e }) {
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
        }
    }

    selected?.let { e ->
        Dialog(onDismissRequest = { selected = null }) {
            Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                Column(Modifier.padding(18.dp)) {
                    Text(e.event, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text(AppText.get(R.string.mnemo_detail_time, e.whenText), style = MaterialTheme.typography.bodySmall)
                    if (e.people.isNotEmpty()) Text(AppText.get(R.string.mnemo_detail_people, e.people.joinToString("、")),
                        style = MaterialTheme.typography.bodySmall)
                    if (e.tags.isNotEmpty()) Text(AppText.get(R.string.mnemo_detail_tags, e.tags.joinToString("  ")),
                        style = MaterialTheme.typography.bodySmall)
                    e.source?.let { Text(AppText.get(R.string.mnemo_detail_source, it), style = MaterialTheme.typography.bodySmall) }
                    if (e.quotes.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text(AppText.get(R.string.mnemo_detail_quotes), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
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
                    TextButton(onClick = { selected = null }, modifier = Modifier.align(Alignment.End)) {
                        Text(AppText.get(R.string.mnemo_close))
                    }
                }
            }
        }
    }

    if (confirmUninstall) {
        AlertDialog(
            onDismissRequest = { confirmUninstall = false },
            title = { Text(AppText.get(R.string.mnemo_semantic_uninstall)) },
            text = { Text(AppText.get(R.string.mnemo_semantic_uninstall_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmUninstall = false
                    scope.launch {
                        busy = true
                        val msg = withContext(Dispatchers.IO) { uninstallSemantic(context) }
                        semanticAvailable = checkSemantic()
                        semanticOn = semanticAvailable
                        notice = msg
                        busy = false
                    }
                }) { Text(AppText.get(R.string.mnemo_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmUninstall = false }) { Text(AppText.get(R.string.mnemo_close)) } },
        )
    }

    if (showTaxonomy) {
        TaxonomyScreen(onDismiss = { onTaxonomyChange(false) }, onNotice = { notice = it })
    }

    notice?.let { msg ->
        AlertDialog(onDismissRequest = { notice = null }, title = { Text(AppText.get(R.string.mnemo_import_result)) },
            text = { Text(msg) }, confirmButton = { TextButton(onClick = { notice = null }) { Text(AppText.get(R.string.mnemo_confirm)) } })
    }
}

/** 语义检索安装：uv 装独立 python -> venv -> 清华源装依赖 -> 从 hf-mirror 下载模型并验 sha256；幂等。 */
private fun installSemantic(context: android.content.Context): String {
    // 脚本内不使用 shell 变量，全部写字面路径，避免 Kotlin raw string 的 $ 模板插值编译错误
    // 模型恢复：卸载会删 models/，重装统一从 hf-mirror 网络下载三件套并用 python 验 sha256
    val script = """
        set -e
        if [ ! -x /root/.hermes/mnemo/venv/bin/python ]; then
          if [ ! -x /root/.hermes/mnemo/runtime/cpython-3.14.9-linux-aarch64-gnu/bin/python3 ]; then
            /root/.hermes/tools/uv-0.13.5-linux-arm64/uv python install 3.14.9 --install-dir /root/.hermes/mnemo/runtime
          fi
          /root/.hermes/mnemo/runtime/cpython-3.14.9-linux-aarch64-gnu/bin/python3 -m venv /root/.hermes/mnemo/venv
          /root/.hermes/tools/uv-0.13.5-linux-arm64/uv pip install --python /root/.hermes/mnemo/venv/bin/python --index-url https://pypi.tuna.tsinghua.edu.cn/simple --link-mode=copy onnxruntime==1.32.0 tokenizers==0.22.1
        fi
        mkdir -p /root/.hermes/mnemo/models
        if [ ! -f /root/.hermes/mnemo/models/embed-int8.onnx ]; then
          curl -L --fail -o /root/.hermes/mnemo/models/embed-int8.onnx https://hf-mirror.com/Xenova/bge-small-zh-v1.5/resolve/main/onnx/model_int8.onnx
          curl -L --fail -o /root/.hermes/mnemo/models/tokenizer.json https://hf-mirror.com/Xenova/bge-small-zh-v1.5/resolve/main/tokenizer.json
          curl -L --fail -o /root/.hermes/mnemo/models/config.json https://hf-mirror.com/Xenova/bge-small-zh-v1.5/resolve/main/config.json
          printf '%s  %s\n' b9837c19ce154ff0726d398ee77abbc03a7faf0476c6f93016c84e531be7ebb5 /root/.hermes/mnemo/models/embed-int8.onnx 48cea5d44424912a6fd1ea647bf4fe50b55ab8b1e5879c3275f80e339e8fae26 /root/.hermes/mnemo/models/tokenizer.json d4193ead3a810fd694fa8a31d7fc72fbaebc0668b603e398734bf2f6538ff42f /root/.hermes/mnemo/models/config.json > /tmp/mnemo-sha256.txt
          cd /root/.hermes/mnemo/models && sha256sum -c /tmp/mnemo-sha256.txt
        fi
        /root/.hermes/mnemo/venv/bin/python /root/.hermes/mnemo/mnemo.py status
    """.trimIndent()
    return runShell(context, script, "mnemo_semantic_install_done")
}

/** 语义检索卸载：只删 mnemo 自己的 runtime/venv/models，绝不碰 Hermes。 */
private fun uninstallSemantic(context: android.content.Context): String {
    val script = """
        rm -rf /root/.hermes/mnemo/runtime /root/.hermes/mnemo/venv /root/.hermes/mnemo/models
        echo DONE
    """.trimIndent()
    return runShell(context, script, "mnemo_semantic_uninstall_done", successMark = "DONE")
}

private fun runShell(
    context: android.content.Context, script: String,
    okResKey: String, successMark: String = "\"semantic\": true",
): String {
    return try {
        val p = BootstrapRuntime(context).processBuilder("/bin/sh", "-c", script).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }
        val err = p.errorStream.bufferedReader().use { it.readText() }
        p.waitFor(300, TimeUnit.SECONDS)
        if (out.contains(successMark.replace(" ", "")) || out.replace(" ", "").contains(successMark.replace(" ", "")) ||
            out.contains(successMark)) {
            context.getString(when (okResKey) {
                "mnemo_semantic_install_done" -> R.string.mnemo_semantic_install_done
                else -> R.string.mnemo_semantic_uninstall_done
            })
        } else {
            // 只取最后几行里最有价值的报错，避免整段安装日志塞进弹窗
            val lines = (err + "\n" + out).lineSequence().map { it.trim() }
                .filter { it.isNotBlank() && !it.startsWith("Downloading") && !it.startsWith("Downloaded") }
                .toList()
            val brief = lines.takeLast(3).joinToString(" / ").take(160)
            context.getString(R.string.mnemo_semantic_fail, brief.ifBlank { AppText.get(R.string.mnemo_unknown_error) })
        }
    } catch (e: Exception) {
        context.getString(R.string.mnemo_semantic_fail, e.message ?: "unknown")
    }
}

/**
 * 词表页：分类（单选语义，这里只维护列表）/人物（多选）两分区。
 * taxonomy.yml 形如：
 *   cats:
 *     - 决定
 *     # - 停用过的分类
 *   people:
 *     - 张三
 * 删除词条 = 停用（改成注释行），不抹除已记录条目。
 */
@Composable
private fun TaxonomyScreen(onDismiss: () -> Unit, onNotice: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cats by remember { mutableStateOf<List<String>>(emptyList()) }
    var people by remember { mutableStateOf<List<String>>(emptyList()) }
    var tState by remember { mutableStateOf(TaxonomyState(emptyList(), emptyList(), "", "")) }
    var catInput by remember { mutableStateOf("") }
    var peopleInput by remember { mutableStateOf("") }
    var confirmDisable by remember { mutableStateOf<String?>(null) }
    // P3：别名编辑 / 用量统计 / 词表导入导出
    var aliasCanonical by remember { mutableStateOf("") }
    var aliasValue by remember { mutableStateOf("") }
    var usage by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    fun parseYaml(text: String): TaxonomyState {
        var section = ""
        val cs = mutableListOf<String>()
        val ps = mutableListOf<String>()
        val dims = mutableListOf<String>()
        val aliases = mutableListOf<String>()
        var inDims = false
        var inAliases = false
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("cats:") -> { section = "cats"; inDims = false; inAliases = false }
                trimmed.startsWith("people:") -> { section = "people"; inDims = false; inAliases = false }
                trimmed.startsWith("dims:") -> { section = ""; inDims = true; inAliases = false; dims.add(line) }
                trimmed.startsWith("aliases:") -> { section = ""; inDims = false; inAliases = true; aliases.add(line) }
                inDims -> dims.add(line)              // 原样保留 dims 块（含缩进/注释）
                inAliases -> aliases.add(line)        // 原样保留 aliases 块
                trimmed.startsWith("- ") -> {
                    val v = trimmed.removePrefix("- ").trim()
                    if (v.isNotBlank()) (if (section == "cats") cs else if (section == "people") ps else mutableListOf()).add(v)
                }
            }
        }
        return TaxonomyState(cs, ps, dims.joinToString("\n"), aliases.joinToString("\n"))
    }

    fun renderYaml(c: List<String>, p: List<String>): String {
        // v3：schema_version 必须有，否则 mnemo.py 判定词表损坏降级（P1 契约）
        val sb = StringBuilder("# mnemo 词表 v3。删除本文件 = 不启用词表，记录不受限制\n")
        sb.append("schema_version: 3\n")
        sb.append("cats:\n")
        c.forEach { sb.append("  - ").append(it).append("\n") }
        sb.append("people:\n")
        p.forEach { sb.append("  - ").append(it).append("\n") }
        if (tState.dimsBlock.isNotBlank()) sb.append(tState.dimsBlock).append("\n")
        if (tState.aliasesBlock.isNotBlank()) sb.append(tState.aliasesBlock).append("\n")
        return sb.toString()
    }

    suspend fun loadTaxonomy() = withContext(Dispatchers.IO) {
        val r = GuestFileManager.read(context, "/root/.hermes/mnemo/taxonomy.yml")
        if (r.ok) parseYaml(r.output) else TaxonomyState(emptyList(), emptyList(), "", "")
    }

    val aliasExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/yaml")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = renderYaml(cats, people).toByteArray(Charsets.UTF_8)
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        ?: error("open output failed")
                    AppText.get(R.string.mnemo_taxonomy_export_done)
                }.getOrElse { AppText.get(R.string.mnemo_taxonomy_io_fail, it.message ?: "unknown") }
            }
            onNotice(msg)
        }
    }
    val aliasImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?.toString(Charsets.UTF_8) ?: error("read failed")
                    if (!text.contains("schema_version: 3")) error(AppText.get(R.string.mnemo_taxonomy_bad_v3))
                    val t = parseYaml(text)
                    val tmp = "/tmp/mnemo-taxonomy-import.yml"
                    val proc = BootstrapRuntime(context).processBuilder("/bin/sh", "-c", "cat > $tmp && echo OK").start()
                    DataOutputStream(proc.outputStream).use { it.write(text.toByteArray(Charsets.UTF_8)); it.flush() }
                    proc.inputStream.bufferedReader().use { it.readText() }
                    proc.waitFor(20, TimeUnit.SECONDS)
                    val mv = BootstrapRuntime(context).processBuilder(
                        "/bin/sh", "-c", "mv $tmp /root/.hermes/mnemo/taxonomy.yml && echo OK").start()
                    val ok = mv.inputStream.bufferedReader().use { it.readText() }
                    mv.waitFor(20, TimeUnit.SECONDS)
                    if (!ok.contains("OK")) error("move failed")
                    cats = t.cats; people = t.people; tState = t
                    AppText.get(R.string.mnemo_taxonomy_import_done)
                }.getOrElse { AppText.get(R.string.mnemo_taxonomy_io_fail, it.message ?: "unknown") }
            }
            onNotice(msg)
        }
    }

    /** P3：解析 aliases 原文块为 canonical -> aliases 列表。 */
    fun parseAliases(block: String): MutableMap<String, MutableList<String>> {
        val out = linkedMapOf<String, MutableList<String>>()
        block.lineSequence().forEach { line ->
            val t = line.trim()
            if (t == "aliases:") return@forEach
            val i = t.indexOf(':')
            if (i <= 0) return@forEach
            val k = t.substring(0, i).trim()
            val v = t.substring(i + 1).trim().trim('[', ']')
            if (k.isNotBlank()) out[k] = v.split(',').map { it.trim().trim('\'', '"') }
                .filter { it.isNotBlank() }.toMutableList()
        }
        return out
    }

    /** P3：把 canonical -> aliases 写回 aliasesBlock。 */
    fun writeAliasesBlock(map: Map<String, List<String>>): String {
        val sb = StringBuilder("aliases:\n")
        map.forEach { (k, vals) -> sb.append("  ").append(k).append(": [").append(vals.joinToString(", ")).append("]\n") }
        return sb.toString().trimEnd()
    }

    /** P3：只读扫描 events.jsonl，统计 cat/people/维度值使用次数（降序前 20）。 */
    suspend fun loadUsage() = withContext(Dispatchers.IO) {
        runCatching {
            val r = GuestFileManager.read(context, "/root/.hermes/mnemo/events.jsonl")
            if (!r.ok) return@withContext emptyList()
            val c = mutableMapOf<String, Int>()
            r.output.lineSequence().filter { it.isNotBlank() }.forEach { line ->
                runCatching {
                    val o = org.json.JSONObject(line)
                    o.optJSONArray("tags")?.let { arr ->
                        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.forEach { c[it] = (c[it] ?: 0) + 1 }
                    }
                    o.optJSONArray("people")?.let { arr ->
                        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.forEach { c["@" + it] = (c["@" + it] ?: 0) + 1 }
                    }
                }
            }
            c.entries.sortedByDescending { it.value }.take(20).map { it.key to it.value }
        }.getOrDefault(emptyList())
    }

    suspend fun saveTaxonomy(c: List<String>, p: List<String>): String = withContext(Dispatchers.IO) {
        try {
            val tmp = "/tmp/mnemo-taxonomy.yml"
            val data = renderYaml(c, p).toByteArray(Charsets.UTF_8)
            val proc = BootstrapRuntime(context).processBuilder("/bin/sh", "-c", "cat > $tmp && echo OK").start()
            DataOutputStream(proc.outputStream).use { it.write(data); it.flush() }
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor(20, TimeUnit.SECONDS)
            if (!out.contains("OK")) return@withContext context.getString(R.string.mnemo_taxonomy_save_fail, "write tmp failed")
            val mv = BootstrapRuntime(context).processBuilder(
                "/bin/sh", "-c", "mv $tmp /root/.hermes/mnemo/taxonomy.yml && echo OK").start()
            val out2 = mv.inputStream.bufferedReader().use { it.readText() }
            mv.waitFor(20, TimeUnit.SECONDS)
            if (out2.contains("OK")) context.getString(R.string.mnemo_taxonomy_saved)
            else context.getString(R.string.mnemo_taxonomy_save_fail, "move failed")
        } catch (e: Exception) {
            context.getString(R.string.mnemo_taxonomy_save_fail, e.message ?: "unknown")
        }
    }

    LaunchedEffect(Unit) {
        val t = loadTaxonomy()
        cats = t.cats
        people = t.people
        tState = t
        usage = loadUsage()
    }

    Box(Modifier.fillMaxSize().background(UiTokens.backgroundBrush())) {
        Column(Modifier.fillMaxSize()) {
            // 顶部栏：返回 + 标题 + 管理词库（占位动作，与效果图一致）
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) { Text("←", style = MaterialTheme.typography.titleLarge) }
                Text(AppText.get(R.string.mnemo_taxonomy_title), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                TextButton(onClick = { onNotice(AppText.get(R.string.mnemo_taxonomy_manage_hint)) }) {
                    Text(AppText.get(R.string.mnemo_taxonomy_manage))
                }
            }
            Text(AppText.get(R.string.mnemo_taxonomy_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 18.dp))
            Column(Modifier.fillMaxSize().weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {

                Spacer(Modifier.height(12.dp))
                AppCard(Modifier.fillMaxWidth()) {
                  Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
                    Text(AppText.get(R.string.mnemo_taxonomy_cats), style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold)
                    if (cats.isEmpty()) Text(AppText.get(R.string.mnemo_taxonomy_empty),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    cats.forEach { c ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("cat:" + c, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Switch(checked = true, onCheckedChange = { if (!it) confirmDisable = c })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        OutlinedTextField(value = catInput, onValueChange = { catInput = it }, singleLine = true,
                            label = { Text(AppText.get(R.string.mnemo_taxonomy_input_hint)) },
                            modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(6.dp))
                        TextButton(onClick = {
                            val v = catInput.trim()
                            if (v.isNotBlank() && v !in cats) {
                                val next = cats + v
                                cats = next; catInput = ""
                                tState = tState.copy(cats = next); scope.launch { onNotice(saveTaxonomy(next, people)) }
                            }
                        }) { Text(AppText.get(R.string.mnemo_taxonomy_add_cat)) }
                    }
                  }
                }

                AppCard(Modifier.fillMaxWidth()) {
                  Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
                    Text(AppText.get(R.string.mnemo_taxonomy_people), style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold)
                    if (people.isEmpty()) Text(AppText.get(R.string.mnemo_taxonomy_empty),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    people.forEach { p ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(p, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Switch(checked = true, onCheckedChange = { if (!it) confirmDisable = p })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        OutlinedTextField(value = peopleInput, onValueChange = { peopleInput = it }, singleLine = true,
                            label = { Text(AppText.get(R.string.mnemo_taxonomy_input_hint)) },
                            modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(6.dp))
                        TextButton(onClick = {
                            val v = peopleInput.trim()
                            if (v.isNotBlank() && v !in people) {
                                val next = people + v
                                people = next; peopleInput = ""
                                tState = tState.copy(people = next); scope.launch { onNotice(saveTaxonomy(cats, next)) }
                            }
                        }) { Text(AppText.get(R.string.mnemo_taxonomy_add_person)) }
                    }
                  }
                }

                Spacer(Modifier.height(12.dp))
                // P3-1：别名分区（canonical -> alias 精确映射，只写词表不动历史事件）
                AppCard(Modifier.fillMaxWidth()) {
                  Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
                    Text(AppText.get(R.string.mnemo_taxonomy_aliases), style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold)
                    val amap = parseAliases(tState.aliasesBlock)
                    if (amap.isEmpty()) {
                        Text(AppText.get(R.string.mnemo_taxonomy_alias_empty), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        amap.forEach { (canonical, aliases) ->
                            Text(canonical + " ← " + aliases.joinToString("、"),
                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        OutlinedTextField(value = aliasCanonical, onValueChange = { aliasCanonical = it }, singleLine = true,
                            label = { Text(AppText.get(R.string.mnemo_taxonomy_alias_canonical)) },
                            modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(6.dp))
                        OutlinedTextField(value = aliasValue, onValueChange = { aliasValue = it }, singleLine = true,
                            label = { Text(AppText.get(R.string.mnemo_taxonomy_alias_value)) },
                            modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(6.dp))
                        TextButton(onClick = {
                            val c = aliasCanonical.trim()
                            val a = aliasValue.trim()
                            if (c.isNotBlank() && a.isNotBlank()) {
                                val next = parseAliases(tState.aliasesBlock)
                                val list = next.getOrPut(c) { mutableListOf() }
                                if (a !in list) list.add(a)
                                tState = tState.copy(aliasesBlock = writeAliasesBlock(next))
                                aliasCanonical = ""; aliasValue = ""
                                scope.launch { onNotice(saveTaxonomy(cats, people)) }
                            }
                        }) { Text(AppText.get(R.string.mnemo_taxonomy_alias_add)) }
                    }
                  }
                }

                Spacer(Modifier.height(12.dp))
                // P3-2：用量统计（只读扫描，标注未使用值）
                AppCard(Modifier.fillMaxWidth()) {
                  Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
                    Text(AppText.get(R.string.mnemo_taxonomy_usage), style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold)
                    if (usage.isEmpty()) {
                        Text(AppText.get(R.string.mnemo_taxonomy_usage_empty), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            usage.take(12).forEach { (k, n) ->
                                Text("$k  ($n)", style = MaterialTheme.typography.bodySmall,
                                    color = if (k in cats || k.removePrefix("@") in people) MaterialTheme.colorScheme.onSurface
                                            else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                  }
                }

                Spacer(Modifier.height(12.dp))
                // P3-3：词表跨设备导入导出（独立 yaml，与备份 zip 区分）
                Row {
                    Button(onClick = { aliasExportLauncher.launch("mnemo-taxonomy.yml") }) {
                        Text(AppText.get(R.string.mnemo_taxonomy_export))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { aliasImportLauncher.launch(arrayOf("text/yaml", "application/octet-stream", "*/*")) }) {
                        Text(AppText.get(R.string.mnemo_taxonomy_import))
                    }
                }

            } // scroll column
            // 底部固定栏
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
                .navigationBarsPadding().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    // 重置为默认：清空用户自定义 cats/people/aliases，恢复空 cats/people
                    cats = emptyList(); people = emptyList()
                    tState = TaxonomyState(emptyList(), emptyList(), tState.dimsBlock, "")
                    scope.launch { onNotice(saveTaxonomy(emptyList(), emptyList())) }
                }, modifier = Modifier.weight(1f)) { Text(AppText.get(R.string.mnemo_taxonomy_reset)) }
                Button(onClick = onDismiss, modifier = Modifier.weight(1.5f)) { Text(AppText.get(R.string.mnemo_taxonomy_done)) }
            }
        } // Box
    }

    confirmDisable?.let { name ->
        AlertDialog(
            onDismissRequest = { confirmDisable = null },
            text = { Text(AppText.get(R.string.mnemo_taxonomy_disable_confirm, name)) },
            confirmButton = {
                TextButton(onClick = {
                    val nextCats = cats.filter { it != name }
                    val nextPeople = people.filter { it != name }
                    cats = nextCats
                    people = nextPeople
                    confirmDisable = null
                    tState = tState.copy(cats = nextCats, people = nextPeople); scope.launch { onNotice(saveTaxonomy(nextCats, nextPeople)) }
                }) { Text(AppText.get(R.string.mnemo_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmDisable = null }) { Text(AppText.get(R.string.mnemo_close)) } },
        )
    }
}
