package app.smallthings.email.legacy.view

import app.smallthings.email.core.android.webkit.WebViewConfig
import android.app.Activity
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.android.testing.RobolectricTest
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.util.ReflectionHelpers
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow

/** Pause just the asynchronous text preparation. The real view owns ticket and commit checks. */
@Implements(NativeMessageBodyView::class, isInAndroidSdk = false)
open class ManualBodyWorker : org.robolectric.shadows.ShadowViewGroup() {
    @RealObject private lateinit var body: NativeMessageBodyView
    internal var preview: NativeBodySubmission? = null

    @Implementation
    protected fun renderPreview(html: String, ready: () -> Unit) {
        val ticket = ReflectionHelpers.getField<Long>(body, "previewTicket")
        preview = NativeBodySubmission(html, ticket) { error -> if (error == null) ready() }
    }
}

internal class NativeBodySubmission(
    val html: String,
    val identity: Any,
    private val complete: (Throwable?) -> Unit,
) {
    fun finish(error: Throwable? = null) = complete(error)
    override fun equals(other: Any?) = other is NativeBodySubmission && identity == other.identity
    override fun hashCode() = identity.hashCode()
}

internal fun NativeMessageBodyView.submission(): NativeBodySubmission? {
    if (hasPreview) {
        val ticket = ReflectionHelpers.getField<Long>(this, "previewTicket")
        return (Shadow.extract<Any>(this) as? ManualBodyWorker)?.preview?.takeIf { it.identity == ticket }
    }
    val resolver = ReflectionHelpers.getField<ReaderImageResolver?>(this, "imageResolver") ?: return null
    val projection = ReflectionHelpers.getField<NativeReaderProjection?>(this, "readerProjection") ?: return null
    return NativeBodySubmission(projection.source, resolver) { error ->
        fun current() = ReflectionHelpers.getField<ReaderImageResolver?>(this, "imageResolver") === resolver
        fun browser() = ReflectionHelpers.getField<ExtendedMessageView?>(this, "extendedView")
        val deadline = System.nanoTime() + 10_000_000_000L
        fun hasText() = ReflectionHelpers.getField<android.widget.TextView?>(this, "readableView") != null
        while (current() && !hasText() && browser() == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(4)
        }
        if (current() && !hasText()) {
            val web = checkNotNull(browser())
            if (error == null) {
                web.webViewClient.onPageCommitVisible(web, shadowOf(web).lastLoadDataWithBaseURL.baseUrl)
            } else {
                ReflectionHelpers.callInstanceMethod<Unit>(web, "finish",
                    ReflectionHelpers.ClassParameter.from(Throwable::class.java, error))
            }
        }
    }
}

internal val NativeMessageBodyView.allowsPictures: Boolean
    get() = ReflectionHelpers.getField(this, "extendedImagesAllowed")

