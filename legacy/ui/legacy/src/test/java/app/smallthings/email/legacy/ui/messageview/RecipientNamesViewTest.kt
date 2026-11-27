package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.legacy.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class RecipientNamesViewTest : RobolectricTest() {
    @Test
    fun rtlNamesAndAdditionalCountUseLocalBoundsInAnOffsetRow() {
        val fixture = OffsetRow(View.LAYOUT_DIRECTION_RTL)
        fixture.bindRecipients()

        assertEquals(View.VISIBLE, fixture.count.visibility)
        assertTrue(fixture.count.text.isNotEmpty())
        assertTrue(fixture.count.left >= 0 && fixture.count.right < fixture.names.left)
        assertEquals(fixture.count.measuredWidth, fixture.count.width)
        assertEquals("RTL recipient text must end at the row's local right edge", fixture.row.width, fixture.names.right)
        assertEquals(fixture.names.measuredWidth, fixture.names.width)
    }

    @Test
    fun ltrNamesAndAdditionalCountStayInsideAnOffsetRow() {
        val fixture = OffsetRow(View.LAYOUT_DIRECTION_LTR)
        fixture.bindRecipients()

        assertEquals(View.VISIBLE, fixture.count.visibility)
        assertEquals(0, fixture.names.left)
        assertEquals(fixture.names.measuredWidth, fixture.names.width)
        assertTrue(fixture.count.left > fixture.names.right && fixture.count.right <= fixture.row.width)
        assertEquals(fixture.count.measuredWidth, fixture.count.width)
    }

    @Test
    fun aCountThatConsumesTheRowStaysInsideBothLayoutDirections() {
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val fixture = OffsetRow(direction)
            fixture.row.setRecipients(listOf("Avery", "Casey"), 3)
            fixture.row.measure(View.MeasureSpec.makeMeasureSpec(1, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
            fixture.row.layout(0, 0, 1, fixture.row.measuredHeight)
            assertEquals(0, fixture.names.width)
            assertEquals(View.VISIBLE, fixture.count.visibility)
            assertEquals(0, fixture.count.left)
            assertEquals(1, fixture.count.right)
            assertTrue(fixture.count.height < fixture.row.height)
        }
    }

    @Test
    fun clearingAnOffsetRtlRowRemovesThePreviousNamesAndCount() {
        val fixture = OffsetRow(View.LAYOUT_DIRECTION_RTL)
        fixture.bindRecipients()
        assertTrue(fixture.names.text.isNotEmpty())
        assertEquals(View.VISIBLE, fixture.count.visibility)

        fixture.row.setRecipients(emptyList(), 0)
        fixture.layout()

        assertEquals("", fixture.names.text.toString())
        assertEquals("", fixture.count.text.toString())
        assertEquals(View.GONE, fixture.count.visibility)
    }

    private class OffsetRow(private val direction: Int) {
        private val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_Legacy_Test,
        )
        private val parent = FrameLayout(context)
        val row = RecipientNamesView(context, null).apply { layoutDirection = direction }
        val names: TextView = row.findViewById(R.id.recipient_names)
        val count: TextView = row.findViewById(R.id.recipient_count)

        init {
            parent.addView(row, FrameLayout.LayoutParams(200, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.LEFT).apply {
                leftMargin = 37
            })
        }

        fun bindRecipients() {
            row.setRecipients(listOf("Avery", "Casey"), 3)
            layout()
        }

        fun layout() {
            parent.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
            parent.layout(0, 0, parent.measuredWidth, parent.measuredHeight)
            assertEquals(37, row.left)
            assertEquals(200, row.width)
            assertEquals(direction, row.layoutDirection)
        }
    }
}
