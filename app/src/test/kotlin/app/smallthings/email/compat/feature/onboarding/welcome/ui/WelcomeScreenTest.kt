package app.smallthings.email.compat.feature.onboarding.welcome.ui

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.common.provider.AppNameProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.smallthingz.ui.MaterialActionButton

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class WelcomeScreenTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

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
