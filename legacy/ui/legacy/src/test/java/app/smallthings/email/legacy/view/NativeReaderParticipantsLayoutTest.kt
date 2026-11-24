package app.smallthings.email.legacy.view

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.messageview.RecipientNamesView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class NativeReaderParticipantsLayoutTest : RobolectricTest() {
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
