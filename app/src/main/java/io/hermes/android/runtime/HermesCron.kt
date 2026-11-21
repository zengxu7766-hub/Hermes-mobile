package io.hermes.android.runtime

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Hermes 定时任务（cron）只读读取器。
 *
 * Hermes 把定时任务存放在 ~/.hermes/cron/jobs.json，由 gateway 调度执行。
 * 这里直接从宿主侧读取该 JSON 做预览，不依赖 gateway 是否运行，也不解析
 * `hermes cron list` 的文本输出（格式不稳定）。创建/修改仍由终端的
 * `hermes cron` 命令完成——本对象只负责读。
 */
object HermesCron {

    data class Job(
        val id: String,
        val name: String,
        val schedule: String,
        val prompt: String,
        val state: String,
        val nextRunAt: String,
        val enabled: Boolean,
        val pinned: Boolean,
        val lastRunAt: String = "",
        val lastStatus: String = "",
    )

    /** 兼容安装器可能出现的多个 HERMES_HOME 路径，与 HermesGateway.isConfigured 对齐。 */
    private fun jobsFile(context: Context): File? {
        val root = File(context.filesDir, "runtime-data/ubuntu")
        return listOf(
            "root/root/.hermes/cron/jobs.json",
            "root/.hermes/cron/jobs.json",
            "root/root/.local/share/hermes/cron/jobs.json",
            "root/root/.hermes/hermes-agent/.hermes/cron/jobs.json",
        ).map { File(root, it) }.firstOrNull { it.isFile }
    }

    /** 配置文件是否存在，用于区分"尚未配置"和"没有任何定时任务"。 */
    fun isConfigured(context: Context): Boolean = HermesGateway.isConfigured(context)

    fun read(context: Context): Result<List<Job>> = runCatching {
        val file = jobsFile(context) ?: return@runCatching emptyList()
        val text = file.readText().trim()
        if (text.isEmpty()) return@runCatching emptyList()
        val jobs = JSONObject(text).optJSONArray("jobs") ?: return@runCatching emptyList()
        (0 until jobs.length()).mapNotNull { i ->
            runCatching {
                val o = jobs.optJSONObject(i) ?: return@runCatching null
                val id = o.optString("id")
                val name = o.optString("name").ifEmpty { id.take(10) }
                // schedule 在新版 Hermes 里是对象 {"kind":"cron","expr":...}，旧版是字符串。
                val scheduleObj = o.optJSONObject("schedule")
                val scheduleText = when {
                    scheduleObj != null ->
                        scheduleObj.optString("expr")
                            .ifEmpty { scheduleObj.optString("display") }
                            .ifEmpty { o.optString("schedule_display") }
                    else -> o.optString("schedule")
                }
                Job(
                    id = id,
                    name = name,
                    schedule = scheduleText,
                    prompt = o.optString("prompt"),
                    state = o.optString("state"),
                    nextRunAt = formatTime(o.opt("next_run_at")?.toString().orEmpty()),
                    enabled = o.optBoolean("enabled", true),
                    pinned = o.optBoolean("pinned", false),
                    lastRunAt = formatTime(o.opt("last_run_at")?.toString().orEmpty()),
                    lastStatus = o.optString("last_status"),
                )
            }.getOrNull()
        }
    }

