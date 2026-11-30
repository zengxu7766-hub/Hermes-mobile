package io.hermes.android

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.hermes.android.runtime.MessagePlatform
import io.hermes.android.runtime.MessagingConfigRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 字段类型：纯文本 / 密码（可切换明文） / 多行文本 / 逗号分隔标签。 */
enum class ChannelFieldType { TEXT, PASSWORD, TEXTAREA, TAGLIST }

/** 单个配置字段的 schema：全部来自注册表，弹窗组件不认识具体通道。 */
data class ChannelFieldSchema(
    val key: String,
    val label: String,
    val type: ChannelFieldType = ChannelFieldType.TEXT,
    val placeholder: String = "",
    val required: Boolean = false,
)

/** 通道配置 schema：id / 名称 / 图标 / 说明 / 启用开关 config key / 字段列表。 */
data class ChannelConfigSchema(
    val id: String,
    val name: String,
    val iconRes: Int,
    val iconTint: Color,
    val iconBg: Color,
    val description: String,
    val enabledKey: String,
    val fields: List<ChannelFieldSchema>,
)

/**
 * 通道 schema 注册表。新增通道只需在这里加一份 schema，弹窗组件零改动。
 * 字段沿用 Hermes 官方 .env / config.yaml 配置。
 */
object ChannelConfigRegistry {
    fun schema(platform: MessagePlatform): ChannelConfigSchema = when (platform) {
        MessagePlatform.QQ -> ChannelConfigSchema(
            id = "qq", name = AppText.get(R.string.channel_name_qq),
            iconRes = R.drawable.platform_qq, iconTint = Color.Unspecified, iconBg = UiTokens.Semantic.TILE_QQ,
            description = AppText.get(R.string.channel_desc_qq),
            enabledKey = "platforms.qqbot.enabled",
            fields = listOf(
                ChannelFieldSchema("QQ_APP_ID", AppText.get(R.string.channel_field_app_id), required = true),
                ChannelFieldSchema("QQ_CLIENT_SECRET", AppText.get(R.string.channel_field_app_secret),
                    type = ChannelFieldType.PASSWORD, required = true),
                ChannelFieldSchema("QQ_ALLOWED_USERS", AppText.get(R.string.channel_field_allowed_openid),
                    type = ChannelFieldType.TAGLIST, placeholder = AppText.get(R.string.channel_hint_allowed_openid)),
            )
        )
        MessagePlatform.WECHAT -> ChannelConfigSchema(
            id = "wechat", name = AppText.get(R.string.channel_name_wechat),
            iconRes = R.drawable.ic_platform_wechat, iconTint = Color.Unspecified, iconBg = UiTokens.Semantic.TILE_WECHAT,
            description = AppText.get(R.string.channel_desc_wechat),
            enabledKey = "platforms.weixin.enabled",
            fields = listOf(
                ChannelFieldSchema("WEIXIN_ACCOUNT_ID", AppText.get(R.string.channel_field_wx_account), required = true),
                ChannelFieldSchema("WEIXIN_TOKEN", AppText.get(R.string.channel_field_wx_token),
                    type = ChannelFieldType.PASSWORD, required = true),
                ChannelFieldSchema("WEIXIN_BASE_URL", AppText.get(R.string.channel_field_wx_base),
                    placeholder = AppText.get(R.string.channel_hint_wx_base)),
                ChannelFieldSchema("WEIXIN_ALLOWED_USERS", AppText.get(R.string.channel_field_allowed_id),
                    type = ChannelFieldType.TAGLIST, placeholder = AppText.get(R.string.channel_hint_allowed_id)),
            )
        )
        MessagePlatform.FEISHU -> ChannelConfigSchema(
            id = "feishu", name = AppText.get(R.string.channel_name_feishu),
            iconRes = R.drawable.ic_platform_feishu, iconTint = Color.Unspecified, iconBg = UiTokens.Semantic.TILE_QQ,
            description = AppText.get(R.string.channel_desc_feishu),
            enabledKey = "platforms.feishu.enabled",
            fields = listOf(
                ChannelFieldSchema("FEISHU_APP_ID", AppText.get(R.string.channel_field_fs_app_id), required = true),
                ChannelFieldSchema("FEISHU_APP_SECRET", AppText.get(R.string.channel_field_app_secret),
                    type = ChannelFieldType.PASSWORD, required = true),
                ChannelFieldSchema("FEISHU_DOMAIN", AppText.get(R.string.channel_field_fs_domain),
                    placeholder = AppText.get(R.string.channel_hint_fs_domain)),
                ChannelFieldSchema("FEISHU_CONNECTION_MODE", AppText.get(R.string.channel_field_fs_mode),
                    placeholder = AppText.get(R.string.channel_hint_fs_mode)),
                ChannelFieldSchema("FEISHU_ALLOWED_USERS", AppText.get(R.string.channel_field_fs_allowed),
                    type = ChannelFieldType.TAGLIST, placeholder = AppText.get(R.string.channel_hint_fs_allowed)),
            )
        )
    }
}

