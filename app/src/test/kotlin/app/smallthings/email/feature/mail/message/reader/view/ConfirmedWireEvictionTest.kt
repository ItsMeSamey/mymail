package app.smallthings.email.legacy.view

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Binder
import android.view.View
import app.smallthings.email.app.common.BaseApplication
import app.smallthings.email.compat.html.cleaner.HtmlDisplayPolicy
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import assertk.assertThat
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.module.Module
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.smallthingz.blitz.EmailHtmlView.LayoutWire

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class ConfirmedWireEvictionTest {
    private val cache = ReaderHtmlCache.shared
    private val app = object : BaseApplication() {
        override fun provideAppModule(): Module = error("Startup is outside the memory callback")
    }
    private val context = RuntimeEnvironment.getApplication()
    private val token = Binder()
    private val slot = mock<View>().also {
        whenever(it.context).thenReturn(context)
        whenever(it.resources).thenReturn(context.resources)
        whenever(it.isAttachedToWindow).thenReturn(true)
        whenever(it.hasWindowFocus()).thenReturn(true)
        whenever(it.windowToken).thenReturn(token)
        whenever(it.width).thenReturn(720)
    }
    private val direct = Executor { it.run() }
    private val account = "confirmed-source-owner"

    // Inspect only whether the actual production fields still hold data. No state is injected.
    private fun held(name: String, target: Any): Any? =
        target.javaClass.getDeclaredField(name).run { isAccessible = true; get(target) }

    private fun assertReleased() {
        val offer = held("offered", ConfirmedForegroundWire) as AtomicReference<*>
        assertThat(offer.get()).isNull()
        val flight = checkNotNull(held("flight", ConfirmedForegroundWire))
        assertThat(held("source",flight)).isNull()
        assertThat(held("work",flight)).isNull()
    }

    private fun exercise(invalidate: (() -> Unit)?, during: Boolean = false) {
        cache.clear()
        try {
            val generation = cache.currentGeneration()
            val message = checkNotNull(cache.messageAtGeneration(generation, account, 1, 2, "uid"))
            val input = "<html><body>" + "<p>Local confirmed synthetic paragraph</p>".repeat(600) + "</body></html>"
            val source = cache.render(message,input,HtmlDisplayPolicy("<meta>",null,listOf("reader")),false) { input }
            val owner = ReaderHtmlCache.ProjectionOwner(cache.currentProjectionEpoch(),account,1,2,"uid",3,100,true)
            val selected = NativeReaderProjection.capture(context,source,context.nativeReaderPalette(),false,false)
            val projected = selected.compactSource()
            val metrics = context.resources.displayMetrics
            val wire = mock<LayoutWire>()
            whenever(wire.retainedBytes()).thenReturn(4096L)
            mockStatic(LayoutWire::class.java).use { native ->
                native.`when`<LayoutWire> { LayoutWire.prepare(projected,720,metrics.heightPixels,metrics.density,false) }
                    .thenAnswer { if (during) invalidate?.invoke(); wire }
                ConfirmedForegroundWire.capture(slot,owner,source,generation,false,false,direct)
                native.verify { LayoutWire.prepare(projected,720,metrics.heightPixels,metrics.density,false) }
                if (!during) {
                    assertThat((held("offered",ConfirmedForegroundWire) as AtomicReference<*>).get()).isNotNull()
                    val actualFlight = checkNotNull(held("flight",ConfirmedForegroundWire))
                    assertThat(held("work",actualFlight)).isNotNull()
                    invalidate?.invoke()
                }
                if (invalidate == null) {
                    val take = checkNotNull(ConfirmedForegroundWire.bind(slot,selected,owner))
                    assertThat(take(720,metrics.heightPixels,metrics.density,false,projected)).isSameInstanceAs(wire)
                } else {
                    assertReleased()
                    assertThat(ConfirmedForegroundWire.bind(slot,selected,owner)).isNull()
                }
            }
        } finally { cache.clear() }
    }

    @Test fun actualSelectedWorkerCanConsumeCompletedWire() = exercise(null)
    @Test fun actualRunningLowCallbackDropsCompletedForegroundData() =
        exercise({ app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) })
    @Suppress("DEPRECATION")
    @Test fun actualLowMemoryCallbackDropsCompletedForegroundData() = exercise({ app.onLowMemory() })
    @Test fun removingActualAccountDropsCompletedForegroundData() = exercise({ cache.removeAccount(account) })
    @Test fun trimWhilePreparingCannotRepublishFinishedOutput() =
        exercise({ app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) }, during = true)
}
