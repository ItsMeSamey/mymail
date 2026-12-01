package org.smallthingz.blitz

import android.graphics.Rect
import android.view.View
import android.widget.TextView
import androidx.core.view.descendants
import app.smallthings.email.compat.html.cleaner.HtmlHeadPrefixProvider
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class ParagraphFlowLayoutTest {
    private val cleaner = HtmlProcessor(emptySet(), object : HtmlHeadPrefixProvider {
        override val headHtml = ""
        override val headPrefixHtml = ""
    })
    private val paragraphs = "<p>First</p>\n<p>Second</p>\n<p><strong>Last</strong></p>"
    private fun mode(source: String): String = MailDom.read(cleaner.processForDisplay(source)).paragraphFlow

    @Test fun onlyOrdinaryParagraphsReceiveFlowGeometry() {
        val fixture = "<head><style media='screen'>/* blank */</style><style></style></head><body>$paragraphs</body>"
        assertThat(mode(fixture)).isEqualTo("quirks")
        assertThat(mode("<!doctype html>$fixture")).isEqualTo("collapse")
        assertThat(mode("<style>p{margin-top:16px}</style>$paragraphs")).isEqualTo("collapse")
        for (other in listOf(
            "<body style='display:flex; flex-direction:column'>$paragraphs</body>",
            "<style>p{float:left}</style>$paragraphs",
            "<style media='print'>p{margin-top:16px}</style>$paragraphs",
            "<pre>First\n\nSecond</pre>", "<table><tr><td>$paragraphs</td></tr></table>",
            "<p>First</p><p></p><p>Last</p>", "Visible inline text$paragraphs",
            "<p hidden>Hidden</p>$paragraphs", "<body data-email-reader-paragraph-flow='quirks'><div>Sender</div></body>",
        )) assertThat(mode(other), other).isEqualTo("")
    }

    @Test fun adjacentBlockMarginsCollapseAndOnlyUnstyledQuirksFirstInsetDisappears() {
        val normal = geometry(mode(paragraphs))
        assertThat(normal).isEqualTo(listOf(0, 16, 16))
        assertThat(geometry(mode("<!doctype html>$paragraphs"))).isEqualTo(listOf(16, 16, 16))
        assertThat(geometry(mode(paragraphs.replaceFirst("<p>", "<p style='margin-top:16px'>"))))
            .isEqualTo(listOf(16, 16, 16))
        assertThat(geometry("")).isEqualTo(listOf(16, 32, 32))
    }

    @Test fun senderMarginsCombineWithTheirSignsAndPaddingAndBordersStayInsideTheBoxes() {
        val style = "<body style='padding-top:8px;border:2px solid'><p>First</p>" +
            "<p style='margin-top:20px;padding-top:3px'>Second</p><p><strong>Last</strong></p></body>"
        val flow = mode(style)
        assertThat(flow).isEqualTo("quirks")
        assertThat(geometry(flow, 6, 20, rootPadding = 8, rootBorder = 2, middlePadding = 3))
            .isEqualTo(listOf(10, 23, 16))
        assertThat(geometry(flow, -3, -8)).isEqualTo(listOf(0, -8, 16))
        assertThat(geometry(flow, 6, -8)).isEqualTo(listOf(0, -2, 16))
        assertThat(geometry(flow, 0, 0)).isEqualTo(listOf(0, 0, 16))
    }

    // As in MailRendererInteractionTest, supply computed CSS at the JNI boundary and measure
    // real Android views. First/second exercise flattened TextViews; the last is a nested strong.
    private fun geometry(flow: String, firstBottom: Int = 16, middleTop: Int = 16,
        rootPadding: Int = 0, rootBorder: Int = 0, middlePadding: Int = 0): List<Int> {
        val nodes = ByteArrayOutputStream()
        DataOutputStream(nodes).use { out ->
            fun box(kind: Int, count: Int, top: Int, bottom: Int, padding: Int = 0, border: Int = 0) {
                out.writeByte(0x80 or kind)
                out.writeByte(0)
                out.write(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0x1f))
                out.writeShort(0)
                out.writeShort(0)
                out.writeInt(-0x1000000)
                out.writeInt(0)
                out.writeInt(-0x1000000)
                listOf(16f, 400f, Float.NaN, 0f, top.toFloat(), 0f, bottom.toFloat(), 0f, padding.toFloat(),
                    0f, 0f, Float.NaN, Float.NaN, border.toFloat()).forEach(out::writeFloat)
                out.writeShort(count)
            }
            fun text(value: String) {
                out.writeByte(1)
                out.writeInt(value.length)
                out.writeBytes(value)
            }
            box(ViewTree.BLOCK, 3, 0, 0, rootPadding, rootBorder)
            box(ViewTree.BLOCK, 1, 16, firstBottom)
            text("First")
            box(ViewTree.BLOCK, 1, middleTop, 16, middlePadding)
            text("Second")
            box(ViewTree.BLOCK, 1, 16, 16)
            box(ViewTree.INLINE, 1, 0, 0)
            text("Last")
        }
        val wire = ByteArrayOutputStream()
        DataOutputStream(wire).use {
            it.writeByte(2)
            it.writeInt(5 + nodes.size())
            nodes.writeTo(it)
            it.writeShort(0)
            it.writeShort(0)
        }
        val document = EmailHtmlView.Document(ViewTree.read(wire.toByteArray()), 320, flow)
        val view = EmailHtmlView(RuntimeEnvironment.getApplication())
        view.setDocument(document, emptyMap())
        view.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        view.layout(0, 0, 320, view.measuredHeight)
        val lines = view.descendants.filterIsInstance<TextView>().map { label ->
            Rect(0, 0, label.width, label.height).also { view.offsetDescendantRectToMyCoords(label, it) }
        }.toList()
        return listOf(lines[0].top, lines[1].top - lines[0].bottom, lines[2].top - lines[1].bottom)
    }
}
