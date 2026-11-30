package io.hermes.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.hermes.android.runtime.GuestFileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class MemoryDocState(
    var text: String = "",
    var snapshot: String = "",
    var mtime: Long? = null,
    var exists: Boolean = false,
    var loaded: Boolean = false,
    var error: String? = null,
)

/** 记忆/人设弹窗：记忆模式为 MEMORY.md / USER.md 双页签；人设模式为单文件 SOUL.md，无页签。 */
@Composable fun MemoryDialog(onDismiss: () -> Unit, personaMode: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val paths = if (personaMode) listOf("/root/.hermes/SOUL.md") else listOf(
        "/root/.hermes/memories/MEMORY.md",
        "/root/.hermes/memories/USER.md",
    )
    val tabNames = if (personaMode) listOf("SOUL.md") else listOf("MEMORY.md", "USER.md")
    val iconRes = if (personaMode) R.drawable.ic_entry_persona else R.drawable.ic_entry_memory
    val title = AppText.get(if (personaMode) R.string.persona_title else R.string.memory_title)
    val desc = AppText.get(if (personaMode) R.string.persona_desc else R.string.memory_desc)
    var selected by remember { mutableStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var docs by remember {
        mutableStateOf(List(paths.size) { MemoryDocState() })
    }

    LaunchedEffect(Unit) {
        val loaded = paths.map { path ->
            val r = withContext(Dispatchers.IO) { GuestFileManager.read(context, path) }
            val mt = withContext(Dispatchers.IO) { GuestFileManager.mtime(context, path) }
            val content = if (r.ok) r.output else ""
            MemoryDocState(
                text = content, snapshot = content, mtime = mt,
                exists = mt != null,
                loaded = true,
                error = if (r.ok || mt == null) null
                    else AppText.get(R.string.memory_load_failed, r.output.ifEmpty { "?" }),
            )
        }
        docs = loaded
    }

    fun updateDoc(index: Int, block: MemoryDocState.() -> Unit) {
        // copy() 生成新实例再 apply：mutableStateOf(List) 用结构相等判定，
        // 直接 apply 改同一对象引用不会触发重组，编辑框会卡住不刷新。
        docs = docs.mapIndexed { i, d -> if (i == index) d.copy().apply(block) else d }
    }

    fun save() {
        if (saving) return
        val index = selected
        val doc = docs[index]
        if (doc.text == doc.snapshot) return
        saving = true
        scope.launch {
            val path = paths[index]
            val r = withContext(Dispatchers.IO) { GuestFileManager.write(context, path, doc.text) }
            if (r.ok) {
                val reread = withContext(Dispatchers.IO) { GuestFileManager.read(context, path) }
                val persisted = reread.ok && reread.output == doc.text
                val mt = withContext(Dispatchers.IO) { GuestFileManager.mtime(context, path) }
                if (persisted) updateDoc(index) { snapshot = doc.text; mtime = mt; exists = true; error = null }
                else updateDoc(index) { error = AppText.get(R.string.memory_save_failed, "readback mismatch") }
            } else {
                updateDoc(index) { error = AppText.get(R.string.memory_save_failed, r.output.ifEmpty { "?" }) }
            }
            saving = false
        }
    }

    val doc = docs[selected]
    val dirty = doc.loaded && doc.text != doc.snapshot
    val lineCount = if (doc.text.isEmpty()) 0 else doc.text.lines().size
    val charCount = doc.text.length

    Dialog(
        onDismissRequest = { if (!dirty) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = true),
    ) {
        Box(Modifier.fillMaxSize().background(UiTokens.Semantic.DIALOG_SCRIM)) {
            Column(
                Modifier.align(Alignment.Center)
                    .fillMaxWidth().padding(horizontal = 20.dp)
                    .fillMaxHeight(0.9f)
                    .shadow(28.dp, RoundedCornerShape(22.dp), ambientColor = UiTokens.Semantic.DIALOG_SCRIM_ALT)
                    .clip(RoundedCornerShape(22.dp))
                    .border(1.dp, AppTheme.colors.outlineOnSurface, RoundedCornerShape(22.dp))
                    .background(AppTheme.colors.surfaceElevated)
                    .padding(horizontal = 20.dp, vertical = 20.dp)
            ) {
                // 顶部图标 + 关闭
                Box(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(painterResource(iconRes), null,
                            Modifier.size(46.dp), tint = Color.Unspecified)
                    }
                    Box(
                        Modifier.size(26.dp).clip(CircleShape).background(UiTokens.Semantic.ICON_BG_GRAY)
                            .clickable { onDismiss() }.align(Alignment.TopEnd),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(painterResource(R.drawable.ic_close), AppText.get(R.string.ui_close),
                            Modifier.size(14.dp), tint = UiTokens.Semantic.TEXT_MUTED_ALT)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(title, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 16.5.sp, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(desc, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 10.5.sp, lineHeight = 16.sp)

                Spacer(Modifier.height(16.dp))
                if (!doc.loaded) {
                    Box(Modifier.fillMaxWidth().height(280.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = UiTokens.Semantic.ACCENT)
                    }
                } else {
                    // 页签（人设模式只有一个文件，不显示）
                    if (!personaMode) {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(UiTokens.Semantic.ICON_BG_GRAY)
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            tabNames.forEachIndexed { i, name ->
                                val active = i == selected
                                Row(
                                    Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                                        .background(if (active) AppTheme.colors.surfaceElevated else Color.Transparent)
                                        .shadow(if (active) 0.5.dp else 0.dp, RoundedCornerShape(9.dp),
                                            ambientColor = UiTokens.Semantic.SHADOW_CARD, spotColor = UiTokens.Semantic.SHADOW_CARD)
                                        .clickable { selected = i }
                                        .padding(vertical = 9.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(name, color = if (active) UiTokens.Semantic.ACCENT else UiTokens.Semantic.TEXT_MUTED_ALT,
                                        fontSize = 12.sp, style = MaterialTheme.typography.labelMedium)
                                    Spacer(Modifier.width(6.dp))
                                    Text(AppText.get(R.string.memory_lines_short, linesOf(docs[i].text)),
                                        color = if (active) UiTokens.Semantic.TEXT_MUTED_ALT else UiTokens.Semantic.TEXT_PLACEHOLDER, fontSize = 10.sp)
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(paths[selected].replace("/root/.hermes/memories/", "~/.hermes/memories/")
                                .replace("/root/.hermes/", "~/.hermes/"),
                            color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 10.sp)
                        Text(AppText.get(R.string.memory_chars_modified, charCount, modifiedLabel(doc.mtime)),
                            color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 10.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = doc.text,
                        onValueChange = { v -> updateDoc(selected) { text = v } },
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        textStyle = TextStyle(fontSize = 12.5.sp, lineHeight = 19.sp,
                            fontFamily = FontFamily.Monospace, color = UiTokens.Semantic.TEXT_PRIMARY),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = UiTokens.Semantic.FOCUS_BORDER,
                            unfocusedBorderColor = UiTokens.Semantic.UNFOCUS_BORDER,
                            cursorColor = UiTokens.Semantic.ACCENT,
                        ),
                        shape = RoundedCornerShape(14.dp),
                    )
                    if (doc.error != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(doc.error ?: "", color = UiTokens.Semantic.ERROR_LIGHT, fontSize = 11.sp)
                    } else if (!doc.exists) {
                        Spacer(Modifier.height(6.dp))
                        Text(AppText.get(R.string.memory_not_found), color = UiTokens.Semantic.TEXT_PLACEHOLDER, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(6.dp).clip(CircleShape)
                                .background(if (dirty) UiTokens.Semantic.WARN else UiTokens.Semantic.CURSOR_OFF_GREY))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                (if (dirty) AppText.get(R.string.memory_unsaved) else AppText.get(R.string.memory_saved)) +
                                    " · " + AppText.get(R.string.memory_lines, lineCount),
                                color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 11.sp,
                            )
                        }
                        Button(
                            onClick = { save() },
                            enabled = dirty && !saving,
                            shape = RoundedCornerShape(23.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = UiTokens.Semantic.ACCENT,
                                disabledContainerColor = UiTokens.Semantic.DISABLED_BG,
                                contentColor = AppTheme.colors.onSurfaceElevated,
                                disabledContentColor = UiTokens.Semantic.TEXT_DISABLED,
                            ),
                            modifier = Modifier.height(46.dp),
                        ) {
                            Text(if (saving) AppText.get(R.string.common_saving) else AppText.get(R.string.common_save),
                                fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }
}

private fun linesOf(text: String): Int = if (text.isEmpty()) 0 else text.lines().size

private fun modifiedLabel(mtime: Long?): String {
    if (mtime == null) return "—"
    val diff = System.currentTimeMillis() / 1000 - mtime
    if (diff in 0..60) return AppText.get(R.string.memory_just_now)
    val fmt = SimpleDateFormat("M月d日 HH:mm", AppText.locale)
    return AppText.get(R.string.memory_modified_at, fmt.format(Date(mtime * 1000)))
}
