package app.smallthings.email.android

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleInitializer
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.startup.AppInitializer
import androidx.startup.InitializationProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class WindowGrainLifecycleTest {
    @Test
    fun twoActivitiesQuickReturnAndPressureShareOneHiddenRelease() {
        val app = RuntimeEnvironment.getApplication()
        if (!AppInitializer.getInstance(app).isEagerlyInitialized(ProcessLifecycleInitializer::class.java)) {
            Robolectric.setupContentProvider(InitializationProvider::class.java)
        }
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        var releases = 0
        val grain = WindowGrainLifecycle { releases++ }
        lifecycle.addObserver(grain)
        val main = shadowOf(Looper.getMainLooper())
        try {
            Robolectric.buildActivity(Activity::class.java).setup().use { first ->
                Robolectric.buildActivity(Activity::class.java).setup().use { second ->
                    assertThat(lifecycle.currentState).isEqualTo(Lifecycle.State.RESUMED)
                    second.pause().stop()
                    main.idleFor(Duration.ofSeconds(12))
                    grain.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
                    assertThat(releases).isEqualTo(0)
                    first.pause().stop()
                    main.idleFor(Duration.ofSeconds(2))
                    first.restart().start().resume()
                    main.idleFor(Duration.ofSeconds(12))
                    assertThat(releases).isEqualTo(0)
                    first.pause().stop()
                    main.idleFor(Duration.ofSeconds(2))
                    grain.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                    assertThat(releases).isEqualTo(0)
                    grain.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
                    grain.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                    grain.releaseIfHidden()
                    assertThat(releases).isEqualTo(1)
                    first.restart().start().resume().pause().stop()
                    main.idleFor(Duration.ofSeconds(12))
                    assertThat(releases).isEqualTo(2)
                }
            }
        } finally {
            lifecycle.removeObserver(grain)
        }
    }
}
