package app.aaps.core.ui.compose.preference

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*

class OverviewMarksPreferenceTest {
    private val preferences = mock<Preferences>()
    private val profile = mock<ProfileUtil>()
    private val low = UnitDoubleKey.OverviewLowMark
    private val high = UnitDoubleKey.OverviewHighMark

    @Test fun noAmbiguousUnitsNoOverlapAndNoEchoOfRejectedEdit() {
        whenever(profile.units).thenReturn(GlucoseUnit.MGDL)
        whenever(preferences.getRaw(high)).thenReturn(110.0)
        val state = UnitDoublePreferenceState(preferences, profile, low, mutableStateOf("72"), mutableStateMapOf())
        for (invalid in listOf("5", "110", "115", "NaN", "Infinity")) {
            assertThat(state.updateDisplayValue(invalid)).isFalse()
            assertThat(state.displayValue).isEqualTo("72")
        }
        assertThat(state.updateDisplayValue("25")).isTrue()
        verify(preferences).put(eq(low), eq(25.0))
        verify(preferences, times(1)).put(eq(low), any<Double>())
    }

    @Test fun noReversalOrCollidingRoundingInMmol() {
        whenever(profile.units).thenReturn(GlucoseUnit.MMOL)
        whenever(preferences.getRaw(low)).thenReturn(108.0)
        whenever(preferences.getRaw(high)).thenReturn(180.0)
        val state = UnitDoublePreferenceState(preferences, profile, high, mutableStateOf("10.0"), mutableStateMapOf())
        assertThat(state.updateDisplayValue("5.9")).isFalse()
        assertThat(state.updateDisplayValue("6.0")).isFalse()
        assertThat(state.updateDisplayValue("6.1")).isTrue()
        verify(preferences).put(high, 6.1 * Constants.MMOLL_TO_MGDL)
    }
}
