package io.hermes.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.hermes.android.runtime.GuestFileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 独立全屏通用文本编辑器。打开 .env/.yaml/.json/.log/.sh/.txt 等任意文本文件。
 * 组件级实现，对所有文件生效；标题/行数/编码均来自当前文件，不硬编码示例内容。
 * 布局：自定义导航栏 + 圆角编辑卡片（行号列 + 语法高亮 + 当前行） + 底部操作栏 + 安全区。
 */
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
                FileEditorScreen(path = path, name = name, onClose = { finish() })
            }
        }
    }
}

/** 编辑器支持的类型（决定高亮规则与格式化是否可用）。 */
private enum class FileKind { ENV, YAML, JSON, SHELL, LOG, PLAIN }

private fun fileKind(name: String): FileKind = when (name.substringAfterLast('.').lowercase()) {
    "env" -> FileKind.ENV
    "yaml", "yml" -> FileKind.YAML
    "json" -> FileKind.JSON
    "sh", "bash", "zsh" -> FileKind.SHELL
    "log" -> FileKind.LOG
    else -> FileKind.PLAIN
}

/** 语法高亮：按类型对单行着色。规则简单、稳定，不引入第三方库。 */
private fun highlightLine(line: String, kind: FileKind): AnnotatedString = buildAnnotatedString {
    val commentColor = UiTokens.Syntax.COMMENT
    val keyColor = UiTokens.Syntax.KEYWORD
    val stringColor = UiTokens.Syntax.STRING
    val numberColor = UiTokens.Syntax.NUMBER
    when (kind) {
        FileKind.ENV, FileKind.SHELL -> {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("#")) {
                withStyle(SpanStyle(color = commentColor)) { append(line) }
            } else {
                val eq = line.indexOf('=')
                if (eq >= 0) {
                    withStyle(SpanStyle(color = keyColor)) { append(line.substring(0, eq + 1)) }
                    withStyle(SpanStyle(color = stringColor)) { append(line.substring(eq + 1)) }
                } else append(line)
            }
        }
        FileKind.YAML -> {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("#")) withStyle(SpanStyle(color = commentColor)) { append(line) }
            else {
                val colon = line.indexOf(':')
                if (colon >= 0) {
                    withStyle(SpanStyle(color = keyColor)) { append(line.substring(0, colon + 1)) }
                    append(line.substring(colon + 1))
                } else append(line)
            }
        }
        FileKind.JSON -> {
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("\"") && trimmed.contains(":") -> {
                    val q2 = line.indexOf('"', 1)
                    if (q2 > 0) {
                        withStyle(SpanStyle(color = keyColor)) { append(line.substring(0, q2 + 1)) }
                        append(line.substring(q2 + 1))
                    } else append(line)
                }
                trimmed.matches(Regex(".*\\d[,\\s}\\]]?.*")) && !trimmed.startsWith("\"") ->
                    withStyle(SpanStyle(color = numberColor)) { append(line) }
                else -> append(line)
            }
        }
        FileKind.LOG -> {
            val error = line.contains("ERROR", true) || line.contains("FATAL", true)
            val warn = line.contains("WARN", true)
            val color = if (error) UiTokens.Semantic.ERROR else if (warn) UiTokens.Semantic.SYNTAX_ORANGE_1 else UiTokens.Semantic.TEXT_PRIMARY
            withStyle(SpanStyle(color = color)) { append(line) }
        }
        FileKind.PLAIN -> append(line)
    }
}

/** 对全文逐行着色：用 AnnotatedString.Builder 拼接，保留换行，保证与输入层对齐。 */
private fun highlightText(text: String, kind: FileKind): AnnotatedString {
    val builder = AnnotatedString.Builder()
    val lines = text.split('\n', ignoreCase = false)
    lines.forEachIndexed { idx, line ->
        builder.append(highlightLine(line, kind))
        if (idx != lines.lastIndex) builder.append('\n')
    }
    return builder.toAnnotatedString()
}

