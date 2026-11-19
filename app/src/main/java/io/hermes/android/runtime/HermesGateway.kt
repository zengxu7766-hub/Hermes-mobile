package io.hermes.android.runtime

import android.content.Context
import io.hermes.android.AppText
import io.hermes.android.R
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

data class HermesGatewayState(
    val running: Boolean = false,   // 用户期望网关运行
    val active: Boolean = false,    // 本 App 启动的网关进程存活
    val busy: Boolean = false,
    val error: String? = null,
)

/**
 * Hermes 引擎（首页"启动/停止 hermes 网关"按钮）。
 *
 * "启动"执行裸 `hermes` 命令——它作为 gateway client 连上后台网关并进入交互式
 * 对话 TUI（`hermes gateway run` 只是纯后台网关，不会进对话）。TUI 需要 PTY，
 * 因此用 terminalProcessBuilder 而非普通管道。进程由 App 前台服务持有，
 * 停止时只管理本 App 拉起的进程，不影响用户在终端手动启动的会话。
 *
 * "停止"必须优雅关闭：先 /exit 退出对话，再 Ctrl+C 关网关，最后 SIGTERM 兜底。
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
            // 用裸 `hermes` 进入交互式对话 TUI（用户要求的启动行为）；TUI 需 PTY，
            // 用 terminalProcessBuilder 挂 libterminal-runner.so 提供伪终端。
            val owned = BootstrapRuntime(context).terminalProcessBuilder(80, 24, "/bin/bash", "-lc",
                "${hermesEnv()}\nexec hermes").start()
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
        // 裸 hermes TUI 停在交互式对话里：先 /exit 退出对话，再 Ctrl+C 关网关，最后兜底 SIGTERM。
        gracefulStop(gatewayProcess)
        gatewayProcess = null
        // 网页端是普通管道进程（非 PTY、无 terminal runner），直接销毁即可
        destroy(dashboardProcess)
        dashboardProcess = null
        setDesired(context, false)
        state.update { it.copy(busy = false, active = false, running = false) }
        RuntimeStore.log(context, LogCategory.RUNTIME).append("Hermes gateway stopped\n")
    }

    /**
     * 优雅停止裸 hermes TUI：先 /exit 关闭对话，再 Ctrl+C 关网关，最后 SIGTERM 兜底。
     *
     * 关键：该进程由 terminalProcessBuilder 启动，stdin 走 libterminal-runner.so 的
     * 帧协议 [type=0][int32 长度][字节]（见 native/terminal_runner.c:95-103），
     * 直接写裸字节会被当成帧头误解析。必须用 DataOutputStream 按帧写入：
     *  - /exit\n 作为 type=0 数据帧 → runner 写入 PTY master → TUI process_command 退出对话
     *  - Ctrl+C(0x03) 作为 type=0 数据帧 → PTY 的 VINTR → 内核给前台进程组发 SIGINT
     */
    private fun gracefulStop(proc: Process?) {
        if (proc == null) return
        try {
            if (proc.isAlive) {
                val stream = DataOutputStream(proc.outputStream)
                fun frame(bytes: ByteArray) {
                    stream.writeByte(0); stream.writeInt(bytes.size); stream.write(bytes); stream.flush()
                }
                // 1) /exit 退出对话（TUI process_command -> _should_exit -> app.exit）
                runCatching { frame("/exit\n".toByteArray()) }
                if (!proc.waitFor(3, TimeUnit.SECONDS) && proc.isAlive) {
                    // 2) Ctrl+C → PTY VINTR → SIGINT 关网关
                    runCatching { frame(byteArrayOf(3)) }
                    if (!proc.waitFor(3, TimeUnit.SECONDS) && proc.isAlive) {
                        // 3) 兜底：SIGTERM -> SIGKILL
                        destroy(proc)
                    }
                }
            }
        } finally {
            runCatching { proc.outputStream.close() }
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
