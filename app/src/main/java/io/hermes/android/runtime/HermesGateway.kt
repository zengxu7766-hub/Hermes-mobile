package io.hermes.android.runtime

import android.content.Context
import io.hermes.android.AppText
import io.hermes.android.R
import io.hermes.android.core.ServiceId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.TimeUnit

data class HermesGatewayState(
    val running: Boolean = false,   // 用户期望网关运行
    val active: Boolean = false,    // 网关进程实际存活（由 probeState 探测，不再只信内存句柄）
    val ready: Boolean = false,     // 网关真正就绪（端口可连且 /api/health 返回 200）。进程起来了不等于服务可用：MCP 发现、工具预热可能还要几十秒
    val busy: Boolean = false,
    val busySince: Long = 0L,       // busy 开始时间（SystemClock.elapsedRealtime），用于超时强制复位
    val error: String? = null,
) {
    /** busy 是否超过给定毫秒数——用于识别卡死的"切换中"。 */
    fun busyOlderThan(ms: Long): Boolean = busy && busySince > 0L &&
        android.os.SystemClock.elapsedRealtime() - busySince > ms
}

/**
 * Hermes 网关引擎（首页"启动/停止 hermes 网关"按钮）。
 *
 * "启动"执行 `hermes gateway run`（纯后台网关，非交互式对话），普通管道进程即可。
 * "停止"执行官方 `hermes gateway stop` 优雅关闭，再 destroy 本 App 拉起的进程兜底。
 * 进程由 App 前台服务持有，停止时只管理本 App 拉起的进程，不影响用户在终端手动启动的会话。
 *
 * 网页端（v1.0.0 起为 Webapp）不单独常驻进程——它是 gateway 的一个监听器，
 * 由 config.yaml 的 `webapp.enabled` 控制，随网关一起启停。
 * 端口统一取自 [ServiceId.HERMES.defaultPort]，与配置文件、安装器保持同一事实来源。
 */
object HermesGateway {
    val state = MutableStateFlow(HermesGatewayState())
    val DASHBOARD_PORT: Int = ServiceId.HERMES.defaultPort
    val DASHBOARD_URL: String = "http://127.0.0.1:$DASHBOARD_PORT"

    /** 控制 Webapp 监听器开关的配置键（官方 config.yaml，`hermes config set` 写入）。 */
    private const val WEBAPP_ENABLED_KEY = "webapp.enabled"

    /**
     * Webapp 凭据的格式，与官方 `gateway/webapp_listener.py` 的 `_TOKEN_FORMAT` 一致：
     * `secrets.token_urlsafe(32)` 产生 43 个 URL-safe 字符。格式不符视为无效，不注入页面。
     */
    private val WEBAPP_TOKEN_FORMAT = Regex("[A-Za-z0-9_-]{43}")

    /**
     * 构建 Webapp 前端的超时。官方命令在 bundle 最新时只读 receipt（秒级），真正重建要跑
     * Vite 并可能下载依赖，手机上可能数分钟，所以给足 20 分钟再判失败。
     */
    private const val WEBAPP_BUILD_TIMEOUT_SECONDS = 1200L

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

    /** 忙碌超时后强制复位，杜绝"切换中"永久卡死。start/stop/restart 入口与 UI 读取时都调用。 */
    fun releaseStuckBusy() {
        if (state.value.busyOlderThan(BUSY_TIMEOUT_MS)) {
            state.update { it.copy(busy = false, busySince = 0L, error = "操作超时，已自动复位，请重试") }
        }
    }

    /** 记录 busy 开始；由各操作在置 busy=true 时调用。 */
    private fun markBusy() {
        state.update { it.copy(busy = true, busySince = android.os.SystemClock.elapsedRealtime(), error = null) }
    }

    /** 清除 busy（finally 中无条件调用，异常路径也不卡住）。 */
    private fun clearBusy() {
        state.update { it.copy(busy = false, busySince = 0L) }
    }

