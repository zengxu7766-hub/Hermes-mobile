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
 * 只管理 `hermes gateway run`（消息平台网关：Telegram/Discord 等），
 * 官方推荐 Termux/WSL/Docker 用 run 前台运行。进程由 App 前台服务持有，
 * 停止时只销毁本 App 拉起的进程，不影响用户在终端手动启动的会话。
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
            val owned = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
                "${hermesEnv()}\nexec hermes gateway run").start()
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
        // Hermes 前台停在交互式对话里：先 /exit 退出对话，再 Ctrl+C 关网关，最后兜底 SIGTERM。
        gracefulStop(gatewayProcess)
        gatewayProcess = null
        // 网页端是 gateway 打开时按需拉起的，一起停掉
        gracefulStop(dashboardProcess)
        dashboardProcess = null
        setDesired(context, false)
        state.update { it.copy(busy = false, active = false, running = false) }
        RuntimeStore.log(context, LogCategory.RUNTIME).append("Hermes gateway stopped\n")
    }

    /**
     * 优雅停止：hermes 的交互式 TUI 需要先 /exit 关闭对话，再 Ctrl+C（0x03）中断，
     * 直接 destroy()（SIGTERM）虽然 TUI 有 handler，但跳过对话关闭可能留下后台任务。
     * 管道 stdin 上 Ctrl+C 不会触发内核 SIGINT，需直接写 0x03 字节让 prompt_toolkit 处理。
     */
    private fun gracefulStop(proc: Process?) {
        if (proc == null) return
        try {
            if (proc.isAlive) {
                val out = runCatching { proc.outputStream }.getOrNull()
                // 1) /exit 退出对话（TUI process_command -> _should_exit -> app.exit）
                out?.let { runCatching { it.write("/exit\n".toByteArray()); it.flush() } }
                if (!proc.waitFor(3, TimeUnit.SECONDS) && proc.isAlive) {
                    // 2) Ctrl+C（0x03）关网关；管道上写字节由 prompt_toolkit 解释为中断
                    out?.let { runCatching { it.write(3); it.flush() } }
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
