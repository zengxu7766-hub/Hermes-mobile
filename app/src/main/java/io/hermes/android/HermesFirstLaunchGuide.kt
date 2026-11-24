package io.hermes.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.hermes.android.runtime.HermesInstaller
import io.hermes.android.runtime.RuntimeStore
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/**
 * 首启分步向导（覆盖锁屏式安装界面）。
 *
 * 未安装完成前用不透明覆盖层锁住整个首页——用户无法进入主界面，
 * 必须完成 7 步安装。界面按移动端简约卡片风格呈现：
 * 顶部标题、整体进度环、逐步骤状态、最近安装日志（可展开查看全部并一键复制）、
 * 底部步骤计数与主操作按钮。
 */
@Composable
fun HermesFirstLaunchGuide(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val installState by HermesInstaller.state.collectAsState()
    val scope = rememberCoroutineScope()
    val showLogDialog = remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { HermesInstaller.refresh(context) }

    LaunchedEffect(installState.available) {
        if (installState.available) {
            RuntimeStore.operationLock.withLock { RuntimeStore.refreshInstallation(context) }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        content()
        if (!installState.available) {
            val bg = UiTokens.Semantic.BG_PAGE
            val card = UiTokens.Semantic.WHITE
            val primary = UiTokens.Semantic.PRIMARY
            val onSurface = UiTokens.Semantic.TEXT_PRIMARY
            val muted = UiTokens.Semantic.TEXT_MUTED
            val doneGreen = UiTokens.Semantic.SUCCESS
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(bg)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(56.dp))
                    Text("Hermes Mobile", color = onSurface, fontWeight = FontWeight.Bold,
                        fontSize = 30.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text("首次启动需要安装运行环境与 Hermes 核心", color = muted,
                        fontSize = 13.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(22.dp))

                    // ===== 进度卡片 =====
                    val steps = installState.steps
                    val overall = overallProgress(steps)
                    val currentIdx = if (installState.busy)
                        steps.indexOfFirst { !it.completed && it.error == null } else -1
                    CardBox(card) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (installState.busy) "正在安装运行环境" else if (installState.available) "安装完成" else "准备安装",
                                color = onSurface, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Text("$overall%", color = primary, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                        }
                        LinearProgressIndicator(
                            progress = { overall / 100f },
                            modifier = Modifier.fillMaxWidth().height(6.dp).padding(horizontal = 18.dp),
                            color = primary, trackColor = UiTokens.Semantic.BLUE_TRACK_LIGHT,
                        )
                        Spacer(Modifier.height(10.dp))
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                            steps.forEachIndexed { idx, step ->
                                StepRow(step, isCurrent = idx == currentIdx,
                                    current = onSurface, muted = muted, primary = primary, doneGreen = doneGreen)
                                if (idx != steps.lastIndex) Spacer(Modifier.height(2.dp))
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }

                    Spacer(Modifier.height(16.dp))

                    // ===== 日志卡片 =====
                    val recent = installState.logs.takeLast(5)
                    CardBox(card) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(doneGreen))
                            Spacer(Modifier.width(8.dp))
                            Text("INSTALL LOG", color = muted, fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp, letterSpacing = 1.2.sp)
                        }
                        if (recent.isEmpty()) {
                            Text("暂无日志", color = muted, fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 18.dp).padding(bottom = 14.dp))
                        } else {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                                recent.forEach { entry ->
                                    LogLine(entry, onSurface = onSurface, muted = muted,
                                        primary = primary, doneGreen = doneGreen)
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("共 ${installState.logs.size} 条 · 显示最近 ${recent.size} 条",
                                color = muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { showLogDialog.value = true }) {
                                Text("打开详细安装日志 ›", color = primary, fontSize = 12.sp)
                            }
                        }
                    }

                    Spacer(Modifier.height(18.dp))
                    val stepNo = if (currentIdx >= 0) currentIdx + 1 else steps.count { it.completed }
                    Text("步骤 $stepNo/${steps.size}", color = muted, fontSize = 12.sp)
                    Spacer(Modifier.height(12.dp))

                    val currentError = steps.firstOrNull { it.error != null }?.error
                    if (currentError != null) {
                        Text("错误：$currentError", color = UiTokens.Semantic.ERROR, fontSize = 12.sp,
                            modifier = Modifier.padding(bottom = 10.dp))
                    }

                    Button(
                        onClick = { scope.launch { runCatching { HermesInstaller.install(context) } } },
                        enabled = !installState.busy,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(26.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = primary),
                    ) {
                        if (installState.busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                            Spacer(Modifier.size(10.dp))
                        }
                        Text(
                            if (installState.busy) "安装中，请勿退出"
                            else if (currentError != null) "重试安装"
                            else "开始安装",
                            color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                        )
                    }
                    Spacer(Modifier.height(40.dp))
                }
            }
        }
    }

    if (showLogDialog.value) {
        DetailedLogDialog(
            logsText = HermesInstaller.logsText(),
            onDismiss = { showLogDialog.value = false },
            onCopy = { text ->
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Hermes 安装日志", text))
            },
        )
    }
}

