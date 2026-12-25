package app.smallthings.email.legacy.helper

import android.os.SystemClock
import java.util.concurrent.ThreadFactory

/**
 * Executes the given [block] and returns pair of elapsed realtime in milliseconds and result of the code block.
 */
inline fun <T> measureRealtimeMillisWithResult(block: () -> T): Pair<Long, T> {
    val start = SystemClock.elapsedRealtime()
    val result = block()
    val elapsedTime = SystemClock.elapsedRealtime() - start
    return elapsedTime to result
}

class NamedThreadFactory(private val threadNamePrefix: String) : ThreadFactory {
    var counter: Int = 0

    override fun newThread(runnable: Runnable) = Thread(runnable, "$threadNamePrefix-${counter++}")
}
