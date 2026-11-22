package io.hermes.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.hermes.android.runtime.SkillsRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 技能弹窗：读真实技能列表按分类分组，开关即时写 config.yaml 的 skills.disabled。 */
@Composable fun SkillsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var categories by remember { mutableStateOf<List<SkillsRepo.Category>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf("") }

    suspend fun reload() {
        val list = withContext(Dispatchers.IO) { SkillsRepo.list(context) }
        categories = list
        loaded = true
    }

    LaunchedEffect(Unit) { reload() }
    LaunchedEffect(scanning) {
        if (scanning) {
            reload()
            scanning = false
            toast = AppText.get(R.string.skills_scanned)
        }
    }

    val allSkills = categories.flatMap { it.skills }
    val enabledCount = allSkills.count { it.enabled }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = true),
    ) {
        Box(Modifier.fillMaxSize().background(Color(0x4D0E1426))) {
            Column(
                Modifier.align(Alignment.Center)
                    .fillMaxWidth().padding(horizontal = 20.dp)
                    .widthIn(max = 420.dp)
                    .wrapContentHeight()
                    .shadow(28.dp, RoundedCornerShape(22.dp), ambientColor = Color(0x550A122A))
                    .clip(RoundedCornerShape(22.dp))
                    .border(1.dp, Color.White, RoundedCornerShape(22.dp))
                    .background(Color.White)
                    .padding(horizontal = 18.dp, vertical = 18.dp)
            ) {
                // 头部图标 + 关闭
                Box(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF14B8A6)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.ic_tasks), null, Modifier.size(28.dp), tint = Color.White)
                        }
                    }
                    Box(
                        Modifier.size(26.dp).clip(CircleShape).background(Color(0xFFF0F2F6))
                            .clickable { onDismiss() }.align(Alignment.TopEnd),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(painterResource(R.drawable.ic_close), AppText.get(R.string.ui_close),
                            Modifier.size(14.dp), tint = Color(0xFF8E94A4))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(AppText.get(R.string.skills_title), Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = Color(0xFF1B2233), fontSize = 16.5.sp, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(AppText.get(R.string.skills_desc), Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = Color(0xFF8E94A4), fontSize = 10.5.sp, lineHeight = 16.sp)

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF34B37E)))
                    Spacer(Modifier.width(5.dp))
                    Text(AppText.get(R.string.skills_enabled_count, enabledCount, allSkills.size),
                        color = Color(0xFF34B37E), fontSize = 11.sp, modifier = Modifier.weight(1f))
                    Row(Modifier.clickable(enabled = !scanning) {
                        scanning = true
                        toast = ""
                    }) {
                        if (scanning) {
                            CircularProgressIndicator(Modifier.size(14.dp), color = Color(0xFF4468EF), strokeWidth = 2.dp)
                        } else {
                            Icon(painterResource(R.drawable.ic_restart), null, Modifier.size(13.dp), tint = Color(0xFF4468EF))
                        }
                        Spacer(Modifier.width(3.dp))
                        Text(AppText.get(R.string.skills_rescan), color = Color(0xFF4468EF), fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))

                if (!loaded) {
                    Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Color(0xFF4468EF))
                    }
                } else if (allSkills.isEmpty()) {
                    Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        Text(AppText.get(R.string.skills_not_found), color = Color(0xFF8E94A4), fontSize = 12.sp)
                    }
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                        categories.forEach { cat ->
                            item(key = "cat_${cat.name}") {
                                Text(categoryLabel(cat.name), color = Color(0xFF4468EF), fontSize = 11.sp,
                                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                            }
                            items(cat.skills, key = { it.name }) { skill ->
                                SkillRow(skill) { newEnabled ->
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) {
                                            SkillsRepo.setEnabled(context, skill.name, newEnabled)
                                        }
                                        if (ok) {
                                            categories = categories.map { c ->
                                                c.copy(skills = c.skills.map {
                                                    if (it.name == skill.name) it.copy(enabled = newEnabled) else it
                                                })
                                            }
                                            toast = ""
                                        } else {
                                            toast = AppText.get(R.string.skills_save_failed)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) {
                    if (toast.isNotEmpty()) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(Color(0xFFFF9F0A)))
                        Spacer(Modifier.width(5.dp))
                        Text(toast, color = Color(0xFFFF9F0A), fontSize = 10.sp)
                    } else {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(Color(0xFF34B37E)))
                        Spacer(Modifier.width(5.dp))
                        Text(AppText.get(R.string.skills_auto_saved), color = Color(0xFF8E94A4), fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable private fun SkillRow(skill: SkillsRepo.Skill, onToggle: (Boolean) -> Unit) {
    var checked by remember(skill.enabled) { mutableStateOf(skill.enabled) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clickable { checked = !checked; onToggle(checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(categoryColor(skill.category)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(categoryIcon(skill.category)), null, Modifier.size(18.dp), tint = Color.White)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(skill.name, color = Color(0xFF1B2233), fontSize = 12.5.sp)
            Text(skill.category, color = Color(0xFFB0B6C4), fontSize = 10.sp)
        }
        Switch(checked = checked, onCheckedChange = { checked = it; onToggle(it) },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = Color(0xFF4468EF),
                uncheckedThumbColor = Color.White, uncheckedTrackColor = Color(0xFFD9DEE9)))
    }
}

private fun categoryLabel(category: String) = when (category) {
    "web" -> "网页搜索"; "productivity" -> "效率工具"; "creative" -> "创意设计"
    "research" -> "研究资料"; "media" -> "影音媒体"; "email" -> "邮件"
    "autonomous-ai-agents" -> "自主智能体"; "software-development" -> "软件开发"
    "note-taking" -> "笔记"; "social-media" -> "社交媒体"; "other" -> "其它"
    else -> category
}

private fun categoryIcon(category: String) = when (category) {
    "web" -> R.drawable.ic_link; "productivity" -> R.drawable.ic_document
    "creative" -> R.drawable.ic_tasks; "research" -> R.drawable.ic_document
    "media" -> R.drawable.ic_notification; "email" -> R.drawable.ic_document
    "autonomous-ai-agents" -> R.drawable.ic_terminal; "software-development" -> R.drawable.ic_terminal
    "note-taking" -> R.drawable.ic_document; else -> R.drawable.ic_settings
}

private fun categoryColor(category: String) = when (category) {
    "web" -> Color(0xFF5B8DEF); "productivity" -> Color(0xFFF5A623)
    "creative" -> Color(0xFFA78BFA); "research" -> Color(0xFF34B37E)
    "media" -> Color(0xFFEC4899); "email" -> Color(0xFF60A5FA)
    "autonomous-ai-agents" -> Color(0xFF8B5CF6); "software-development" -> Color(0xFF0EA5E9)
    else -> Color(0xFF94A3B8)
}