    /** next_run_at 可能是 epoch 毫秒（数字）或 ISO 字符串，统一成可读文本。 */
    private fun formatTime(raw: String): String {
        if (raw.isEmpty() || raw == "null") return ""
        val fmt = java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.getDefault())
        raw.toLongOrNull()?.let { ms ->
            return runCatching { fmt.format(java.util.Date(ms)) }.getOrDefault(raw.take(25))
        }
        // ISO-8601：2026-12-01T09:00:00+08:00
        if (raw.length >= 16 && raw[4] == '-' && raw[7] == '-' && raw[10] == 'T') {
            return runCatching {
                val sdf = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.getDefault())
                fmt.format(sdf.parse(raw.take(19))!!)
            }.getOrDefault(raw.take(25))
        }
        return raw.take(25)
    }

    private fun hermesEnv() = """
        export HOME=/root
        export HERMES_HOME=/root/.hermes
        export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin
    """.trimIndent()

    /** 在 guest 内执行一条 hermes cron 命令，返回是否成功。 */
    private suspend fun runCron(context: Context, script: String, timeoutSeconds: Long): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val proc = BootstrapRuntime(context)
                .processBuilder("/bin/bash", "-lc", "${hermesEnv()}\n$script").start()
            val out = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
            if (!proc.waitFor(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)) proc.destroyForcibly()
            (proc.exitValue() == 0) to out.takeLast(2000)
        }

    /** 真实切换任务启停：官方 hermes cron pause/resume <id>。 */
    suspend fun setEnabled(context: Context, job: Job, enabled: Boolean): Pair<Boolean, String> {
        if (job.id.isEmpty()) return false to "missing job id"
        val verb = if (enabled) "resume" else "pause"
        // id 由官方生成，仍是路径组件；拒绝任何危险字符，防命令注入。
        if (!job.id.matches(Regex("[A-Za-z0-9._-]+"))) return false to "invalid job id"
        return runCron(context, "hermes cron $verb '${job.id}' 2>&1", 60)
    }

    /** 触发一次立即运行（在下次 scheduler tick 执行）：官方 hermes cron run <id>。 */
    suspend fun runNow(context: Context, job: Job): Pair<Boolean, String> {
        if (job.id.isEmpty() || !job.id.matches(Regex("[A-Za-z0-9._-]+"))) return false to "invalid job id"
        return runCron(context, "hermes cron run '${job.id}' 2>&1", 60)
    }

    /**
     * 从标准 5 段 cron 表达式推算未来 count 次运行时间（本地时区）。
     * 仅支持纯数字/星号/逗号/步长，复杂的（含名称/特殊宏）返回空列表由 UI 友好占位。
     */
    fun upcomingFromCron(expr: String, count: Int = 3): List<String> {
        val parts = expr.trim().split(Regex("\\s+"))
        if (parts.size != 5) return emptyList()
        fun parseField(field: String, min: Int, max: Int): Set<Int>? {
            if (field == "*") return (min..max).toSet()
            val out = mutableSetOf<Int>()
            for (seg in field.split(",")) {
                val step = seg.split("/")
                val rangePart = step[0]
                val stepN = if (step.size > 1) step[1].toIntOrNull() ?: return null else 1
                if (stepN <= 0) return null
                val range = if (rangePart == "*") min..max else {
                    val ab = rangePart.split("-")
                    if (ab.size == 2) {
                        val a = ab[0].toIntOrNull() ?: return null
                        val b = ab[1].toIntOrNull() ?: return null
                        a..b
                    } else {
                        val v = rangePart.toIntOrNull() ?: return null
                        v..v
                    }
                }
                out += range.filter { it in min..max && (it - range.first) % stepN == 0 }
            }
            return out.ifEmpty { null }
        }
        val minutes = parseField(parts[0], 0, 59) ?: return emptyList()
        val hours = parseField(parts[1], 0, 23) ?: return emptyList()
        val dom = parseField(parts[2], 1, 31) ?: return emptyList()
        val months = parseField(parts[3], 1, 12) ?: return emptyList()
        // 第 5 段（周）在「日」已给定时不参与推算（与 croniter 的 OR 语义不同，这里取保守交集）。
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        cal.add(java.util.Calendar.MINUTE, 1)
        val fmt = java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.getDefault())
        val results = mutableListOf<String>()
        var guard = 0
        while (results.size < count && guard++ < 60 * 24 * 366) {
            if (cal.get(java.util.Calendar.MONTH) + 1 in months &&
                cal.get(java.util.Calendar.DAY_OF_MONTH) in dom &&
                cal.get(java.util.Calendar.HOUR_OF_DAY) in hours &&
                cal.get(java.util.Calendar.MINUTE) in minutes) {
                results += fmt.format(cal.time)
            }
            cal.add(java.util.Calendar.MINUTE, 1)
        }
        return results
    }
}
