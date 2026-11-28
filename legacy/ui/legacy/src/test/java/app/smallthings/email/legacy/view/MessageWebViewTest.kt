package app.smallthings.email.legacy.view

import android.net.Uri
import android.os.Looper
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.android.testing.RobolectricTest
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock

class MessageWebViewTest : RobolectricTest() {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun passiveClientBlocksNavigationAndResourcesBeforeAndAfterDocumentCommit() {
        val clipboard = org.mockito.kotlin.mock<app.smallthings.email.legacy.helper.ClipboardManager>()
        val client = LegacyMailWebViewClient(clipboard, null, null).apply { passive = true }
        val view = android.webkit.WebView(context)
        try {
            var commits = 0
            client.onReaderCommit = { commits++ }
            repeat(2) { phase ->
                if (phase == 1) client.onPageCommitVisible(view, "about:blank#test")
                for (uri in listOf("https://example.invalid/mail", "file:///unavailable", "cid:test")) {
                    val request = org.mockito.kotlin.mock<android.webkit.WebResourceRequest>()
                    org.mockito.kotlin.whenever(request.url).thenReturn(android.net.Uri.parse(uri))
                    assertThat(client.shouldOverrideUrlLoading(view, request)).isEqualTo(true)
                    assertThat(client.shouldInterceptRequest(view, request) != null).isEqualTo(true)
                }
            }
            assertThat(commits).isEqualTo(1)
            org.mockito.kotlin.verifyNoInteractions(clipboard)
        } finally {
            view.destroy()
        }
    }

    @Test
    fun passiveClientWouldReturnAnEmptyResponseForAnInterceptedInlineMainFrame() {
        val clipboard = org.mockito.kotlin.mock<app.smallthings.email.legacy.helper.ClipboardManager>()
        val client = LegacyMailWebViewClient(clipboard, null, null).apply { passive = true }
        val view = android.webkit.WebView(context)
        try {
            for (url in listOf("about:blank?email-reader=1", "data:text/html,fixture")) {
                val request = org.mockito.kotlin.mock<android.webkit.WebResourceRequest>()
                org.mockito.kotlin.whenever(request.url).thenReturn(android.net.Uri.parse(url))
                org.mockito.kotlin.whenever(request.isForMainFrame).thenReturn(true)

                val denied = checkNotNull(client.shouldInterceptRequest(view, request))
                org.junit.Assert.assertNull(denied.data)

                client.passive = false
                org.junit.Assert.assertNull(client.shouldInterceptRequest(view, request))
                client.passive = true
            }
        } finally {
            view.destroy()
        }
    }

