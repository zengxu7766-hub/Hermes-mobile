package io.hermes.android

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.hermes.android.runtime.MessagingConfigRepo
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 消息通道原生配置页：QQ / 微信。字段与官方 .env / config.yaml 对齐。 */
class MessagingConfigActivity : LocalizedActivity() {
    private var platform = "QQ"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        platform = when (intent.getStringExtra("platform")) {
            "WECHAT" -> "微信"
            "FEISHU" -> "飞书"
            else -> "QQ"
        }
        setContent {
            ManagerTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MessagingConfigScreen(platform, onBack = { finish() })
                }
            }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable private fun MessagingConfigScreen(platform: String, onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val isQq = platform == "QQ"
    val isFeishu = platform == "飞书"
    // key -> (显示名, 是否密钥)
    val fields = when {
        isQq -> listOf(
            "QQ_APP_ID" to ("App ID" to false),
            "QQ_CLIENT_SECRET" to ("App Secret" to true),
            "QQ_ALLOWED_USERS" to ("允许的用户 OpenID（逗号分隔，留空=开放）" to false),
        )
        isFeishu -> listOf(
            "FEISHU_APP_ID" to ("App ID（cli_ 开头）" to false),
            "FEISHU_APP_SECRET" to ("App Secret" to true),
            "FEISHU_DOMAIN" to ("域名：feishu(国内) / lark(国际)" to false),
            "FEISHU_CONNECTION_MODE" to ("连接模式：websocket(推荐) / webhook" to false),
            "FEISHU_ALLOWED_USERS" to ("允许的用户 open_id（逗号分隔）" to false),
        )
        else -> listOf(
            "WEIXIN_ACCOUNT_ID" to ("账号 ID（扫码登录后获得）" to false),
            "WEIXIN_TOKEN" to ("Token（扫码登录自动保存，一般留空）" to true),
            "WEIXIN_ALLOWED_USERS" to ("允许的用户 ID（逗号分隔）" to false),
        )
    }
    val enabledKey = when {
        isQq -> "platforms.qqbot.enabled"
        isFeishu -> "platforms.feishu.enabled"
        else -> "platforms.weixin.enabled"
    }

    var values by remember { mutableStateOf(mapOf<String, String>()) }
    var enabled by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(platform) {
        val env = withContext(Dispatchers.IO) { MessagingConfigRepo.readEnv(context, fields.map { it.first }) }
        values = fields.associate { (key, _) -> key to (env[key] ?: "") }
        enabled = withContext(Dispatchers.IO) { MessagingConfigRepo.getEnabled(context, enabledKey) }
        loaded = true
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(platform + AppText.get(R.string.cfg_channel_title)) },
            navigationIcon = { IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), AppText.get(R.string.ui_go_back)) } },
        )
    }) { pad ->
        if (!loaded) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = androidx.compose.ui.Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        Column(Modifier.fillMaxSize().padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                when {
                    isQq -> "在 q.qq.com 创建机器人获取 App ID 与 App Secret；凭据保存在 ~/.hermes/.env。"
                    isFeishu -> "在 open.feishu.cn 创建企业自建应用并开启机器人能力；获取 App ID/Secret 后填入，推荐 websocket 模式。"
                    else -> "微信需在终端执行 hermes gateway setup 选 Weixin 扫码登录；此处可补充账号 ID 与访问策略。"
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()) {
                Text(when {
                    isQq -> "启用 QQ 机器人"
                    isFeishu -> "启用飞书"
                    else -> "启用微信"
                }, modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium)
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            fields.forEach { (key, label) ->
                OutlinedTextField(
                    values[key] ?: "", { v -> values = values + (key to v) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(label.first) }, singleLine = label.second,
                )
            }
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall,
                color = if (status.startsWith("OK")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            Spacer(Modifier.weight(1f))
            Button(onClick = {
                status = "..."
                (context as? MessagingConfigActivity)?.lifecycleScope?.launch {
                    // 收集当前草稿：从 values state 里读（前面 OutlinedTextField 直接改 draft，需同步）
                    val toWrite = values
                    val (ok, msg) = withContext(Dispatchers.IO) { MessagingConfigRepo.writeEnv(context, toWrite) }
                    val (ok2, _) = withContext(Dispatchers.IO) { MessagingConfigRepo.setEnabled(context, enabledKey, enabled) }
                    status = if (ok && ok2) "OK 已保存，重启网关生效" else "ERR: ${msg}"
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(AppText.get(R.string.cfg_save)) }
        }
    }
}