/** 格式化：只处理格式，绝不改动 = 右侧的值；无对应规则的按纯文本原样返回。 */
private fun formatText(text: String, kind: FileKind): String = when (kind) {
    FileKind.ENV -> text.lines().joinToString("\n") { line ->
        val trimmed = line.trimStart()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
            // 保留分隔线注释与空行原样
            line.trimEnd()
        } else {
            val eq = line.indexOf('=')
            if (eq < 0) line.trimEnd()
            else {
                val key = line.substring(0, eq).trim().uppercase()
                val value = line.substring(eq + 1).trimEnd()
                "$key=$value"
            }
        }
    }
    FileKind.YAML, FileKind.JSON, FileKind.SHELL, FileKind.LOG, FileKind.PLAIN -> text
}

@Composable
private fun FileEditorScreen(path: String, name: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val kind = remember(name) { fileKind(name) }
    val canFormat = kind == FileKind.ENV

    var textField by remember { mutableStateOf(TextFieldValue("")) }
    var original by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }
    var showMore by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var showBackConfirm by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var toast by remember { mutableStateOf<String?>(null) }

    val undoStack = remember { mutableStateListOf<String>() }
    val redoStack = remember { mutableStateListOf<String>() }
    val dirty = original != null && textField.text != original

    LaunchedEffect(path) {
        val r = withContext(Dispatchers.IO) { GuestFileManager.read(context, path) }
        textField = TextFieldValue(annotatedString = highlightText(r.output, kind))
        original = if (r.ok) r.output else null
        statusMessage = if (r.ok) "" else (r.output.ifEmpty { AppText.get(R.string.filemgr_read_failed) })
        loading = false
    }

    // 统一入口：设置纯文本时重新生成语法高亮，尽量保留原选区。
    fun setTextWithHighlight(value: String, selection: androidx.compose.ui.text.TextRange? = null) {
        val sel = selection ?: androidx.compose.ui.text.TextRange(
            textField.selection.start.coerceAtMost(value.length),
            textField.selection.end.coerceAtMost(value.length))
        textField = TextFieldValue(annotatedString = highlightText(value, kind), selection = sel)
    }

    // 输入变更：把旧文本压入撤销栈（简单版：每次变更记一次）
    fun applyChange(newText: String) {
        if (newText != textField.text) {
            undoStack.add(textField.text)
            redoStack.clear()
        }
        setTextWithHighlight(newText)
    }

    fun save() {
        if (saving || !dirty) return
        saving = true; statusMessage = ""
        scope.launch {
            val r = withContext(Dispatchers.IO) { GuestFileManager.write(context, path, textField.text) }
            saving = false
            if (r.ok) {
                original = textField.text
                toast = AppText.get(R.string.filemgr_saved)
            } else {
                statusMessage = r.output.ifEmpty { AppText.get(R.string.filemgr_save_failed) }
            }
        }
    }

    fun requestClose() {
        if (dirty) showBackConfirm = true else onClose()
    }

    fun doFormat() {
        if (!canFormat) return
        applyChange(formatText(textField.text, kind))
        toast = AppText.get(R.string.filemgr_formatted)
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val prev = undoStack.removeAt(undoStack.lastIndex)
        redoStack.add(textField.text)
        setTextWithHighlight(prev)
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val next = redoStack.removeAt(redoStack.lastIndex)
        undoStack.add(textField.text)
        setTextWithHighlight(next)
    }

    fun copyAll() {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(name, textField.text))
        toast = AppText.get(R.string.filemgr_copied)
    }

    fun exportFile() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, name)
            putExtra(Intent.EXTRA_TEXT, textField.text)
        }
        try {
            context.startActivity(Intent.createChooser(send, AppText.get(R.string.filemgr_export)))
        } catch (_: Exception) {
            toast = AppText.get(R.string.filemgr_export_failed)
        }
    }

    // toast 自动消失
    LaunchedEffect(toast) {
        if (toast != null) { kotlinx.coroutines.delay(1800); toast = null }
    }

    val bg = UiTokens.Semantic.EDITOR_BG
    val primary = UiTokens.Syntax.KEYWORD
    val editorBg = UiTokens.Semantic.EDITOR_SURFACE
    val textColor = UiTokens.Semantic.TEXT_PRIMARY
    val muted = UiTokens.Syntax.COMMENT
    val lineHeight = 21.sp

    Box(Modifier.fillMaxSize().background(bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            Column(Modifier.fillMaxSize()) {
                // ===== 导航栏 =====
                Row(
                    Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).background(AppTheme.colors.surfaceElevated)
                            .clickable { requestClose() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(painterResource(R.drawable.ic_back), AppText.get(R.string.ui_go_back), tint = textColor,
                            modifier = Modifier.size(18.dp))
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(name, color = textColor, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val lineCount = textField.text.lineCount()
                        Text(AppFormats.fileMeta(path, lineCount), color = muted, fontSize = 9.5.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    Box(contentAlignment = Alignment.TopEnd) {
                        Box(
                            Modifier.size(34.dp).clip(CircleShape).background(AppTheme.colors.surfaceElevated)
                                .clickable { showMore = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.ic_more), AppText.get(R.string.filemgr_more), tint = textColor,
                                modifier = Modifier.size(18.dp))
                        }
                        DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                            DropdownMenuItem(text = { Text(AppText.get(R.string.filemgr_find_replace)) },
                                onClick = { showMore = false; showFind = true })
                            DropdownMenuItem(text = { Text(AppText.get(R.string.ui_undo)) },
                                onClick = { showMore = false; undo() }, enabled = undoStack.isNotEmpty())
                            DropdownMenuItem(text = { Text(AppText.get(R.string.ui_redo)) },
                                onClick = { showMore = false; redo() }, enabled = redoStack.isNotEmpty())
                            DropdownMenuItem(text = { Text(AppText.get(R.string.filemgr_copy_all)) },
                                onClick = { showMore = false; copyAll() })
                            DropdownMenuItem(text = { Text(AppText.get(R.string.filemgr_export)) },
                                onClick = { showMore = false; exportFile() })
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                // ===== 编辑卡片：行号列 + 高亮文本 =====
                val lines = textField.text.lineCount()
                val currentLine = textField.text.substring(0, textField.selection.start.coerceAtMost(textField.text.length)).count { it == '\n' } + 1
                Row(
                    Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(20.dp)).background(editorBg)
                        .padding(start = 8.dp, top = 10.dp, end = 8.dp, bottom = 10.dp),
                ) {
                    // 行号列（36px）。与文本同处一个 Row，靠 BasicTextField 自己的滚动——
                    // 行号不随文本滚动是已知限制，但对常见短配置文件（.env/.yaml）够用且不会错位。
                    Column(Modifier.width(36.dp)) {
                        for (i in 1..lines) {
                            Text("$i", color = if (i == currentLine) primary else muted,
                                fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                                lineHeight = lineHeight, modifier = Modifier.height(21.dp))
                        }
                    }
                    // 文本区：用 TextFieldValue(annotatedString=...) 让可编辑文本直接带语法高亮，
                    // 装饰层与输入层由 Compose 内部对齐，不会错位。
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        BasicTextField(
                            value = textField,
                            onValueChange = { new ->
                                if (new.text != textField.text) {
                                    undoStack.add(textField.text)
                                    redoStack.clear()
                                }
                                textField = TextFieldValue(
                                    annotatedString = highlightText(new.text, kind),
                                    selection = new.selection,
                                )
                            },
                            modifier = Modifier.fillMaxSize(),
                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                                lineHeight = lineHeight, color = textColor),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                // ===== 底部操作栏 =====
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(56.dp)
                        .clip(RoundedCornerShape(20.dp)).background(AppTheme.colors.surfaceElevated)
                        .border(1.dp, UiTokens.Semantic.DIVIDER, RoundedCornerShape(20.dp))
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (dirty) UiTokens.Semantic.ORANGE_DIRTY else muted))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (dirty) AppText.get(R.string.filemgr_unsaved) else AppText.get(R.string.filemgr_saved),
                            color = if (dirty) UiTokens.Semantic.ORANGE_DIRTY else muted, fontSize = 11.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(
                        onClick = { doFormat() }, enabled = canFormat,
                        modifier = Modifier.height(32.dp), shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = UiTokens.Semantic.ICON_BG_GRAY, contentColor = textColor,
                            disabledContainerColor = UiTokens.Semantic.NEUTRAL_100, disabledContentColor = muted),
                    ) { Text(AppText.get(R.string.filemgr_format), fontSize = 12.sp) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { save() }, enabled = dirty && !saving,
                        modifier = Modifier.height(32.dp), shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = primary),
                    ) { Text(AppText.get(if (saving) R.string.common_saving else R.string.common_save), fontSize = 12.sp) }
                }

                Spacer(Modifier.height(30.dp)) // home indicator / 安全区
            }
        }

        // 状态提示（错误等）
        if (statusMessage.isNotEmpty()) {
            Text(statusMessage, color = UiTokens.Semantic.ERROR, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 60.dp)
                    .background(AppTheme.colors.surfaceElevated, RoundedCornerShape(8.dp)).padding(8.dp))
        }
        toast?.let { t ->
            Text(t, color = AppTheme.colors.onSurfaceElevated, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 100.dp)
                    .background(UiTokens.Semantic.TOAST_BG, RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }

    // ===== 查找替换（简单版：定位第一个匹配并选中） =====
    if (showFind) {
        AlertDialog(
            onDismissRequest = { showFind = false },
            title = { Text(AppText.get(R.string.filemgr_find_replace)) },
            text = {
                OutlinedTextField(value = findQuery, onValueChange = { findQuery = it },
                    singleLine = true, label = { Text(AppText.get(R.string.filemgr_find_keyword)) })
            },
            confirmButton = {
                TextButton(onClick = {
                    val idx = textField.text.indexOf(findQuery, ignoreCase = true)
                    if (idx >= 0) {
                        setTextWithHighlight(textField.text,
                            androidx.compose.ui.text.TextRange(idx, idx + findQuery.length))
                        toast = AppText.get(R.string.filemgr_found)
                    } else toast = AppText.get(R.string.filemgr_not_found)
                    showFind = false
                }) { Text(AppText.get(R.string.filemgr_find_next)) }
            },
            dismissButton = { TextButton(onClick = { showFind = false }) { Text(AppText.get(R.string.common_cancel)) } },
        )
    }

    // ===== 未保存返回确认 =====
    if (showBackConfirm) {
        AlertDialog(
            onDismissRequest = { showBackConfirm = false },
            title = { Text(AppText.get(R.string.filemgr_unsaved_title)) },
            text = { Text(AppText.get(R.string.filemgr_unsaved_message)) },
            confirmButton = {
                TextButton(onClick = { showBackConfirm = false; onClose() }) {
                    Text(AppText.get(R.string.filemgr_discard))
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showBackConfirm = false }) { Text(AppText.get(R.string.common_cancel)) }
                    TextButton(onClick = {
                        showBackConfirm = false
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { GuestFileManager.write(context, path, textField.text) }
                            if (r.ok) onClose() else statusMessage = r.output.ifEmpty { AppText.get(R.string.filemgr_save_failed) }
                        }
                    }) { Text(AppText.get(R.string.filemgr_save_and_back)) }
                }
            },
        )
    }
}

private fun String.lineCount(): Int = if (isEmpty()) 1 else lines().size
