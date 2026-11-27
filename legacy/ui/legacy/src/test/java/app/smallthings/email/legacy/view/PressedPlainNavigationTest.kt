package app.smallthings.email.legacy.view

import android.net.Uri
import android.util.Base64
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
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
    fun passiveReaderServesOnlyItsBoundHtmlForChromiumMetadata() = fixture { _, _, _, renderer ->
        val authored = html.replace("First local message", "Accessible café 中文 þÿþÿþÿ 😀 #&+/%")
        renderer.displayPassiveReaderDocument(authored) {}
        val load = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        val client = renderer.webViewClient
        assertNotEquals(authored, load.data)
        assertTrue(load.data.contains("Accessible café 中文 þÿþÿþÿ 😀 #&+/%"))
        assertTrue(load.data.contains("Content-Security-Policy"))

        val expected = request(inlinePrefix)

        fun blocked(request: WebResourceRequest, view: WebView = renderer) {
            assertNull(checkNotNull(client.shouldInterceptRequest(view, request)).data)
        }

        blocked(request(inlineUri(load.data)))
        blocked(request("data:text/plain;charset=utf-8;base64,"))
        blocked(request("data:text/html;charset=iso-8859-1;base64,"))
        blocked(request("$inlinePrefix#fragment"))
        blocked(request(inlinePrefix + "%0A"))
        blocked(request(inlinePrefix, mainFrame = false))
        blocked(request(inlinePrefix, method = "POST"))
        blocked(request(inlinePrefix, redirect = true))
        blocked(expected, mock<WebView>())
        blocked(request(load.baseUrl))
        blocked(request("https://example.invalid/document"))
        blocked(request("file:///fixture.html"))
        blocked(request("cid:fixture"))
        assertTrue(client.shouldOverrideUrlLoading(renderer, expected))

        // A late warm callback does not revoke the current renderer's inline load.
        client.onPageCommitVisible(renderer, "data:text/html,%3C!--reader-warm--%3E")
        assertNull(renderer.committedReaderDocumentUrl)
        val first = checkNotNull(client.shouldInterceptRequest(renderer, expected))
        val repeated = checkNotNull(client.shouldInterceptRequest(renderer, expected))
        val firstStream = requireNotNull(first.data) { "The empty provider metadata request needs the projected HTML" }
        val repeatedStream = requireNotNull(repeated.data)
        assertNotSame(firstStream, repeatedStream)
        assertEquals("text/html", first.mimeType)
        assertEquals("utf-8", first.encoding)
        assertEquals("no-store", first.responseHeaders?.get("Cache-Control"))
        assertEquals(load.data, firstStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        assertEquals(load.data, repeatedStream.bufferedReader(Charsets.UTF_8).use { it.readText() })

        renderer.displayPassiveReaderDocument(authored.replace("Accessible", "Fresh renderer content")) {}
        val next = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        val nextClient = renderer.webViewClient
        blocked(expected)
        val replaced = checkNotNull(nextClient.shouldInterceptRequest(renderer, expected))
        assertEquals(next.data, requireNotNull(replaced.data).bufferedReader(Charsets.UTF_8).use { it.readText() })
        assertTrue(renderer.settings.blockNetworkLoads)
    }

    @Test
    fun passiveInlineAdmissionExpiresAtTheOwnedCommitOrRetirement() = fixture { _, _, _, renderer ->
        renderer.displayPassiveReaderDocument(html) {}
        val committed = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        val committingClient = renderer.webViewClient
        val committedRequest = request(inlinePrefix)
        committingClient.onPageCommitVisible(renderer, committed.baseUrl)
        assertEquals(committed.baseUrl, renderer.committedReaderDocumentUrl)
        assertNull(checkNotNull(committingClient.shouldInterceptRequest(renderer, committedRequest)).data)

        renderer.displayPassiveReaderDocument(html) {}
        val retiringClient = renderer.webViewClient
        renderer.retireReaderDocument()
        assertNull(renderer.committedReaderDocumentUrl)
        val retiredRequest = request(inlinePrefix)
        assertNull(checkNotNull(retiringClient.shouldInterceptRequest(renderer, retiredRequest)).data)
    }

    private val inlinePrefix = "data:text/html;charset=utf-8;base64,"

    private fun inlineUri(text: String, flags: Int = Base64.NO_WRAP): String =
        inlinePrefix + Base64.encodeToString(text.toByteArray(Charsets.UTF_8), flags)

    private fun request(
        address: String,
        mainFrame: Boolean = true,
        method: String = "GET",
        redirect: Boolean = false,
    ): WebResourceRequest = mock<WebResourceRequest> {
        on { url }.thenReturn(Uri.parse(address))
        on { this.method }.thenReturn(method)
        on { isForMainFrame }.thenReturn(mainFrame)
        on { isRedirect }.thenReturn(redirect)
    }

    @Test
    fun ordinaryPassiveHandoffSendsASecondNavigationForIdenticalContent() = fixture { home, pool, slot, renderer ->
        renderer.displayPassiveReaderDocument(html) {}
        val passive = checkNotNull(shadowOf(renderer).lastLoadDataWithBaseURL)
        assertTrue(passive.data.contains("<pre>First local message</pre>"))
        assertTrue(passive.data.contains("Content-Security-Policy"))
        val response = checkNotNull(renderer.webViewClient.shouldInterceptRequest(renderer, request(inlinePrefix)))
        assertEquals(passive.data, requireNotNull(response.data).bufferedReader(Charsets.UTF_8).use { it.readText() })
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
