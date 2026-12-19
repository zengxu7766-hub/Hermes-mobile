package io.hermes.android.runtime

import android.content.Context
import android.system.Os
import io.hermes.android.core.ArchivePaths
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * 分步安装引擎：把 Hermes 运行环境装进 App 私有目录。
 *
 * 步骤（首启与"重新安装"共用同一引擎）：
 *  1. PREPARE   检查架构/空间/网络，准备目录
 *  2. ROOTFS    下载 Ubuntu base tarball（断点续传）+ SHA256 校验
 *  3. EXTRACT   解压 rootfs 到 runtime-data/ubuntu，写入安装标记
 *  4. HERMES    在 PRoot 内执行官方 install.sh（--non-interactive），安装 Hermes 核心
 *  5. VERIFY    校验 hermes 命令与 dashboard 可用性，落盘组件记录
 *  6. DONE      安装完成
 *
 * 每一步的进度、错误与日志都写入 [state]，供分步向导 Compose UI 渲染；
 * 下载进度支持断点续传，失败后重试不重复下载。
 */
object HermesInstaller {
    val DASHBOARD_PORT: Int = ComponentManifest.DASHBOARD_PORT

    // HERMES 安装 git 源竞速候选（空格分隔，无空格字符）。首个 ls-remote 成功者胜出；
    // 全部失败时脚本回退官方源。镜像仅为传输代理，内容仍指向 NousResearch/hermes-agent。
    private const val HERMES_GIT_SOURCES =
        "https://github.com/NousResearch/hermes-agent.git " +
        "https://gh-proxy.com/https://github.com/NousResearch/hermes-agent.git " +
        "https://ghproxy.net/https://github.com/NousResearch/hermes-agent.git " +
        "https://github.moeyy.xyz/https://github.com/NousResearch/hermes-agent.git"

    enum class Step { PREPARE, ROOTFS, EXTRACT, BOOTSTRAP, HERMES, VERIFY, DONE }

    data class StepState(
        val step: Step = Step.PREPARE,
        val running: Boolean = false,
        val completed: Boolean = false,
        val detail: String = "",
        val progress: Int = -1, // 0..100, -1 = 不确定
        val error: String? = null,
    )

    /** 一条结构化安装日志：时间、步骤、状态（ok / .. / fail）、详情。 */
    data class LogEntry(val time: String, val step: String, val status: String, val detail: String) {
        val line: String get() = "$time $step $status $detail"
    }

    data class InstallState(
        val available: Boolean = false, // Hermes 是否已安装可用
        val steps: List<StepState> = Step.entries.map { StepState(step = it) },
        val log: String = "",
        val logs: List<LogEntry> = emptyList(),
        val busy: Boolean = false,
    ) {
        val current: StepState get() = steps.firstOrNull { !it.completed && it.error == null } ?: steps.last()
    }

    val state = MutableStateFlow(InstallState())

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun rootfsRoot(filesDir: File) = File(filesDir, "runtime-data/ubuntu")
    // PRoot 绑定 filesDir/manager -> /manager；归档必须放在其下，guest 内才可见
    private fun downloadDir(filesDir: File) = File(filesDir, "manager/staging/rootfs").apply { mkdirs() }
    private fun archive(filesDir: File) = File(downloadDir(filesDir), ComponentManifest.ROOTFS_NAME)
    private fun partial(filesDir: File) = File(downloadDir(filesDir), "rootfs.part")

    /** 从任意位置读取安装状态（首启判断是否已完成）。 */
    fun refresh(context: Context) {
        val root = rootfsRoot(context.filesDir)
        val rootfsReady = File(root, ".hermes-rootfs.json").isFile
        val hermesReady = listOf(
            File(root, "root/.local/bin/hermes"),
            File(root, "root/.hermes/bin/hermes"),
            File(root, "root/.hermes/hermes-agent/.hermes/bin/hermes"),
        ).any { it.isFile }
        state.update {
            it.copy(available = rootfsReady && hermesReady,
                steps = if (rootfsReady && hermesReady)
                    it.steps.map { st -> st.copy(completed = true, running = false) }
                else it.steps)
        }
    }

    private fun updateStep(step: Step, block: (StepState) -> StepState) {
        state.update { s -> s.copy(steps = s.steps.map { if (it.step == step) block(it) else it }) }
    }

