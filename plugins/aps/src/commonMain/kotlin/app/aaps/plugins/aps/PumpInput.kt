package app.aaps.plugins.aps

/** SMB rounds using the reciprocal step. The basal-only fallback does not use this divisor. */
internal fun invalidSmbIncrement(microBolusAllowed: Boolean, increment: Double): Boolean =
    microBolusAllowed && (!increment.isFinite() || increment <= 0.0 || !(1.0 / increment).isFinite())
