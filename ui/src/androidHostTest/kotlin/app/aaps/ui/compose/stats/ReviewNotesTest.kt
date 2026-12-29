package app.aaps.ui.compose.stats

import android.content.Context
import app.aaps.core.data.model.CA
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReviewNotesTest {

    @Test
    fun labelsSurviveReopenAndClearingOneLeavesOtherEventsUntouched() {
        val context: Context = RuntimeEnvironment.getApplication()
        val entry = CA(id = 7L, timestamp = 123456L, duration = 0L, amount = 30.0)
        val first = requireNotNull(reviewKey(entry))
        val second = requireNotNull(reviewKey(entry.copy(id = 8L)))
        ReviewNotes.update(context, first, MealTag.WITHOUT_FOOD)
        ReviewNotes.update(context, second, MealTag.WITH_FOOD)
        assertThat(ReviewNotes.read(context)).containsExactly(first, MealTag.WITHOUT_FOOD, second, MealTag.WITH_FOOD)
        ReviewNotes.update(context, first, MealTag.LOW_TREATMENT)
        assertThat(ReviewNotes.read(context)).containsExactly(first, MealTag.LOW_TREATMENT, second, MealTag.WITH_FOOD)
        val reused = requireNotNull(reviewKey(entry.copy(timestamp = 789123L)))
        assertThat(ReviewNotes.read(context)).doesNotContainKey(reused)
        ReviewNotes.update(context, first, MealTag.UNKNOWN)
        assertThat(ReviewNotes.read(context)).containsExactly(second, MealTag.WITH_FOOD)
    }
}
