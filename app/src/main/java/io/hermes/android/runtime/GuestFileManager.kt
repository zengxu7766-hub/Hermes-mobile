package io.hermes.android.runtime

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataOutputStream
import java.util.concurrent.TimeUnit

/**
 * 沙箱（guest Ubuntu）文件管理器：通过 PRoot 内的 shell 浏览与编辑文件。
 * 所有路径都是 guest 内绝对路径（/root、/etc、/home 等）。
 */
object GuestFileManager {

    data class Entry(val name: String, val path: String, val isDir: Boolean, val size: Long)
    data class Result(val ok: Boolean, val output: String)

    /** shell 单引号转义，防止路径中的 ' 破坏命令。 */
    private fun q(path: String) = "'" + path.replace("'", "'\\''") + "'"

    private fun exec(context: Context, script: String, timeoutSec: Long = 20): Result {
        val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc", script).start()
        val out = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
        if (!proc.waitFor(timeoutSec, TimeUnit.SECONDS)) proc.destroyForcibly()
        return Result(proc.exitValue() == 0, out)
    }

    /** 列出目录。每行格式：d|f + TAB + size + TAB + name。 */
    suspend fun list(context: Context, dir: String): Result = withContext(Dispatchers.IO) {
        val safe = if (dir.isEmpty()) "/" else dir
        // 用 find -printf 输出「类型 TAB 大小 TAB 名称」，完全不含 shell 变量（$），
        // 避免 Kotlin 三引号字符串把 $f 当模板插值（三引号里 \ 不是转义符，\$ 无效）。
        // \t / \n 由 find 自己解释成制表符/换行，Kotlin 原样传递即可。
        val script = """
            cd ${q(safe)} 2>/dev/null || { echo "__ERR__cannot open"; exit 1; }
            find . -maxdepth 1 -mindepth 1 -printf '%y\t%s\t%f\n' 2>/dev/null
        """.trimIndent()
        exec(context, script).let { r ->
            Result(r.ok, r.output.lines().filter { it.isNotEmpty() && it != "__ERR__cannot open" }
                .joinToString("\n"))
        }
    }

    /** 解析 list 返回的文本为条目（供 UI 用，避免跨层传二进制）。 */
    fun parseListing(text: String, dir: String): List<Entry> {
        val safe = if (dir.isEmpty()) "/" else dir
        return text.lines().filter { it.isNotEmpty() }.mapNotNull { line ->
            val parts = line.split("\t", limit = 3)
            if (parts.size < 3) null else Entry(
                name = parts[2],
                path = if (safe == "/") "/${parts[2]}" else "$safe/${parts[2]}",
                isDir = parts[0] == "d",
                size = parts[1].toLongOrNull() ?: 0,
            )
        }.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
    }

    suspend fun read(context: Context, path: String): Result = withContext(Dispatchers.IO) {
        exec(context, "cat -- ${q(path)}", timeoutSec = 20)
    }

    /** 读取文件修改时间（epoch 秒）；文件不存在或读取失败返回 null。 */
    suspend fun mtime(context: Context, path: String): Long? = withContext(Dispatchers.IO) {
        exec(context, "[ -f ${q(path)} ] && stat -c %Y -- ${q(path)} || echo __NO_FILE__")
            .output.trim().let { if (it == "__NO_FILE__") null else it.toLongOrNull() }
    }

    suspend fun write(context: Context, path: String, content: String): Result = withContext(Dispatchers.IO) {
        val parent = path.substringBeforeLast('/').ifEmpty { "/" }
        val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc",
            "mkdir -p ${q(parent)} && cat > ${q(path)} && echo __WRITE_OK__").start()
        runCatching {
            DataOutputStream(proc.outputStream).use { it.write(content.toByteArray(Charsets.UTF_8)); it.flush() }
        }
        val out = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
        if (!proc.waitFor(20, TimeUnit.SECONDS)) proc.destroyForcibly()
        Result(proc.exitValue() == 0 && "__WRITE_OK__" in out, out.replace("__WRITE_OK__", "").trim())
    }

    /** 删除文件或目录（rm -rf，路径经 q() 转义）。 */
    suspend fun delete(context: Context, path: String): Result = withContext(Dispatchers.IO) {
        exec(context, "rm -rf -- ${q(path)} && echo __DELETE_OK__").let { r ->
            Result(r.ok && "__DELETE_OK__" in r.output,
                r.output.replace("__DELETE_OK__", "").trim().ifEmpty { if (r.ok) "" else "删除失败" })
        }
    }
}
