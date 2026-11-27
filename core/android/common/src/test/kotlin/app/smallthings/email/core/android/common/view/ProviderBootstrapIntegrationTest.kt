package app.smallthings.email.core.android.common.view

import android.os.Looper
import androidx.webkit.internal.WebViewGlueCommunicator
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.times
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ProviderBootstrapIntegrationTest {
    @Test
    fun androidXBootstrapExceptionReachesTheMainListenerAndReleasesTheTicket() {
        val startup = ReaderProviderStartup()
        val queued = ArrayDeque<Runnable>()
        val executor = Executor { queued.addLast(it) }
        val outcomes = mutableListOf<Boolean>()
        val mainLooper = Looper.getMainLooper()
        val failure = IllegalStateException("fixture WebView provider unavailable")
        val app = RuntimeEnvironment.getApplication()

        fun request() = requestProvider(
            context = app,
            callback = {
                assertSame(mainLooper, Looper.myLooper())
                outcomes += it
            },
            startup = startup,
            startupExecutor = { executor },
        )

        mockStatic(WebViewGlueCommunicator::class.java).use { glue ->
            glue.`when`<ClassLoader> { WebViewGlueCommunicator.getWebViewClassLoader() }.thenThrow(failure)
            request()
            assertEquals(1, queued.size)
            // Run AndroidX's submitted task on the Mockito-owning thread. Capture the old escaping
            // exception so the same baseline assertion can inspect the actual main-looper outcome.
            val escaped = runCatching { queued.removeFirst().run() }.exceptionOrNull()
            if (escaped != null) assertSame(failure, escaped)
            glue.verify { WebViewGlueCommunicator.getWebViewClassLoader() }
            assertEquals(emptyList<Boolean>(), outcomes)
            shadowOf(mainLooper).idle()
            assertEquals("A failed AndroidX bootstrap must deliver one main-thread outcome", listOf(false), outcomes)
            assertNull(escaped)
            assertEquals(false, startup.ready)

            request()
            assertEquals("A new request must submit a second AndroidX bootstrap", 1, queued.size)
            queued.removeFirst().run()
            glue.verify({ WebViewGlueCommunicator.getWebViewClassLoader() }, times(2))
            assertEquals(listOf(false), outcomes)
            shadowOf(mainLooper).idle()
            assertEquals(listOf(false, false), outcomes)
        }
    }
}
