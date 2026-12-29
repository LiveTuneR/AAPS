package app.aaps.workflow

/** Both passes subtract these exact three readings. Keep the existing inclusive lower bound. */
internal fun validDeviationInputs(now: Double, previous: Double, older: Double): Boolean =
    now.isFinite() && now >= 39 && previous.isFinite() && previous >= 39 && older.isFinite() && older >= 39