    @Test
    fun passiveDocumentReceiptsReportOnlyTheGeneratedDocumentToken() {
        val clipboard = org.mockito.kotlin.mock<app.smallthings.email.legacy.helper.ClipboardManager>()
        val web = WebView(context)
        val token = "about:blank?email-reader=71"
        val events = mutableListOf<Pair<String, Long>>()
        fun request(url: String) = org.mockito.kotlin.mock<WebResourceRequest> {
            on { this.url }.thenReturn(Uri.parse(url))
            on { isForMainFrame }.thenReturn(true)
            on { method }.thenReturn("GET")
        }
        try {
            ReaderOpenQaTrace.observeForQa(includePassiveDocumentReceipts = true) { _, phase, renderer, _, stamp ->
                assertSame(web, renderer)
                events += phase to stamp
            }
            val client = LegacyMailWebViewClient(clipboard, null, null).apply { passive = true }
            client.expectPassiveInlineDocument(web, "<p>Owned fixture</p>")
            client.tracePassiveMainFrames(token, checkNotNull(ReaderOpenQaTrace.contextTrace()))
            checkNotNull(checkNotNull(client.shouldInterceptRequest(web, request("data:text/html;charset=utf-8;base64,"))).data)
            assertNull(checkNotNull(client.shouldInterceptRequest(web, request("https://fixture.invalid/not-the-owned-document"))).data)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(
                "qa-passive-main-frame-served-inline", "qa-passive-document-served-inline|$token",
                "qa-passive-main-frame-remote", "qa-passive-document-remote|$token",
            ), events.map { it.first })
            assertEquals(events[0].second, events[1].second)
            assertEquals(events[2].second, events[3].second)
        } finally {
            ReaderOpenQaTrace.observeForQa(null)
            web.destroy()
        }
    }

    @Test
    fun passiveMainFrameObservationIsBoundedOwnedAndDeliveredOnMain() {
        val clipboard = org.mockito.kotlin.mock<app.smallthings.email.legacy.helper.ClipboardManager>()
        val client = LegacyMailWebViewClient(clipboard, null, null).apply { passive = true }
        val web = WebView(context)
        val worker = Executors.newSingleThreadExecutor()
        val main = shadowOf(Looper.getMainLooper())
        val emitted = mutableListOf<String>()
        val interceptedTimes = mutableListOf<Long>()
        val token = "about:blank?email-reader=fixture"

        fun request(url: String, mainFrame: Boolean = true): WebResourceRequest =
            org.mockito.kotlin.mock<WebResourceRequest> {
                on { this.url }.thenReturn(Uri.parse(url))
                on { isForMainFrame }.thenReturn(mainFrame)
            }

        fun checkBlocked(request: WebResourceRequest) {
            assertNull(checkNotNull(client.shouldInterceptRequest(web, request)).data)
        }

        val expected = request(token)
        val otherToken = request("about:blank?email-reader=other")
        val data = request("data:text/html,fixture")
        val remote = request("https://example.invalid")
        val other = request("example:fixture")
        val subframe = request("https://example.invalid/subframe", mainFrame = false)
        try {
            ReaderOpenQaTrace.observeForQa(null)
            assertNull(ReaderOpenQaTrace.contextTrace())
            worker.submit { checkBlocked(expected) }.get(3, TimeUnit.SECONDS)
            ReaderOpenQaTrace.observeForQa { _, phase, renderer, _, interceptedAt ->
                assertSame(Looper.getMainLooper(), Looper.myLooper())
                assertSame(web, renderer)
                emitted += phase
                interceptedTimes += interceptedAt
            }
            main.idle()
            assertTrue(emitted.isEmpty())

            client.tracePassiveMainFrames(token, checkNotNull(ReaderOpenQaTrace.contextTrace()))
            val interceptionFinished = worker.submit<Long> {
                repeat(12) { checkBlocked(expected) }
                checkBlocked(otherToken)
                checkBlocked(data)
                checkBlocked(remote)
                checkBlocked(other)
                checkBlocked(subframe)
                System.nanoTime()
            }.get(3, TimeUnit.SECONDS)

            assertTrue(emitted.isEmpty())
            ShadowSystemClock.advanceBy(Duration.ofMillis(16))
            main.idle()
            assertEquals(12, interceptedTimes.size)
            assertTrue(interceptedTimes.all { it <= interceptionFinished })
            assertEquals(
                mapOf(
                    "qa-passive-main-frame-expected" to 8,
                    "qa-passive-main-frame-other-local" to 2,
                    "qa-passive-main-frame-remote" to 1,
                    "qa-passive-main-frame-other" to 1,
                ),
                emitted.groupingBy { it }.eachCount(),
            )

            worker.submit { checkBlocked(remote) }.get(3, TimeUnit.SECONDS)
            client.retire()
            worker.submit { checkBlocked(other) }.get(3, TimeUnit.SECONDS)
            main.idle()
            assertEquals(12, emitted.size)
        } finally {
            client.retire()
            ReaderOpenQaTrace.observeForQa(null)
            worker.shutdownNow()
            web.destroy()
        }
    }

    @Test
    fun retainedRendererQueriesTouchCapabilityOnceAndReappliesMutableSettings() {
        val manager = org.mockito.Mockito.spy(context.packageManager)
        val touch = android.content.pm.PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH
        val fakeTouch = android.content.pm.PackageManager.FEATURE_FAKETOUCH_MULTITOUCH_DISTINCT
        org.mockito.Mockito.doReturn(false).`when`(manager).hasSystemFeature(touch)
        org.mockito.Mockito.doReturn(true).`when`(manager).hasSystemFeature(fakeTouch)
        val owner = object : android.content.ContextWrapper(context) {
            override fun getPackageManager() = manager
        }
        val renderer = MessageWebView(owner)
        try {
            // This host has no AndroidX WebView provider. Keep only its optional dark-mode probe disabled.
            org.mockito.Mockito.mockStatic(androidx.webkit.WebViewFeature::class.java).use {
                org.mockito.Mockito.clearInvocations(manager)
                renderer.configure(WebViewConfig(false, false, 80))
                assertThat(renderer.settings.displayZoomControls).isEqualTo(false)
                val zoom = renderer.settings.textZoom
                renderer.settings.displayZoomControls = true
                renderer.blockNetworkData(false)
                renderer.configure(WebViewConfig(false, true, 150))
                assertThat(renderer.settings.displayZoomControls).isEqualTo(false)
                assertThat(renderer.settings.loadWithOverviewMode).isEqualTo(true)
                assertThat(renderer.settings.textZoom > zoom).isEqualTo(true)
                assertThat(renderer.settings.blockNetworkLoads).isEqualTo(true)
                org.mockito.Mockito.verify(manager).hasSystemFeature(touch)
                org.mockito.Mockito.verify(manager).hasSystemFeature(fakeTouch)
            }
        } finally {
            renderer.destroy()
        }
    }

    @Test
    fun configure_shouldNotUseViewSpecificHardwareLayer() {
        val testSubject = MessageWebView(context).apply {
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }

        try {
            testSubject.configure(
                WebViewConfig(
                    useDarkMode = false,
                    autoFitWidth = false,
                    textZoom = 100,
                ),
            )
        } catch (_: UnsupportedOperationException) {
            // Robolectric's WebView provider can reject the AndroidX dark-mode WebSettings API.
        }

        assertThat(testSubject.layerType).isEqualTo(View.LAYER_TYPE_NONE)
    }
}
