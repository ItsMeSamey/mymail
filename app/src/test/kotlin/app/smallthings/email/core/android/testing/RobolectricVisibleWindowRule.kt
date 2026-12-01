package app.smallthings.email.core.android.testing

import android.os.Looper
import java.time.Duration
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf

/**
 * Lets Robolectric's legacy window manager expose real window visibility to lifecycle tests.
 * The property is scoped to the whole test, including its Activity setup and cleanup.
 */
class RobolectricVisibleWindowRule : ExternalResource() {
    private var previousValue: String? = null

    override fun before() {
        previousValue = System.getProperty(PROPERTY)
        System.setProperty(PROPERTY, "true")
    }

    override fun after() {
        val previous = previousValue
        if (previous == null) {
            System.clearProperty(PROPERTY)
        } else {
            System.setProperty(PROPERTY, previous)
        }
    }

    private companion object {
        const val PROPERTY = "robolectric.areWindowsMarkedVisible"
    }
}

/** Give every paused vsync a turn so ValueAnimator sees elapsed time between frames. */
internal fun advancePausedFrames(milliseconds: Long) {
    require(milliseconds >= 0)
    val looper = shadowOf(Looper.getMainLooper())
    var remaining = milliseconds
    while (remaining > 0) {
        val step = minOf(16L, remaining)
        looper.idleFor(Duration.ofMillis(step))
        remaining -= step
    }
}