class NativeMessageBodyViewTest : RobolectricTest() {
    @Test fun selectedProjectionRequiresItsSourcePaletteDarkModeAndOriginalColorChoice() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val host = activity.get()
            val colors = host.nativeReaderPalette()
            val html = "<html><body><p>Authored foreground</p></body></html>"
            val body = NativeMessageBodyView(host)
            body.configure(WebViewConfig(false, true, 100), originalColors = false)
            fun reused(candidate: NativeReaderProjection, source: String = html): Boolean {
                candidate.layoutSource()
                body.seedPressedProjection(candidate)
                body.displayExtended(source, WebViewConfig(false, true, 100), null, { null }, false, { false }, {}) {}
                assertThat(body.allowsPictures).isFalse()
                return ReflectionHelpers.getField<NativeReaderProjection>(body, "readerProjection") === candidate
            }
            val ready = NativeReaderProjection.capture(host, html, colors, false, false)
            assertThat(reused(ready)).isTrue()
            assertThat(reused(ready, String(html.toCharArray()))).isFalse()
            assertThat(reused(NativeReaderProjection.capture(host, html, colors.copy(primary = colors.primary xor 1), false, false))).isFalse()
            assertThat(reused(NativeReaderProjection.capture(host, html, colors, true, false))).isFalse()
            assertThat(reused(NativeReaderProjection.capture(host, html, colors, false, true))).isFalse()
            body.retire()
        }
    }

    @Config(instrumentedPackages = ["app.smallthings.email.legacy.view"], shadows = [ManualBodyWorker::class])
    @Test fun previewOwnsNeitherProviderAndRetirementRejectsLateCompletion() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val body = NativeMessageBodyView(activity.get())
            var completions = 0
            body.displayPreview("<b>first</b>") { completions++ }
            val first = checkNotNull(body.submission())
            assertThat(ReflectionHelpers.getField<ReaderImageResolver?>(body, "imageResolver")).isNull()
            assertThat(body.childCount).isEqualTo(0)
            assertThat(body.allowsPictures).isFalse()
            body.displayPreview("<b>second</b>") { completions++ }
            first.finish()
            assertThat(body.committedPreview).isNull()
            assertThat(completions).isEqualTo(0)
            val second = checkNotNull(body.submission())
            second.finish()
            assertThat(body.committedPreview).isNotNull()
            assertThat(completions).isEqualTo(1)
            body.retire()
            second.finish()
            assertThat(body.submission()).isNull()
            assertThat(body.hasPreview).isFalse()
            assertThat(body.committedPreview).isNull()
            assertThat(completions).isEqualTo(1)
        }
    }

    @Test fun pictureOnlyPreviewCompletesWithoutFetchingPictures() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val body = NativeMessageBodyView(activity.get())
            activity.get().setContentView(body)
            var ready = 0
            body.displayPreview("""<img src="https://example.invalid/picture">""") { ready++ }
            val deadline = System.nanoTime() + 10_000_000_000L
            while (ready == 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(4)
            }
            assertThat(ready).isEqualTo(1)
            val label = body.getChildAt(0) as android.widget.TextView
            assertThat(label.text.isNotBlank()).isTrue()
            assertThat(label.text.contains("example.invalid")).isFalse()
            assertThat(ReflectionHelpers.getField<ReaderImageResolver?>(body, "imageResolver")).isNull()
            body.retire()
        }
    }

    @Test fun passivePreviewDisplaysReadableTextWithoutInteractiveLinksOrImageAccess() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val body = NativeMessageBodyView(activity.get())
            activity.get().setContentView(body)
            var ready = 0
            body.displayPreview(
                """<a href="https://example.invalid/route">Route details</a>
                   <img src="https://example.invalid/map" alt="Station map">""",
            ) { ready++ }
            val deadline = System.nanoTime() + 10_000_000_000L
            while (ready == 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(4)
            }
            assertThat(ready).isEqualTo(1)
            assertThat(body.childCount).isEqualTo(1)
            val label = body.getChildAt(0) as android.widget.TextView
            assertThat(label.text.contains("Route details")).isTrue()
            assertThat(label.isTextSelectable).isFalse()
            val text = label.text
            assertThat(text is android.text.Spanned &&
                text.getSpans(0, text.length, android.text.style.ClickableSpan::class.java).isNotEmpty()).isFalse()
            assertThat(text.contains("example.invalid")).isFalse()
            assertThat(ReflectionHelpers.getField<ReaderImageResolver?>(body, "imageResolver")).isNull()
            body.retire()
            assertThat(body.childCount).isEqualTo(0)
        }
    }

    @Test fun grantingImagesPreservesTheDocumentAndNeverGrantsTheNextMessage() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val body = NativeMessageBodyView(activity.get())
            body.displayExtended("first", WebViewConfig(false, true, 100), null, { null }, false, { true }, {}) {}
            val first = checkNotNull(body.submission())
            body.showPictures()
            body.showPictures()
            assertThat(body.allowsPictures).isTrue()
            assertThat(body.submission()).isEqualTo(first)
            body.displayExtended("second", WebViewConfig(false, true, 100), null, { null }, false, { true }, {}) {}
            assertThat(body.allowsPictures).isFalse()
            assertThat(body.submission()?.html).isEqualTo("second")
            body.retire()
        }
    }
}
