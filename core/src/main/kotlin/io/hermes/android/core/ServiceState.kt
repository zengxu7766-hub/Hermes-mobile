package io.hermes.android.core

enum class ServiceId(val label: String, val defaultPort: Int) {
    /**
     * Webapp 端口的唯一事实来源；HermesGateway / ComponentManifest 均从此取值。
     *
     * v1.0.0 起官方用 `hermes webapp` 取代 `hermes dashboard`，默认端口为 9120
     * （见官方 hermes_cli/subcommands/webapp.py: `webapp.port (default 9120)`）。
     * 旧 dashboard 的 9119 仅作为历史配置迁移来源保留。
     */
    HERMES("Hermes", 9120)
}
enum class ProcessState { STOPPED, STARTING, RUNNING, STOPPING, CRASHED }
enum class HealthState { UNKNOWN, WAITING, AVAILABLE, RECHECKING, UNRESPONSIVE, DISABLED }
enum class MaintenanceState { IDLE, INSTALLING, BACKING_UP, UPDATING, RESTORING }

/** Stable status identity; UI layers supply translations. */
enum class ServiceSummary(val defaultText: String) {
    STARTING("启动中"),
    STOPPING("停止中"),
    CRASHED("异常退出"),
    STOPPED("已停止"),
    WEB_UI_DISABLED("运行中，WebUI 已关闭"),
    RECHECKING("后台复查中"),
    UNRESPONSIVE("后台无响应"),
    WAITING("等待后台就绪"),
    AVAILABLE("后台可访问");
}

data class ServiceStatus(
    val id: ServiceId,
    val desiredRunning: Boolean = false,
    val process: ProcessState = ProcessState.STOPPED,
    val health: HealthState = HealthState.UNKNOWN,
    val checkedAtMillis: Long? = null,
    val detail: String = "",
    val processGeneration: Long = 0,
    val history: ServiceHistory = ServiceHistory(),
) {
    val ready: Boolean get() = process == ProcessState.RUNNING &&
        health in setOf(HealthState.AVAILABLE, HealthState.RECHECKING, HealthState.DISABLED)
    val displayedProcess: ProcessState get() = if (process == ProcessState.RUNNING &&
        health in setOf(HealthState.UNKNOWN, HealthState.WAITING)) ProcessState.STARTING else process
    // A recent failed probe should not unload a working page. RECHECKING is shown
    // explicitly, while readiness/maintenance still requires a fresh AVAILABLE probe.
    val canOpenWebUi: Boolean get() = process == ProcessState.RUNNING && (health == HealthState.AVAILABLE || health == HealthState.RECHECKING)

    fun summaryKind(): ServiceSummary = when {
        process == ProcessState.STARTING -> ServiceSummary.STARTING
        process == ProcessState.STOPPING -> ServiceSummary.STOPPING
        process == ProcessState.CRASHED -> ServiceSummary.CRASHED
        process == ProcessState.STOPPED -> ServiceSummary.STOPPED
        health == HealthState.DISABLED -> ServiceSummary.WEB_UI_DISABLED
        health == HealthState.RECHECKING -> ServiceSummary.RECHECKING
        health == HealthState.UNRESPONSIVE -> ServiceSummary.UNRESPONSIVE
        health != HealthState.AVAILABLE -> ServiceSummary.WAITING
        else -> ServiceSummary.AVAILABLE
    }

    fun summary(): String = summaryKind().defaultText

    /** Reopening the app must never turn persisted business observations into fresh evidence. */
    fun awaitingReconciliation() = copy(
        health = HealthState.UNKNOWN, checkedAtMillis = null,
    )
}
