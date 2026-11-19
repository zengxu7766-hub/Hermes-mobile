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
        } catch (e: Exception) {
            setDesired(context, false)
            state.value = HermesGatewayState(error = e.message ?: "启动失败")
            throw e
        }
    }

    suspend fun stop(context: Context) = withContext(NonCancellable + Dispatchers.IO) {
        state.update { it.copy(busy = true) }
        monitor?.cancelAndJoin(); monitor = null
        // "Ctrl+C"：向网关主进程发送 SIGINT（kill -INT），等价于终端里按 Ctrl+C。
        // PID 由启动时写入的 /tmp/hermes-gw.pid 指定（guest /tmp 映射为宿主 rootfs/tmp）。
        // 在 Kotlin 侧读 pidfile 再拼命令，避免 shell 的 $ 与 Kotlin 字符串模板冲突。
        runCatching {
            val pidFile = File(BootstrapRuntime(context).rootfs, "tmp/hermes-gw.pid")
            val pid = runCatching { pidFile.readText().trim() }.getOrNull()?.takeIf { it.all(Char::isDigit) }
            if (!pid.isNullOrEmpty()) {
                // $pid 在此是 Kotlin 字符串插值（引用上面的 Kotlin 变量），展开成纯数字
                val command = "kill -INT $pid 2>/dev/null; echo SIGINT=$pid; rm -f /tmp/hermes-gw.pid"
                val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
                    "${hermesEnv()}\n$command").start()
                if (!proc.waitFor(10, TimeUnit.SECONDS)) proc.destroyForcibly()
                RuntimeStore.log(context, LogCategory.RUNTIME)
                    .append("[gateway Ctrl+C] exit=${runCatching { proc.exitValue() }.getOrDefault(-1)}\n")
            } else {
                RuntimeStore.log(context, LogCategory.RUNTIME).append("[gateway Ctrl+C] pidfile missing\n")
            }
        }
        // 兜底：SIGINT 后仍未退出则强杀本 App 的进程句柄
        if (gatewayProcess?.isAlive == true) {
            if (!gatewayProcess!!.waitFor(5, TimeUnit.SECONDS)) destroy(gatewayProcess)
        }
        gatewayProcess = null
        destroy(dashboardProcess); dashboardProcess = null
        setDesired(context, false)
        state.update { it.copy(busy = false, active = false, running = false) }
        RuntimeStore.log(context, LogCategory.RUNTIME).append("Hermes gateway stopped\n")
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
