package app.smallthings.email.core.preference

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** Admits writes in call order and keeps the storage work off the caller's thread. */
internal class OrderedPreferenceWrites(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
) {
    private val queue = Mutex()

    val hasPendingWrites: Boolean
        get() = queue.isLocked

    fun enqueue(write: () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            queue.withLock {
                withContext(ioDispatcher) {
                    // The scope can already use ioDispatcher even when this launch starts on a UI caller.
                    yield()
                    write()
                }
            }
        }
    }
}
