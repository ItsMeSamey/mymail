package app.smallthings.email.legacy.mailstore

import android.app.Activity
import android.os.Looper
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.view.descendants
import android.view.LayoutInflater
import app.smallthings.email.android.R
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.TestCoreResourceProvider
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.ui.messageview.MessageContainerView
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.WebViewConfig
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.legacy.view.allowsPictures
import app.smallthings.email.legacy.view.submission
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.lang.reflect.InvocationTargetException
import java.time.Duration
import java.util.Base64
import org.jsoup.Jsoup
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Follows the production MIME extractor and container through submission to the Android-only JNI renderer. */
@Config(sdk = [28])
class NativeReaderMimePresentationTest : LegacyMailRobolectricTest() {
    private val display = DisplayHtml(HtmlSettings(useDarkMode = false), object : CssClassNameProvider {
        override val defaultNamespaceClassName = "mail"
        override val rootClassName = "mail-root"
        override val mainContentClassName = "mail-main"
        override val plainTextMessagePreClassName = "mail-plain"
        override val signatureClassName = "mail-signature"
    }, emptyList())

    private fun message(contentType: String, body: String, transfer: String = "8bit"): MessageViewInfo {
        val raw = ("MIME-Version: 1.0\nContent-Type: $contentType\nContent-Transfer-Encoding: $transfer\n\n$body")
            .trimEnd('\n').replace("\n", "\r\n")
        val parsed = MimeMessage.parseMimeMessage(raw.byteInputStream(), false)
        val extractor = MessageViewInfoExtractor(DI.get(AttachmentInfoExtractor::class.java),
            HtmlProcessor(setOf("mail"), display), TestCoreResourceProvider()).forReader()
        return extractor.extractMessageForView(parsed, null, false)
    }

    private fun page(activity: Activity, info: MessageViewInfo, plain: Boolean, readable: Boolean = false): Pair<MessageContainerView, NativeMessageBodyView> {
        val container = LayoutInflater.from(activity).inflate(R.layout.message_container, null) as MessageContainerView
        val config = mock<WebViewConfigProvider>()
        whenever(config.createForMessageView()).thenReturn(WebViewConfig(false, true, 100))
        ReflectionHelpers.setField(container, "webViewConfigProvider\$delegate", lazyOf(config))
        ReflectionHelpers.setField(container, "displayHtml\$delegate", lazyOf(display))
        container.mountRenderer()
        container.readableOnly = readable
        container.displayMessageViewContainer(info, plain, { false }, false, null, mock())
        return container to container.findViewById(R.id.message_content)
    }

