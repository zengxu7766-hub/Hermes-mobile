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

    suspend fun stop(context: Context) = withContext(NonCancellable + Dispatchers.IO) {
        state.update { it.copy(busy = true) }
        monitor?.cancelAndJoin(); monitor = null

        // 停止网关：对齐 Hermes 官方约定的完整闭环（见网关停止讨论）——
        //  1. 优先读官方 $HERMES_HOME/gateway.pid（JSON，含 pid），后备读本 App 的 /tmp/hermes-gw.pid；
        //  2. 校验 pid 对应的进程确实是 hermes gateway（读 /proc/<pid>/cmdline），防止 pid 复用误杀；
        //  3. SIGTERM → 等 6 秒 → 未死则 SIGKILL → 复查进程是否真的消失；
        //  4. 用退出码 0（已停）/1（失败）反馈，UI 不再"显示失败但其实已停"。
        // 脚本 Base64 传入 guest 执行。用 § 作为 shell $ 的占位符，最后统一替换，
        // 彻底规避 raw string 里 $ 被 Kotlin 当模板插值（raw string 里 \$ 不转义）。
        val script = """
            export HOME=/root
            export HERMES_HOME=/root/.hermes
            export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin
            PID=""
            if [ -f "§HERMES_HOME/gateway.pid" ]; then
              PID=§(python3 -c "import json;print(json.load(open('§HERMES_HOME/gateway.pid')).get('pid',''))" 2>/dev/null)
            fi
            if [ -z "§PID" ] && [ -f /tmp/hermes-gw.pid ]; then
              PID=§(head -n1 /tmp/hermes-gw.pid | tr -dc '0-9')
            fi
            case "§PID" in ''|*[!0-9]*) echo "STOP_BAD_PID:§PID"; exit 1;; esac
            CMDLINE=§(tr '\0' ' ' < /proc/§PID/cmdline 2>/dev/null)
            case "§CMDLINE" in *hermes*gateway*) ;; *) echo "STOP_NOT_GATEWAY:§PID:§CMDLINE"; exit 1;; esac
            kill -TERM "§PID" 2>/dev/null
            i=0
            while [ §i -lt 6 ]; do
              kill -0 "§PID" 2>/dev/null || { echo "STOPPED_TERM:§PID"; rm -f /tmp/hermes-gw.pid; exit 0; }
              i=§((i+1)); sleep 1
            done
            kill -KILL "§PID" 2>/dev/null
            sleep 1
            if kill -0 "§PID" 2>/dev/null; then echo "STOP_FAILED:§PID"; exit 1; fi
            echo "STOPPED_KILL:§PID"; rm -f /tmp/hermes-gw.pid; exit 0
        """.trimIndent().replace('§', '$')
        val b64 = android.util.Base64.encodeToString(script.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        var stopped = false
        runCatching {
            val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
                "echo $b64 | base64 -d > /tmp/_hermes_stop.sh && bash /tmp/_hermes_stop.sh").start()
            val out = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
            if (!proc.waitFor(15, TimeUnit.SECONDS)) proc.destroyForcibly()
            stopped = proc.exitValue() == 0
            RuntimeStore.log(context, LogCategory.RUNTIME).append("[gateway stop] ${out.trim()} exit=${proc.exitValue()}\n")
        }
        // 兜底：清掉本 App 的进程句柄与 dashboard（它们不是网关主进程，独立处理）
        destroy(gatewayProcess); gatewayProcess = null
        destroy(dashboardProcess); dashboardProcess = null
        setDesired(context, false)
        state.update { it.copy(busy = false, active = false, running = false,
            error = if (stopped) null else "网关停止可能未完全成功，请查看运行日志") }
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
        // 旧 run 进程若还活着，销毁后重新拉起，保持 App 的进程句柄与 desired 状态一致
        monitor?.cancelAndJoin(); monitor = null
        destroy(gatewayProcess); gatewayProcess = null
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
