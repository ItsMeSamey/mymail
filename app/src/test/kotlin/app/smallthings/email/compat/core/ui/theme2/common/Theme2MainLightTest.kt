package app.smallthings.email.compat.core.ui.legacy.theme2.common

import app.smallthings.email.android.R

import android.content.Context
import android.view.ContextThemeWrapper
import android.widget.EditText
import androidx.core.content.res.use
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import app.smallthings.email.android.R as ThemeR

@RunWith(RobolectricTestRunner::class)
class Theme2MainLightTest {
    @Test
    fun `EditText uses primary fixed dim for text highlight`() {
        val context = RuntimeEnvironment.getApplication()
        val themedContext = ContextThemeWrapper(context, R.style.Theme2_Main_Light)

        val testSubject = EditText(themedContext)

        val expectedHighlightColor = themedContext.resolveColor(ThemeR.attr.colorPrimaryFixedDim)

        assertThat(testSubject.highlightColor).isEqualTo(expectedHighlightColor)
    }

    private fun Context.resolveColor(attributeId: Int): Int {
        val typedArray = obtainStyledAttributes(intArrayOf(attributeId))

        return typedArray.use {
            it.getColor(0, 0)
        }
    }
}
