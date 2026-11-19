package io.hermes.android.runtime

import android.content.Context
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
                Job(
                    id = id,
                    name = name,
                    schedule = o.optString("schedule"),
                    prompt = o.optString("prompt"),
                    state = o.optString("state"),
                    nextRunAt = formatTime(o.opt("next_run_at")?.toString().orEmpty()),
                    enabled = o.optBoolean("enabled", true),
                    pinned = o.optBoolean("pinned", false),
                )
            }.getOrNull()
        }
    }

    /** next_run_at 可能是 epoch 毫秒（数字）或 ISO 字符串，统一成可读文本。 */
    private fun formatTime(raw: String): String {
        if (raw.isEmpty() || raw == "null") return ""
        val value = raw.toLongOrNull() ?: return raw.take(25)
        return runCatching {
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(value))
        }.getOrDefault(raw.take(25))
    }
}
