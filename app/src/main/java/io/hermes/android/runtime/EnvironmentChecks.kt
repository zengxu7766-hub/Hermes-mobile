package io.hermes.android.runtime

import io.hermes.android.AppText
import io.hermes.android.R

import android.content.Context
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

enum class EnvironmentCheckStatus { OK, ATTENTION, FAILED }
data class EnvironmentCheckItem(val title: String, val status: EnvironmentCheckStatus, val detail: String)
enum class EnvironmentRepairTarget { RUNTIME_FILES, PYTHON_DEPENDENCIES, HERMES_DASHBOARD }
data class EnvironmentCheckReport(val checkedAtMillis: Long, val items: List<EnvironmentCheckItem>,
    val canRepair: Boolean, val repairExplanation: String, val repairProblem: OperationProblem? = null,
    val repairTargets: List<EnvironmentRepairTarget> = emptyList()) {
    internal fun requireRepairable() {
        if (!canRepair) throw OperationProblemException(repairProblem ?: RuntimeRepairEligibility.blocked(repairExplanation))
    }
}

/** Explicit local checks; never starts either server, rewrites configuration or recovers journals. */
internal class EnvironmentChecks(private val context: Context,
    private val pythonCheck: suspend (BootstrapRuntime) -> Boolean = ::probePython) {
    suspend fun check(): EnvironmentCheckReport = withContext(Dispatchers.IO) {
        val runtime = BootstrapRuntime(context)
        val root = runtime.rootfs
        val items = mutableListOf<EnvironmentCheckItem>()
        fun item(title: String, status: EnvironmentCheckStatus, detail: String) { items += EnvironmentCheckItem(title, status, detail) }
        val native = File(context.applicationInfo.nativeLibraryDir)
        val launchFiles = listOf("libprocess-runner.so", "libproot.so", "libproot-loader.so")
        val nativeReady = launchFiles.all { File(native, it).isFile && File(native, it).canExecute() }
        item(AppText.get(R.string.ui_apk_launch_components), if (nativeReady) EnvironmentCheckStatus.OK else EnvironmentCheckStatus.FAILED,
            if (nativeReady) AppText.get(R.string.ui_bundled_launch_files_are_readable_and_executable) else AppText.get(R.string.ui_apk_launch_components_are_missing_or_not_executable_install))
        val bundled = readJson { runtime.bundledManifest() }
        // Hermes Mobile：分步安装器写 .hermes-rootfs.json + root/.local/bin/hermes，
        // 旧版 .hermes-bootstrap.json(kind=complete) 不再产生。两者任一存在都视为已安装。
        val legacyMarker = readJson {
            val file = File(root, ".hermes-bootstrap.json")
            require(file.isFile && file.length() <= 64 * 1024)
            JSONObject(file.readText())
        }
        val hermesMarker = readJson {
            val file = File(root, ".hermes-rootfs.json")
            require(file.isFile && file.length() <= 64 * 1024)
            JSONObject(file.readText())
        }
        val hermesBin = listOf("root/.local/bin/hermes", "root/.hermes/bin/hermes",
            "root/.hermes/hermes-agent/.hermes/bin/hermes").any { File(root, it).isFile }
        val installed = (legacyMarker?.optString("kind") == "complete" && legacyMarker.optString("abi") == runtime.abi) ||
            (hermesMarker != null && hermesBin)
        item(AppText.get(R.string.ui_runtime_installation_record), if (installed) EnvironmentCheckStatus.OK else EnvironmentCheckStatus.FAILED,
            if (installed) AppText.get(R.string.ui_complete_runtime_recognized) else AppText.get(R.string.ui_complete_initialization_is_unfinished_or_its_record_is_unrecognized))
        val pending = listOf("restore.json", "update.json", "runtime-update.json", "environment-repair.json", "persona.json", "backup-retention.json").any {
            DurableFiles.exists(File(context.filesDir, "operations/$it"))
        }
        item(AppText.get(R.string.ui_maintenance_recovery_records), if (pending) EnvironmentCheckStatus.ATTENTION else EnvironmentCheckStatus.OK,
            if (pending) AppText.get(R.string.ui_an_unfinished_operation_exists_return_to_the_manager_to) else AppText.get(R.string.ui_no_pending_maintenance_recovery_found))
        // Hermes Mobile 实际结构：官方 install.sh 在 ~/.hermes 下装 uv 管理的 Python3.14，
        // hermes 命令在 ~/.local/bin；不再有 opt/hermes-venv、opt/hermes/main.py、Xvfb。
        val resources = listOf(
            "Ubuntu Shell" to "usr/bin/dash",
            "Hermes" to "root/.local/bin/hermes",
            AppText.get(R.string.ui_hermes_entry_point) to "root/.hermes/config.yaml")
        val missing = resources.filterNot { File(root, it.second).let { file -> file.isFile && file.canRead() } }.map { it.first }
        item(AppText.get(R.string.ui_runtime_resource_files), if (missing.isEmpty()) EnvironmentCheckStatus.OK else EnvironmentCheckStatus.FAILED,
            if (missing.isEmpty()) AppText.get(R.string.ui_key_entry_files_exist_this_does_not_verify_complete) else AppText.get(R.string.ui_missing_or_unreadable, missing.joinToString("、")))
        val dashboard = HermesDashboard.inspect(root)
        val versions = if (installed) runCatching { InstalledVersions.read(root) }.getOrNull() else null
        val components = versions?.components ?: InstalledVersionInspection.read(root).components
        val hermesVersion = components["Hermes"]
        // Hermes Mobile：网页端由官方 `hermes dashboard` 按需拉起，不再依赖内置静态资源。
        // 没有内置 dist 属正常，不应判为缺失。
        val dashboardStatus = when {
            dashboard?.readable == true && (dashboard.version == null || dashboard.version == hermesVersion) -> EnvironmentCheckStatus.OK
            dashboard?.readable == true -> EnvironmentCheckStatus.ATTENTION
            installed -> EnvironmentCheckStatus.OK  // 无内置资源但 Hermes 已装：dashboard 由官方提供
            else -> EnvironmentCheckStatus.ATTENTION
        }
        item(AppText.get(R.string.environment_dashboard_assets), dashboardStatus,
            if (dashboard?.readable == true)
                AppText.get(R.string.environment_dashboard_found,
                    AppText.get(if (dashboard.source == "data") R.string.environment_dashboard_data else R.string.environment_dashboard_bundled),
                    dashboard.version ?: AppText.get(R.string.ui_unknown), hermesVersion ?: AppText.get(R.string.ui_unknown))
            else "Hermes 官方网页端（打开网页端时按需启动）")
        val hermesVersionRecord = File(context.filesDir, "manager/components/hermes.json").isFile
        val identityReady = versions != null || (installed && hermesVersionRecord)
        item(AppText.get(R.string.ui_version_and_backup_identity), if (identityReady) EnvironmentCheckStatus.OK else EnvironmentCheckStatus.FAILED,
            if (identityReady) AppText.get(R.string.ui_component_combination_and_backup_compatibility_identity_are_readable) else AppText.get(R.string.ui_version_information_is_incomplete_so_a_repair_transaction_cannot))
        var dependenciesReady = false
        val pythonFilesReady = listOf("usr/bin/env", "usr/bin/dash", "root/.local/bin/hermes")
            .all { File(root, it).let { file -> file.isFile && file.canRead() } }
        if (installed && nativeReady && !pending && pythonFilesReady) {
            dependenciesReady = try { pythonCheck(runtime) }
                catch (failure: CancellationException) { throw failure }
                catch (_: Exception) { false }
            item(AppText.get(R.string.ui_python_dependencies), if (dependenciesReady) EnvironmentCheckStatus.OK else EnvironmentCheckStatus.FAILED,
                if (dependenciesReady) AppText.get(R.string.ui_loaded_quart_fastapi_and_faiss_in_isolated_mode_without)
                else AppText.get(R.string.ui_python_or_a_dependency_failed_to_load_check_runtime))
        } else item(AppText.get(R.string.ui_python_dependencies), EnvironmentCheckStatus.ATTENTION,
            AppText.get(R.string.ui_installation_launch_files_and_maintenance_conditions_must_pass_first))
        val sameImage = installed && bundled?.optString("kind") == "complete" &&
            legacyMarker?.optString("sha256") == bundled.optString("sha256")
        // 新版分步安装环境不再在 APK 内打包完整运行时（bundled manifest 不存在），
        // 旧逻辑只从 bundled 的 unpackedBytes 取 required，导致永远显示"资源大小无法识别"。
        // 改为按已安装 rootfs 的实际体积估算修复所需暂存空间：修复=重新下载+解压+数据快照，
        // 约需 2×运行时体积 + 64MiB 余量；未安装时用官方 rootfs 包大小兜底。
        val rootfsBytes = if (installed && root.isDirectory)
            runCatching { root.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L) else 0L
        val baselineBytes = rootfsBytes.takeIf { it > 0 } ?: ComponentManifest.ROOTFS_BYTES
        val required = baselineBytes * 2 + 64L * 1024 * 1024
        val enoughSpace = context.filesDir.usableSpace >= required
        item(AppText.get(R.string.ui_repair_staging_space), if (enoughSpace) EnvironmentCheckStatus.OK else EnvironmentCheckStatus.ATTENTION,
            AppText.get(R.string.ui_available_mib_runtime_preparation_requires_at_least_mib_snapshot,
                context.filesDir.usableSpace / 1024 / 1024, required / 1024 / 1024))
        val identityProblem = bundled?.let { RuntimeRepairEligibility.inspect(root, it, versions) }
        val repairMatches = sameImage && identityProblem == null
        // 新版分步安装环境：dashboard 由官方按需提供（null 正常），versions 可能缺失。
        // 只有真实文件缺失或依赖加载失败才算受损，避免已装好的环境误报"需处理"。
        val newStyleEnv = hermesMarker != null && hermesBin
        val damaged = if (newStyleEnv) missing.isNotEmpty() || !dependenciesReady
            else missing.isNotEmpty() || dashboard?.readable != true || installed && !dependenciesReady
        val reason = when {
            pending -> AppText.get(R.string.ui_complete_the_pending_maintenance_operation_then_check_again)
            !nativeReady -> AppText.get(R.string.ui_install_an_apk_with_the_same_signing_certificate_to)
            !installed -> AppText.get(R.string.ui_initialize_the_runtime_first_an_unrecognized_existing_runtime_will)
            newStyleEnv && !damaged -> AppText.get(R.string.ui_no_resource_damage_was_identified_by_this_check_manage)
            identityProblem != null -> identityProblem.summary
            versions == null || !repairMatches -> AppText.get(R.string.problem_repair_unknown_summary)
            !damaged -> AppText.get(R.string.ui_no_resource_damage_was_identified_by_this_check_manage)
            else -> AppText.get(R.string.ui_the_same_version_bundled_resources_can_be_redeployed_the)
        }
        val canRepair = !pending && nativeReady && installed && versions != null && repairMatches && damaged
        val problem = if (canRepair) null else if (!pending && nativeReady && installed && identityProblem != null)
            identityProblem else RuntimeRepairEligibility.blocked(reason)
        val targets = if (!pending && nativeReady && installed) buildList {
            if (sameImage && EnvironmentRepairRepository.missingRestorableFiles(root, bundled, components).isNotEmpty())
                add(EnvironmentRepairTarget.RUNTIME_FILES)
            if (sameImage && !dependenciesReady && EnvironmentRepairRepository.pythonMatchesBaseline(root))
                add(EnvironmentRepairTarget.PYTHON_DEPENDENCIES)
            if (hermesVersion?.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")) == true &&
                (dashboard?.readable != true || dashboard.version != hermesVersion)) add(EnvironmentRepairTarget.HERMES_DASHBOARD)
        } else emptyList()
        EnvironmentCheckReport(System.currentTimeMillis(), items, canRepair, reason, problem, targets)
    }

    private fun readJson(read: () -> JSONObject): JSONObject? = runCatching(read).getOrNull()

    companion object {
        internal suspend fun probePython(runtime: BootstrapRuntime): Boolean = runtime.execute("/bin/bash", "-lc",
            "export HOME=/root; export HERMES_HOME=/root/.hermes; export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin; hermes --version && echo environment-check-ok",
            timeoutSeconds = 45).let {
            it.exitCode == 0 && it.output.lineSequence().any { line -> line.trim() == "environment-check-ok" }
        }
    }
}
