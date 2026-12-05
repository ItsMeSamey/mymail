package app.smallthings.email.compat.feature.account.common.ui

import android.content.Context
import android.provider.Settings
import android.view.Choreographer

internal interface AccountFrameClock {
    val durationScale: Float
    fun post(frame: Choreographer.FrameCallback)
    fun remove(frame: Choreographer.FrameCallback)
}

internal class AndroidAccountFrameClock(private val context: Context) : AccountFrameClock {
    override val durationScale get() = Settings.Global.getFloat(context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE, 1f).coerceAtLeast(0f)
    override fun post(frame: Choreographer.FrameCallback) = Choreographer.getInstance().postFrameCallback(frame)
    override fun remove(frame: Choreographer.FrameCallback) = Choreographer.getInstance().removeFrameCallback(frame)
}

/** Cancel even a frame already captured by the platform. */
internal class AccountFrames(
    private val clock: AccountFrameClock,
    private val running: () -> Boolean,
    private val sample: (Long, Float) -> Unit,
) {
    private var pending: Choreographer.FrameCallback? = null
    val durationScale get() = clock.durationScale
    fun request() {
        if (!running() || pending != null) return
        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(time: Long) {
                if (pending !== this) return
                pending = null
                sample(time, durationScale)
                request()
            }
        }
        pending = frame
        clock.post(frame)
    }
    fun cancel() {
        pending?.let(clock::remove)
        pending = null
    }
}
