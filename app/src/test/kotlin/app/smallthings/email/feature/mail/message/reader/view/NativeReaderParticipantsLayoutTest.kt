package app.smallthings.email.legacy.view

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.messageview.RecipientNamesView
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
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
    fun narrowAndWidePanesGiveTheSenderAndAddressTheSpaceBesideTheAvatar() {
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val row = participants().apply { layoutDirection = direction }
            val avatar = row.findViewById<View>(R.id.contact_picture)
            val sender = row.findViewById<TextView>(R.id.from)
            val address = row.findViewById<TextView>(R.id.reader_sender_address)
            val date = row.findViewById<TextView>(R.id.date)
            val names = row.findViewById<RecipientNamesView>(R.id.recipients)
            val crypto = row.findViewById<View>(R.id.crypto_status_icon)
            val minimumNameWidth = (88 * row.resources.displayMetrics.density).roundToInt()
            val maximumEndInset = (24 * row.resources.displayMetrics.density).roundToInt()

            sender.text = "Avery"
            address.text = "avery@example.invalid"
            address.visibility = View.VISIBLE
            date.text = "16/06/2023"
            names.setRecipients(listOf("First"), 1)
            crypto.visibility = View.VISIBLE
            sender.alpha = 0.72f
            for (width in listOf(420, 192, 420)) {
                row.render(width)
                assertThat(sender.width >= minimumNameWidth).isTrue()
                assertThat(address.left to address.right).isEqualTo(sender.left to sender.right)
                assertThat(address.top >= sender.bottom).isTrue()
                assertThat(date.top >= address.bottom).isTrue()
                assertThat(names.top >= date.bottom).isTrue()
                if (direction == View.LAYOUT_DIRECTION_RTL) {
                    assertThat(sender.right <= avatar.left).isTrue()
                    assertThat(sender.left in 0..maximumEndInset).isTrue()
                } else {
                    assertThat(sender.left >= avatar.right).isTrue()
                    assertThat(row.width - sender.right in 0..maximumEndInset).isTrue()
                }
                assertThat(sender.alpha).isEqualTo(0.72f)
                assertThat(crypto.visibility).isEqualTo(View.VISIBLE)
            }
            assertThat(row.findViewById<View>(R.id.reader_header_reply)).isNull()
            assertThat(row.findViewById<View>(R.id.reader_header_forward)).isNull()

            names.setRecipients(listOf("Second"), 1)
            address.text = "new@example.invalid"
            row.render(192)
            val recipientsText = row.findViewById<TextView>(R.id.recipient_names).text.toString()
            assertThat("Second" in recipientsText && "First" !in recipientsText).isTrue()
            assertThat(address.text.toString()).isEqualTo("new@example.invalid")
        }
    }
}
