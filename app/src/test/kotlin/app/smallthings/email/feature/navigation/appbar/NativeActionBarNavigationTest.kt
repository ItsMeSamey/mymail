package app.smallthings.email.legacy.ui.navigation

import android.app.Application
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.app.ActionBar
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.graphics.drawable.DrawerArrowDrawable
import androidx.navigation.FloatingWindow
import androidx.navigation.NavArgument
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavGraphNavigator
import androidx.navigation.Navigator
import androidx.navigation.NavType
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeActionBarNavigationTest {
    private lateinit var owner: ActivityController<TestActivity>
    private lateinit var activity: TestActivity
    private lateinit var controller: NavController
    private lateinit var binding: NativeActionBarNavigationBinding
    private var destroyed = false

    @Before
    fun setUp() {
        owner = Robolectric.buildActivity(TestActivity::class.java).setup()
        activity = owner.get()
        controller = NavController(activity)
        binding = NativeActionBarNavigationBinding(activity, controller)
    }

    @After
    fun tearDown() {
        binding.close()
        if (!destroyed) owner.pause().stop().destroy()
    }

    @Test
    fun destinationTitleAndAlwaysUpReachNativeToolbar() {
        binding.close()
        controller.navigatorProvider.addNavigator(TestNavigator())
        controller.graph = controller.navigatorProvider.getNavigator<NavGraphNavigator>("navigation")
            .createDestination().apply {
                id = 100
                addDestination(destination("Folders"))
                addDestination(destination("Second").apply { id = 2 })
                setStartDestination(1)
            }

        // Register after graph setup, as both real callers do: the current destination is delivered immediately.
        binding = NativeActionBarNavigationBinding(activity, controller)
        assertEquals("Folders", activity.toolbar.title.toString())
        controller.navigate(2)
        assertEquals("Second", activity.toolbar.title.toString())
        assertTrue(checkNotNull(activity.supportActionBar).displayOptions and ActionBar.DISPLAY_HOME_AS_UP != 0)
        assertEquals(1f, (activity.toolbar.navigationIcon as DrawerArrowDrawable).progress, 0f)
        assertEquals(activity.getString(R.string.native_navigation_up_description), activity.toolbar.navigationContentDescription)
    }

    @Test
    fun nullLabelsAndFloatingWindowsPreserveUnderlyingToolbar() {
        binding.onDestinationChanged(controller, destination("Folders"), null)
        val arrow = activity.toolbar.navigationIcon
        binding.onDestinationChanged(controller, destination(null), null)
        binding.onDestinationChanged(controller, DialogDestination().apply { label = "Dialog" }, null)

        assertEquals("Folders", activity.toolbar.title.toString())
        assertSame(arrow, activity.toolbar.navigationIcon)
    }

    @Test
    fun navigationCommonFormatsTextAndStringResourceArguments() {
        val destination = destination("{title}: {name}").apply {
            addArgument("title", NavArgument.Builder().setType(NavType.ReferenceType).build())
            addArgument("name", NavArgument.Builder().setType(NavType.StringType).build())
        }
        val arguments = Bundle().apply {
            putInt("title", R.string.prefs_title)
            putString("name", "Example")
        }

        binding.onDestinationChanged(controller, destination, arguments)

        assertEquals(activity.getString(R.string.prefs_title) + ": Example", activity.toolbar.title.toString())
    }

    @Test
    fun missingLabelArgumentPreservesFailureWithoutMutatingToolbar() {
        binding.onDestinationChanged(controller, destination("Folders"), null)
        val arrow = activity.toolbar.navigationIcon
        try {
            binding.onDestinationChanged(controller, destination("{missing}"), Bundle())
            fail("Missing label arguments must retain the navigation formatter failure")
        } catch (_: IllegalArgumentException) {
            assertEquals("Folders", activity.toolbar.title.toString())
            assertSame(arrow, activity.toolbar.navigationIcon)
        }
    }

    @Test
    fun destroyedOwnerRetiresCallbacksAndCloseIsIdempotent() {
        binding.onDestinationChanged(controller, destination("Folders"), null)
        val bar = checkNotNull(activity.supportActionBar)
        owner.pause().stop().destroy()
        destroyed = true

        binding.onDestinationChanged(controller, destination("Stale"), null)
        binding.close()
        binding.close()

        assertEquals("Folders", bar.title.toString())
    }

    @Test
    fun localizedUpDescriptionsPreserveRegionalFallback() {
        val expected = listOf(
            Locale.FRENCH to "Remonter",
            // Mail ships French as its regional fallback, including for Canadian French.
            Locale.CANADA_FRENCH to "Remonter",
            Locale.JAPANESE to "上へ移動",
            Locale("en", "AU") to "Navigate up",
        )
        expected.forEach { (locale, text) ->
            val configuration = Configuration(activity.resources.configuration).apply { setLocale(locale) }
            val context = activity.createConfigurationContext(configuration)
            assertEquals(locale.toLanguageTag(), text, context.getString(R.string.native_navigation_up_description))
        }
    }

    private fun destination(title: CharSequence?) = NavDestination("test").apply {
        id = 1
        label = title
    }

    @Navigator.Name("test")
    private class TestNavigator : Navigator<NavDestination>() {
        override fun createDestination() = NavDestination("test")
    }

    private class DialogDestination : NavDestination("dialog"), FloatingWindow

    class TestActivity : AppCompatActivity() {
        lateinit var toolbar: NativeMailToolbar

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Legacy_Test)
            super.onCreate(savedInstanceState)
            toolbar = NativeMailToolbar(this)
            setContentView(toolbar)
            setSupportActionBar(toolbar)
        }

        override fun onDestroy() {
            toolbar.close()
            super.onDestroy()
        }
    }
}
