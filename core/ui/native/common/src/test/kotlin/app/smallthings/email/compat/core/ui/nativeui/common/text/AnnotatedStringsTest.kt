package app.smallthings.email.compat.core.ui.nativeui.common.text

import android.graphics.Typeface
import android.text.style.StyleSpan
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AnnotatedStringsTest {
    @Test
    fun bold() {
        val input = "text"
        val result = input.bold()
        val spans = result.getSpans(0, result.length, StyleSpan::class.java)

        assertThat(result.toString()).isEqualTo(input)
        assertThat(spans.size).isEqualTo(1)
        assertThat(spans.single().style).isEqualTo(Typeface.BOLD)
        assertThat(result.getSpanStart(spans.single())).isEqualTo(0)
        assertThat(result.getSpanEnd(spans.single())).isEqualTo(input.length)
    }
}
