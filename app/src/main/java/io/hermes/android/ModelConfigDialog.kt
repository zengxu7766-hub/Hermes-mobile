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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.widget.Toast
import io.hermes.android.runtime.ModelConfigRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 模型配置弹窗：从 config.yaml/.env/模型缓存读取当前值展示；拉取/测试/保存为 UI 占位，不接真实动作。 */
@Composable fun ModelConfigDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var endpoint by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var selectedModel by remember { mutableStateOf("") }
    var models by remember { mutableStateOf<List<ModelConfigRepo.ModelEntry>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var keyVisible by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var latency by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        val cfg = withContext(Dispatchers.IO) { ModelConfigRepo.read(context) }
        endpoint = cfg.baseUrl
        apiKey = cfg.apiKey
        selectedModel = cfg.model
        models = cfg.models
        loaded = true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = true),
    ) {
        Box(Modifier.fillMaxSize().background(UiTokens.Semantic.DIALOG_SCRIM)) {
            Column(
                Modifier.align(Alignment.Center)
                    .fillMaxWidth().padding(horizontal = 20.dp)
                    .wrapContentHeight()
                    .shadow(28.dp, RoundedCornerShape(22.dp), ambientColor = UiTokens.Semantic.DIALOG_SCRIM_ALT)
                    .clip(RoundedCornerShape(22.dp))
                    .border(1.dp, AppTheme.colors.outlineOnSurface, RoundedCornerShape(22.dp))
                    .background(AppTheme.colors.surfaceElevated)
                    .padding(horizontal = 20.dp, vertical = 20.dp)
            ) {
                Box(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(painterResource(R.drawable.ic_entry_model), null,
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
                Text(AppText.get(R.string.model_title), Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 16.5.sp, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(AppText.get(R.string.model_desc), Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 10.5.sp, lineHeight = 16.sp)

                Spacer(Modifier.height(16.dp))
                if (!loaded) {
                    Box(Modifier.fillMaxWidth().height(280.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = UiTokens.Semantic.ACCENT)
                    }
                } else {
                    // 接口地址
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(AppText.get(R.string.model_endpoint), Modifier.weight(1f),
                            color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 12.sp)
                        Text(if (busy) AppText.get(R.string.model_fetching) else AppText.get(R.string.model_fetch),
                            color = UiTokens.Semantic.ACCENT, fontSize = 11.sp,
                            modifier = Modifier.clickable(enabled = !busy) {
                                error = null
                                scope.launch {
                                    busy = true
                                    val result = ModelConfigRepo.fetchModels(context, endpoint, apiKey)
                                    busy = false
                                    result.onSuccess { models = it }
                                        .onFailure { error = AppText.get(R.string.model_fetch_failed, it.message ?: "") }
                                }
                            })
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = endpoint, onValueChange = { endpoint = it },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        textStyle = TextStyle(fontSize = 12.5.sp, color = UiTokens.Semantic.TEXT_PRIMARY),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = UiTokens.Semantic.FOCUS_BORDER, unfocusedBorderColor = UiTokens.Semantic.UNFOCUS_BORDER,
                            cursorColor = UiTokens.Semantic.ACCENT),
                        shape = RoundedCornerShape(12.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    // API 密钥
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(AppText.get(R.string.model_api_key), Modifier.weight(1f),
                            color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 12.sp)
                        Text(AppText.get(R.string.model_key_local), color = UiTokens.Semantic.TEXT_PLACEHOLDER, fontSize = 10.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = apiKey, onValueChange = { apiKey = it },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        textStyle = TextStyle(fontSize = 12.5.sp, color = UiTokens.Semantic.TEXT_PRIMARY),
                        singleLine = true,
                        visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            Icon(painterResource(if (keyVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                                null, Modifier.size(18.dp).clickable { keyVisible = !keyVisible },
                                tint = UiTokens.Semantic.TEXT_MUTED_ALT)
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = UiTokens.Semantic.FOCUS_BORDER, unfocusedBorderColor = UiTokens.Semantic.UNFOCUS_BORDER,
                            cursorColor = UiTokens.Semantic.ACCENT),
                        shape = RoundedCornerShape(12.dp),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(AppText.get(R.string.model_key_env_hint, ModelConfigRepo.KEY_ENV),
                        color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 10.sp)
                    Spacer(Modifier.height(8.dp))
                    // 模型（DropdownMenu 锚在按钮上）
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(AppText.get(R.string.model_list), Modifier.weight(1f),
                            color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 12.sp)
                        Text(AppText.get(R.string.model_fetched, models.size), color = UiTokens.Semantic.SUCCESS, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = selectedModel, onValueChange = {}, readOnly = true,
                            modifier = Modifier.fillMaxWidth().height(48.dp).clickable { expanded = true },
                            textStyle = TextStyle(fontSize = 12.5.sp, color = UiTokens.Semantic.TEXT_PRIMARY),
                            trailingIcon = {
                                Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp),
                                    tint = UiTokens.Semantic.TEXT_MUTED_ALT)
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = UiTokens.Semantic.ACCENT, unfocusedBorderColor = UiTokens.Semantic.ACCENT,
                                disabledBorderColor = UiTokens.Semantic.ACCENT),
                            shape = RoundedCornerShape(12.dp),
                            enabled = false,
                        )
                        DropdownMenu(
                            expanded = expanded, onDismissRequest = { expanded = false },
                            modifier = Modifier.fillMaxWidth(0.9f).background(AppTheme.colors.surfaceElevated),
                        ) {
                            models.forEach { m ->
                                val ctxLabel = if (m.contextLength >= 1_000_000) "${m.contextLength / 1_000_000}M"
                                    else if (m.contextLength >= 1000) "${m.contextLength / 1000}K" else ""
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(m.name, fontSize = 12.sp, color = UiTokens.Semantic.TEXT_PRIMARY,
                                                modifier = Modifier.weight(1f))
                                            if (ctxLabel.isNotEmpty()) Text(ctxLabel, fontSize = 10.sp, color = UiTokens.Semantic.TEXT_MUTED_ALT)
                                            if (m.name == selectedModel) Icon(painterResource(R.drawable.ic_tasks), null,
                                                Modifier.size(14.dp), tint = UiTokens.Semantic.ACCENT)
                                        }
                                    },
                                    onClick = { selectedModel = m.name; expanded = false },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = {
                                error = null
                                scope.launch {
                                    busy = true
                                    val result = ModelConfigRepo.testConnection(context, endpoint, apiKey)
                                    busy = false
                                    result.onSuccess { latency = it }
                                        .onFailure { error = AppText.get(R.string.model_test_failed, it.message ?: "") }
                                }
                            },
                            enabled = !busy,
                            shape = RoundedCornerShape(20.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = UiTokens.Semantic.ACCENT),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text(if (busy) AppText.get(R.string.model_testing) else AppText.get(R.string.model_test), fontSize = 12.sp)
                        }
                        Spacer(Modifier.weight(1f))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(
                                if (latency != null) UiTokens.Semantic.SUCCESS else UiTokens.Semantic.TEXT_PLACEHOLDER))
                            Spacer(Modifier.width(5.dp))
                            Text(latency?.let { AppText.get(R.string.model_connected, it) }
                                ?: AppText.get(R.string.model_not_tested),
                                color = if (latency != null) UiTokens.Semantic.SUCCESS else UiTokens.Semantic.TEXT_PLACEHOLDER, fontSize = 10.sp)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            error = null
                            scope.launch {
                                busy = true
                                val (ok, msg) = ModelConfigRepo.saveAndApply(context, endpoint, apiKey, selectedModel)
                                busy = false
                                if (ok) {
                                    Toast.makeText(context, AppText.get(R.string.model_saved), Toast.LENGTH_SHORT).show()
                                    onDismiss()
                                } else error = AppText.get(R.string.model_save_failed, msg)
                            }
                        },
                        enabled = !busy && selectedModel.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(23.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = UiTokens.Semantic.ACCENT),
                    ) {
                        Text(if (busy) AppText.get(R.string.common_saving) else AppText.get(R.string.model_save_apply), fontSize = 14.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(UiTokens.Semantic.WARN))
                        Spacer(Modifier.width(5.dp))
                        Text(AppText.get(R.string.model_unsaved_hint), color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 10.sp)
                    }
                    error?.let { msg ->
                        Spacer(Modifier.height(6.dp))
                        Text(msg, color = UiTokens.Semantic.RED_STRONG, fontSize = 11.sp, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}
