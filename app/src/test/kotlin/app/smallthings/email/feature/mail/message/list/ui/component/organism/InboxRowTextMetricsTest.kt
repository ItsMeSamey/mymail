package app.smallthings.email.feature.mail.message.list.ui.component.organism

import android.content.Context
import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import smallthingz.ui.text.NativeTypographyMetrics
import smallthingz.ui.text.resolveEditorMetrics
import smallthingz.ui.unit.Density

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class InboxRowTextMetricsTest {
    @Test fun reusesMetricsOnlyForTheExactFontInputs() {
        val context = RuntimeEnvironment.getApplication()
        val cache = InboxRowTextMetrics()
        val first = cache.resolve(context, 14f, 20f)
        assertSame(first, cache.resolve(context, 14f, 20f))
        assertNotSame(first, cache.resolve(context, 16f, 20f))
        assertNotSame(first, cache.resolve(context, 14f, 24f))

        fun changed(edit: Configuration.() -> Unit): Context =
            context.createConfigurationContext(Configuration(context.resources.configuration).apply(edit))
        assertSame(first, cache.resolve(changed { }, 14f, 20f))
        val largeFont = changed { fontScale = 2f }
        val otherDensity = changed { densityDpi += 80 }
        for (changed in listOf(largeFont, otherDensity)) {
            val adjusted = cache.resolve(changed, 14f, 20f)
            assertEquals(NativeTypographyMetrics(14f, 20f, 400).resolveEditorMetrics(Density(changed)), adjusted)
            assertNotSame(first, adjusted)
            assertSame(adjusted, cache.resolve(changed, 14f, 20f))
        }
        assertSame(first, cache.resolve(context, 14f, 20f))
    }

    @Test fun changingInboxTypographyCannotGrowTheCache() {
        val context = RuntimeEnvironment.getApplication()
        val cache = InboxRowTextMetrics()
        val original = cache.resolve(context, 14f, 20f)
        repeat(8) { cache.resolve(context, 30f + it, 42f) }
        val revisited = cache.resolve(context, 14f, 20f)
        assertNotSame(original, revisited)
        assertEquals(original, revisited)
    }
}
