package io.hermes.android.runtime

import android.content.Context
import io.hermes.android.AppText
import io.hermes.android.R
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.TimeUnit

data class HermesGatewayState(
    val running: Boolean = false,   // 用户期望网关运行
    val active: Boolean = false,    // 本 App 启动的网关进程存活
    val busy: Boolean = false,
    val error: String? = null,
)

/**
 * Hermes 网关引擎（首页"启动/停止 hermes 网关"按钮）。
 *
 * "启动"执行 `hermes gateway run`（纯后台网关，非交互式对话），普通管道进程即可。
 * "停止"执行官方 `hermes gateway stop` 优雅关闭，再 destroy 本 App 拉起的进程兜底。
 * 进程由 App 前台服务持有，停止时只管理本 App 拉起的进程，不影响用户在终端手动启动的会话。
 *
 * dashboard（网页端 9119）不在此常驻——由 HermesWebActivity 打开网页时按需拉起。
 */
object HermesGateway {
    val state = MutableStateFlow(HermesGatewayState())
    const val DASHBOARD_URL = "http://127.0.0.1:9119"

    private var gatewayProcess: Process? = null
    private var dashboardProcess: Process? = null
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitor: Job? = null

    fun desired(context: Context): Boolean =
        context.getSharedPreferences("hermes", Context.MODE_PRIVATE).getBoolean("gateway_desired", false)

    private fun setDesired(context: Context, value: Boolean) {
        check(context.getSharedPreferences("hermes", Context.MODE_PRIVATE).edit()
            .putBoolean("gateway_desired", value).commit())
    }

    fun refresh(context: Context) { state.update { it.copy(running = desired(context)) } }

    private fun hermesEnv(): String = """
        export HOME=/root
        export HERMES_HOME=/root/.hermes
        export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin
    """.trimIndent()

    /** 确认 Hermes 已配置（setup 完成）。覆盖安装器可能出现的多个 HOME 路径。 */
    fun isConfigured(context: Context): Boolean {
        val root = File(context.filesDir, "runtime-data/ubuntu")
        return listOf(
            "root/.hermes/config.yaml", "root/.hermes/auth.json",
            "root/root/.local/share/hermes/config.yaml",
            "root/root/.hermes/config.yaml", "root/root/.hermes/auth.json",
            "root/root/.hermes/hermes-agent/.hermes/config.yaml",
        ).any { File(root, it).isFile }
    }