    private val logTimeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    /**
     * 写一条日志。行首若为已知步骤名（PREPARE/ROOTFS/…）或 ERROR[...]，自动拆出
     * step/status/detail；否则归入当前步骤、状态用 ".."。原始文本仍写入 [InstallState.log]，
     * 结构化条目写入 [InstallState.logs]，供向导表格与一键复制使用。
     */
    private fun log(line: String) {
        val time = logTimeFormat.format(Date())
        val known = Step.entries.map { it.name }.toSet() + "ERROR"
        val trimmed = line.trim()
        val first = trimmed.substringBefore(' ').trimEnd(':')
        val (step, status, detail) = when {
            first == "ERROR" || first.startsWith("ERROR[") -> {
                val stepName = if (first.startsWith("ERROR[")) first.substringAfter('[').substringBefore(']') else state.value.current.step.name
                val body = trimmed.substringAfter(']').trim().removePrefix(":").trim()
                Triple(stepName.ifBlank { "ERROR" }, "fail", body.ifBlank { trimmed })
            }
            first in known -> {
                val rest = trimmed.substringAfter(' ').let { if (it == trimmed) "" else it }
                val okWord = Regex("""\bok\b""").containsMatchIn(rest)
                val st = when {
                    okWord || rest.startsWith("ok") -> "ok"
                    rest.startsWith("fail") -> "fail"
                    else -> ".."
                }
                // 去掉详情里与 status 重复的词与前缀（如 "ok: abi=arm64" -> "abi=arm64"）
                val body = if (st != "..") rest.replace(Regex("""\bok\b"""), "").trim()
                    .removePrefix(":").trim().removePrefix(",").trim() else rest
                Triple(first, st, body)
            }
            else -> Triple(state.value.current.step.name, "..", trimmed)
        }
        state.update { s ->
            s.copy(
                log = (s.log + line + "\n").takeLast(8000),
                logs = (s.logs + LogEntry(time, step, status, detail)).takeLast(500),
            )
        }
    }

    /** 导出全部日志为纯文本（一键复制用）。 */
    fun logsText(): String = state.value.logs.joinToString("\n") { it.line } + "\n"

    /** 完整安装流程；每步失败抛异常，UI 可重试（下载进度保留）。 */
    suspend fun install(context: Context) = withContext(Dispatchers.IO) {
        if (state.value.busy) return@withContext
        state.update {
            it.copy(busy = true, log = "", logs = emptyList(), steps = Step.entries.map { st -> StepState(step = st) })
        }
        try {
            stepPrepare(context)
            stepDownloadRootfs(context)
            stepExtractRootfs(context)
            stepBootstrap(context)
            stepInstallHermes(context)
            stepVerify(context)
            // mnemo 骨架铺设（幂等；失败不阻断安装，仅记日志）
            // 含 P3 宿主侧接线指南（p3_doc）：随骨架一并铺设到 ~/.hermes/mnemo/docs/
            try {
                val r = MnemoInstaller.install(context)
                log("MNEMO: ${r.message}")
                log("MNEMO: P3 接线指南随骨架铺设（~/.hermes/mnemo/docs/）")
            } catch (e: Exception) {
                log("MNEMO 铺设失败（不影响核心）: ${e.message}")
            }
            updateStep(Step.DONE) { it.copy(running = false, completed = true, detail = "安装完成") }
            refresh(context)
        } catch (e: Exception) {
            val cur = state.value.current.step
            updateStep(cur) { it.copy(running = false, error = e.message ?: "未知错误") }
            log("ERROR[${cur.name}]: ${e.message}")
            throw e
        } finally {
            state.update { it.copy(busy = false) }
        }
    }

    private fun stepPrepare(context: Context) {
        val s = Step.PREPARE
        updateStep(s) { it.copy(running = true, detail = "检查设备环境") }
        val runtime = BootstrapRuntime(context)
        check(runtime.abi == "arm64-v8a") { "仅支持 ARM64 设备（当前 ${runtime.abi}）" }
        check(context.filesDir.usableSpace >= 2_500_000_000L) { "存储空间不足，至少需要 2.5GB 可用空间" }
        downloadDir(context.filesDir)
        rootfsRoot(context.filesDir).mkdirs()
        log("PREPARE ok: abi=${runtime.abi}")
        updateStep(s) { it.copy(running = false, completed = true, detail = "环境检查通过") }
    }

