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

    /** 已安装环境版本，供关于页逐项展示。全部为容器环境内自动探测所得。 */
    data class EnvironmentVersions(
        val hermes: String? = null,
        val ubuntu: String? = null,
        val node: String? = null,
        val python: String? = null,
        val npm: String? = null,
        val pnpm: String? = null,
    )

    /**
     * 在 PRoot guest 内并行探测 Hermes / Ubuntu / Node / Python / npm / pnpm 版本。
     * 单项探测失败返回 null，由 UI 显示友好提示；整体失败返回全 null。
     * 用一条脚本一次启动进程，避免多次进程启动开销；每条结果以 `KEY=value` 标记，
     * 用罕见分隔符包裹以便稳健解析，失败输出 `KEY=`（空值）。
     */
    suspend fun detectEnvironmentVersions(context: Context): EnvironmentVersions = withContext(Dispatchers.IO) {
        // 未初始化环境时不要启动 PRoot（会失败或卡住），直接返回空值由 UI 友好提示。
        val runtimeReady = File(root(context), ".hermes-rootfs.json").isFile ||
            File(root(context), ".hermes-bootstrap.json").isFile
        if (!runtimeReady) return@withContext EnvironmentVersions()
        val script = """
            export HOME=/root
            export HERMES_HOME=/root/.hermes
            # Node/npm/pnpm 装在 Harness 环境里，不在基础 PATH 中；先动态定位其 bin 目录。
            NODE_BIN=""
            for d in /manager/extensions/harness/program/node/bin /root/.local/bin /usr/local/bin; do
                if [ -x "${'$'}d/node" ]; then NODE_BIN="${'$'}d"; break; fi
            done
            # 兜底：常见安装目录浅层搜索（限深度，避免扫描整个 rootfs 拖慢探测）。
            if [ -z "${'$'}NODE_BIN" ]; then
                FOUND=${'$'}(find /manager /opt /usr/local /root/.nvm -maxdepth 6 -type f -name node -perm -u+x 2>/dev/null | head -1)
                if [ -n "${'$'}FOUND" ]; then NODE_BIN=${'$'}(dirname "${'$'}FOUND"); fi
            fi
            if [ -n "${'$'}NODE_BIN" ]; then export PATH="${'$'}NODE_BIN:${'$'}PATH"; fi
            echo '__HM_BEGIN__'
            echo "HERMES=${'$'}(hermes --version 2>/dev/null | head -1 || true)"
            echo "UBUNTU=${'$'}(grep -E '^(PRETTY_NAME|VERSION_ID)=' /etc/os-release 2>/dev/null | sed 's/^[^=]*=//' | tr '\n' ' ' | xargs)"
            echo "NODE=${'$'}(node --version 2>/dev/null | head -1 || true)"
            echo "PYTHON=${'$'}(python3 --version 2>/dev/null || true)"
            echo "NPM=${'$'}(npm --version 2>/dev/null | head -1 || true)"
            echo "PNPM=${'$'}(pnpm --version 2>/dev/null | head -1 || true)"
            echo '__HM_END__'
        """.trimIndent()
        val output = runCatching {
            val proc = BootstrapRuntime(context).processBuilder("/bin/sh", "-lc", script).start()
            val text = proc.inputStream.bufferedReader().use { it.readText() }
            if (!proc.waitFor(20, TimeUnit.SECONDS)) proc.destroyForcibly()
            text
        }.getOrDefault("")
        fun extract(key: String): String? {
            val line = output.lineSequence().firstOrNull { it.startsWith("$key=") } ?: return null
            return line.removePrefix("$key=").trim().ifBlank { null }
        }
        return@withContext EnvironmentVersions(
            hermes = extract("HERMES"),
            ubuntu = extract("UBUNTU"),
            node = extract("NODE"),
            python = extract("PYTHON"),
            npm = extract("NPM"),
            pnpm = extract("PNPM"),
        )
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

    data class CheckResult(val available: Boolean, val message: String, val raw: String)

    /**
     * 检查 Hermes 是否有新版本——对齐官方 WebUI 的实现：执行 `hermes update --check`，
     * 它在 guest 内用本地 git 仓库比对远端 release/分支，输出 "Update available" 或
     * "Up to date"，不依赖 GitHub Release 打包资产（官方源没有这些资产）。
     */
    suspend fun checkUpdate(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val runtime = BootstrapRuntime(context)
        val script = """
            export HOME=/root
            export HERMES_HOME=/root/.hermes
            export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin
            hermes update --check 2>&1
            echo __CHECK_EXIT=$?
        """.trimIndent()
        val proc = runtime.processBuilder("/bin/bash", "-lc", script).start()
        val output = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
        if (!proc.waitFor(90, java.util.concurrent.TimeUnit.SECONDS)) proc.destroyForcibly()
        val available = Regex("Update available|Selected release available", RegexOption.IGNORE_CASE).containsMatchIn(output)
        val upToDate = Regex("Up to date|No newer release|Already up to date", RegexOption.IGNORE_CASE).containsMatchIn(output)
        val message = when {
            available -> "Hermes 有新版本可用，请到「关于 → 应用内更新」执行更新"
            upToDate -> "Hermes 已是最新版本"
            output.isBlank() -> "无法获取更新信息，请检查网络后重试"
            else -> output.lines().filter { it.isNotBlank() }.takeLast(3).joinToString(" ").take(200)
        }
        CheckResult(available, message, output.take(4000))
    }
}
