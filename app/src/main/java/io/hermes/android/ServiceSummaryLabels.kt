package io.hermes.android

import io.hermes.android.core.ServiceStatus
import io.hermes.android.core.ServiceSummary

internal fun ServiceStatus.localizedSummary(): String = AppText.get(when (summaryKind()) {
    ServiceSummary.STARTING -> R.string.status_starting
    ServiceSummary.STOPPING -> R.string.status_stopping
    ServiceSummary.CRASHED -> R.string.status_crashed
    ServiceSummary.STOPPED -> R.string.status_stopped
    ServiceSummary.WEB_UI_DISABLED -> R.string.status_web_ui_disabled
    ServiceSummary.RECHECKING -> R.string.status_rechecking
    ServiceSummary.UNRESPONSIVE -> R.string.status_unresponsive
    ServiceSummary.WAITING -> R.string.status_waiting
    ServiceSummary.AVAILABLE -> R.string.status_available
})
