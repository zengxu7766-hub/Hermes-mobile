package io.hermes.android.core

data class ServiceEvent(val atMillis: Long, val summary: String)

/** Historical evidence only: never use these records to infer current readiness. */
data class ServiceHistory(val lastAnomaly: ServiceEvent? = null, val lastRecovery: ServiceEvent? = null)

class ServiceHistoryTracker(initial: ServiceHistory = ServiceHistory()) {
    var history: ServiceHistory = initial
        private set
    private enum class Problem { PROCESS, WEB_UI }
    private val pending = mutableSetOf<Problem>()

    fun newProcess() { pending.clear() }
    fun stopped() { pending.clear(); newProcess() }

    fun processFailed(summary: String, atMillis: Long) {
        pending.add(Problem.PROCESS)
        anomaly(summary, atMillis)
    }

    fun observe(health: HealthState, atMillis: Long) {
        val failures = mutableListOf<String>()
        val recoveries = mutableListOf<String>()
        if (health == HealthState.UNRESPONSIVE && pending.add(Problem.WEB_UI)) failures += "后台无响应"
        if (health == HealthState.AVAILABLE || health == HealthState.DISABLED) {
            if (pending.remove(Problem.PROCESS)) recoveries += if (health == HealthState.AVAILABLE) "进程与后台已恢复" else "进程已恢复（WebUI 已关闭）"
        }
        if (health == HealthState.AVAILABLE && pending.remove(Problem.WEB_UI)) recoveries += "后台访问已恢复"
        if (failures.isNotEmpty()) anomaly(failures.joinToString("；"), atMillis)
        if (recoveries.isNotEmpty()) history = history.copy(lastRecovery = ServiceEvent(atMillis, recoveries.joinToString("；")))
    }

    private fun anomaly(summary: String, atMillis: Long) {
        history = history.copy(lastAnomaly = ServiceEvent(atMillis,
            SecretRedactor.redact(summary).filter { !it.isISOControl() }.take(384)))
    }
}
