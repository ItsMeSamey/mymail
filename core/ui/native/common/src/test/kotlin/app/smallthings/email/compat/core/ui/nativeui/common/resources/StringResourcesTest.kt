package app.smallthings.email.compat.core.ui.nativeui.common.resources

import android.content.Context
import android.graphics.Typeface
import android.text.style.StyleSpan
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.core.ui.nativeui.common.test.R
import app.smallthings.email.compat.core.ui.nativeui.common.text.bold
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StringResourcesTest {
    @Test
    fun `annotatedStringResource preserves bold argument spans`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val argument = "text".bold()
        val result = annotatedStringResource(context, R.string.StringResourcesTest, argument)
        val spans = result.getSpans(0, result.length, StyleSpan::class.java)

        assertThat(result.toString()).isEqualTo("prefix text suffix")
        assertThat(spans.size).isEqualTo(1)
        assertThat(spans.single().style).isEqualTo(Typeface.BOLD)
        assertThat(result.getSpanStart(spans.single())).isEqualTo("prefix ".length)
        assertThat(result.getSpanEnd(spans.single())).isEqualTo("prefix ".length + argument.length)
    }
}
