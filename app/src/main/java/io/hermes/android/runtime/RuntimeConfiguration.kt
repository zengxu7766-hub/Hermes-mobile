package io.hermes.android.runtime

import io.hermes.android.requireLocalized
import io.hermes.android.LocalizedStateException
import io.hermes.android.LocalizedFailure

import io.hermes.android.AppText
import io.hermes.android.R

import android.content.Context
import android.util.AtomicFile
import android.system.Os
import io.hermes.android.core.LocalEndpoint
import io.hermes.android.core.ServiceId
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.security.SecureRandom

data class WebUiConnection(
    val endpoint: LocalEndpoint? = null,
    val enabled: Boolean = true,
    val note: String? = null,
    val lanEnabled: Boolean = false,
)

/** Seed the Hermes core without creating any message-platform adapters. */
class RuntimeConfiguration(private val persistent: File, private val rootfs: File) {
    constructor(context: Context) : this(File(context.filesDir, "persistent"), File(context.filesDir, "runtime-data/ubuntu"))

    private companion object {
        /** 旧版本写入 cmd_config.json 的 dashboard.port 遗留值：6185（更早）与 9119（dashboard 时代）。 */
        val LEGACY_DASHBOARD_PORTS = setOf(6185, 9119)
    }

    fun prepareDefaults() {
        listOf("home", "hermes/data", "manager").forEach { File(persistent, it).mkdirs() }
        val hermes = File(persistent, "hermes/data/cmd_config.json")
        if (!DurableFiles.exists(hermes)) {
            writeNew(File(persistent, "manager/hermes-initial-password"), "Aa7" + secret(20))
            writeNew(hermes, JSONObject().put("dashboard", JSONObject()
                .put("host", "127.0.0.1").put("port", ServiceId.HERMES.defaultPort)).put("platform", JSONArray()).toString(2))
        } else migrateDashboardPort(hermes)
    }

    /**
     * 把旧版本写入的 dashboard.port 迁到当前 [ServiceId.HERMES.defaultPort]。
     *
     * 历史遗留值有两代：更早的 6185，以及 dashboard 时代的 9119。v1.0.0 起网页端改为
     * gateway 的 Webapp 监听器，默认 9120。这里**只迁移这两个已知遗留值**，用户自行
     * 设置的其他端口原样保留（不做无条件覆盖，避免抹掉用户的主动配置）。
     * 只改 port 一个字段，其余配置原样保留；任何异常静默放弃，不阻塞启动（下次启动会重试）。
     */
    private fun migrateDashboardPort(file: File) {
        runCatching {
            if (!file.isFile || file.length() > 8 * 1024 * 1024) return@runCatching
            if (java.nio.file.Files.isSymbolicLink(file.toPath())) return@runCatching
            val document = JSONObject(file.readText(Charsets.UTF_8).removePrefix("\uFEFF"))
            val config = document.optJSONObject("dashboard") ?: return@runCatching
            val current = config.opt("port")?.toString()?.toIntOrNull() ?: return@runCatching
            if (current !in LEGACY_DASHBOARD_PORTS) return@runCatching
            config.put("port", ServiceId.HERMES.defaultPort)
            val mode = Os.stat(file.path).st_mode and 511
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            try {
                output.write(document.toString(2).toByteArray(Charsets.UTF_8))
                Os.fchmod(output.fd, mode)
                atomic.finishWrite(output)
            } catch (failure: Throwable) { atomic.failWrite(output); throw failure }
        }
    }

