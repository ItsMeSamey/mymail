package org.smallthingz.blitz

import android.app.Activity
import android.graphics.Rect
import android.os.Looper
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TableRow
import android.widget.TextView
import androidx.core.view.descendants
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import java.util.zip.GZIPInputStream
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w600dp-h900dp-mdpi", instrumentedPackages = ["org.smallthingz.blitz"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WindowedDigestInteractionTest {
    @Test
    fun regularSizeExposesBothDigestEndsAndNarrowLargeTextRequestsFallback() {
        // Production ViewTree output for a 250-check synthetic digest at 360 CSS px.
        val stream = checkNotNull(javaClass.getResourceAsStream("/reader/digest-360-ltr.wire.gz"))
        val wire = GZIPInputStream(stream).use { it.readBytes() }
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            for (zoom in listOf(100, 170)) {
                val scroll = ScrollView(owner.get()).apply { isSmoothScrollingEnabled = false }
                val body = EmailHtmlView(owner.get())
                body.setTextZoom(zoom)
                scroll.addView(body)
                owner.get().setContentView(scroll, ViewGroup.LayoutParams(360, 720))
                val document = EmailHtmlView.Document(ViewTree.read(wire), 360, "")
                val plan = checkNotNull(document.windowedTablePlan())
                assertThat(plan.classify(body.snapshotTableMetrics(document))).isTrue()
                val urls = mutableListOf<String>()
                body.setLinkListener { urls.add(it) }
                var ready = false
                var unsupported = false
                body.displayDocument(document, null, plan, object : TableViewport.Listener {
                    override fun ready() { ready = true }
                    override fun unsupported() { unsupported = true }
                })
                scroll.measure(exactly(360), exactly(720))
                scroll.layout(0, 0, 360, 720)
                scroll.viewTreeObserver.dispatchOnPreDraw()

                fun text(value: String) = body.descendants.filterIsInstance<TextView>().single { it.text.toString() == value }
                assertThat(text("Deployment checks").gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK).isEqualTo(Gravity.START)
                assertThat(text("Preview deployment completed").gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
                    .isEqualTo(Gravity.CENTER_HORIZONTAL)

                val viewport = body.descendants.filterIsInstance<TableViewport>().single()
                val bounds = Rect(0, 0, viewport.width, viewport.height)
                body.offsetDescendantRectToMyCoords(viewport, bounds)
                for ((suffix, offset) in listOf("001" to bounds.top, "250" to bounds.bottom - scroll.height)) {
                    scroll.scrollTo(0, offset.coerceAtLeast(0))
                    scroll.viewTreeObserver.dispatchOnPreDraw()
                    shadowOf(Looper.getMainLooper()).idle()
                    scroll.viewTreeObserver.dispatchOnPreDraw()
                    val checks = viewport.descendants.filterIsInstance<TextView>().filter { "Synthetic check " in it.text }
                    assertThat(ready).isEqualTo(zoom == 100)
                    assertThat(unsupported).isEqualTo(zoom == 170)
                    if (zoom == 170) {
                        assertThat(checks.none()).isTrue()
                        continue
                    }
                    val label = checks.single { "Synthetic check $suffix" in it.text }
                    assertThat(label.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK).isEqualTo(Gravity.START)
                    val row = generateSequence(label as View) { it.parent as? View }.filterIsInstance<TableRow>().first()
                    val link = row.descendants.filterIsInstance<TextView>().single { it.text.toString() == "Passed" }
                    assertThat(link.isShown && link.isTextSelectable).isTrue()
                    assertThat(link.createAccessibilityNodeInfo().text.toString()).isEqualTo("Passed")
                    val value = link.text as Spanned
                    value.getSpans(0, value.length, ClickableSpan::class.java).single().onClick(link)
                }
                val expected = if (zoom == 100) listOf("001", "250").map { "https://example.invalid/build/check-$it" } else emptyList()
                assertThat(urls.toList()).isEqualTo(expected)
            }
        }
    }

    private fun exactly(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
}