/** 每步等权：已完成=1，进行中按其 progress（不确定则按 50%），未开始=0。 */
private fun overallProgress(steps: List<HermesInstaller.StepState>): Int {
    if (steps.isEmpty()) return 0
    val sum = steps.sumOf { s ->
        when {
            s.completed -> 1.0
            s.running -> if (s.progress in 0..100) s.progress / 100.0 else 0.5
            else -> 0.0
        }
    }
    return (sum * 100 / steps.size).toInt().coerceIn(0, 100)
}

@Composable
private fun CardBox(color: Color, content: @Composable () -> Unit) {
    // 必须用 Column：Box 的子元素是层叠的，会让标题行/进度条/步骤列表全挤在左上角互相覆盖。
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(color)
            .border(1.dp, UiTokens.Semantic.CARD_BORDER, RoundedCornerShape(18.dp)),
    ) { content() }
}

@Composable
private fun StepRow(
    step: HermesInstaller.StepState,
    isCurrent: Boolean,
    current: Color,
    muted: Color,
    primary: Color,
    doneGreen: Color,
) {
    val iconColor = when {
        step.error != null -> UiTokens.Semantic.ERROR
        step.completed -> primary
        step.running -> primary
        else -> muted
    }
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isCurrent) UiTokens.Semantic.ICON_BG_BLUE else Color.Transparent)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            when {
                step.error != null -> Text("✕", color = iconColor, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                step.completed -> Box(Modifier.size(22.dp).clip(RoundedCornerShape(11.dp)).background(primary),
                    contentAlignment = Alignment.Center) { Text("✓", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                step.running -> CircularProgressIndicator(Modifier.size(20.dp), color = primary,
                    trackColor = UiTokens.Semantic.BLUE_TRACK, strokeWidth = 2.5.dp)
                else -> Box(Modifier.size(20.dp).clip(RoundedCornerShape(10.dp))
                    .border(1.5.dp, muted, RoundedCornerShape(10.dp)))
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(step.step.name, color = if (step.running || step.completed) current else muted,
            fontWeight = if (step.running) FontWeight.Bold else FontWeight.Medium,
            fontSize = 14.sp, letterSpacing = 0.6.sp, modifier = Modifier.weight(1f))
        val status = when {
            step.error != null -> "失败"
            step.completed -> "已完成"
            step.running -> if (step.progress in 0..100) "${step.progress}%" else "进行中"
            else -> "等待"
        }
        Text(status, color = if (step.running) primary else muted, fontSize = 12.sp)
    }
}

@Composable
private fun LogLine(entry: HermesInstaller.LogEntry, onSurface: Color, muted: Color, primary: Color, doneGreen: Color) {
    val ok = entry.status == "ok"
    Text(
        buildAnnotatedStringTime(entry, muted = muted, statusColor = if (ok) doneGreen else primary, detailColor = onSurface),
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 17.sp),
        modifier = Modifier.padding(vertical = 1.dp),
    )
}

private fun buildAnnotatedStringTime(entry: HermesInstaller.LogEntry, muted: Color, statusColor: Color, detailColor: Color): androidx.compose.ui.text.AnnotatedString {
    return androidx.compose.ui.text.buildAnnotatedString {
        pushStyle(androidx.compose.ui.text.SpanStyle(color = muted))
        append(entry.time)
        append("  ")
        pop()
        pushStyle(androidx.compose.ui.text.SpanStyle(color = muted))
        append(entry.step.lowercase(java.util.Locale.getDefault()).padEnd(9))
        pop()
        pushStyle(androidx.compose.ui.text.SpanStyle(color = statusColor, fontWeight = FontWeight.Bold))
        append(entry.status.padEnd(4))
        pop()
        append("  ")
        append(entry.detail.take(60))
    }
}

@Composable
private fun DetailedLogDialog(logsText: String, onDismiss: () -> Unit, onCopy: (String) -> Unit) {
    val copied = remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("详细安装日志", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text("共 ${logsText.lines().count { it.isNotBlank() }} 条，可复制全部用于错误分析。",
                    color = UiTokens.Semantic.TEXT_MUTED, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(360.dp)
                    .clip(RoundedCornerShape(10.dp)).background(UiTokens.Semantic.BG_PAGE).padding(10.dp)
                    .verticalScroll(rememberScrollState())) {
                    Text(logsText.ifBlank { "暂无日志" }, fontFamily = FontFamily.Monospace, fontSize = 10.sp,
                        color = UiTokens.Semantic.TEXT_PRIMARY)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onCopy(logsText)
                copied.value = true
            }) { Text(if (copied.value) "已复制 ✓" else "一键复制") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}
