package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.legacy.view.ExtendedMessageView
import assertk.assertThat
import assertk.assertions.*
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

class ExtendedMessagePrintTest : RobolectricTest() {
    @Test
    fun headerCanRequireExtendedPrintEvenWhenTheBodyFitsNativeAndCancelReleasesItsView() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val context = controller.get()
            val body = "<p>FIRST" + "x".repeat(1_048_440) + "LAST</p>"
            val parse = Class.forName("org.smallthingz.blitz.MailDom").getDeclaredMethod("parse", String::class.java)
            parse.isAccessible = true
            assertThat((parse.invoke(null, body) as ByteArray).size).isGreaterThan(0)
            val html = MessagePrinter(context, "Email", "No subject").buildFullHtml(
                "<p>Sunday afternoon calendar</p>", body, allowRemoteImages = false,
            )
            assertThat(html.length).isGreaterThan(1_048_576)
            val adapter = NativeMessagePrintAdapter(context, "Synthetic calendar", html, null, null)
            val attributes = PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setResolution(PrintAttributes.Resolution("test", "test", 300, 300))
                .setColorMode(PrintAttributes.COLOR_MODE_COLOR).setMinMargins(PrintAttributes.Margins.NO_MARGINS).build()
            val cancel = CancellationSignal()
            val callback = mock<PrintDocumentAdapter.LayoutResultCallback>()
            adapter.onLayout(null, attributes, cancel, callback, Bundle.EMPTY)
            fun pending() = ReflectionHelpers.getField<ExtendedMessageView?>(adapter, "extendedView")
            fun await(test: () -> Boolean) {
                val limit = System.nanoTime() + 10_000_000_000L
                while (!test() && System.nanoTime() < limit) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(4)
                }
                assertThat(test()).isTrue()
            }
            try {
                await { pending() != null }
                val view = checkNotNull(pending())
                val loaded = shadowOf(view).lastLoadDataWithBaseURL
                assertThat(loaded.data).contains(body)
                assertThat(loaded.data).contains("Sunday afternoon calendar")
                view.webViewClient.onPageCommitVisible(view, loaded.baseUrl)
                assertThat(ReflectionHelpers.getField<Any?>(adapter, "extendedPrinter")).isNull()
                cancel.cancel()
                await { pending() == null }
                verify(callback).onLayoutCancelled()
            } finally {
                adapter.onFinish()
            }
        }
    }
}
