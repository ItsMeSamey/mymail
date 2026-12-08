package app.smallthings.email.compat.feature.onboarding.welcome.ui

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.common.provider.AppNameProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSurfaceMaterial

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class WelcomeScreenTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    @Config(sdk = [28, 35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Suppress("DEPRECATION")
    fun retainedAndFreshHeadingsUseTheSameLargeTextMetrics() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().visible().use { controller ->
            val base = controller.get().createConfigurationContext(Configuration().apply { fontScale = 1f })
            val context = ContextThemeWrapper(base, R.style.Theme_Email_Light)
            val name = object : AppNameProvider { override val appName = "Mail\nExample" }
            fun page() = WelcomeScreen(context, {}, {}, name) as ViewGroup
            fun baselineDistance(page: ViewGroup): Int {
                val title = page.descendants.filterIsInstance<NativeRichTextView>().single { it.isAccessibilityHeading }
                val width = View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY)
                title.measure(width, View.MeasureSpec.UNSPECIFIED)
                val metrics = NativeSurfaceMaterial.textMetrics(context, 20f, 28f)
                assertEquals(name.appName, title.text.toString())
                assertEquals(metrics.sizePx, title.textSize, 0.01f)
                val lineHeight = title.paint.getFontMetricsInt(null) + title.lineSpacingExtra
                assertEquals(metrics.lineHeightPx.toFloat(), lineHeight, 0.01f)
                return title.layout.getLineBaseline(1) - title.layout.getLineBaseline(0)
            }

            val retained = page()
            controller.get().setContentView(retained)
            baselineDistance(retained)
            val resources = context.resources
            val original = Configuration(resources.configuration)
            val large = Configuration(original).apply { fontScale = 2f }
            resources.updateConfiguration(large, resources.displayMetrics)
            retained.dispatchConfigurationChanged(large)
            val fresh = page()
            try {
                assertEquals(baselineDistance(fresh), baselineDistance(retained))
            } finally {
                (fresh as AutoCloseable).close()
                (retained as AutoCloseable).close()
                resources.updateConfiguration(original, resources.displayMetrics)
            }
        }
    }

    @Test fun startAndImportStayIndependentUntilRetirement() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            val events = mutableListOf<String>()
            val page = WelcomeScreen(activity, { events += "start" }, { events += "import" },
                object : AppNameProvider { override val appName = "Fixture" })
            activity.setContentView(page)
            controller.windowFocusChanged(true)
            val start = page.findViewWithTag<MaterialActionButton>(OnboardingWelcomeTestTags.TEST_TAG_BTN_WELCOME_GET_STARTED)
            val siblings = start.parent as ViewGroup
            val importAction = (0 until siblings.childCount).map(siblings::getChildAt)
                .filterIsInstance<MaterialActionButton>().single { it !== start }
            start.performClick()
            importAction.performClick()
            (page as AutoCloseable).close()
            start.performClick()
            importAction.performClick()
            assertEquals(listOf("start", "import"), events)
        }
    }
}
