package info.nightscout.pump.combov2

import app.aaps.core.interfaces.pump.PumpEnactResult
import info.nightscout.comboctl.main.Pump as ComboCtlPump

/** Combo uses percent temps even for an absolute request. A simulated cancel can leave a real temp. */
internal fun PumpEnactResult.recordVerifiedTbr(verified: ComboCtlPump.VerifiedTbr) {
    isPercent = true
    percent = verified.percentage
    duration = verified.remainingMinutes
    isTempCancel = verified.percentage == 100 && verified.remainingMinutes == 0
}

/** Counts are in the same integer pump units. Finishing a command is not evidence of full delivery. */
internal fun confirmedBolusPercent(requested: Int, reported: Int?, success: Boolean): Int? {
    if (requested <= 0 || reported == null || reported < 0) return null
    if (reported >= requested) return if (success) 100 else null
    return (reported * 100L / requested).toInt()
}