    fun read(id: ServiceId, recoverPendingWrite: Boolean = true): WebUiConnection = try {
        val file = File(persistent, "hermes/data/cmd_config.json")
        val document = if (file.exists() || File(file.path + ".bak").exists()) {
            // AtomicFile on older Android versions can leave the original in .bak.
            val backup = File(file.path + ".bak")
            if (recoverPendingWrite) AtomicFile(file).openRead().close()
            val selected = if (!recoverPendingWrite && backup.exists()) backup else file
            requireLocalized(selected.length() <= 8 * 1024 * 1024) { AppText.get(R.string.ui_configuration_file_too_large) }
            JSONObject(selected.inputStream().bufferedReader(Charsets.UTF_8).use { it.readText() }.removePrefix("\uFEFF"))
        } else JSONObject()
        val config = if (document.has("dashboard")) document.optJSONObject("dashboard")
            ?: throw LocalizedStateException(AppText.get(R.string.upstream_dashboard_config_invalid)) else JSONObject()
        val enabled = !config.has("enable") || (config.opt("enable") as? Boolean
            ?: throw LocalizedStateException(AppText.get(R.string.upstream_dashboard_enabled_invalid)))
        if (!enabled) WebUiConnection(enabled = false, note = AppText.get(R.string.ui_webui_is_disabled_in_project_configuration_the_service_process))
        else {
            val host = if (config.has("host")) config.opt("host") as? String else "127.0.0.1"
            val loopback = when (host) {
                "0.0.0.0", "127.0.0.1", "" -> "127.0.0.1"
                "::", "::1", "[::]", "[::1]" -> "::1"
                "localhost" -> "localhost"
                else -> throw LocalizedStateException(AppText.get(R.string.upstream_dashboard_host_invalid))
            }
            val rawPort = if (config.has("port")) config.get("port").toString() else id.defaultPort.toString()
            val port = rawPort.toIntOrNull()?.takeIf { it in 1024..65535 }
                ?: throw LocalizedStateException(AppText.get(R.string.upstream_dashboard_port_invalid))
            val https = run {
                val ssl = config.optJSONObject("ssl")
                ssl?.optBoolean("enable") == true && listOf("cert_file", "key_file").all {
                    guestFile(ssl.optString(it))?.isFile == true
                } && (ssl.optString("ca_certs").isBlank() || guestFile(ssl.optString("ca_certs"))?.isFile == true)
            }
            WebUiConnection(LocalEndpoint(port, loopback, if (https) "https" else "http"), note =
                if (https) AppText.get(R.string.ui_https_uses_system_certificate_verification_for_untrusted_certificates_ch) else null,
                lanEnabled = host == "0.0.0.0")
        }
    } catch (failure: Exception) {
        // Never expose raw JSON parse failures: the source line can contain credentials.
        WebUiConnection(note = if (failure is LocalizedFailure) failure.message else AppText.get(R.string.upstream_dashboard_config_invalid))
    }

    fun requireValidDashboard(): WebUiConnection = read(ServiceId.HERMES).also {
        if (it.enabled && it.endpoint == null) throw LocalizedStateException(it.note ?: AppText.get(R.string.upstream_dashboard_config_invalid))
    }

    /** One atomic file commit: interrupted changes leave either the old or requested host. */
    fun setLanAccess(id: ServiceId, enabled: Boolean) {
        try {
            val connection = read(id)
            require(connection.enabled && connection.endpoint != null)
            val file = File(persistent, "hermes/data/cmd_config.json")
            require(file.isFile && file.length() <= 8 * 1024 * 1024 && !java.nio.file.Files.isSymbolicLink(file.toPath()))
            val mode = Os.stat(file.path).st_mode and 511
            val document = JSONObject(file.readText(Charsets.UTF_8).removePrefix("\uFEFF"))
            val config = document.optJSONObject("dashboard")
                ?: JSONObject().also { document.put("dashboard", it) }
            config.put("host", if (enabled) "0.0.0.0" else "127.0.0.1")
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            try {
                output.write(document.toString(2).toByteArray(Charsets.UTF_8))
                Os.fchmod(output.fd, mode)
                atomic.finishWrite(output)
            } catch (failure: Throwable) { atomic.failWrite(output); throw failure }
            require(JSONObject(file.readText()).toString() == document.toString())
        } catch (_: Exception) {
            // JSON errors can include the line holding a credential.
            throw LocalizedStateException(AppText.get(R.string.ui_unable_to_save_lan_settings_check_webui_configuration_file))
        }
    }

    private fun guestFile(path: String): File? {
        if (path.isBlank()) return null
        val normalized = if (path.startsWith("~/")) "/persistent/home/" + path.removePrefix("~/") else path
        val file = if (normalized.startsWith("/persistent/")) File(persistent, normalized.removePrefix("/persistent/"))
            else File(rootfs, if (normalized.startsWith('/')) normalized.removePrefix("/") else "opt/hermes/$normalized")
        val canonical = file.canonicalFile
        return canonical.takeIf { it.toPath().startsWith(persistent.canonicalFile.toPath()) || it.toPath().startsWith(rootfs.canonicalFile.toPath()) }
    }

    private fun secret(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    private fun writeNew(file: File, value: String) {
        if (file.exists()) return
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try { output.write(value.toByteArray(Charsets.UTF_8)); atomic.finishWrite(output) }
        catch (failure: Throwable) { atomic.failWrite(output); throw failure }
    }
}
