package app.smallthings.email.compat.feature.launcher.navigation

import android.os.Bundle
import androidx.core.os.BundleCompat
import app.smallthings.email.compat.feature.onboarding.main.navigation.restoreOnboardingRoutes
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class LauncherEntryPolicyTest {
    @Test
    fun `onboarding resumes account setup below a retired transfer screen`() {
        val routes = NativeRouteRegistry()
        listOf("welcome", "account-setup").forEach { route ->
            routes.register(route) { error("Validation must not construct the screen") }
        }
        val restored = restoreOnboardingRoutes(state("welcome", "account-setup", "settings-import-qr"), routes)
        val entries = BundleCompat.getParcelableArrayList(restored, "entries", Bundle::class.java).orEmpty()
        assertThat(entries.map { it.getString("route") }).isEqualTo(listOf("welcome", "account-setup"))
    }

    @Test
    fun `release rejects direct debug target before constructing its screen`() {
        val registry = registry(isDebugBuild = false)
        assertThat(areLauncherRoutesAvailable(registry, DEBUG_ROUTE, null)).isFalse()
    }

    @Test
    fun `release rejects stale debug entry anywhere in the restored back stack`() {
        val registry = registry(isDebugBuild = false)
        val restored = state(ORDINARY_ROUTE, DEBUG_ROUTE, ORDINARY_ROUTE)
        assertThat(areLauncherRoutesAvailable(registry, ORDINARY_ROUTE, restored)).isFalse()
    }

    @Test
    fun `debug permits its registered route without constructing a screen during validation`() {
        val registry = registry(isDebugBuild = true)
        assertThat(areLauncherRoutesAvailable(registry, DEBUG_ROUTE, state(DEBUG_ROUTE))).isTrue()
    }

    @Test
    fun `ordinary routes remain available while unknown or incomplete saved routes are rejected`() {
        val registry = registry(isDebugBuild = false)
        assertThat(areLauncherRoutesAvailable(registry, ORDINARY_ROUTE, state(ORDINARY_ROUTE))).isTrue()
        assertThat(areLauncherRoutesAvailable(registry, "https://untrusted.invalid/onboarding", null)).isFalse()
        assertThat(areLauncherRoutesAvailable(registry, ORDINARY_ROUTE, state(null))).isFalse()
    }

    private fun registry(isDebugBuild: Boolean) = NativeRouteRegistry().apply {
        register(ORDINARY_ROUTE) { error("Availability checks must not construct screens") }
        if (isDebugBuild) {
            register("app://secret_debug_settings", listOf("tab")) {
                error("Availability checks must not construct debug screens")
            }
        }
    }

    private fun state(vararg routes: String?): Bundle = Bundle().apply {
        putParcelableArrayList("entries", ArrayList(routes.map { route ->
            Bundle().apply { if (route != null) putString("route", route) }
        }))
    }

    private companion object {
        const val ORDINARY_ROUTE = "app://onboarding"
        const val DEBUG_ROUTE = "app://secret_debug_settings/Notification"
    }
}
