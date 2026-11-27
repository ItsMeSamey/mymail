package app.smallthings.email.core.android.common.view

import java.lang.ref.WeakReference
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderProviderStartupTest {
    @Test fun earlyBackgroundRequestRunsOnceWithoutAdmittingFullReadiness() {
        val provider = ReaderProviderStartup()
        var backgroundStarts = 0
        repeat(2) { provider.requestBackgroundTasks { backgroundStarts++ } }
        assertEquals(1, backgroundStarts)
        assertEquals(false, provider.ready)

        val results = mutableListOf<Boolean>()
        lateinit var complete: (Boolean) -> Unit
        provider.request({ results += it }) { complete = it }
        assertEquals(emptyList<Boolean>(), results)
        complete(true)
        assertEquals(listOf(true), results)
    }

    @Test fun restoredReaderAlreadyStartingProviderSkipsOptionalBackgroundRequest() {
        val provider = ReaderProviderStartup()
        lateinit var complete: (Boolean) -> Unit
        provider.request(null) { complete = it }
        provider.requestBackgroundTasks { error("full startup already requested") }
        complete(true)
        provider.requestBackgroundTasks { error("full startup already complete") }
    }

    @Test fun sharedRequestDeliversEachLiveOwnerExactlyOnce() {
        val provider = ReaderProviderStartup()
        lateinit var finish: (Boolean) -> Unit
        val results = mutableListOf<String>()
        val first = Any()
        val second = Any()
        val notify = { who: Any, success: Boolean ->
            results += "${if (who === first) "first" else "second"}:$success"
        }
        provider.request(weakProviderListener(WeakReference(first), notify)) { finish = it }
        provider.request(weakProviderListener(WeakReference(second), notify)) { error("duplicate start") }
        finish(true)
        finish(false)
        provider.request({ results += "late:$it" }) { error("provider already ready") }
        assertEquals(listOf("first:true", "second:true", "late:true"), results)
    }

    @Test fun canceledAndCollectedOwnersAreSkippedAndFailureAllowsExplicitRetry() {
        val provider = ReaderProviderStartup()
        lateinit var firstFinish: (Boolean) -> Unit
        lateinit var retryFinish: (Boolean) -> Unit
        val events = mutableListOf<Boolean>()
        val cancel = provider.request({ error("canceled callback") }) { firstFinish = it }
        val owner = WeakReference(Any())
        provider.request(weakProviderListener(owner) { _, _ -> error("owner was released") }) { error("duplicate start") }
        provider.request({ events += it }) { error("duplicate start") }
        cancel()
        owner.clear()
        firstFinish(false)
        assertEquals(listOf(false), events)
        provider.request({ events += it }) { retryFinish = it }
        firstFinish(true)
        retryFinish(true)
        retryFinish(false)
        assertEquals(listOf(false, true), events)
    }
}
