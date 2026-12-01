package app.smallthings.email.compat.core.ui.nativeui.common.resources

import android.content.Context
import android.graphics.Typeface
import android.text.style.StyleSpan
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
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
        val resource = R.string.account_settings_automatic_special_folder
        val expected = context.getString(resource, argument.toString())
        val start = expected.indexOf(argument.toString())
        val result = annotatedStringResource(context, resource, argument)
        val spans = result.getSpans(0, result.length, StyleSpan::class.java)

        assertThat(result.toString()).isEqualTo(expected)
        assertThat(spans.size).isEqualTo(1)
        assertThat(spans.single().style).isEqualTo(Typeface.BOLD)
        assertThat(result.getSpanStart(spans.single())).isEqualTo(start)
        assertThat(result.getSpanEnd(spans.single())).isEqualTo(start + argument.length)
    }
}