    private suspend fun stepDownloadRootfs(context: Context) = withContext(Dispatchers.IO) {
        val s = Step.ROOTFS
        updateStep(s) { it.copy(running = true, detail = "下载 Ubuntu 根文件系统") }
        val dest = partial(context.filesDir)
        var offset = if (dest.isFile) dest.length() else 0L
        // 校验已下载部分：若已完整且 SHA 正确，直接重命名复用
        if (offset > 0) {
            val request = Request.Builder().url(ComponentManifest.ROOTFS_URL).head().build()
            val total = client.newCall(request).execute().use { it.header("content-length")?.toLongOrNull() ?: -1L }
            if (total > 0 && offset == total && sha256(dest) == ComponentManifest.ROOTFS_SHA256) {
                dest.renameTo(archive(context.filesDir))
                updateStep(s) { it.copy(running = false, completed = true, progress = 100, detail = "已下载（校验通过）") }
                return@withContext
            }
        }
        val request = Request.Builder().url(ComponentManifest.ROOTFS_URL)
            .let { if (offset > 0) it.header("Range", "bytes=$offset-") else it }.build()
        client.newCall(request).execute().use { resp ->
            check(resp.isSuccessful || resp.code == 206) { "下载失败：HTTP ${resp.code}" }
            val body = resp.body ?: error("空响应体")
            val total = if (resp.code == 206) offset + body.contentLength() else body.contentLength()
            val raf = RandomAccessFile(dest, if (offset > 0) "rw" else "rw").apply { seek(offset) }
            val buf = ByteArray(256 * 1024)
            var read: Int
            var lastPct = -1
            body.byteStream().use { input ->
                while (input.read(buf).also { read = it } != -1) {
                    raf.write(buf, 0, read)
                    offset += read
                    if (total > 0) {
                        val pct = (offset * 100 / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            updateStep(s) { it.copy(progress = pct, detail = "下载中 $pct%") }
                        }
                    }
                }
            }
            raf.close()
        }
        val actual = sha256(dest)
        check(actual == ComponentManifest.ROOTFS_SHA256) {
            "SHA256 校验失败：期望 ${ComponentManifest.ROOTFS_SHA256.take(16)}…，实际 ${actual.take(16)}…"
        }
        dest.renameTo(archive(context.filesDir))
        updateStep(s) { it.copy(running = false, completed = true, progress = 100, detail = "下载并校验完成") }
        log("ROOTFS download ok, sha256=$actual")
    }

