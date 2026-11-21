package io.hermes.android.runtime

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Hermes 官方备份封装（v1）。
 *
 * 背景：App 自研的 BackupRepository 备份的是 filesDir/persistent（当前架构下为空），
 * 而 Hermes 真实数据在 guest 的 /root/.hermes。因此改为直接调用官方命令：
 *  - 创建：hermes backup          → /root/hermes-backup-<时间戳>.zip
 *  - 恢复：hermes import <zip>
 *  - 列表：扫描 /root/hermes-backup-*.zip
 *  - 删除：删除对应 zip
 */
object OfficialBackup {
    data class BackupFile(val name: String, val path: String, val sizeBytes: Long, val createdAt: Long)

    private const val ROOT = "/root"

    private fun hermesEnv() = """
        export HOME=/root
        export HERMES_HOME=/root/.hermes
        export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin
    """.trimIndent()

    /** 执行 guest 内命令，返回 exitCode 与合并输出。 */
    private suspend fun run(context: Context, script: String, timeoutSeconds: Long): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc", "${hermesEnv()}\n$script").start()
            val out = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
            if (!proc.waitFor(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)) proc.destroyForcibly()
            proc.exitValue() to out
        }

    /** 列出官方完整备份 zip，按时间倒序（通过 guest 命令，宿主无 /root 视图）。 */
    suspend fun list(context: Context): List<BackupFile> = withContext(Dispatchers.IO) {
        // name|size|mtime 分隔输出，避免解析文件名歧义
        val (code, out) = run(context,
            "cd /root && for f in hermes-backup-*.zip; do [ -f \"\$f\" ] && echo \"\$f|\$(stat -c %s \"\$f\")|\$(stat -c %Y \"\$f\")\"; done", 30)
        if (code != 0) return@withContext emptyList()
        out.lineSequence().mapNotNull { line ->
            val parts = line.trim().split("|")
            if (parts.size == 3) {
                runCatching {
                    BackupFile(parts[0], "/root/${parts[0]}", parts[1].toLong(), parts[2].toLong() * 1000)
                }.getOrNull()
            } else null
        }.sortedByDescending { it.createdAt }.toList()
    }

    /** 创建完整备份。返回输出信息（含产物文件名）。 */
    suspend fun create(context: Context): Pair<Boolean, String> {
        val (code, out) = run(context, "cd /root && hermes backup 2>&1", 300)
        return (code == 0) to out.takeLast(2000)
    }

    /** 删除一个官方备份 zip（按文件名，防路径穿越；通过 guest 命令）。 */
    suspend fun delete(context: Context, name: String): Boolean {
        if (!name.matches(Regex("hermes-backup-[A-Za-z0-9._-]+\\.zip"))) return false
        val (code, _) = run(context, "rm -f '/root/$name' 2>&1", 30)
        return code == 0
    }

    /** 恢复备份：hermes import <zip>。使用 --force 覆盖现有文件。 */
    suspend fun restore(context: Context, path: String): Pair<Boolean, String> {
        // 只允许 /root 下的 hermes-backup-*.zip，防任意路径执行
        val name = File(path).name
        if (!name.matches(Regex("hermes-backup-[A-Za-z0-9._-]+\\.zip"))) return false to "Invalid backup file"
        val (code, out) = run(context, "hermes import --force '$path' 2>&1", 600)
        return (code == 0) to out.takeLast(2000)
    }
}