    suspend fun start(context: Context) = withContext(Dispatchers.IO) {
        if (state.value.busy) return@withContext
        if (gatewayProcess?.isAlive == true) return@withContext
        state.value = HermesGatewayState(busy = true, running = true)
        try {
            check(isConfigured(context)) { AppText.get(R.string.hermes_not_configured) }
            // 启动前先清理残留：App 重启或多次点启动会累积多个网关/dashboard 进程（pidfile 只记
            // 最后一个），这里先全部清掉，保证每次从干净状态启动，避免重复进程导致停止失效。
            killAllGatewayProcesses(context)
            destroy(gatewayProcess); gatewayProcess = null
            destroy(dashboardProcess); dashboardProcess = null
            // 启动纯后台网关（非交互式对话），普通管道进程即可，无需 PTY。
            // exec 前把 shell 的 PID 记下——exec 不 fork，该 PID 即 hermes 主进程，
            // 供停止按钮发送 Ctrl+C（SIGINT）精确定位。
            val owned = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
                "${hermesEnv()}\necho \$\$ > /tmp/hermes-gw.pid\nexec hermes gateway run").start()
            gatewayProcess = owned
            setDesired(context, true)
            state.update { it.copy(busy = false, active = true, running = true, error = null) }
            monitor = scope.launch(Dispatchers.IO) {
                val log = RuntimeStore.log(context, LogCategory.RUNTIME)
                runCatching { owned.inputStream.bufferedReader() }.getOrNull()?.useLines { lines ->
                    lines.forEach { line -> log.append("[gateway] $line\n") }
                }
                if (gatewayProcess === owned) state.update { it.copy(active = false) }
            }
            // 启动按钮同时拉起 dashboard（网页端 9119）：它与网关是两个独立进程。
            // 异步启动，避免等待端口就绪（最多 20 秒）阻塞网关启动；ensureDashboard 内部
            // 负责记录日志与端口探测，且会跳过已在运行的 dashboard，不会重复拉起。
            scope.launch(Dispatchers.IO) {
                runCatching { ensureDashboard(context) }
                    .onFailure { e -> RuntimeStore.log(context, LogCategory.RUNTIME)
                        .append("[dashboard] 启动失败: " + (e.message ?: "未知错误") + "\n") }
            }
        } catch (e: Exception) {
            setDesired(context, false)
            state.value = HermesGatewayState(error = e.message ?: "启动失败")
            throw e
        }
    }

    /**
     * 清理全部网关 + dashboard 进程（实测根因修复）。
     * 旧逻辑只按 pidfile 里的单个 PID 停，但 proot 对 $$ 做了 PID 重映射（guest 视角 PID 与
     * /proc 的宿主 PID 不在同一空间），且多次启动会累积多个网关/dashboard 进程——pidfile 只记
     * 最后一个，其余漏网。改为遍历 /proc 按 cmdline 特征（gateway run / dashboard --host）
     * 找出全部目标进程，先 TERM 全部（dashboard 先停，避免它自愈拉回网关），等 3 秒后存活的
     * KILL 兜底，最后复查确实清空。只匹配这两个明确特征，终端里手动跑的交互式 hermes 不含它们，
     * 不会被误杀。Base64 传脚本进 guest 执行；§ 作为 shell $ 占位符规避 raw string 插值。
     * @return 是否确认全部清理干净。
     */
    private suspend fun killAllGatewayProcesses(context: Context): Boolean {
        val script = """
            export HOME=/root
            export HERMES_HOME=/root/.hermes
            export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin
            collect_pids() {
              GW=""; DASH=""
              for p in /proc/[0-9]*; do
                pid=§{p##*/}
                cmd=§(tr '\0' ' ' < "§p/cmdline" 2>/dev/null) || continue
                case "§cmd" in
                  *"gateway run"*) GW="§GW §pid";;
                  *"dashboard --host"*) DASH="§DASH §pid";;
                esac
              done
            }
            collect_pids
            for p in §DASH; do kill -TERM "§p" 2>/dev/null; done
            for p in §GW; do kill -TERM "§p" 2>/dev/null; done
            sleep 3
            for p in §DASH §GW; do
              if kill -0 "§p" 2>/dev/null; then kill -KILL "§p" 2>/dev/null; fi
            done
            sleep 1
            collect_pids
            if [ -n "§GW" ] || [ -n "§DASH" ]; then
              echo "STOP_FAILED remaining GW=§GW DASH=§DASH"; exit 1
            fi
            rm -f /tmp/hermes-gw.pid "§HERMES_HOME/gateway.pid" 2>/dev/null
            echo "STOPPED_ALL"
            exit 0
        """.trimIndent().replace('§', '$')
        val b64 = android.util.Base64.encodeToString(script.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        var cleaned = false
        runCatching {
            val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
                "echo $b64 | base64 -d > /tmp/_hermes_stop.sh && bash /tmp/_hermes_stop.sh").start()
            val out = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
            if (!proc.waitFor(15, TimeUnit.SECONDS)) proc.destroyForcibly()
            cleaned = proc.exitValue() == 0
            RuntimeStore.log(context, LogCategory.RUNTIME).append("[gateway stop] ${out.trim()} exit=${proc.exitValue()}\n")
        }
        return cleaned
    }

    suspend fun stop(context: Context) = withContext(NonCancellable + Dispatchers.IO) {
        state.update { it.copy(busy = true) }
        monitor?.cancelAndJoin(); monitor = null
        val cleaned = killAllGatewayProcesses(context)
        // 兜底：清掉本 App 的进程句柄与 dashboard（它们不是网关主进程，独立处理）
        destroy(gatewayProcess); gatewayProcess = null
        destroy(dashboardProcess); dashboardProcess = null
        setDesired(context, false)
        state.update { it.copy(busy = false, active = false, running = false,
            error = if (cleaned) null else "网关停止可能未完全成功，请查看运行日志") }
        RuntimeStore.log(context, LogCategory.RUNTIME).append("Hermes gateway stop requested\n")
    }

    /** 重启网关：官方 `hermes gateway restart`，并重建本 App 持有的 run 进程。 */
    suspend fun restart(context: Context) = withContext(Dispatchers.IO) {
        state.update { it.copy(busy = true) }
        runCatching {
            val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
                "${hermesEnv()}\nhermes gateway restart").start()
            if (!proc.waitFor(30, TimeUnit.SECONDS)) proc.destroyForcibly()
            RuntimeStore.log(context, LogCategory.RUNTIME)
                .append("[gateway restart] exit=${runCatching { proc.exitValue() }.getOrDefault(-1)}\n")
        }
        // 清掉所有残留（含上面 restart 命令刚起的），再由 App 统一拉起唯一一个受控进程，
        // 避免多次重启累积重复进程导致停止失效。
        monitor?.cancelAndJoin(); monitor = null
        killAllGatewayProcesses(context)
        destroy(gatewayProcess); gatewayProcess = null
        destroy(dashboardProcess); dashboardProcess = null
        setDesired(context, true)
        try {
            // 与 start() 一致：exec 前写 pidfile，保证重启后 Ctrl+C 仍能定位新进程
            val owned = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
                "${hermesEnv()}\necho \$\$ > /tmp/hermes-gw.pid\nexec hermes gateway run").start()
            gatewayProcess = owned
            state.update { it.copy(busy = false, active = true, running = true, error = null) }
            monitor = scope.launch(Dispatchers.IO) {
                val log = RuntimeStore.log(context, LogCategory.RUNTIME)
                runCatching { owned.inputStream.bufferedReader() }.getOrNull()?.useLines { lines ->
                    lines.forEach { line -> log.append("[gateway] $line\n") }
                }
                if (gatewayProcess === owned) state.update { it.copy(active = false) }
            }
            // 与 start() 一致：重启后异步重新拉起 dashboard，保证网页端仍可用。
            scope.launch(Dispatchers.IO) {
                runCatching { ensureDashboard(context) }
                    .onFailure { e -> RuntimeStore.log(context, LogCategory.RUNTIME)
                        .append("[dashboard] 重启后拉起失败: " + (e.message ?: "未知错误") + "\n") }
            }
        } catch (e: Exception) {
            state.value = HermesGatewayState(error = e.message ?: "重启失败")
            throw e
        }
    }

    /** 检测 dashboard（9119）是否已在运行：本 App 持有的进程存活，或端口可连接。不拉起服务。 */
    fun dashboardRunning(): Boolean {
        if (dashboardProcess?.isAlive == true) return true
        return runCatching { java.net.Socket("127.0.0.1", 9119).use { true } }.getOrDefault(false)
    }

    /** 打开网页端时按需拉起 dashboard（若未运行）。返回是否可访问。 */
    suspend fun ensureDashboard(context: Context): Boolean = withContext(Dispatchers.IO) {
        check(isConfigured(context)) { AppText.get(R.string.hermes_not_configured) }
        if (dashboardProcess?.isAlive == true) return@withContext true
        val owned = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
            "${hermesEnv()}\nexec hermes dashboard --host 127.0.0.1 --port 9119").start()
        dashboardProcess = owned
        scope.launch(Dispatchers.IO) {
            val log = RuntimeStore.log(context, LogCategory.RUNTIME)
            runCatching { owned.inputStream.bufferedReader() }.getOrNull()?.useLines { lines ->
                lines.forEach { line -> log.append("[dashboard] $line\n") }
            }
        }
        // 等待端口就绪（最多 20 秒）
        repeat(20) {
            val up = runCatching { java.net.Socket("127.0.0.1", 9119).use { true } }.getOrDefault(false)
            if (up) return@withContext true
            delay(1000)
        }
        false
    }

    private fun destroy(proc: Process?) {
        if (proc == null) return
        proc.destroy()
        if (!proc.waitFor(6, TimeUnit.SECONDS)) {
            proc.destroyForcibly()
            runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
        }
        runCatching { proc.inputStream.close(); proc.errorStream.close() }
    }

    suspend fun close() {
        withContext(NonCancellable + Dispatchers.IO) {
            monitor?.cancelAndJoin(); monitor = null
            destroy(gatewayProcess); destroy(dashboardProcess)
            gatewayProcess = null; dashboardProcess = null
        }
        scope.cancel()
    }
}