/**
 * 通用消息通道配置弹窗：居中白卡 + 遮罩 + schema 驱动字段。
 * 组件本身不认识任何具体通道，全部文案/字段来自 [schema]。
 * 保存真实写入 Hermes 的 ~/.hermes/.env 与 config.yaml（沿用 MessagingConfigRepo）。
 */
@Composable
fun ChannelConfigDialog(
    schema: ChannelConfigSchema,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var values by remember(schema.id) { mutableStateOf(mapOf<String, String>()) }
    var enabled by remember(schema.id) { mutableStateOf(false) }
    var snapshot by remember(schema.id) { mutableStateOf<Pair<Map<String, String>, Boolean>?>(null) }
    var loaded by remember(schema.id) { mutableStateOf(false) }
    var saving by remember(schema.id) { mutableStateOf(false) }
    var error by remember(schema.id) { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember(schema.id) { mutableStateOf(false) }
    val passwordVisible = remember(schema.id) { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(schema.id) {
        val env = withContext(Dispatchers.IO) { MessagingConfigRepo.readEnv(context, schema.fields.map { it.key }) }
        val loadedValues = schema.fields.associate { it.key to (env[it.key] ?: "") }
        val loadedEnabled = withContext(Dispatchers.IO) { MessagingConfigRepo.getEnabled(context, schema.enabledKey) }
        values = loadedValues
        enabled = loadedEnabled
        snapshot = loadedValues to loadedEnabled
        loaded = true
    }

    val dirty = snapshot != null && (values != snapshot!!.first || enabled != snapshot!!.second)

    fun attemptDismiss() {
        if (saving) return
        if (dirty) showDiscardConfirm = true else onDismiss()
    }

    fun save() {
        if (saving) return
        val missing = schema.fields.filter { it.required && values[it.key].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            error = AppText.get(R.string.channel_required_hint, missing.joinToString { it.label })
            return
        }
        saving = true; error = null
        scope.launch {
            // 1) 凭据写入 ~/.hermes/.env
            val (okEnv, msgEnv) = withContext(Dispatchers.IO) { MessagingConfigRepo.writeEnv(context, values) }
            // 2) 开关写入 config.yaml 的 platforms.<id>.enabled
            val (okEnabled, msgEnabled) = withContext(Dispatchers.IO) {
                MessagingConfigRepo.setEnabled(context, schema.enabledKey, enabled)
            }
            // 3) 读回校验：确认 .env 的键真的落地（防"假成功"）
            val reread = withContext(Dispatchers.IO) { MessagingConfigRepo.readEnv(context, schema.fields.map { it.key }) }
            val envPersisted = schema.fields.all { reread[it.key] == (values[it.key] ?: "") }
            val enabledPersisted = withContext(Dispatchers.IO) {
                MessagingConfigRepo.getEnabled(context, schema.enabledKey)
            } == enabled
            saving = false
            when {
                !okEnv -> error = msgEnv.ifBlank { AppText.get(R.string.cfg_save_env_failed) }
                !okEnabled -> error = msgEnabled.ifBlank { AppText.get(R.string.cfg_save_enabled_failed) }
                !envPersisted -> error = AppText.get(R.string.cfg_save_env_verify_failed)
                !enabledPersisted -> error = AppText.get(R.string.cfg_save_enabled_verify_failed)
                else -> {
                    snapshot = values to enabled
                    Toast.makeText(context, AppText.get(R.string.cfg_saved), Toast.LENGTH_SHORT).show()
                    onSaved()
                }
            }
        }
    }

    Dialog(
        onDismissRequest = { attemptDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = false),
    ) {
        // 遮罩
        Box(
            Modifier.fillMaxSize()
                .background(UiTokens.Semantic.DIALOG_SCRIM)
                .clickable(enabled = true, onClick = { attemptDismiss() })
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            // 弹窗卡片（点击不穿透到遮罩）
            Column(
                Modifier.fillMaxWidth()
                    .wrapContentHeight()
                    .shadow(28.dp, RoundedCornerShape(22.dp), ambientColor = UiTokens.Semantic.DIALOG_SCRIM_ALT)
                    .clip(RoundedCornerShape(22.dp))
                    .border(1.dp, AppTheme.colors.surfaceElevated, RoundedCornerShape(22.dp))
                    .background(AppTheme.colors.surfaceElevated)
                    .clickable(enabled = false, onClick = {})
                    .padding(horizontal = 20.dp, vertical = 20.dp),
            ) {
                if (!loaded) {
                    Box(Modifier.fillMaxWidth().height(280.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = UiTokens.Semantic.ACCENT)
                    }
                } else {
                    // 顶部图标 + 关闭按钮
                    Box(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(schema.iconBg),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(painterResource(schema.iconRes), null, Modifier.size(30.dp), tint = schema.iconTint)
                            }
                        }
                        Box(
                            Modifier.size(26.dp).clip(CircleShape).background(UiTokens.Semantic.ICON_BG_GRAY)
                                .clickable { attemptDismiss() }.align(Alignment.TopEnd),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.ic_close), AppText.get(R.string.ui_close),
                                Modifier.size(14.dp), tint = UiTokens.Semantic.TEXT_MUTED_ALT)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(schema.name + AppText.get(R.string.cfg_channel_title),
                        Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                        color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 16.5.sp,
                        style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(schema.description, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                        color = UiTokens.Semantic.TEXT_MUTED_ALT, fontSize = 10.5.sp, lineHeight = 16.sp)
                    Spacer(Modifier.height(16.dp))

                    // 启用开关
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(AppText.get(R.string.channel_enable, schema.name), Modifier.weight(1f),
                            color = UiTokens.Semantic.TEXT_PRIMARY, fontSize = 14.sp)
                        Switch(checked = enabled, onCheckedChange = { enabled = it })
                    }
                    Spacer(Modifier.height(12.dp))

                    // 字段区：超高时内部滚动，保存按钮固定在底部
                    Column(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        schema.fields.forEach { field ->
                            val isPassword = field.type == ChannelFieldType.PASSWORD
                            val visible = passwordVisible[field.key] == true
                            OutlinedTextField(
                                value = values[field.key] ?: "",
                                onValueChange = { values = values + (field.key to it) },
                                modifier = Modifier.fillMaxWidth().height(50.dp),
                                enabled = enabled,
                                label = { Text(field.label, fontSize = 12.sp) },
                                placeholder = field.placeholder.takeIf { it.isNotBlank() }?.let { { Text(it, fontSize = 11.sp) } },
                                singleLine = field.type != ChannelFieldType.TEXTAREA,
                                maxLines = if (field.type == ChannelFieldType.TEXTAREA) 3 else 1,
                                textStyle = TextStyle(fontSize = 13.sp),
                                visualTransformation = if (isPassword && !visible) PasswordVisualTransformation()
                                    else VisualTransformation.None,
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                    keyboardType = if (isPassword) KeyboardType.Password else KeyboardType.Text),
                                trailingIcon = if (isPassword) {
                                    {
                                        TextButton(onClick = { passwordVisible[field.key] = !visible }) {
                                            Text(AppText.get(if (visible) R.string.channel_hide else R.string.channel_show),
                                                fontSize = 11.sp)
                                        }
                                    }
                                } else null,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = UiTokens.Semantic.FOCUS_BORDER,
                                    unfocusedBorderColor = UiTokens.Semantic.UNFOCUS_BORDER_ALT,
                                    disabledBorderColor = UiTokens.Semantic.DIVIDER,
                                ),
                                shape = RoundedCornerShape(12.dp),
                            )
                        }
                    }
                    error?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, color = UiTokens.Semantic.ERROR, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = { save() },
                        enabled = enabled && !saving && dirty,
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(23.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = UiTokens.Semantic.ACCENT,
                            disabledContainerColor = UiTokens.Semantic.BLUE_DISABLED,
                        ),
                    ) {
                        Text(AppText.get(if (saving) R.string.common_saving else R.string.common_save),
                            color = AppTheme.colors.onSurfaceElevated, fontSize = 13.5.sp)
                    }
                }
            }
        }
    }

    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text(AppText.get(R.string.channel_discard_title)) },
            text = { Text(AppText.get(R.string.channel_discard_message)) },
            confirmButton = {
                TextButton(onClick = { showDiscardConfirm = false; onDismiss() }) {
                    Text(AppText.get(R.string.channel_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) { Text(AppText.get(R.string.channel_continue_edit)) }
            },
        )
    }
}
