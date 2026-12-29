package app.aaps.wear.complications.cwf

import android.content.Context
import android.content.ContextWrapper
import app.aaps.wear.AAPSLoggerTest
import app.aaps.wear.watchfaces.CustomWatchface
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

/** Check the actual references, without depending on garbage collection or timing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CwfRetentionTest {

    @Test
    fun processWideStyleStateDoesNotOwnAService() {
        val face = CustomWatchface::class.java
        val owners = face.declaredFields.filter { Modifier.isStatic(it.modifiers) && Context::class.java.isAssignableFrom(it.type) }
        assertThat(owners.map { it.name }).isEmpty()
    }

    @Test
    fun cachedDynamicValuesDoNotOwnTheirSourceWatchFace() {
        val provider = CustomWatchface::class.java.declaredClasses.single { it.simpleName == "DynProvider" }
        assertThat(provider.declaredFields.filter { Context::class.java.isAssignableFrom(it.type) }.map { it.name }).isEmpty()
    }

    @Test
    fun firstBindingIsNotRetainedByTheCachedDrawingFunction() {
        val app = RuntimeEnvironment.getApplication()
        val first = ContextWrapper(app)
        val logger = AAPSLoggerTest()
        val pipeline = CwfFaceComplication.pipeline(first, logger)
        assertThat(CwfFaceComplication.pipeline(ContextWrapper(app), logger)).isSameInstanceAs(pipeline)
        val provider = pipeline.javaClass.getDeclaredField("watchFaceProvider").apply { isAccessible = true }.get(pipeline)
        val contexts = listOf(pipeline, provider).flatMap { owner ->
            owner.javaClass.declaredFields.filter { Context::class.java.isAssignableFrom(it.type) }.map {
                it.isAccessible = true
                it.get(owner)
            }
        }
        assertThat(contexts).isNotEmpty()
        contexts.forEach { assertThat(it).isSameInstanceAs(app) }
    }
}