    private suspend fun stepExtractRootfs(context: Context) = withContext(Dispatchers.IO) {
        val s = Step.EXTRACT
        updateStep(s) { it.copy(running = true, detail = "解压根文件系统") }
        val root = rootfsRoot(context.filesDir)
        val extracted = File(root, ".hermes-rootfs.json").isFile
        if (!extracted) {
            // Java 层解压：此时 guest 还是空的，不能用 guest 内的 tar。
            // symlink 后建，避免穿越目录；权限用 Os.chmod，设备节点由 /dev 绑定提供。
            data class Link(val name: String, val target: String, val hard: Boolean)
            val links = mutableListOf<Link>()
            val rootPath = root.canonicalFile.toPath()
            var written = 0L
            var entries = 0
            archive(context.filesDir).inputStream().use { raw ->
                TarArchiveInputStream(GZIPInputStream(raw)).use { tar ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val entry = tar.nextEntry ?: break
                        entries++
                        if (entries % 500 == 0) {
                            updateStep(s) { it.copy(detail = "解压中：$entries 个条目") }
                        }
                        val path = ArchivePaths.entry(rootPath, entry.name, allowUnixEscapes = true)
                        check(path.parent.toFile().canonicalFile.toPath().startsWith(rootPath)) {
                            "非法归档路径：${entry.name}"
                        }
                        when {
                            entry.isSymbolicLink || entry.isLink -> links += Link(entry.name, entry.linkName, entry.isLink)
                            entry.isDirectory -> check(path.toFile().isDirectory || path.toFile().mkdirs())
                            entry.isFile -> {
                                check(entry.size in 0..(1024L * 1024 * 1024)) { "无效文件大小：${entry.name}" }
                                written += entry.size
                                check(written <= 4_000_000_000L) { "解压体积超出限制" }
                                path.parent.toFile().mkdirs()
                                path.toFile().outputStream().use { tar.copyTo(it) }
                                Os.chmod(path.toString(), entry.mode and 511)
                            }
                            else -> Unit
                        }
                    }
                }
            }
            links.filter { it.hard }.forEach { link ->
                val path = ArchivePaths.entry(rootPath, link.name, allowUnixEscapes = true)
                val target = ArchivePaths.entry(rootPath, link.target, allowUnixEscapes = true)
                check(target.toFile().canonicalFile.toPath().startsWith(rootPath)) { "硬链接越界：${link.name}" }
                path.parent.toFile().mkdirs()
                target.toFile().copyTo(path.toFile(), overwrite = true)
                // Ubuntu 26.04 的 multicall coreutils 用硬链接暴露每个命令；
                // 复制成普通文件后必须补可执行位，否则 guest 内 mkdir/chmod 等 Permission denied。
                val executable = (link.name.contains("bin/") || link.name.endsWith(".sh") || target.toFile().canExecute())
                if (executable) Os.chmod(path.toString(), 493) // 0755
            }
            links.filterNot { it.hard }.forEach { link ->
                val path = ArchivePaths.entry(rootPath, link.name, allowUnixEscapes = true)
                check(path.parent.toFile().canonicalFile.toPath().startsWith(rootPath)) { "符号链接越界：${link.name}" }
                path.parent.toFile().mkdirs()
                val target = ArchivePaths.link(rootPath, path, link.target, allowUnixEscapes = true)
                try { Os.symlink(target.toString(), path.toString()) }
                catch (_: android.system.ErrnoException) { /* SELinux may forbid some symlinks */ }
            }
            // PRoot 需要这些目录存在；DNS 由 GuestDns.refresh 动态写入。
            listOf("root", "tmp", "proc", "sys", "dev", "run", "var/tmp", "var/log", "var/cache", "persistent")
                .forEach { File(root, it).mkdirs() }
            Os.chmod(File(root, "tmp").path, 1023)
            Os.chmod(File(root, "var/tmp").path, 1023)
            File(root, "etc/resolv.conf").writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")

            val marker = JSONObject()
                .put("id", ComponentManifest.ROOTFS_NAME)
                .put("sha256", ComponentManifest.ROOTFS_SHA256)
                .put("installedAt", System.currentTimeMillis())
            File(root, ".hermes-rootfs.json").writeText(marker.toString())
        }
        // 幂等修复：即便 rootfs 是上一次已解压的，也要保证 env/bin/sh 可执行。
        repairCoreCommands(root)
        updateStep(s) { it.copy(running = false, completed = true, detail = "根文件系统就绪") }
        log("EXTRACT ok")
    }

    /**
     * Ubuntu 26.04 采用 Rust multicall coreutils + usr-merge：
     *   /usr/bin/env -> ../lib/cargo/bin/coreutils/env ->(hardlink) /usr/bin/coreutils
     *   /bin -> usr/bin, /bin/sh -> dash
     * PRoot 启动命令依赖 /usr/bin/env 与 /bin/sh；多层链接在 Android 上可能失效，
     * 导致 "/usr/bin/env is not executable"。直接落成真实可执行文件兜底。
     */
    private fun repairCoreCommands(root: File) {
        val coreutils = File(root, "usr/bin/coreutils")
        val envFile = File(root, "usr/bin/env")
        runCatching {
            val isSymlink = java.nio.file.Files.isSymbolicLink(envFile.toPath())
            if (coreutils.isFile && (isSymlink || !envFile.canExecute())) {
                if (isSymlink) java.nio.file.Files.deleteIfExists(envFile.toPath())
                coreutils.copyTo(envFile, overwrite = true)
                Os.chmod(envFile.path, 493) // 0755
                log("EXTRACT fix: /usr/bin/env backed by real coreutils binary (was symlink=$isSymlink)")
            }
        }
        val dash = File(root, "usr/bin/dash")
        val binSh = File(root, "bin/sh")
        runCatching {
            if (!binSh.canExecute() && dash.isFile) {
                File(root, "bin").mkdirs()
                dash.copyTo(binSh, overwrite = true)
                Os.chmod(binSh.path, 493)
                log("EXTRACT fix: /bin/sh backed by real dash binary")
            }
        }
        // 已解压设备上：multicall coreutils 的硬链接副本可能缺可执行位，
        // 递归给 bin 目录与 cargo/coreutils 目录补 0755/可写（幂等）。
        runCatching {
            listOf("usr/bin", "bin", "usr/lib/cargo/bin/coreutils", "usr/sbin", "sbin", "usr/local/bin")
                .forEach { rel -> chmodTree(File(root, rel)) }
            log("EXTRACT fix: executable/permission bits restored on core dirs")
        }
    }

    private fun chmodTree(dir: File) {
        if (!dir.exists()) return
        runCatching { Os.chmod(dir.path, 493) } // 0755
        dir.listFiles()?.forEach { f ->
            runCatching { Os.chmod(f.path, 493) }
            if (f.isDirectory) chmodTree(f)
        }
    }

    /**
     * Ubuntu base 极简：先用 apt 装 Hermes 安装器所需的基础包。
     * 这一步幂等（检查 dpkg 标记），失败可重试。
     */
    private suspend fun stepBootstrap(context: Context) = withContext(Dispatchers.IO) {
        val s = Step.BOOTSTRAP
        updateStep(s) { it.copy(running = true, detail = "安装基础依赖（curl / git / python3）", progress = -1) }
        val marker = File(rootfsRoot(context.filesDir), ".hermes-bootstrap.json")
        if (!marker.isFile) {
          coroutineScope {
            val runtime = BootstrapRuntime(context)
            val repo = ComponentManifest.APT_REPO_ARM // ARM64 only device
            val mirror = ComponentManifest.APT_REPO_MIRROR // 备用镜像（不同 CDN）
            val codename = ComponentManifest.APT_CODENAME
            val script = """
                set -e
                export DEBIAN_FRONTEND=noninteractive
                export DEBIAN_PRIORITY=critical
                export UCF_FORCE_CONFFOLD=1
                export NEEDRESTART_MODE=a
                export TMPDIR=/tmp
                export TMP=/tmp
                export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
                # ---- 参考 Complete Linux Installer 的 dpkg/apt 兼容配置 ----
                mkdir -p /usr/sbin /usr/local/bin /usr/local/sbin /var/lib/dbus /etc/apt/apt.conf.d /etc/dpkg/dpkg.cfg.d
                chmod 755 /usr /usr/local /usr/bin /usr/sbin /bin /sbin /etc 2>/dev/null || true
                chmod -R 755 /usr/lib/cargo /usr/libexec 2>/dev/null || true
                chmod -R 777 /var/lib/dpkg /var/cache /tmp /var/tmp 2>/dev/null || true
                # 清理上次失败残留的半安装状态与 .dpkg-new 临时文件
                rm -rf /var/lib/dpkg/*-old /var/lib/dpkg/*-new /var/lib/dpkg/lock* \
                  /usr/bin/*.dpkg-new /usr/lib/*.dpkg-new /etc/*.lock /etc/*.PID /etc/*~ 2>/dev/null || true
                printf '#!/bin/sh\nexit 101\n' > /usr/sbin/policy-rc.d && chmod 755 /usr/sbin/policy-rc.d
                [ -x /usr/bin/systemctl ] || { printf '#!/bin/sh\nexit 0\n' > /usr/bin/systemctl; chmod 755 /usr/bin/systemctl; }
                # dpkg 强制选项：Android/PRoot 无真正 chown 语义，必须 force-all 等
                echo force-all > /etc/dpkg/dpkg.cfg.d/00-hermes
                echo force-unsafe-io >> /etc/dpkg/dpkg.cfg.d/00-hermes
                echo force-overwrite >> /etc/dpkg/dpkg.cfg.d/00-hermes
                echo force-confold >> /etc/dpkg/dpkg.cfg.d/00-hermes
                echo force-confdef >> /etc/dpkg/dpkg.cfg.d/00-hermes
                echo force-depends >> /etc/dpkg/dpkg.cfg.d/00-hermes
                # apt 源（Ubuntu 26.04 = resolute，ARM ports）。
                # 关键：Ubuntu 基础镜像自带 deb822 源 /etc/apt/sources.list.d/ubuntu.sources（用
                # archive/security.ubuntu.com），VPN 出口节点被 DNS 劫持时这些地址会返回 400 且
                # InRelease 未签名，导致 apt update 整体失败。先彻底清掉自带源，只保留 ports 源。
                rm -f /etc/apt/sources.list.d/* /etc/apt/sources.list.save 2>/dev/null || true
                # ports 官方源为主、阿里云镜像为辅（不同 CDN，规避单一出口节点被劫持）。
                cat > /etc/apt/sources.list <<'EOF_SRC'
                deb $repo $codename main restricted universe multiverse
                deb $repo $codename-updates main restricted universe multiverse
                deb $repo $codename-security main restricted universe multiverse
                deb $mirror $codename main restricted universe multiverse
                deb $mirror $codename-updates main restricted universe multiverse
                deb $mirror $codename-security main restricted universe multiverse
                EOF_SRC
                echo 'APT::Sandbox::User "root";' > /etc/apt/apt.conf.d/99hermes
                echo 'Acquire::http::Pipeline-Depth "0";' >> /etc/apt/apt.conf.d/99hermes
                echo 'Acquire::http::No-Cache "true";' >> /etc/apt/apt.conf.d/99hermes
                echo 'Acquire::PDiffs "false";' >> /etc/apt/apt.conf.d/99hermes
                echo 'Acquire::ForceIPv4 "true";' >> /etc/apt/apt.conf.d/99hermes
                echo 'Acquire::Retries "3";' >> /etc/apt/apt.conf.d/99hermes
                echo 'Acquire::http::Timeout "30";' >> /etc/apt/apt.conf.d/99hermes
                dpkg --configure -a 2>/dev/null || true
                # apt update 加重试：网络抖动/坏 CDN 节点常见于首次握手，清列表重来 3 次。
                APT_OK=0
                for try in 1 2 3; do
                    if apt-get update -o APT::Sandbox::User=root -o Acquire::http::Pipeline-Depth=0 -o Acquire::PDiffs=false; then
                        APT_OK=1; break
                    fi
                    echo "apt-get update 第 ${'$'}{try} 次失败，重试..."
                    rm -rf /var/lib/apt/lists/* 2>/dev/null || true
                    sleep 2 2>/dev/null || true
                done
                [ "${'$'}APT_OK" = "1" ] || { echo "apt-get update 三次均失败"; exit 1; }
                apt-get install -y --no-install-recommends -o APT::Sandbox::User=root \
                  -o Acquire::Retries=3 -o Dpkg::Options::="--force-all" -o Dpkg::Options::="--force-unsafe-io" \
                  -o Dpkg::Options::="--force-overwrite" -o Dpkg::Options::="--force-confdef" \
                  -o Dpkg::Options::="--force-confold" -o Dpkg::Use-Pty=0 \
                  coreutils ca-certificates curl wget git python3 python3-venv xz-utils unzip procps net-tools
                dpkg --configure -a 2>/dev/null || true
                rm -f /etc/*.lock /etc/*.PID /etc/*~
                echo HERMES_BOOTSTRAP_OK
            """.trimIndent()
            val process = runtime.processBuilder("/bin/sh", "-c", script).start()
            val reader = async(Dispatchers.IO) {
                process.inputStream.bufferedReader().useLines { lines -> lines.forEach { log(it) } }
            }
            try {
                withTimeout(20 * 60_000L) {
                    while (process.isAlive) delay(500)
                    reader.await()
                }
                check(process.exitValue() == 0) { "基础依赖安装失败，退出码 ${process.exitValue()}" }
            } finally {
                if (process.isAlive) {
                    process.destroy()
                    if (!process.waitFor(8, TimeUnit.SECONDS)) process.destroyForcibly()
                }
                reader.cancel()
            }
            marker.writeText(JSONObject().put("installedAt", System.currentTimeMillis()).toString())
          }
        }
        updateStep(s) { it.copy(running = false, completed = true, detail = "基础依赖就绪") }
        log("BOOTSTRAP ok")
    }

    private suspend fun stepInstallHermes(context: Context) = withContext(Dispatchers.IO) {
        val s = Step.HERMES
        updateStep(s) { it.copy(running = true, detail = "安装 Hermes 核心（可能需要 10-30 分钟）", progress = -1) }
        coroutineScope {
        val runtime = BootstrapRuntime(context)
        val script = """
            set -e
            export HOME=/root
            export HERMES_HOME=/root/.hermes
            mkdir -p /root/.hermes
            curl -fsSL --http1.1 --retry 4 --retry-all-errors --retry-delay 2 --max-time 120 \
              ${ComponentManifest.HERMES_INSTALL_URL} -o /tmp/hermes-install.sh || \
            curl -fsSL --http1.1 --retry 4 --retry-all-errors --retry-delay 2 --max-time 120 \
              ${ComponentManifest.HERMES_INSTALL_URL_FALLBACK} -o /tmp/hermes-install.sh
            [ -s /tmp/hermes-install.sh ] || { echo "install.sh 下载失败"; exit 1; }
            # git clone 源竞速。用户网络下 github.com 走 fake-ip，git pack 大传输易断；
            # 并行探测候选源，取最快 ls-remote 成功者注入 HERMES_REPO_URL 给 install.sh。
            # 全失败则回退官方源（保持原行为，fail-open）。纯 POSIX sh 写法，外层是 /bin/sh。
            rm -rf /tmp/hermes-src-lock /tmp/hermes-src-winner
            for url in ${HERMES_GIT_SOURCES}; do
              (
                if timeout 20 git ls-remote --exit-code --heads "${'$'}url" >/dev/null 2>&1; then
                  # mkdir 原子争锁：只有第一个成功者写结果，保证“最快者胜出”
                  if mkdir /tmp/hermes-src-lock 2>/dev/null; then
                    printf '%s' "${'$'}url" > /tmp/hermes-src-winner
                  fi
                fi
              ) &
            done
            wait
            if [ -s /tmp/hermes-src-winner ]; then
              export HERMES_REPO_URL="${'$'}(cat /tmp/hermes-src-winner)"
              echo "HERMES_SRC chosen: ${'$'}HERMES_REPO_URL"
            else
              echo "HERMES_SRC all probes failed; using official source"
            fi
            # 官方 install.sh 使用 bash 专有语法（for ((...)) / [[ ]]），
            # 必须用 bash 执行；用 sh(dash) 会报 "Bad for loop variable"。
            bash /tmp/hermes-install.sh --channel ${ComponentManifest.HERMES_CHANNEL} \
              --skip-browser --skip-computer-use --non-interactive
            echo HERMES_INSTALL_OK
        """.trimIndent()
        val process = runtime.processBuilder("/bin/sh", "-c", script).start()
        val reader = async(Dispatchers.IO) {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    log(line)
                    if (line.contains("HERMES_INSTALL_OK")) {
                        updateStep(s) { it.copy(progress = 95, detail = "安装脚本执行完毕") }
                    }
                }
            }
        }
        try {
            kotlinx.coroutines.withTimeout(40 * 60_000L) {
                while (process.isAlive) kotlinx.coroutines.delay(500)
                reader.await()
            }
            check(process.exitValue() == 0) { "install.sh 退出码 ${process.exitValue()}" }
        } finally {
            if (process.isAlive) {
                process.destroy()
                if (!process.waitFor(8, TimeUnit.SECONDS)) process.destroyForcibly()
            }
            reader.cancel()
        }
        updateStep(s) { it.copy(running = false, completed = true, progress = 100, detail = "Hermes 核心已安装") }
        log("HERMES install ok")
        }
    }

    private suspend fun stepVerify(context: Context) = withContext(Dispatchers.IO) {
        val s = Step.VERIFY
        updateStep(s) { it.copy(running = true, detail = "校验安装结果") }
        val root = rootfsRoot(context.filesDir)
        // 官方 install.sh 把命令发布到 ~/.local/bin/hermes（HERMES_HOME 自定义时在其下）
        val candidates = listOf(
            File(root, "root/.local/bin/hermes"),
            File(root, "root/.hermes/bin/hermes"),
            File(root, "root/.hermes/hermes-agent/.hermes/bin/hermes"),
        )
        check(candidates.any { it.isFile }) { "未找到 hermes 命令，安装可能未成功" }
        val marker = JSONObject()
            .put("version", "official-${ComponentManifest.HERMES_CHANNEL}")
            .put("installedAt", System.currentTimeMillis())
        File(context.filesDir, "manager/components/hermes.json").apply { parentFile.mkdirs(); writeText(marker.toString()) }
        updateStep(s) { it.copy(running = false, completed = true, detail = "校验通过") }
        log("VERIFY ok")
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            var n: Int
            while (input.read(buf).also { n = it } != -1) md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun describe(): String = "Hermes 官方发行版分步安装引擎"
}
