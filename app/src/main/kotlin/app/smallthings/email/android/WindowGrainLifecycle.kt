package app.smallthings.email.android

import android.content.ComponentCallbacks2
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/** Share the page grain across visible windows and quick returns to Mail. */
internal class WindowGrainLifecycle(private val releaseGrain: () -> Unit) : DefaultLifecycleObserver {
    private val main = Handler(Looper.getMainLooper())
    private val releaseAfterGrace = Runnable { releaseIfHidden() }
    private var pending = false

    override fun onStart(owner: LifecycleOwner) {
        main.removeCallbacks(releaseAfterGrace)
        pending = false
    }

    override fun onStop(owner: LifecycleOwner) {
        pending = true
        main.postDelayed(releaseAfterGrace, 10_000)
    }

    fun onTrimMemory(level: Int) {
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            releaseIfHidden()
        }
    }

    fun releaseIfHidden() {
        if (!pending) return
        main.removeCallbacks(releaseAfterGrace)
        pending = false
        releaseGrain()
    }
}
