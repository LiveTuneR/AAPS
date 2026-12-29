package app.aaps.plugins.sync.nsclientV3

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.nsclient.NSClientRepository
import app.aaps.core.objects.workflow.WorkOutcome
import kotlinx.coroutines.CancellationException

// A failed request can carry a URL, a response body or an entire settings document.
// Never copy these to the status line, WorkManager output or another log.
internal fun Exception.nsFailureText(operation: String): String {
    if (this is CancellationException) throw this
    val detail = message?.trim().orEmpty()
    if (detail.isNotEmpty() && detail.length <= 180 && detail.none { it in "\r\n?={}[]@/" } &&
        !detail.contains("token", ignoreCase = true) && !detail.contains("bearer", ignoreCase = true) &&
        !detail.contains("authorization", ignoreCase = true) && !detail.contains("password", ignoreCase = true))
        return detail
    return "$operation (${this::class.simpleName ?: "Error"})"
}

internal fun NSClientV3Plugin.loadFailure(
    operation: String,
    error: Exception,
    logger: AAPSLogger,
    repository: NSClientRepository
): WorkOutcome.Failure {
    val detail = error.nsFailureText(operation)
    logger.error(LTag.NSCLIENT, "$operation failed. $detail")
    repository.addLog(if (operation == "Settings") "◄ ERROR SETTINGS" else "◄ ERROR", detail)
    lastOperationError = detail
    if (operation == "Status") repository.updateStatus(status)
    return WorkOutcome.Failure(detail)
}
