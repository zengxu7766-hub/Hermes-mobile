package io.hermes.android.runtime

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 应用内更新引擎（关于页入口）。
 *
 * 两层更新：
 *  - Hermes 核心：官方自带 `hermes update`，在 PRoot 内执行即可（保留用户配置/技能/记忆）
 *  - 运行环境（glibc rootfs）：整包替换成本高、风险大，引导走「重新安装」流程
 *
 * 状态写入 [state] 供关于页渲染进度与结果。
 */
object HermesUpdater {
    data class UpdateState(
        val busy: Boolean = false,
        val kind: String = "",          // "hermes" / "environment"
        val detail: String = "",
        val log: String = "",
        val error: String? = null,
        val success: Boolean = false,
    )

    val state = MutableStateFlow(UpdateState())

    private fun root(context: Context) = File(context.filesDir, "runtime-data/ubuntu")

    /** 读取已安装组件版本，供关于页显示。 */
    fun installedVersions(context: Context): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val r = root(context)
        val rootfsMarker = File(r, ".hermes-rootfs.json")
        if (rootfsMarker.isFile) {
            val id = runCatching { JSONObject(rootfsMarker.readText()).optString("id") }.getOrDefault("")
            result["运行环境"] = id.ifBlank { "已安装" }
        }
        val hermesMarker = File(context.filesDir, "manager/components/hermes.json")
        if (hermesMarker.isFile) {
            val version = runCatching { JSONObject(hermesMarker.readText()).optString("version") }.getOrDefault("")
            result["Hermes 核心"] = version.ifBlank { "已安装" }
        }
        return result
    }

    /** 更新 Hermes 核心：在 PRoot 内执行官方 `hermes update`。 */
    suspend fun updateHermes(context: Context) = withContext(Dispatchers.IO) {
        if (state.value.busy) return@withContext
        state.value = UpdateState(busy = true, kind = "hermes", detail = "正在更新 Hermes 核心…")
        coroutineScope {
            val runtime = BootstrapRuntime(context)
            // hermes 命令位于 ~/.local/bin；用登录 shell 保证 PATH 正确
            val script = """
                set -e
                export HOME=/root
                export HERMES_HOME=/root/.hermes
                export PATH=/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
                hermes update --yes
                echo HERMES_UPDATE_OK
            """.trimIndent()
            val process = runtime.processBuilder("/bin/sh", "-c", script).start()
            val reader = async(Dispatchers.IO) {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line -> state.update { it.copy(log = (it.log + line + "\n").takeLast(6000)) } }
                }
            }
            try {
                withTimeout(20 * 60_000L) {
                    while (process.isAlive) delay(500)
                    reader.await()
                }
                val code = process.exitValue()
                if (code != 0) throw IllegalStateException("hermes update 退出码 $code")
                val marker = File(context.filesDir, "manager/components/hermes.json")
                marker.writeText(JSONObject()
                    .put("version", "official-${ComponentManifest.HERMES_CHANNEL}")
                    .put("installedAt", System.currentTimeMillis()).toString())
                state.update { it.copy(busy = false, success = true, detail = "Hermes 核心已更新") }
            } catch (e: Exception) {
                state.update { it.copy(busy = false, error = e.message ?: "更新失败") }
                throw e
            } finally {
                if (process.isAlive) {
                    process.destroy()
                    if (!process.waitFor(8, TimeUnit.SECONDS)) process.destroyForcibly()
                }
                reader.cancel()
            }
        }
    }

    /** 重置状态（对话框关闭时调用）。 */
    fun reset() { state.value = UpdateState() }
}
