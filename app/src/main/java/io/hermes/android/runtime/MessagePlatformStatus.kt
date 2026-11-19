package io.hermes.android.runtime

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

enum class MessagePlatform(val types: Set<String>, val minimumVersion: String) {
    QQ(setOf("qq_official", "qq_official_webhook", "qqbot"), "4.0.0"),
    WECHAT(setOf("weixin_oc", "weixin"), "4.22.0"),
    FEISHU(setOf("feishu", "lark"), "4.0.0")
}

enum class AdapterState { UNCONFIGURED, DISABLED, STOPPED, STARTING, RUNNING, ERROR, UNKNOWN, UNSUPPORTED }
data class MessagePlatformStatus(val platform: MessagePlatform, val state: AdapterState = AdapterState.UNKNOWN,
    val total: Int = 0, val running: Int = 0)

/** Only configuration counts and expiring observer status leave the private data directory. */
internal class MessagePlatformStatusReader(private val context: Context) {
    fun read(nonce: String?, serviceRunning: Boolean, serviceStarting: Boolean): List<MessagePlatformStatus> {
        // Hermes Mobile：绑定状态以 guest 内 Hermes 实际配置为准（~/.hermes/.env + config.yaml）。
        // 宿主侧直接读文件映射路径（filesDir/runtime-data/ubuntu/root/.hermes/...），无需进 PRoot。
        val hermesEnv = listOf(
            File(context.filesDir, "runtime-data/ubuntu/root/.hermes/.env"),
            File(context.filesDir, "runtime-data/ubuntu/root/root/.local/share/hermes/.env"),
            File(context.filesDir, "runtime-data/ubuntu/root/root/.hermes/.env"),
        ).firstOrNull { it.isFile }
        if (hermesEnv != null) {
            val text = runCatching { hermesEnv.readText(Charsets.UTF_8) }.getOrDefault("")
            val hasKey = { key: String -> text.lines().any {
                val t = it.trim()
                t.startsWith("$key=") && t.substringAfter('=', "").trim().isNotEmpty() && !t.startsWith("#")
            } }
            val qqConfigured = hasKey("QQ_APP_ID") && hasKey("QQ_CLIENT_SECRET")
            val wxConfigured = hasKey("WEIXIN_ACCOUNT_ID") || hasKey("WEIXIN_TOKEN")
            val fsConfigured = hasKey("FEISHU_APP_ID") && hasKey("FEISHU_APP_SECRET")
            fun status(configured: Boolean) = if (configured)
                (if (serviceRunning) AdapterState.RUNNING else AdapterState.STOPPED) else AdapterState.UNCONFIGURED
            return listOf(
                MessagePlatformStatus(MessagePlatform.QQ, status(qqConfigured), if (qqConfigured) 1 else 0,
                    if (qqConfigured && serviceRunning) 1 else 0),
                MessagePlatformStatus(MessagePlatform.WECHAT, status(wxConfigured), if (wxConfigured) 1 else 0,
                    if (wxConfigured && serviceRunning) 1 else 0),
                MessagePlatformStatus(MessagePlatform.FEISHU, status(fsConfigured), if (fsConfigured) 1 else 0,
                    if (fsConfigured && serviceRunning) 1 else 0),
            )
        }
        val file = File(context.filesDir, "persistent/hermes/data/cmd_config.json")
        if (!file.exists()) return MessagePlatform.entries.map { MessagePlatformStatus(it, AdapterState.UNCONFIGURED) }
        return runCatching {
            require(file.isFile && file.length() <= 8 * 1024 * 1024)
            val bytes = file.readBytes()
            val config = JSONObject(bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF"))
            val array = config.optJSONArray("platform")
            require(!config.has("platform") || array != null)
            val configs = (0 until (array?.length() ?: 0)).map { array!!.getJSONObject(it) }
            val observation = runCatching {
                require(!nonce.isNullOrEmpty())
                val snapshot = File(context.filesDir, "persistent/manager/platform-observation.json")
                require(snapshot.isFile && snapshot.length() <= 128 * 1024)
                JSONObject(snapshot.readText()).also {
                    require(it.getInt("schema") == 1 && it.getString("nonce") == nonce)
                    require(SystemClock.elapsedRealtime() - it.getLong("elapsedMs") in 0..12_000)
                    require(it.getString("configDigest") == digest(nonce, bytes))
                }
            }.getOrNull()
            val reports = observation?.optJSONArray("adapters")
            MessagePlatform.entries.map { platform ->
                val selected = configs.filter { it.optString("type") in platform.types }
                val enabled = selected.filter { it.optBoolean("enable", true) }
                val states = enabled.map { item ->
                    val key = digest(nonce.orEmpty(), (item.optString("type") + "\u0000" + item.optString("id")).toByteArray())
                    val matching = (0 until (reports?.length() ?: 0)).mapNotNull { reports?.optJSONObject(it) }
                        .filter { it.optString("key") == key }
                    matching.singleOrNull()?.optString("status") ?: "unknown"
                }
                val running = states.count { it == "running" }
                val sources = File(context.filesDir, "runtime-data/ubuntu/opt/hermes/hermes/core/platform/sources")
                val supported = !sources.isDirectory || (if (platform == MessagePlatform.WECHAT)
                    File(sources, "weixin_oc/weixin_oc_adapter.py").isFile
                    else File(sources, "qqofficial").isDirectory || File(sources, "qqofficial_webhook").isDirectory)
                val state = when {
                    !supported -> AdapterState.UNSUPPORTED
                    selected.isEmpty() -> AdapterState.UNCONFIGURED
                    enabled.isEmpty() -> AdapterState.DISABLED
                    serviceStarting -> AdapterState.STARTING
                    !serviceRunning -> AdapterState.STOPPED
                    "error" in states -> AdapterState.ERROR
                    "unknown" in states -> AdapterState.UNKNOWN
                    states.all { it == "running" } -> AdapterState.RUNNING
                    "pending" in states -> AdapterState.STARTING
                    else -> AdapterState.STOPPED
                }
                MessagePlatformStatus(platform, state, selected.size, running)
            }
        }.getOrElse { MessagePlatform.entries.map { MessagePlatformStatus(it) } }
    }

    private fun digest(nonce: String, bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").run {
        update((nonce + ":").toByteArray()); digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
