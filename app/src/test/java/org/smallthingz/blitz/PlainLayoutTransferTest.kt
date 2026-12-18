package org.smallthingz.blitz

import android.app.Activity
import android.content.res.Configuration
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.core.android.webkit.WebViewConfig
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.util.function.Supplier
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlainLayoutTransferTest {
    private val html = "<html><head></head><body><p>Synthetic plain text</p></body></html>"
    private val window = Any()

    @Test fun committedImageFreeSelectionAvoidsOneActualMailDomParseAndIsSingleUse() {
        val transfer = PlainLayoutTransfer<ByteArray>()
        var parses = 0
        val prepare = Supplier {
            parses++
            MailDom.parse(html)
        }
        val preview = prepare.get()
        transfer.offer(html, viewport(), preview, true)
        val selected = transfer.takeOrPrepare(html, viewport(), prepare)
        assertThat(selected === preview).isEqualTo(true)
        assertThat(parses).isEqualTo(1)
        assertThat(transfer.takeOrPrepare(html, viewport(), prepare).contentEquals(preview)).isEqualTo(true)
        assertThat(parses).isEqualTo(2)
    }

    @Test fun aDifferentSourceWindowViewportOrEligibilityUsesNormalPreparation() {
        val original = viewport()
        val changes = listOf(
            viewport(otherWindow = Any()), viewport(width = 480), viewport(height = 1000),
            viewport(density = 3f), viewport(dark = true), viewport(fit = false), viewport(fontScale = 1.2f),
        )
        fun assertMiss(source: String, target: PlainLayoutTransfer.Viewport, imageFree: Boolean) {
            val transfer = PlainLayoutTransfer<Int>()
            transfer.offer(html, original, 1, imageFree)
            assertThat(transfer.takeOrPrepare(source, target) { 2 }).isEqualTo(2)
            transfer.offer(html, original, 1, true)
            assertThat(transfer.takeOrPrepare(html, original) { 3 }).isEqualTo(3)
        }
        for (target in changes) assertMiss(html, target, true)
        assertMiss(String(html.toCharArray()), original, true)
        assertMiss(html, original, false)
    }

    @Test fun realPressedAndSelectedSubmissionsCarryTheSameTicketOnlyForMatchingPresentation() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val view = NativeMessageBodyView(controller.get())
            val source = "<html><head>${MessageHtmlThemeSlot.HEAD_PREFIX_HTML}</head><body>Plain</body></html>"
            val config = WebViewConfig(false, true, 100)
            fun currentTicket(): Any? {
                val request = ReflectionHelpers.getField<Any>(view, "message")
                return ReflectionHelpers.getField(request, "transfer")
            }
            fun press(): Any {
                view.configure(config)
                view.displayPreview(source, pressedPlain = true) {}
                return checkNotNull(currentTicket())
            }
            val offered = press()
            view.retireForSelected()
            view.display(source, null, { null }, false) {}
            assertThat(currentTicket() === offered).isEqualTo(true)
            press()
            view.retireForSelected()
            view.configure(config.copy(textZoom = 125))
            view.display(source, null, { null }, false) {}
            assertThat(currentTicket() == null).isEqualTo(true)
            press()
            view.retireForSelected()
            view.display(source, null, { null }, true) {}
            assertThat(currentTicket() == null).isEqualTo(true)
            press()
            view.retire()
            view.display(source, null, { null }, false) {}
            assertThat(currentTicket() == null).isEqualTo(true)
            view.displayPreview(source) {}
            assertThat(currentTicket() == null).isEqualTo(true)
            view.retire()
        }
    }

    private fun viewport(
        otherWindow: Any = window, width: Int = 320, height: Int = 640, density: Float = 2f,
        dark: Boolean = false, fit: Boolean = true, fontScale: Float = 1f,
    ) = PlainLayoutTransfer.Viewport(otherWindow, width, height, density, dark, fit,
        Configuration().also { it.fontScale = fontScale })
}