    private const val BUSY_TIMEOUT_MS = 30_000L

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
        releaseStuckBusy()
        if (state.value.busy) return@withContext
        if (gatewayProcess?.isAlive == true) return@withContext
        markBusy()
        try {
            check(isConfigured(context)) { AppText.get(R.string.hermes_not_configured) }
            // 启动前先清理残留（信号 kill，绕开官方 stop 在 proot PID 重映射下失效的 ownership 检查）。
            killAllGatewayProcesses(context)
            destroy(gatewayProcess); gatewayProcess = null
            destroy(dashboardProcess); dashboardProcess = null
            // 启动纯后台网关（非交互式对话），普通管道进程即可，无需 PTY。
            val owned = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
                "${hermesEnv()}\necho \$\$ > /tmp/hermes-gw.pid\nexec hermes gateway run").start()
            gatewayProcess = owned
            setDesired(context, true)
            state.update { it.copy(active = true, ready = false, running = true, error = null) }
            monitor = scope.launch(Dispatchers.IO) {
                val log = RuntimeStore.log(context, LogCategory.RUNTIME)
                runCatching { owned.inputStream.bufferedReader() }.getOrNull()?.useLines { lines ->
                    lines.forEach { line -> log.append("[gateway] $line\n") }
                }
                if (gatewayProcess === owned) state.update { it.copy(active = false, ready = false) }
            }
            // 启动按钮同时拉起 dashboard（网页端），异步避免阻塞。
            // 由 ensureDashboard 负责开启 webapp.enabled 并等待端口就绪。
            scope.launch(Dispatchers.IO) {
                runCatching { ensureDashboard(context) }
                    .onFailure { e -> RuntimeStore.log(context, LogCategory.RUNTIME)
                        .append("[webapp] 启动失败: " + (e.message ?: "未知错误") + "\n") }
            }
        } catch (e: Exception) {
            setDesired(context, false)
            state.update { it.copy(error = e.message ?: "启动失败") }
            throw e
        } finally {
            clearBusy()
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
                  *"hermes webapp"*) DASH="§DASH §pid";;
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
        releaseStuckBusy()
        if (state.value.busy) return@withContext
        markBusy()
        try {
            // 关键：不能 cancelAndJoin 等待 monitor——它阻塞在读网关 stdout 上（网关活着流就不结束），
            // join 会永远等下去，导致 stop 卡死、kill 脚本根本执行不到。
            // 只发 cancel 信号不等待；先杀进程，stdout 关闭后 monitor 的 useLines 自然结束退出。
            monitor?.cancel(); monitor = null
            val cleaned = killAllGatewayProcesses(context)
            destroy(gatewayProcess); gatewayProcess = null
            destroy(dashboardProcess); dashboardProcess = null
            setDesired(context, false)
            state.update { it.copy(active = false, ready = false, running = false,
                error = if (cleaned) null else "网关停止可能未完全成功，请查看运行日志") }
            RuntimeStore.log(context, LogCategory.RUNTIME).append("Hermes gateway stop requested\n")
        } finally {
            clearBusy()
        }
    }

    /** 重启网关：官方 `hermes gateway restart`，并重建本 App 持有的 run 进程。 */
    suspend fun restart(context: Context) = withContext(Dispatchers.IO) {
        releaseStuckBusy()
        if (state.value.busy) return@withContext
        markBusy()
        try {
            runCatching {
                val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
                    "${hermesEnv()}\nhermes gateway restart").start()
                if (!proc.waitFor(30, TimeUnit.SECONDS)) proc.destroyForcibly()
                RuntimeStore.log(context, LogCategory.RUNTIME)
                    .append("[gateway restart] exit=${runCatching { proc.exitValue() }.getOrDefault(-1)}\n")
            }
            // 清掉残留，再由 App 统一拉起唯一受控进程（保留信号 kill，官方 stop 在管道里失效）。
            // 同 stop：monitor 阻塞读 stdout，不能 join 等待，只 cancel 后先杀进程让它自然退出。
            monitor?.cancel(); monitor = null
            killAllGatewayProcesses(context)
            destroy(gatewayProcess); gatewayProcess = null
            destroy(dashboardProcess); dashboardProcess = null
            setDesired(context, true)
            val owned = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
                "${hermesEnv()}\necho \$\$ > /tmp/hermes-gw.pid\nexec hermes gateway run").start()
            gatewayProcess = owned
            state.update { it.copy(active = true, ready = false, running = true, error = null) }
            monitor = scope.launch(Dispatchers.IO) {
                val log = RuntimeStore.log(context, LogCategory.RUNTIME)
                runCatching { owned.inputStream.bufferedReader() }.getOrNull()?.useLines { lines ->
                    lines.forEach { line -> log.append("[gateway] $line\n") }
                }
                if (gatewayProcess === owned) state.update { it.copy(active = false, ready = false) }
            }
            // 重启后异步确保 Webapp 监听器就绪（gateway 启动时读取 webapp.enabled）。
            scope.launch(Dispatchers.IO) {
                runCatching { ensureDashboard(context) }
                    .onFailure { e -> RuntimeStore.log(context, LogCategory.RUNTIME)
                        .append("[webapp] 重启后拉起失败: " + (e.message ?: "未知错误") + "\n") }
            }
        } catch (e: Exception) {
            state.update { it.copy(error = e.message ?: "重启失败") }
            throw e
        } finally {
            clearBusy()
        }
    }

    /**
     * 实际探测网关/dashboard 是否在运行，更新 state.active，使面板能反映网页面板等外部操作。
     * 网关：遍历 /proc 按 cmdline 特征匹配（一个逻辑进程有 3 层 proot 包装，任一存在即算运行）；
     * dashboard：端口可连即算运行。
     * @return 探测到的网关是否运行。
     */
    suspend fun probeState(context: Context): Boolean = withContext(Dispatchers.IO) {
        val procs = runCatching { File("/proc").listFiles { f -> f.name.all(Char::isDigit) } }.getOrNull()
        if (procs == null) {
            // 读不到 /proc（SELinux 限制）时保持原状态，避免一律误判为"已停止"。
            return@withContext state.value.active
        }
        val gatewayUp = procs.any { p ->
            val cmd = runCatching { File(p, "cmdline").readBytes().toString(Charsets.UTF_8) }.getOrDefault("")
            cmd.contains("gateway run")
        } || gatewayProcess?.isAlive == true
        // 进程存活不等于服务就绪：gateway 启动后还要跑 MCP 发现、模型预热，可能几十秒。
        // 这期间 /api/health 不返回 200，页面会 socket-ticket 超时。探测一次 health 区分
        // "启动中"和"运行中"，失败不应把 active 打回 false（进程还活着）。
        val ready = if (gatewayUp) gatewayHealthy() else false
        state.update { it.copy(active = gatewayUp, ready = ready) }
        gatewayUp
    }

    /** 网关 HTTP 服务是否真正可用：`/api/health` 返回 200。同步短超时，供 5 秒轮询调用。 */
    private fun gatewayHealthy(): Boolean = runCatching {
        val conn = java.net.URL("$DASHBOARD_URL/api/health").openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 1500
        conn.readTimeout = 1500
        try {
            conn.responseCode == 200
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    /** 检测 dashboard 是否已在运行：本 App 持有的进程存活，或端口可连接。不拉起服务。 */
    fun dashboardRunning(): Boolean {
        if (dashboardProcess?.isAlive == true) return true
        return runCatching { java.net.Socket("127.0.0.1", DASHBOARD_PORT).use { true } }.getOrDefault(false)
    }

    /**
     * 确保网页端可访问。返回是否可访问。
     *
     * v1.0.0 起官方用 `hermes webapp` 取代 `hermes dashboard`：Webapp 不是独立进程，
     * 而是 **gateway 的一个监听器**（`gateway/webapp_listener.py`，默认 9120，由
     * `config.yaml` 的 `webapp.enabled` 控制）。因此这里不再拉起第二个进程，只负责：
     *  1. 确保 `webapp.enabled: true`（未开启时用官方 `hermes config set` 写入）；
     *  2. 等待端口就绪——gateway 启动时读取该配置并自行监听。
     *
     * 旧实现执行 `hermes dashboard --host ... --port 9119`，在 v1.0.0 下会另起一个
     * 已废弃的 dashboard 服务，与 gateway 的 Webapp 抢同一个回环端口。
     */
    suspend fun ensureDashboard(context: Context): Boolean = withContext(Dispatchers.IO) {
        check(isConfigured(context)) { AppText.get(R.string.hermes_not_configured) }
        val log = RuntimeStore.log(context, LogCategory.RUNTIME)
        // Webapp 由 gateway 提供；已就绪则直接复用，避免重复写配置。
        if (dashboardRunning()) return@withContext true
        // 开启监听器开关。gateway 只在启动时读该配置，所以未开启时需重启网关才能生效。
        val enabled = runCatching { MessagingConfigRepo.getEnabled(context, WEBAPP_ENABLED_KEY) }
            .getOrDefault(false)
        if (!enabled) {
            val (ok, detail) = runCatching { MessagingConfigRepo.setEnabled(context, WEBAPP_ENABLED_KEY, true) }
                .getOrDefault(false to "配置写入异常")
            if (!ok) {
                log.append("[webapp] 开启 $WEBAPP_ENABLED_KEY 失败: $detail\n")
                return@withContext false
            }
            log.append("[webapp] 已开启 $WEBAPP_ENABLED_KEY，重启网关以生效\n")
            restartGatewayForWebapp(context)
        }
        // 等待端口就绪（最多 20 秒）
        repeat(20) {
            val up = runCatching { java.net.Socket("127.0.0.1", DASHBOARD_PORT).use { true } }.getOrDefault(false)
            if (up) return@withContext true
            delay(1000)
        }
        log.append("[webapp] 端口 $DASHBOARD_PORT 未在 20 秒内就绪\n")
        false
    }

    /**
     * Webapp 前端 bundle 的状态。
     *
     * 网页端的页面由 `apps/desktop/dist-webapp/` 这份 Vite 产物提供，而它**不随 rootfs
     * 镜像带下来**——官方安装脚本会构建它，Hermes-mobile 只是解压镜像，因此这一步缺失。
     * bundle 不在时网关不提供页面；`hermes update` 后旧产物会被打上 `.hermes-stale`
     * 标记，网关同样拒绝提供（`gateway/webapp_listener.bundle_stale_reason`）。
     *
     * 这里只读两个文件，不执行任何命令，因此可以放心在打开网页端前调用。
     */
    enum class WebappBundle { Ready, Missing, Stale }

    fun webappBundleState(context: Context): WebappBundle {
        val root = File(context.filesDir, "runtime-data/ubuntu")
        val candidates = listOf(
            "root/.hermes/hermes-agent/apps/desktop/dist-webapp",
            "root/root/.hermes/hermes-agent/apps/desktop/dist-webapp",
            "root/root/.local/share/hermes/hermes-agent/apps/desktop/dist-webapp",
        )
        val dist = candidates.map { File(root, it) }.firstOrNull { it.isDirectory }
            ?: return WebappBundle.Missing
        if (!File(dist, "index.html").isFile) return WebappBundle.Missing
        // `mark_webapp_stale` 写这个文件表示产物与后端不再匹配（`hermes update` 重建失败）。
        return if (File(dist, ".hermes-stale").isFile) WebappBundle.Stale else WebappBundle.Ready
    }

    /**
     * 构建 Webapp 前端 bundle（官方 `hermes webapp --build-only`）。
     *
     * bundle 已是最新时官方命令只读一份 receipt 就返回，不会重建；只有缺失或过期才真正
     * 构建。构建可能下载前端依赖，在手机上耗时数分钟，所以调用方必须先征得用户同意。
     */
    suspend fun buildWebappBundle(context: Context): Boolean = withContext(Dispatchers.IO) {
        val log = RuntimeStore.log(context, LogCategory.RUNTIME)
        log.append("[webapp] 开始构建前端 bundle\n")
        val result = BootstrapRuntime(context).execute(
            "/bin/bash", "-lc", "${hermesEnv()}\nhermes webapp --build-only",
            timeoutSeconds = WEBAPP_BUILD_TIMEOUT_SECONDS,
        )
        result.output.lines().filter { it.isNotBlank() }.forEach { log.append("[webapp] $it\n") }
        val ok = result.exitCode == 0 && webappBundleState(context) == WebappBundle.Ready
        log.append("[webapp] 构建${if (ok) "完成" else "失败"}（exit=${result.exitCode}）\n")
        ok
    }

    /**
     * 读取 Webapp 的浏览器凭据（dashboard session token）。
     *
     * v1.0.0 的 Webapp 不再把凭据注入页面（`SurfacePolicy("webapp").html_token = false`），
     * 只允许通过一次性启动链接把凭据写进该标签页的 `sessionStorage`。启动链接要经过
     * `_peer_is_server_user` 校验（读 `/proc/net/tcp` 比对连接属主 UID），而 Android 的
     * SELinux 禁止应用读这个文件，因此链接在手机上无法兑换。
     *
     * 凭据本身由 gateway 存在 `$HERMES_HOME/webapp/session-token`（`browser_session_token`
     * 写入，权限 0600）。这个路径在 rootfs 里，而 rootfs 就在 App 自己的数据目录下，
     * 所以可以直接读文件，不必经过 proot。
     *
     * 文件不存在或格式不对时返回 null（格式为 `secrets.token_urlsafe(32)`，43 个 URL-safe 字符）。
     */
    fun readWebappSessionToken(context: Context): String? {
        val root = File(context.filesDir, "runtime-data/ubuntu")
        val candidates = listOf(
            "root/.hermes/webapp/session-token",
            "root/root/.hermes/webapp/session-token",
            "root/root/.local/share/hermes/webapp/session-token",
        )
        val token = candidates
            .map { File(root, it) }
            .firstOrNull { it.isFile }
            ?.let { file -> runCatching { file.readText().trim() }.getOrNull() }
            .orEmpty()
        return token.takeIf { WEBAPP_TOKEN_FORMAT.matches(it) }
    }

    /**
     * 重启网关，让新写入的 `webapp.enabled` 生效（官方说明：gateway 仅在启动时读取该配置）。
     * 先清理残留再拉起，与 [start] 走同一条启动命令，保持单一入口。
     */
    private suspend fun restartGatewayForWebapp(context: Context) {
        killAllGatewayProcesses(context)
        destroy(gatewayProcess)
        gatewayProcess = null
        val owned = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
            "${hermesEnv()}\necho \$\$ > /tmp/hermes-gw.pid\nexec hermes gateway run").start()
        gatewayProcess = owned
        scope.launch(Dispatchers.IO) {
            val log = RuntimeStore.log(context, LogCategory.RUNTIME)
            runCatching { owned.inputStream.bufferedReader() }.getOrNull()?.useLines { lines ->
                lines.forEach { line -> log.append("[gateway] $line\n") }
            }
            if (gatewayProcess === owned) state.update { it.copy(active = false, ready = false) }
        }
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
            // 先停进程让 monitor 的 stdout 读取自然结束，只 cancel 不 join，避免阻塞退出。
            destroy(gatewayProcess); destroy(dashboardProcess)
            monitor?.cancel(); monitor = null
            gatewayProcess = null; dashboardProcess = null
        }
        scope.cancel()
    }
}
