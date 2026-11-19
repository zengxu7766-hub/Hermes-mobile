package io.hermes.android.runtime

import io.hermes.android.AppText
import io.hermes.android.R

import io.hermes.android.BuildConfig
import org.json.JSONObject
import java.io.File

data class VersionInspection(val components: Map<String, String>, val notice: String, val checkedAtMillis: Long)

/** Display-only inspection survives partial upstream replacements. Maintenance keys remain strict. */
object InstalledVersionInspection {
    val MATCHED_NOTICE get() = AppText.get(R.string.ui_component_versions_match)
    internal val paths = listOf(".astrbot-bootstrap.json", "opt/astrbot/astrbot/__init__.py",
        "opt/astrbot/astrbot/dashboard/dist/assets/version", "opt/astrbot/.astrbot-source.json",
        "opt/astrbot-venv/pyvenv.cfg", "var/lib/astrbot-manager/astrbot-python.lock.txt")

    fun read(root: File): VersionInspection {
        // Hermes Mobile: 版本来自首启安装/应用内更新写入的组件记录，
        // 而非原 AstrBot 的文件。hermes.json 位于 filesDir/manager/components/。
        val filesDir = root.parentFile?.parentFile ?: root
        val hermesRecord = runCatching {
            JSONObject(File(File(filesDir, "manager/components"), "hermes.json").readText())
        }.getOrNull()
        val hermesVersion = hermesRecord?.optString("version")?.takeIf { it.isNotBlank() }
        // 同时保留 "AstrBot" 键，兼容首页等仍按该键读取版本文案的位置。
        val components = linkedMapOf(
            "App" to BuildConfig.VERSION_NAME,
            "Hermes" to (hermesVersion ?: AppText.get(R.string.ui_unknown)),
            "AstrBot" to (hermesVersion ?: AppText.get(R.string.ui_unknown)))
        val notice = if (hermesVersion == null)
            AppText.get(R.string.ui_version_combination_unverified_some_component_versions_are_unrecognized)
        else MATCHED_NOTICE
        return VersionInspection(components, notice, System.currentTimeMillis())
    }
}

/** Cheap metadata checks every poll; periodically reread even if timestamps were preserved. */
internal class VersionInspectionWatcher(private val files: File) {
    private var signature: List<String>? = null
    private var lastRead = Long.MIN_VALUE
    fun readIfChanged(monotonicMillis: Long): VersionInspection? {
        val root = File(files, "runtime-data/ubuntu")
        val tracked = InstalledVersionInspection.paths.map { File(root, it) } + File(files, "manager/astrbot-startup.json") +
            AstrBotDashboard.candidates(root).flatMap { listOf(it.second, File(it.second, "index.html"), File(it.second, "assets/version")) }
        val current = tracked.map { "${it.exists()}:${it.length()}:${it.lastModified()}" }
        if (current == signature && lastRead != Long.MIN_VALUE && monotonicMillis - lastRead < 60_000) return null
        val result = InstalledVersionInspection.read(root)
        signature = current
        lastRead = monotonicMillis
        return result
    }
}
