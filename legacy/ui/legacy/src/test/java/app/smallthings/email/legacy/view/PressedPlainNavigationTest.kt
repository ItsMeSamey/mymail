package app.smallthings.email.legacy.view

import android.view.View
import android.widget.FrameLayout
import androidx.webkit.WebViewFeature
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import app.smallthings.email.legacy.ui.messageview.ReaderWebViewPool
import app.smallthings.email.legacy.ui.messageview.ReaderWebViewPoolTest.Home
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

class PressedPlainNavigationTest : RobolectricTest() {
    private val html = "<html><head>" + MessageHtmlThemeSlot.HEAD_PREFIX_HTML +
        "</head><body><pre>First local message</pre></body></html>"
    private val config = WebViewConfig(false, false, 100)

    private fun fixture(run: (Home, ReaderWebViewPool, FrameLayout, MessageWebView) -> Unit) {
        val variables = object : CssVariableNameProvider {
            override val blockquoteDefaultBorderLeftColor = "--quote-border"
        }
        startKoin {
            modules(module {
                single { WebViewClientFactory() }
                single<CssVariableNameProvider> { variables }
                factory { LegacyMailWebViewClient(mock(), null, null) }
            })
        }
        try {
            mockStatic(WebViewFeature::class.java).use {
                Robolectric.buildActivity(Home::class.java).setup().visible().use { activity ->
                    val home = activity.get()
                    val slot = FrameLayout(home)
                    home.setContentView(slot)
                    home.readerWebViewPool.use { pool ->
                        pool.warm()
                        val renderer = requireNotNull(pool.acquireReady(home))
                        try {
                            renderer.configure(config)
                            renderer.setReaderNetworkAllowed(false)
                            slot.addView(renderer)
                            layout(slot, 320)
                            run(home, pool, slot, renderer)
                        } finally {
                            (renderer.parent as? android.view.ViewGroup)?.removeView(renderer)
                            pool.release(renderer)
                        }
                    }
                }
            }
        } finally {
            stopKoin()
        }
    }

    private fun layout(slot: FrameLayout, width: Int) {
        slot.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        slot.layout(0, 0, width, 480)
    }

    @Test
    fun ordinaryPassiveHandoffSendsASecondNavigationForIdenticalContent() = fixture { home, pool, slot, renderer ->
        renderer.displayPassiveReaderDocument(html) {}
        val passive = shadowOf(renderer).lastLoadDataWithBaseURL
        renderer.webViewClient.onPageCommitVisible(renderer, passive.baseUrl)
        slot.removeView(renderer)
        assertSame(renderer, pool.adoptReady(home, renderer))
        slot.addView(renderer)
        var commits = 0
        renderer.displayReaderDocument(html, null) { commits++ }
        val selected = shadowOf(renderer).lastLoadDataWithBaseURL
        assertNotSame(passive, selected)
        assertNotEquals(passive.baseUrl, selected.baseUrl)
        assertEquals(passive.data, selected.data)
        renderer.webViewClient.onPageCommitVisible(renderer, selected.baseUrl)
        assertEquals(1, commits)
    }
}
