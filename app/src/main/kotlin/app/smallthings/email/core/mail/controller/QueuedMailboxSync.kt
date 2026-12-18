package app.smallthings.email.legacy.controller

import java.util.concurrent.Semaphore
import kotlinx.coroutines.Job

internal fun <T> awaitQueuedMailboxSync(
    lifetime: Job?, enqueue: (Runnable) -> T, remove: (T) -> Boolean, sync: () -> Unit,
) {
    if (lifetime?.isActive == false) return
    val finished = Semaphore(0)
    val command = enqueue(Runnable {
        try {
            if (lifetime?.isActive != false) sync()
        } finally {
            finished.release()
        }
    })
    // Removing this exact command races atomically with the controller taking it.
    // Once taken, its finally owns completion and the pusher retains its wake lock.
    val retirement = lifetime?.invokeOnCompletion {
        if (remove(command)) finished.release()
    }
    try {
        if (lifetime == null) finished.acquire() else finished.acquireUninterruptibly()
    } finally {
        retirement?.dispose()
    }
}
