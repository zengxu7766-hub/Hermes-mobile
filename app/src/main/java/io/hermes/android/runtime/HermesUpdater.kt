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
            # Hermes 会把 node/npm/pnpm 下载到 /root/.hermes/tools/<name>-<ver>-linux-arm64/，
            # 不在基础 PATH 中。用 glob 匹配这些目录（版本可变，不能写死），只加 Node 系工具，
            # 不动 python（系统 python3 已可探测），避免把 python 版本改成 tools 版。
            for d in /root/.hermes/tools/node-*/bin /root/.hermes/tools/npm-*/bin /root/.hermes/tools/pnpm-*; do
                if [ -d "${'$'}d" ]; then PATH="${'$'}d:${'$'}PATH"; fi
            done
            export PATH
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

    data class CheckResult(val available: Boolean, val message: String, val raw: String, val version: String? = null)

    /** 保存最近一次 Hermes 更新检查结果（供「查看待安装更新」弹窗读取，主动/自动检查都会写）。 */
    fun saveCheckResult(context: Context, available: Boolean, version: String?, message: String?) {
        context.getSharedPreferences("hermes_update_check", Context.MODE_PRIVATE).edit()
            .putBoolean("available", available)
            .putString("version", version)
            .putString("message", message)
            .putLong("at", System.currentTimeMillis())
            .apply()
    }

    data class SavedCheck(val available: Boolean, val version: String?, val message: String?, val at: Long)

    /** 读取最近一次检查结果；at=0 表示从未检查过。 */
    fun loadCheckResult(context: Context): SavedCheck {
        val p = context.getSharedPreferences("hermes_update_check", Context.MODE_PRIVATE)
        return SavedCheck(
            available = p.getBoolean("available", false),
            version = p.getString("version", null),
            message = p.getString("message", null),
            at = p.getLong("at", 0L),
        )
    }

    /**
     * 解析 vX.Y.Z 为可比较的三元组；非法返回 null。
     *
     * major 上限 99：官方每夜构建用 v2026.x.x 这类日期 tag，若因上游命名变化漏进筛选，
     * 2026 会被当成版本号从而误判"有新版"。真实语义版本 major 远低于该阈值。
     */
    private fun parseVersion(raw: String?): Triple<Int, Int, Int>? {
        if (raw == null) return null
        val m = Regex("""^v?(\d{1,5})\.(\d{1,5})\.(\d{1,5})$""").matchEntire(raw.trim()) ?: return null
        val major = m.groupValues[1].toInt()
        if (major > 99) return null
        return Triple(major, m.groupValues[2].toInt(), m.groupValues[3].toInt())
    }

    /** latest 是否严格高于 current（按 major→minor→patch 数值比较）。 */
    private fun isNewer(latest: Triple<Int, Int, Int>, current: Triple<Int, Int, Int>): Boolean =
        compareValuesBy(latest, current, { it.first }, { it.second }, { it.third }) > 0

    /**
     * 检查 Hermes 是否有新版本——只探测最新版本号，不下载任何更新包。
     *
     * 做法：在 guest 内对已安装的 hermes-agent git 仓库执行 `git ls-remote --tags`，
     * 只读取远端 tag 引用（不 fetch、不下载提交对象），筛出纯语义版本 vX.Y.Z
     * （任意 major；排除 v2026.x.x 日期 tag 与 rc./canary./abandoned- 前缀 tag），
     * 取最大者作为最新版本号；
     * 再读取当前 `hermes --version` 的版本号，做数值比较：
     *  - 最新 > 当前：提示有新版本
     *  - 最新 <= 当前（含相等）：提示已是最新版本，不提醒更新
     * 全流程不执行 `hermes update`（避免任何下载/安装副作用）。
     *
     * 注意：历史上这里只匹配 v0.x.x，官方发布 v1.0.0 后该规则会让检查永久停在 v0.23.6。
     */
    suspend fun checkUpdate(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val runtime = BootstrapRuntime(context)
        val script = """
            export HOME=/root
            export HERMES_HOME=/root/.hermes
            export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin
            AGENT_DIR=/root/.hermes/hermes-agent
            # 当前版本：hermes --version 形如 'Hermes Agent v1.0.0 (...)'，取第一个 vX.Y.Z
            CUR=${'$'}(hermes --version 2>/dev/null | grep -oE 'v[0-9]+\.[0-9]+\.[0-9]+' | head -1)
            echo __CURRENT=${'$'}CUR
            # 最新稳定版本：只查远端 tag 引用，不下载提交对象。
            # 只接受纯语义版本 vX.Y.Z（任意 major），并排除 v2026.x.x 形式的日期 tag；
            # 带前缀的 rc./canary./abandoned- 因不以 v 开头，已被上面的 ^v 排除。
            # 排序前去掉 v 前缀，否则 sort -n 遇到非数字会全部按 0 处理，导致排序失效。
            LATEST=${'$'}(cd ${'$'}AGENT_DIR 2>/dev/null && timeout 40 git ls-remote --tags --refs origin 2>/dev/null \
                | sed 's#.*refs/tags/##' \
                | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+${'$'}' \
                | grep -vE '^v20[0-9]{2}\.' \
                | sed 's/^v//' \
                | sort -t. -k1,1n -k2,2n -k3,3n | tail -1 \
                | sed 's/^/v/')
            echo __LATEST=${'$'}LATEST
        """.trimIndent()
        val proc = runtime.processBuilder("/bin/bash", "-lc", script).start()
        val output = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
        if (!proc.waitFor(90, java.util.concurrent.TimeUnit.SECONDS)) proc.destroyForcibly()

        val currentRaw = Regex("""__CURRENT=(\S+)""").find(output)?.groupValues?.get(1)
        val latestRaw = Regex("""__LATEST=(\S+)""").find(output)?.groupValues?.get(1)
        val current = parseVersion(currentRaw)
        val latest = parseVersion(latestRaw)

        when {
            latestRaw == null -> CheckResult(false, "无法获取最新版本信息，请检查网络后重试", output.take(4000), null)
            current == null -> CheckResult(false, "无法读取当前 Hermes 版本", output.take(4000), latestRaw?.removePrefix("v"))
            isNewer(latest!!, current) -> CheckResult(
                available = true,
                message = "Hermes 有新版本 ${latestRaw} 可用（当前 ${currentRaw}）",
                raw = output.take(4000),
                version = latestRaw.removePrefix("v"),
            )
            else -> CheckResult(
                available = false,
                message = "Hermes 已是最新版本（${latestRaw}）",
                raw = output.take(4000),
                version = latestRaw.removePrefix("v"),
            )
        }
    }
}
