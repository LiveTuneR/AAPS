package app.aaps.pump.apex.shadow

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.TB
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.ProfileFunction
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

class ShadowHistoryTest {
    private val t = 1_798_200_000_000L
    private val end = t + 2 * MINUTE_MS
    private val db = mock<PersistenceLayer>()
    private val profiles = mock<ProfileFunction>()
    private val history = ShadowHistory(db, profiles)
    private fun ids(id: Long) = IDs(pumpSerial = "fixture", pumpId = id, pumpType = PumpType.APEX_TRUCARE_III)
    private fun temp(id: Long, at: Long, span: Long, rate: Double, absolute: Boolean = true) =
        TB(id = id, ids = ids(id), timestamp = at, type = TB.Type.NORMAL, isAbsolute = absolute, rate = rate, duration = span)
    private fun bolus(at: Long, type: BS.Type = BS.Type.NORMAL) =
        BS(id = at, ids = ids(at), timestamp = at, amount = 0.5, type = type, iCfg = ICfg("test", 0L, 0L))

    private suspend fun setup(rows: List<TB> = emptyList(), doses: List<BS> = emptyList(), c: Double = 1.0) {
        whenever(db.getTemporaryBasalsActiveAt(t)).thenReturn(rows.filter { it.timestamp <= t && it.end > t })
        whenever(db.getTemporaryBasalsStartingFromTimeToTime(t, end - 1, true)).thenReturn(rows.filter { it.timestamp >= t })
        whenever(db.getBolusesFromTimeToTime(t, end - 1, true)).thenReturn(doses)
        val profile = mock<EffectiveProfile>()
        whenever(profile.insulinConcentration()).thenReturn(c)
        whenever(profile.getBasal(any<Long>())).thenAnswer { if (it.getArgument<Long>(0) < t + MINUTE_MS) 1.2 else 2.4 }
        whenever(profiles.getProfile(any<Long>())).thenReturn(profile)
    }

    @Test fun exactMidMinuteBoundariesPartialAndPercentageRowsUseReadOnlyQueries() = runTest {
        setup(listOf(
            temp(1, t - 30_000, 45_000, 0.6),
            temp(2, t + 45_000, 45_000, 50.0, false),
            temp(3, end, MINUTE_MS, 8.0)
        ), listOf(bolus(t), bolus(t + 1, BS.Type.PRIMING), bolus(end - 1, BS.Type.SMB), bolus(end)))
        val units = history.read("fixture", t, end) as LocalReading.Units
        assertThat(units.scheduled).isWithin(1e-10).of(0.030)
        assertThat(units.temporary).isWithin(1e-10).of(0.015)
        assertThat(units.bolus).isEqualTo(1.0)
        verify(db).getTemporaryBasalsActiveAt(t)
        verify(db).getTemporaryBasalsStartingFromTimeToTime(t, end - 1, true)
        verify(db).getBolusesFromTimeToTime(t, end - 1, true)
        verifyNoMoreInteractions(db)
    }

    @Test fun aSuspensionStartingOnTheBoundaryIsNotCountedTwice() = runTest {
        setup(listOf(temp(1, t, MINUTE_MS, 0.0).copy(type = TB.Type.PUMP_SUSPEND)))
        val units = history.read("fixture", t, end) as LocalReading.Units
        assertThat(units.scheduled).isWithin(1e-10).of(.04)
        assertThat(units.temporary).isEqualTo(0.0)
    }

    @Test fun conflictingOrUnknownRowsCannotBecomeAnInsulinDifference() = runTest {
        val temp = temp(1, t, MINUTE_MS, 1.0)
        setup(listOf(temp, temp.copy(id = 2, timestamp = t + 10_000)))
        assertThat(history.read("fixture", t, end)).isEqualTo(LocalReading.Missing.OVERLAP)
        setup(listOf(temp))
        assertThat(history.read("other", t, end)).isEqualTo(LocalReading.Missing.FOREIGN)
        setup(doses = listOf(bolus(t).apply { ids.pumpId = null }))
        assertThat(history.read("fixture", t, end)).isEqualTo(LocalReading.Missing.UNCONFIRMED)
        setup(doses = listOf(bolus(t), bolus(t)))
        assertThat(history.read("fixture", t, end)).isEqualTo(LocalReading.Missing.UNCONFIRMED)
        setup(doses = listOf(bolus(t)), c = 2.0)
        assertThat(history.read("fixture", t, end)).isEqualTo(LocalReading.Missing.CONCENTRATION)
    }

    @Test fun missingOrChangingProfileCannotFillGapsWithZero() = runTest {
        setup()
        whenever(profiles.getProfile(t + MINUTE_MS)).thenReturn(null)
        assertThat(history.read("fixture", t, end)).isEqualTo(LocalReading.Missing.PROFILE)
        val changed = mock<EffectiveProfile>()
        whenever(changed.insulinConcentration()).thenReturn(2.0)
        whenever(profiles.getProfile(t + MINUTE_MS)).thenReturn(changed)
        assertThat(history.read("fixture", t, end)).isEqualTo(LocalReading.Missing.CONCENTRATION)
    }
}
