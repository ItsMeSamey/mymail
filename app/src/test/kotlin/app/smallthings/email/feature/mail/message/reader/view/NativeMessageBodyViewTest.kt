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
import org.smallthingz.blitz.MessageBodyView

/** Observe the actual Java request and drive its worker completion from the test thread. */
internal class NativeBodySubmission(private val request: Any) {
    val html: String get() = ReflectionHelpers.getField(request, "html")
    val inline: MessageBodyView.ImageProvider? get() = ReflectionHelpers.getField(request, "inline")
    val remote: MessageBodyView.ImageProvider? get() = ReflectionHelpers.getField(request, "remote")

    fun finish(error: Throwable? = null) {
        val listener = ReflectionHelpers.getField<MessageBodyView.RenderListener?>(request, "listener")
        listener?.onFinished(error)
    }

    override fun equals(other: Any?) = other is NativeBodySubmission && other.request === request
    override fun hashCode() = System.identityHashCode(request)
}

internal fun NativeMessageBodyView.submission() =
    ReflectionHelpers.getField<Any?>(this, "message")?.let(::NativeBodySubmission)

internal val NativeMessageBodyView.allowsPictures: Boolean
    get() = ReflectionHelpers.getField(this, "picturesAllowed")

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
                body.display(source, null, { null }, false) {}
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

    @Test fun previewOwnsNeitherProviderAndRetirementRejectsLateCompletion() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val body = NativeMessageBodyView(activity.get())
            var completions = 0
            body.displayPreview("<b>first</b>") { completions++ }
            val first = checkNotNull(body.submission())
            assertThat(first.inline).isNull()
            assertThat(first.remote).isNull()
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

    @Test fun grantingImagesPreservesTheDocumentAndNeverGrantsTheNextMessage() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val body = NativeMessageBodyView(activity.get())
            body.display("first", null, { null }, false) {}
            val first = body.submission()
            body.showPictures()
            body.showPictures()
            assertThat(body.allowsPictures).isTrue()
            assertThat(body.submission()).isEqualTo(first)
            body.display("second", null, { null }, false) {}
            assertThat(body.allowsPictures).isFalse()
            assertThat(body.submission()?.html).isEqualTo("second")
            body.retire()
        }
    }
}
