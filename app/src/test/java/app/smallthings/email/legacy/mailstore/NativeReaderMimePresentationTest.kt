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
    private val display = DisplayHtml(HtmlSettings(false, false), object : CssClassNameProvider {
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

    private fun page(activity: Activity, info: MessageViewInfo, plain: Boolean): Pair<MessageContainerView, NativeMessageBodyView> {
        val container = LayoutInflater.from(activity).inflate(R.layout.message_container, null) as MessageContainerView
        val config = mock<WebViewConfigProvider>()
        whenever(config.createForMessageView()).thenReturn(WebViewConfig(false, true, 100))
        ReflectionHelpers.setField(container, "webViewConfigProvider\$delegate", lazyOf(config))
        ReflectionHelpers.setField(container, "displayHtml\$delegate", lazyOf(display))
        container.mountRenderer()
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
