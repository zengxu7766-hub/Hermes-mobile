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
        Box(Modifier.fillMaxSize().background(UiTokens.Semantic.DIALOG_SCRIM)) {
            Column(
                Modifier.align(Alignment.Center)
                    .fillMaxWidth().padding(horizontal = 20.dp)
                    .widthIn(max = 420.dp)
                    .wrapContentHeight()
                    .shadow(28.dp, RoundedCornerShape(22.dp), ambientColor = UiTokens.Semantic.DIALOG_SCRIM_ALT)
                    .clip(RoundedCornerShape(22.dp))
                    .border(1.dp, AppTheme.colors.outlineOnSurface, RoundedCornerShape(22.dp))
                    .background(AppTheme.colors.surfaceElevated)
                    .padding(horizontal = 18.dp, vertical = 18.dp)
            ) {
                // 头部图标 + 关闭
                Box(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(painterResource(R.drawable.ic_entry_mcp), null,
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
                Spacer(Modifier.height(8.dp))
                Text(AppText.get(R.string.skills_title), Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 16.5.sp, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(AppText.get(R.string.skills_desc), Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 10.5.sp, lineHeight = 16.sp)

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(UiTokens.Semantic.SUCCESS))
                    Spacer(Modifier.width(5.dp))
                    Text(AppText.get(R.string.skills_enabled_count, enabledCount, allSkills.size),
                        color = UiTokens.Semantic.SUCCESS, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    Row(Modifier.clickable(enabled = !scanning) {
                        scanning = true
                        toast = ""
                    }) {
                        if (scanning) {
                            CircularProgressIndicator(Modifier.size(14.dp), color = UiTokens.Semantic.ACCENT, strokeWidth = 2.dp)
                        } else {
                            Icon(painterResource(R.drawable.ic_restart), null, Modifier.size(13.dp), tint = UiTokens.Semantic.ACCENT)
                        }
                        Spacer(Modifier.width(3.dp))
                        Text(AppText.get(R.string.skills_rescan), color = UiTokens.Semantic.ACCENT, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(10.dp))

                if (!loaded) {
                    Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = UiTokens.Semantic.ACCENT)
                    }
                } else if (allSkills.isEmpty()) {
                    Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        Text(AppText.get(R.string.skills_not_found), color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 12.sp)
                    }
                } else {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                        categories.forEach { cat ->
                            item(key = "cat_${cat.name}") {
                                Text(categoryLabel(cat.name), color = UiTokens.Semantic.ACCENT, fontSize = 11.sp,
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
                        Box(Modifier.size(5.dp).clip(CircleShape).background(UiTokens.Semantic.WARN))
                        Spacer(Modifier.width(5.dp))
                        Text(toast, color = UiTokens.Semantic.WARN, fontSize = 10.sp)
                    } else {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(UiTokens.Semantic.SUCCESS))
                        Spacer(Modifier.width(5.dp))
                        Text(AppText.get(R.string.skills_auto_saved), color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 10.sp)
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
            Icon(painterResource(categoryIcon(skill.category)), null, Modifier.size(18.dp), tint = AppTheme.colors.onSurfaceElevated)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(skill.name, color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 12.5.sp)
            Text(skill.category, color = UiTokens.Semantic.TEXT_PLACEHOLDER, fontSize = 10.sp)
        }
        Switch(checked = checked, onCheckedChange = { checked = it; onToggle(it) },
            colors = SwitchDefaults.colors(
                checkedThumbColor = AppTheme.colors.onSurfaceElevated, checkedTrackColor = UiTokens.Semantic.ACCENT,
                uncheckedThumbColor = AppTheme.colors.onSurfaceElevated, uncheckedTrackColor = UiTokens.Semantic.UNCHECKED_TRACK))
    }
}

private fun categoryLabel(category: String) = when (category) {
    "web" -> AppText.get(R.string.skill_cat_web); "productivity" -> AppText.get(R.string.skill_cat_productivity); "creative" -> AppText.get(R.string.skill_cat_creative)
    "research" -> AppText.get(R.string.skill_cat_research); "media" -> AppText.get(R.string.skill_cat_media); "email" -> AppText.get(R.string.skill_cat_email)
    "autonomous-ai-agents" -> AppText.get(R.string.skill_cat_autonomous_ai_agents); "software-development" -> AppText.get(R.string.skill_cat_software_development)
    "note-taking" -> AppText.get(R.string.skill_cat_note_taking); "social-media" -> AppText.get(R.string.skill_cat_social_media); "other" -> AppText.get(R.string.skill_cat_other)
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
    "web" -> UiTokens.Semantic.BLUE_SKY; "productivity" -> UiTokens.Semantic.CATEGORY_ORANGE
    "creative" -> UiTokens.Semantic.CATEGORY_PURPLE; "research" -> UiTokens.Semantic.SUCCESS
    "media" -> UiTokens.Semantic.CATEGORY_PINK; "email" -> UiTokens.Semantic.BLUE_60
    "autonomous-ai-agents" -> UiTokens.Semantic.CATEGORY_VIOLET; "software-development" -> UiTokens.Semantic.BLUE_CYAN
    else -> UiTokens.Semantic.CATEGORY_GREY
}
