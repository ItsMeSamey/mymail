package app.smallthings.email.compat.feature.launcher.ui

import android.content.Context
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class LauncherWindowInsetsTest {
    @Test
    fun `root reserves cutout and keyboard space and consumes nested insets`() {
        val testSubject = FrameLayout(ApplicationProvider.getApplicationContext<Context>())
        testSubject.installLauncherInsets()
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(8, 24, 8, 16))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(12, 32, 0, 0))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 280))
            .build()

        val remaining = ViewCompat.dispatchApplyWindowInsets(testSubject, insets)

        assertThat(testSubject.paddingLeft).isEqualTo(12)
        assertThat(testSubject.paddingTop).isEqualTo(32)
        assertThat(testSubject.paddingRight).isEqualTo(8)
        assertThat(testSubject.paddingBottom).isEqualTo(280)
        assertThat(remaining.isConsumed).isTrue()

        // Repeated dispatch must not add another layer of system padding.
        ViewCompat.dispatchApplyWindowInsets(testSubject, insets)
        assertThat(testSubject.paddingTop).isEqualTo(32)
        assertThat(testSubject.paddingBottom).isEqualTo(280)
    }

    @Test
    fun `hiding keyboard restores navigation bar padding`() {
        val testSubject = FrameLayout(ApplicationProvider.getApplicationContext<Context>())
        testSubject.installLauncherInsets()
        val bars = Insets.of(0, 24, 0, 24)
        val shown = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 300))
            .build()
        ViewCompat.dispatchApplyWindowInsets(testSubject, shown)

        val hidden = WindowInsetsCompat.Builder(shown)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
            .build()
        ViewCompat.dispatchApplyWindowInsets(testSubject, hidden)

        assertThat(testSubject.paddingTop).isEqualTo(24)
        assertThat(testSubject.paddingBottom).isEqualTo(24)
    }
}
