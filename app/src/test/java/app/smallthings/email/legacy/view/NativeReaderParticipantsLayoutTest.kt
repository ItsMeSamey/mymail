package app.smallthings.email.legacy.view

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintSet
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.messageview.RecipientNamesView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import kotlin.math.roundToInt

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class NativeReaderParticipantsLayoutTest : RobolectricTest() {
    private fun participants() = LayoutInflater.from(
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_Legacy_Test),
    ).inflate(R.layout.message_view_participants, null) as NativeReaderParticipantsLayout

    private fun NativeReaderParticipantsLayout.render(dp: Int) {
        val width = (dp * resources.displayMetrics.density).roundToInt()
        measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        layout(0, 0, width, measuredHeight)
    }

    @Test
    fun stableFullscreenMeasuresKeepTheRecipientLayoutCleanAndChangedTypeUpdatesIt() {
        val row = participants()
        val recipients = row.findViewById<RecipientNamesView>(R.id.recipients)
        val sender = row.findViewById<TextView>(R.id.from)
        val inlineMinimum = recipients.minimumHeight
        row.setFullscreenMetadata(true)
        recipients.setRecipients(listOf("Avery"), 1)
        row.findViewById<TextView>(R.id.date).text = "12:30"
        row.render(480)
        val measuredMinimum = maxOf(inlineMinimum, sender.lineHeight)
        assertEquals(measuredMinimum, recipients.minimumHeight)

        val probe = org.robolectric.Shadows.shadowOf(recipients)
        val requests = List(4) {
            row.forceLayout()
            probe.setDidRequestLayout(false)
            row.render(480)
            probe.didRequestLayout()
        }

        sender.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sender.textSize * 2 + 16)
        // Header typography also supplies explicit leading. Resizing text alone preserves that value.
        sender.setLineHeight(measuredMinimum * 2 + 16)
        row.forceLayout()
        probe.setDidRequestLayout(false)
        row.render(480)
        assertTrue("Changed sender leading must schedule the new recipient minimum", probe.didRequestLayout())
        assertTrue(sender.lineHeight > measuredMinimum)
        assertEquals(sender.lineHeight, recipients.minimumHeight)
        row.setFullscreenMetadata(false)
        row.render(224)
        assertEquals(inlineMinimum, recipients.minimumHeight)
        assertEquals(listOf(false, false, false, false), requests)
    }

    @Test
    fun fullscreenMetadataDoesNotMoveDateWhenTheRecipientEnvelopeArrives() {
        val layout = participants()
        val sender = layout.findViewById<TextView>(R.id.from)
        val date = layout.findViewById<TextView>(R.id.date)
        val recipients = layout.findViewById<RecipientNamesView>(R.id.recipients)
        layout.setFullscreenMetadata(true)
        sender.visibility = View.GONE
        layout.findViewById<View>(R.id.contact_picture).visibility = View.GONE
        layout.findViewById<View>(R.id.menu_primary_action).visibility = View.GONE
        layout.findViewById<View>(R.id.menu_overflow).visibility = View.GONE
        recipients.setTextSize(28)
        date.text = "16/06/2023"
        val dateWidth = date.paint.measureText(date.text.toString()) / date.resources.displayMetrics.density
        val width = (dateWidth + 210).roundToInt()
        layout.render(width)
        val before = listOf(layout.height, recipients.top, recipients.height, date.top)
        recipients.setRecipients(listOf("A very long authoritative mailbox alias with multiple words"), 1)
        layout.render(width)
        assertEquals(before, listOf(layout.height, recipients.top, recipients.height, date.top))
    }

    @Test
    fun regularWidthNeverBuildsConstraintSnapshotsAndCompactReusesThem() {
        val layout = participants()
        fun snapshot(name: String): ConstraintSet? = ReflectionHelpers.getField(layout, name)
        assertNull(snapshot("regular"))
        assertNull(snapshot("compact"))
        layout.render(420)
        assertNull(snapshot("regular"))
        assertNull(snapshot("compact"))
        layout.render(168)
        val regular = snapshot("regular")
        val compact = snapshot("compact")
        assertNotNull(regular)
        assertNotNull(compact)
        layout.render(420)
        layout.render(168)
        assertSame(regular, snapshot("regular"))
        assertSame(compact, snapshot("compact"))
    }

    @Test
    fun paneSwitchesPreserveLivePresentationAndRestoreLogicalGeometryAfterRebind() {
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val layout = participants()
            layout.layoutDirection = direction
            val from = layout.findViewById<TextView>(R.id.from)
            val date = layout.findViewById<TextView>(R.id.date)
            val recipients = layout.findViewById<RecipientNamesView>(R.id.recipients)
            val crypto = layout.findViewById<View>(R.id.crypto_status_icon)
            val overflow = layout.findViewById<View>(R.id.menu_overflow)
            fun assertOverflowAtTrailingEdge() {
                assertEquals(direction, layout.layoutDirection)
                if (direction == View.LAYOUT_DIRECTION_RTL) {
                    assertEquals("RTL overflow must be flush with the left edge", 0, overflow.left)
                } else {
                    assertEquals("LTR overflow must be flush with the right edge", layout.width, overflow.right)
                }
            }
            recipients.setRecipients(listOf("First"), 1)
            date.text = "16/06/2023"
            layout.render(420)
            assertOverflowAtTrailingEdge()
            val initial = listOf(from.left, from.right, date.left, date.right, overflow.left, overflow.top)
            assertTrue(overflow.top < recipients.bottom)
            from.alpha = 0.42f
            overflow.translationY = 3f
            crypto.visibility = View.VISIBLE
            layout.render(168)
            assertOverflowAtTrailingEdge()
            assertTrue(overflow.top >= recipients.bottom)
            assertEquals(0.42f, from.alpha, 0f)
            assertEquals(3f, overflow.translationY, 0f)
            assertEquals(View.VISIBLE, crypto.visibility)

            recipients.setRecipients(listOf("Second"), 1)
            date.text = "17/06/2023"
            from.alpha = 0.73f
            overflow.translationY = 5f
            crypto.visibility = View.GONE
            layout.render(420)
            assertOverflowAtTrailingEdge()
            assertEquals(initial, listOf(from.left, from.right, date.left, date.right, overflow.left, overflow.top))
            assertEquals(0.73f, from.alpha, 0f)
            assertEquals(5f, overflow.translationY, 0f)
            assertEquals(View.GONE, crypto.visibility)
            val names = layout.findViewById<TextView>(R.id.recipient_names).text.toString()
            assertTrue(names.contains("Second"))
            assertFalse(names.contains("First"))
        }
    }

    @Test
    fun narrowPaneKeepsMetadataLegibleAndPreservesTheWideArrangement() {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Context>(), R.style.Theme_Legacy_Test,
        )
        val layout = LayoutInflater.from(context).inflate(R.layout.message_view_participants, null)
        val from = layout.findViewById<TextView>(R.id.from).apply { text = "Sender" }
        val date = layout.findViewById<TextView>(R.id.date).apply { text = "16/06/2023" }
        val recipients = layout.findViewById<RecipientNamesView>(R.id.recipients).apply {
            setRecipients(listOf("User"), 1)
        }
        val recipientNames = recipients.findViewById<TextView>(R.id.recipient_names)
        val crypto = layout.findViewById<View>(R.id.crypto_status_icon).apply { visibility = View.VISIBLE }
        val reply = layout.findViewById<View>(R.id.menu_primary_action)
        val overflow = layout.findViewById<View>(R.id.menu_overflow)

        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        fun render(widthDp: Int) {
            val width = dp(widthDp)
            layout.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            layout.layout(0, 0, width, layout.measuredHeight)
        }

        // Reader card content widths for the observed 360dp and 224dp viewport cases.
        render(328)
        assertTrue(overflow.top < recipients.bottom)
        assertTrue(recipientNames.text.toString().contains("User"))
        recipients.setRecipients(listOf("Other"), 1)
        render(328)
        assertTrue(recipientNames.text.toString().contains("Other"))

        render(192)
        assertTrue(from.width >= dp(88))
        assertTrue(date.width >= dp(88))
        assertTrue(overflow.top >= recipients.bottom)
        assertEquals(overflow.top, reply.top)
        assertEquals(dp(48), reply.width)
        assertEquals(dp(48), overflow.width)
        assertEquals(View.VISIBLE, crypto.visibility)

        reply.visibility = View.GONE
        render(248)
        assertTrue(overflow.top < recipients.bottom)
        assertEquals(View.GONE, reply.visibility)

        date.visibility = View.GONE
        render(328)
        assertTrue(overflow.top < recipients.bottom)
        assertEquals(View.GONE, date.visibility)
        assertEquals(View.VISIBLE, crypto.visibility)

        recipients.setRecipients(emptyList(), 0)
        render(328)
        assertEquals("", recipientNames.text.toString())
    }
}