    @Test fun flowedQuotedLatin1AndVerbatimSignatureSurviveTransferDecoding() {
        val content = "Résumé café \r\nsuite\r\n> citation \r\n> continue\r\n-- \r\nSignature <&>"
        val encoded = Base64.getEncoder().encodeToString(content.toByteArray(Charsets.ISO_8859_1))
        val info = message("text/plain; charset=iso-8859-1; format=flowed; delsp=no", encoded, "base64")
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            for (plain in listOf(false, true)) {
                val (container, view) = page(activity.get(), info, plain)
                val doc = Jsoup.parse(checkNotNull(view.submission()).html)
                val visible = doc.body().text().replace('\u00a0', ' ')
                assertThat(visible.contains("Résumé café suite")).isTrue()
                assertThat(visible.contains("citation continue")).isTrue()
                assertThat(visible.contains("--") && visible.contains("Signature <&>")).isTrue()
                assertThat(doc.select("img,iframe,script").isEmpty()).isTrue()
                container.release()
                assertThat(view.submission()).isNull()
            }
        }
    }

    @Test fun selectedColorChangeRefreshesOnlyTheCurrentDocumentAndPreservesImageConsent() {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val host = FrameLayout(owner.get())
            owner.get().setContentView(host)
            val info = message("text/html; charset=utf-8", "<p>First and final</p><img src='https://example.invalid/maps'>")
            val (pane, body) = page(owner.get(), info, false)
            host.addView(pane, FrameLayout.LayoutParams(0, 0))
            fun original() = ReflectionHelpers.getField<app.smallthings.email.legacy.view.NativeReaderProjection>(
                body, "readerProjection",
            ).originalColors
            val matched = checkNotNull(body.submission())
            assertThat(original()).isFalse()
            matched.finish()
            assertThat(pane.canChangeColors()).isTrue()
            body.layout(0, 0, 0, 480)
            val previousMinimum = body.minimumHeight
            assertThat(pane.changeColors(true)).isTrue()
            val authored = checkNotNull(body.submission())
            assertThat(authored == matched).isFalse()
            assertThat(original()).isTrue()
            assertThat(body.minimumHeight).isEqualTo(480)
            assertThat(body.allowsPictures).isFalse()
            matched.finish()
            assertThat(pane.canChangeColors()).isFalse()
            authored.finish()
            assertThat(body.minimumHeight).isEqualTo(previousMinimum)
            pane.showPictures()
            assertThat(body.allowsPictures).isTrue()
            assertThat(pane.changeColors(false)).isTrue()
            assertThat(original()).isFalse()
            assertThat(body.allowsPictures).isTrue()
            pane.release()
            assertThat(pane.changeColors(true)).isFalse()
        }
    }

    @Test fun extendedColorChangeRebuildsOnlyApprovedContentAndNeverRestartsADeadReader() {
        val originalPaper = "background-color: white; color: black; color-scheme: light;"
        val raw = "<table><tr><td rowspan='2'>Tuesday</td><td>First stop</td></tr><tr><td>Final stop</td></tr></table>"
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val host = FrameLayout(owner.get())
            owner.get().setContentView(host)
            val (pane, body) = page(owner.get(), message("text/html; charset=utf-8", raw), false)
            host.addView(pane, FrameLayout.LayoutParams(0, 0))
            fun open(original: Boolean): WebView {
                body.submission()?.let { request -> request.finish(checkNotNull(nativeParserFailure(request.html))) }
                awaitBody { body.descendants.any { it is WebView } }
                val web = body.descendants.filterIsInstance<WebView>().single()
                val load = checkNotNull(shadowOf(web).lastLoadDataWithBaseURL)
                val doc = Jsoup.parse(checkNotNull(load.data))
                assertThat(doc.selectFirst("td[rowspan=2]")?.text()).isEqualTo("Tuesday")
                assertThat(doc.body().text().contains("Final stop")).isTrue()
                assertThat(doc.select("style").any { it.data().contains(originalPaper) }).isEqualTo(original)
                web.webViewClient.onPageCommitVisible(web, load.baseUrl)
                assertThat(pane.canChangeColors()).isTrue()
                return web
            }
            val matched = open(false)
            val staleClient = matched.webViewClient
            assertThat(pane.changeColors(true)).isTrue()
            val authored = open(true)
            assertThat(staleClient.onRenderProcessGone(matched, mock())).isTrue()
            assertThat(body.descendants.filterIsInstance<WebView>().single() === authored).isTrue()
            assertThat(authored.webViewClient.onRenderProcessGone(authored, mock())).isTrue()
            awaitBody { body.descendants.filterIsInstance<android.widget.TextView>().any { it.text.contains("Final stop") } }
            assertThat(pane.changeColors(false)).isFalse()
            assertThat(body.descendants.any { it is WebView }).isFalse()
            pane.release()
        }
    }

    @Test fun selectedOversizedHtmlHandsBothEndsToTheExtendedReaderExactlyOnce() {
        val html = "<p>Start of itinerary</p><p>" + "x".repeat(1_048_576) + "</p><p>End of itinerary</p>"
        extended(html) { loaded ->
            assertThat(loaded.contains("Start of itinerary") && loaded.contains("End of itinerary")).isTrue()
            assertThat(loaded.count { it == 'x' } >= 1_048_576).isTrue()
        }
    }

    @Test fun selectedRowspanKeepsTheItineraryGridButOrdinaryColspanStaysNative() {
        val rows = "<tr><td rowspan='2'>Tuesday</td><td>Central</td><td>08:15</td></tr>" +
            "<tr><td>North</td><td>09:30</td></tr>"
        extended("<table>$rows</table>") { loaded ->
            val doc = Jsoup.parse(loaded)
            assertThat(doc.selectFirst("td[rowspan=2]")?.text()).isEqualTo("Tuesday")
            assertThat(doc.select("tr").last()?.select("td")?.map { it.text() }).isEqualTo(listOf("North", "09:30"))
        }
        val info = message("text/html; charset=utf-8", "<table><tr><td colspan='2'>Track 4</td></tr></table>")
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val (pane, body) = page(owner.get(), info, false)
            val native = checkNotNull(body.submission())
            val docError = nativeParserFailure(native.html)
            assertThat(docError).isNull()
            assertThat(body.descendants.filterIsInstance<WebView>().count()).isEqualTo(0)
            pane.release()
        }
    }

    @Test fun selectedExtendedReaderRecoversReadableContentWhenTheBrowserProcessExitsBeforeCommit() {
        checkExtendedLoss(committed = false)
    }

    @Test fun selectedExtendedReaderRecoversReadableContentWhenTheBrowserProcessExitsAfterCommit() {
        checkExtendedLoss(committed = true)
    }

    private fun checkExtendedLoss(committed: Boolean) {
        val source = "<table><tr><td rowspan='2'>First stop</td><td>09:30</td></tr><tr><td>Last stop</td></tr></table>" +
            "<p><a href='https://example.invalid/route'>Route details</a></p>" +
            "<img src='https://example.invalid/photo.png' alt='Map of stops'>"
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val host = FrameLayout(owner.get())
            owner.get().setContentView(host)
            val info = message("text/html; charset=utf-8", source)
            val (pane, body) = page(owner.get(), info, false)
            host.addView(pane, FrameLayout.LayoutParams(0, 0))
            var failures = 0
            var ready = 0
            pane.onDocumentLoadFailed = { failures++ }
            pane.onDocumentReadyForDraw = { ready++ }
            val native = checkNotNull(body.submission())
            native.finish(checkNotNull(nativeParserFailure(native.html)))
            awaitBody { body.descendants.any { it is WebView } }
            val web = body.descendants.filterIsInstance<WebView>().single()
            val client = web.webViewClient
            val url = checkNotNull(shadowOf(web).lastLoadDataWithBaseURL).baseUrl
            if (committed) client.onPageCommitVisible(web, url)
            assertThat(client.onRenderProcessGone(web, mock())).isTrue()
            awaitBody { body.descendants.filterIsInstance<android.widget.TextView>().any { it.text.contains("Last stop") } }
            val readable = body.descendants.filterIsInstance<android.widget.TextView>().single { it.text.contains("Last stop") }
            assertThat(readable.text.contains("First stop") && readable.text.contains("09:30")).isTrue()
            assertThat(readable.text.contains("Route details") && readable.text.contains("Map of stops")).isTrue()
            val spans = readable.text as android.text.Spanned
            assertThat(spans.getSpans(0, spans.length, android.text.style.ClickableSpan::class.java).isNotEmpty()).isTrue()
            assertThat(readable.isTextSelectable).isTrue()
            assertThat(body.descendants.any { it is WebView }).isFalse()
            assertThat(body.submission()).isNull()
            assertThat(failures).isEqualTo(0)
            assertThat(ready).isEqualTo(if (committed) 2 else 1)
            assertThat(pane.canChangeColors()).isFalse()
            assertThat(pane.changeColors(true)).isFalse()
            pane.showPictures()
            assertThat(pane.allowsRemoteImagesForPrint(info)).isFalse()
            client.onPageCommitVisible(web, url)
            assertThat(body.descendants.any { it is WebView }).isFalse()
            assertThat(ready).isEqualTo(if (committed) 2 else 1)
            pane.release()
            client.onRenderProcessGone(web, mock())
            assertThat(ready).isEqualTo(if (committed) 2 else 1)
        }
    }

    @Test fun consentReloadMainDocumentErrorRecoversOnlyTheCurrentNewsletter() =
        checkConsentReload(earlyGrant = false)

    @Test fun earlyPictureGrantRecoversTheSelectedNewsletterIfItsReloadFails() =
        checkConsentReload(earlyGrant = true)

    @Test fun hideOrLeaveBeforeFirstCommitRetiresThePendingGrant() {
        val firstOffer = "<table><tr><td rowspan='2'>First shop</td><td>Apples</td></tr><tr><td>Pears</td></tr></table>"
        val nextOffer = "<table><tr><td rowspan='2'>Second shop</td><td>Peaches</td></tr><tr><td>Plums</td></tr></table>"
        val artwork = "<img src='https://example.invalid/offers.png' alt='Offer artwork'>"
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val host = FrameLayout(owner.get())
            owner.get().setContentView(host)
            val (pane, body) = page(owner.get(), message("text/html; charset=utf-8", firstOffer + artwork), false)
            host.addView(pane, FrameLayout.LayoutParams(0, 0))

            fun browser(renderer: NativeMessageBodyView): WebView {
                val request = checkNotNull(renderer.submission())
                request.finish(checkNotNull(nativeParserFailure(request.html)))
                awaitBody { renderer.descendants.any { it is WebView } }
                return renderer.descendants.filterIsInstance<WebView>().single()
            }

            val hidden = browser(body)
            val first = checkNotNull(shadowOf(hidden).lastLoadDataWithBaseURL)
            val hiddenClient = hidden.webViewClient
            pane.showPictures()
            pane.hidePictures()
            val leaving = browser(body)
            val second = checkNotNull(shadowOf(leaving).lastLoadDataWithBaseURL)
            hiddenClient.onPageCommitVisible(hidden, first.baseUrl)
            assertThat(shadowOf(leaving).lastLoadDataWithBaseURL === second).isTrue()
            assertThat(pane.showingRemoteImages).isFalse()

            val leavingClient = leaving.webViewClient
            pane.showPictures()
            pane.pauseExtendedDocument()
            pane.pauseFrame()
            host.removeView(pane)
            val (later, nextBody) = page(owner.get(), message("text/html; charset=utf-8", nextOffer + artwork), false)
            host.addView(later, FrameLayout.LayoutParams(0, 0))
            val next = browser(nextBody)
            val current = checkNotNull(shadowOf(next).lastLoadDataWithBaseURL)
            var ready = 0
            later.onDocumentReadyForDraw = { ready++ }

            leavingClient.onPageCommitVisible(leaving, second.baseUrl)
            assertThat(ready).isEqualTo(0)
            next.webViewClient.onPageCommitVisible(next, current.baseUrl)
            assertThat(ready).isEqualTo(1)
            assertThat(later.canChangeColors()).isTrue()
            assertThat(later.showingRemoteImages).isFalse()
            val doc = Jsoup.parse(checkNotNull(current.data))
            assertThat(doc.body().text().contains("Second shop") && doc.body().text().contains("Plums")).isTrue()
            assertThat(doc.body().text().contains("First shop")).isFalse()

            // Exercise the real request callback with a test resolver as the only possible source of bytes.
            val remote = mock<app.smallthings.email.legacy.view.ReaderImageResolver>()
            fun blocked(view: WebView, client: android.webkit.WebViewClient, html: String) {
                ReflectionHelpers.setField(view, "remote", remote)
                val request = mock<android.webkit.WebResourceRequest>()
                whenever(request.method).thenReturn("GET")
                whenever(request.url).thenReturn(android.net.Uri.parse(Jsoup.parse(html).selectFirst("img")!!.attr("src")))
                assertThat(client.shouldInterceptRequest(view, request)?.data).isNull()
            }
            blocked(hidden, hiddenClient, checkNotNull(first.data))
            blocked(leaving, leavingClient, checkNotNull(second.data))
            blocked(next, next.webViewClient, checkNotNull(current.data))
            org.mockito.kotlin.verifyNoInteractions(remote)
            pane.release()
            later.release()
        }
    }

    private fun checkConsentReload(earlyGrant: Boolean) {
        val source = "<table><tr><td rowspan='2'>Rewards summary</td><td>First offer</td></tr>" +
            "<tr><td>Final offer</td></tr></table><a href='https://example.invalid/offers'>Open offers</a>" +
            "<img src='https://example.invalid/card.png' alt='Offer artwork'>"
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val host = FrameLayout(owner.get())
            owner.get().setContentView(host)
            val (pane, body) = page(owner.get(), message("text/html; charset=utf-8", source), false)
            host.addView(pane, FrameLayout.LayoutParams(0, 0))
            var ready = 0
            var failures = 0
            pane.onDocumentReadyForDraw = { ready++ }
            pane.onDocumentLoadFailed = { failures++ }
            val native = checkNotNull(body.submission())
            native.finish(checkNotNull(nativeParserFailure(native.html)))
            awaitBody { body.descendants.any { it is WebView } }
            val web = body.descendants.filterIsInstance<WebView>().single()
            val client = web.webViewClient
            val first = checkNotNull(shadowOf(web).lastLoadDataWithBaseURL)
            if (earlyGrant) pane.showPictures()
            client.onPageCommitVisible(web, first.baseUrl)
            assertThat(ready).isEqualTo(1)
            if (!earlyGrant) pane.showPictures()
            val reload = checkNotNull(shadowOf(web).lastLoadDataWithBaseURL)
            assertThat(reload.data).isEqualTo(first.data)
            assertThat(web.settings.blockNetworkLoads).isTrue()
            fun error(url: String, main: Boolean, target: WebView = web,
                targetClient: android.webkit.WebViewClient = client) {
                val request = mock<android.webkit.WebResourceRequest>()
                whenever(request.url).thenReturn(android.net.Uri.parse(url))
                whenever(request.isForMainFrame).thenReturn(main)
                targetClient.onReceivedError(target, request, mock())
            }
            error(first.baseUrl, true)
            error("data:text/html;charset=utf-8;base64,", true)
            error(reload.baseUrl, false)
            error("https://example.invalid/card.png", false)
            error("https://other.invalid/", true)
            client.onPageCommitVisible(web, first.baseUrl)
            assertThat(pane.readableOnly).isFalse()
            assertThat(ready).isEqualTo(1)
            error(reload.baseUrl, true)
            assertThat(pane.readableOnly).isTrue()
            awaitBody { body.descendants.filterIsInstance<android.widget.TextView>().any { it.text.contains("Final offer") } }
            val text = body.descendants.filterIsInstance<android.widget.TextView>().single { it.text.contains("Final offer") }
            assertThat(text.text.contains("First offer") && text.text.contains("Open offers") && text.text.contains("Offer artwork")).isTrue()
            val spans = text.text as android.text.Spanned
            assertThat(spans.getSpans(0, spans.length, android.text.style.ClickableSpan::class.java).size).isEqualTo(1)
            assertThat(pane.readableOnly).isTrue()
            assertThat(body.descendants.any { it is WebView }).isFalse()
            assertThat(ready).isEqualTo(2)
            assertThat(failures).isEqualTo(0)
            pane.release()
            val (later, nextBody) = page(owner.get(), message("text/html; charset=utf-8", source), false)
            host.addView(later, FrameLayout.LayoutParams(0, 0))
            val nextNative = checkNotNull(nextBody.submission())
            nextNative.finish(checkNotNull(nativeParserFailure(nextNative.html)))
            awaitBody { nextBody.descendants.any { it is WebView } }
            val next = nextBody.descendants.filterIsInstance<WebView>().single()
            val nextClient = next.webViewClient
            val nextLoad = checkNotNull(shadowOf(next).lastLoadDataWithBaseURL)
            nextClient.onPageCommitVisible(next, nextLoad.baseUrl)
            later.showPictures()
            val nextReload = checkNotNull(shadowOf(next).lastLoadDataWithBaseURL)
            nextClient.onPageCommitVisible(next, nextReload.baseUrl)
            error(reload.baseUrl, true)
            client.onPageCommitVisible(web, reload.baseUrl)
            error(nextReload.baseUrl, true, next, nextClient)
            assertThat(nextBody.descendants.filterIsInstance<WebView>().single() === next).isTrue()
            assertThat(later.readableOnly).isFalse()
            assertThat(ready).isEqualTo(2)
            later.release()
        }
    }

    @Test fun consentReloadEmptyDataCommitDisarmsALateExactMainFrameError() {
        val source = "<table><tr><td rowspan='2'>Newsletter</td><td>Early item</td></tr>" +
            "<tr><td>Final item</td></tr></table><img alt='Artwork' src='https://example.invalid/card.png'>"
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val host = FrameLayout(owner.get())
            owner.get().setContentView(host)
            val (pane, body) = page(owner.get(), message("text/html; charset=utf-8", source), false)
            host.addView(pane, FrameLayout.LayoutParams(0, 0))
            var ready = 0
            var failures = 0
            pane.onDocumentReadyForDraw = { ready++ }
            pane.onDocumentLoadFailed = { failures++ }
            val native = checkNotNull(body.submission())
            native.finish(checkNotNull(nativeParserFailure(native.html)))
            awaitBody { body.descendants.any { it is WebView } }
            val web = body.descendants.filterIsInstance<WebView>().single()
            val client = web.webViewClient
            val alias = "data:text/html;charset=utf-8;base64,"
            client.onPageCommitVisible(web, alias)
            assertThat(ready).isEqualTo(1)

            pane.showPictures()
            val reload = checkNotNull(shadowOf(web).lastLoadDataWithBaseURL)
            assertThat(checkNotNull(reload.data).contains("Final item")).isTrue()
            client.onPageCommitVisible(web, alias)
            val failed = mock<android.webkit.WebResourceRequest>()
            whenever(failed.url).thenReturn(android.net.Uri.parse(reload.baseUrl))
            whenever(failed.isForMainFrame).thenReturn(true)
            client.onReceivedError(web, failed, mock())
            assertThat(pane.readableOnly).isFalse()
            assertThat(body.descendants.filterIsInstance<WebView>().single() === web).isTrue()
            assertThat(ready).isEqualTo(1)
            assertThat(failures).isEqualTo(0)
            pane.release()
        }
    }

    @Test fun explicitPlainOpenNeverSubmitsRichBodyAndOnlyRoutesLinksOnTheCurrentPage() {
        val source = "<p>Start <a href='https://example.invalid/schedule'>schedule</a></p>" +
            "<p hidden>hidden duplicate</p><p style='display: none'>hidden preheader</p>" +
            "<p><img src='https://example.invalid/remote' alt='Last stop'></p>"
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val host = FrameLayout(owner.get())
            owner.get().setContentView(host)
            val (pane, body) = page(owner.get(), message("text/html; charset=utf-8", source), false, readable = true)
            assertThat(body.submission()).isNull()
            var selected = false
            pane.selectedForPresentation = { selected }
            host.addView(pane, FrameLayout.LayoutParams(0, 0))
            pane.resumeFrame()
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(body.childCount).isEqualTo(0)
            selected = true
            pane.resumeFrame()
            awaitBody { body.descendants.filterIsInstance<android.widget.TextView>().any { it.text.contains("Last stop") } }
            val label = body.descendants.filterIsInstance<android.widget.TextView>().single()
            val text = label.text as android.text.Spanned
            assertThat(text.contains("Start") && text.contains("schedule")).isTrue()
            assertThat(text.contains("hidden duplicate") || text.contains("hidden preheader")).isFalse()
            val link = text.getSpans(0, text.length, android.text.style.ClickableSpan::class.java).single()
            val opened = mutableListOf<String>()
            body.setLinkListener { opened.add(it) }
            link.onClick(label)
            selected = false
            pane.pauseExtendedDocument()
            link.onClick(label)
            assertThat(opened).isEqualTo(listOf("https://example.invalid/schedule"))
            assertThat(body.submission()).isNull()
            assertThat(body.descendants.any { it is WebView || it is android.widget.TextView }).isFalse()
            pane.release()
        }
    }

    @Test fun simplifiedHtmlOmitsTransparentPreheadersAndKeepsVisibleTextAndItsRealPlainAlternative() {
        val html = "<html><head><style>.preheader { opacity:0 }</style></head><body>" +
            "<p>Beginning of the visible message</p>" +
            "<div style='opacity:0'><span>Invisible inline preheader</span></div>" +
            "<p class='preheader'>Invisible styled preheader</p>" +
            "<p style='opacity:.5'>Partially transparent notice</p>" +
            "<p class='preheader' style='opacity:1'>Visible override</p>" +
            "<div style='visibility:hidden'>Hidden parent text<span style='visibility:visible'>Visible child</span></div>" +
            "<p>End of the visible message</p></body></html>"
        val original = "Original plain alternative uses the literal expression opacity:0."
        val alternative = "--part\nContent-Type: text/plain; charset=utf-8\n\n$original\n" +
            "--part\nContent-Type: text/html; charset=utf-8\n\n$html\n--part--"
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val host = FrameLayout(owner.get())
            owner.get().setContentView(host)
            fun visibleText(info: MessageViewInfo): String {
                val (pane, body) = page(owner.get(), info, false, readable = true)
                host.addView(pane, FrameLayout.LayoutParams(0, 0))
                awaitBody { body.descendants.filterIsInstance<android.widget.TextView>().any() }
                val text = body.descendants.filterIsInstance<android.widget.TextView>().single().text.toString()
                assertThat(body.submission()).isNull()
                pane.release()
                host.removeView(pane)
                return text
            }
            val derived = visibleText(message("text/html; charset=utf-8", html))
            assertThat(derived.contains("Beginning of the visible message") && derived.contains("End of the visible message")).isTrue()
            assertThat(derived.contains("Invisible inline preheader") || derived.contains("Invisible styled preheader")).isFalse()
            assertThat(derived.contains("Partially transparent notice") && derived.contains("Visible override")).isTrue()
            assertThat(derived.contains("Hidden parent text")).isFalse()
            assertThat(derived.contains("Visible child")).isTrue()
            val fromOriginal = visibleText(message("multipart/alternative; boundary=part", alternative))
            assertThat(fromOriginal.contains(original)).isTrue()
            assertThat(fromOriginal.contains("visible message")).isFalse()
        }
    }

    @Test fun imageOnlyPlainOpenReportsTheLimitationWithoutLoadingImagesOrRepeatingTheFailure() {
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val host = FrameLayout(owner.get())
            owner.get().setContentView(host)
            val info = message("text/html; charset=utf-8", "<p><img src='https://example.invalid/photo.jpg'></p>")
            val (pane, body) = page(owner.get(), info, false, readable = true)
            host.addView(pane, FrameLayout.LayoutParams(0, 0))
            pane.resumeFrame()
            val status = owner.get().getString(R.string.reader_no_readable_text)
            awaitBody { body.descendants.filterIsInstance<android.widget.TextView>().any { it.text.toString() == status } }
            assertThat(body.submission()).isNull()
            assertThat(body.descendants.any { it is WebView }).isFalse()
            assertThat(pane.hasHiddenExternalImages).isFalse()
            pane.release()
        }
    }

    private fun awaitBody(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (!predicate() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            Thread.sleep(5)
        }
        assertThat(predicate()).isTrue()
    }

    private fun extended(raw: String, verify: (String) -> Unit) {
        val info = message("text/html; charset=utf-8", raw)
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            val host = FrameLayout(owner.get())
            owner.get().setContentView(host)
            val (pane, body) = page(owner.get(), info, false)
            // Keep the real pane selected and attached. At zero width the AAR won't dispatch an Android-only JNI worker.
            host.addView(pane, FrameLayout.LayoutParams(0, 0))
            assertThat(pane.isAttachedToWindow && pane.selectedForPresentation()).isTrue()
            var retries = 0
            var ready = 0
            pane.onDocumentLoadFailed = { retries++ }
            pane.onDocumentReadyForDraw = { ready++ }
            val native = checkNotNull(body.submission())
            val rejection = checkNotNull(nativeParserFailure(native.html)) { "This message would lose content on the native path" }
            native.finish(rejection)
            val deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos()
            while (body.descendants.none { it is WebView } && retries == 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                Thread.sleep(5)
            }
            val fallback = body.descendants.filterIsInstance<WebView>().single()
            val load = checkNotNull(shadowOf(fallback).lastLoadDataWithBaseURL)
            verify(checkNotNull(load.data))
            assertThat(body.submission()).isNull()
            assertThat(retries).isEqualTo(0)
            val client = fallback.webViewClient
            client.onPageCommitVisible(fallback, load.baseUrl)
            assertThat(ready).isEqualTo(1)
            pane.release()
            client.onPageCommitVisible(fallback, load.baseUrl)
            assertThat(ready).isEqualTo(1)
            val (later, small) = page(owner.get(), message("text/plain; charset=utf-8", "A different message"), false)
            assertThat(checkNotNull(small.submission()).html.contains("A different message")).isTrue()
            assertThat(small.descendants.filterIsInstance<WebView>().count()).isEqualTo(0)
            later.release()
        }
    }

    /** Execute the shipped producer's real DOM admission, surfacing its typed failure without invoking Android ELF on Linux. */
    private fun nativeParserFailure(html: String): Throwable? {
        val parser = Class.forName("org.smallthingz.blitz.MailDom").getDeclaredMethod("parse", String::class.java)
        parser.isAccessible = true
        return try {
            parser.invoke(null, html)
            null
        } catch (error: InvocationTargetException) {
            error.targetException
        }
    }

    @Test fun missingPlainAlternativeUsesTheHtmlTextAndEmptyMailRetiresCleanly() {
        val htmlOnly = message("multipart/alternative; boundary=only", """
            --only
            Content-Type: text/html; charset=utf-8

            <table><tr><td>Platform 4</td><td>09:30</td></tr></table>
            <img src="https://example.invalid/ticket"><p>Route Ω</p>
            --only--
        """.trimIndent())
        val empty = message("text/plain; charset=utf-8", "  ")
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val (plainPage, plain) = page(activity.get(), htmlOnly, true)
            val fallback = Jsoup.parse(checkNotNull(plain.submission()).html)
            assertThat(fallback.body().text().contains("Platform 4")).isTrue()
            assertThat(fallback.body().text().contains("09:30")).isTrue()
            assertThat(fallback.body().text().contains("Route Ω")).isTrue()
            assertThat(fallback.select("table,img").isEmpty()).isTrue()
            assertThat(plain.allowsPictures).isFalse()
            plainPage.release()
            val (emptyPage, emptyView) = page(activity.get(), empty, false)
            val emptyBody = Jsoup.parse(checkNotNull(emptyView.submission()).html)
            assertThat(emptyBody.body().text().contains("Platform")).isFalse()
            assertThat(emptyBody.select("table,img").isEmpty()).isTrue()
            emptyPage.release()
        }
    }

    @Test fun multipartAlternativeSwitchPreservesDecodedUnicodeAndDropsOldPicturesAndCallbacks() {
        val info = message("multipart/alternative; boundary=fixture", """
            --fixture
            Content-Type: text/plain; charset=utf-8

            Plain עברית 日本語 A&B <a>
            --fixture
            Content-Type: text/html; charset=utf-8

            <table><tr><td>Rich שלום 東京</td></tr></table><a href="https://example.invalid/r">Receipt</a>
            <img src="cid:invoice"><img src="https://example.invalid/logo.png">
            --fixture--
        """.trimIndent())
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val (richPage, rich) = page(activity.get(), info, false)
            val previous = checkNotNull(rich.submission())
            val doc = Jsoup.parse(previous.html)
            assertThat(doc.select("td").text().contains("Rich שלום 東京")).isTrue()
            assertThat(doc.select("a[href]").any { it.text() == "Receipt" }).isTrue()
            assertThat(doc.select("img[src]").map { it.attr("src") }.toSet()).isEqualTo(setOf("cid:invoice", "https://example.invalid/logo.png"))
            assertThat(richPage.hasHiddenExternalImages).isTrue()
            assertThat(rich.allowsPictures).isFalse()
            richPage.release()
            var late = 0
            richPage.onDocumentReadyForDraw = { late++ }
            previous.finish()
            assertThat(late).isEqualTo(0)
            val (plainPage, plain) = page(activity.get(), info, true)
            val plainDoc = Jsoup.parse(checkNotNull(plain.submission()).html)
            assertThat(plainDoc.body().text().contains("Plain עברית 日本語 A&B <a>")).isTrue()
            assertThat(plainDoc.select("img,td").isEmpty()).isTrue()
            assertThat(plainPage.hasHiddenExternalImages).isFalse()
            assertThat(plain.allowsPictures).isFalse()
            plainPage.release()
        }
    }
}
