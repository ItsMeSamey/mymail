package app.smallthings.email.legacy.activity

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.android.R
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
class AlternateRecipientCopyTest : LegacyUiRobolectricTest() {
    @Test fun copyUsesTheAddressShownOnTheReboundRow() {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Email_Light)
            controller.setup()
            val parent = FrameLayout(activity)
            val listener = mock<AlternateRecipientAdapter.AlternateRecipientListener>()
            val adapter = AlternateRecipientAdapter(activity, listener)
            val current = Recipient(Address("current@example.invalid", "Example"))
            val alternate = Recipient(Address("other@example.invalid", "Example"))
            adapter.setCurrentRecipient(current)
            adapter.setAlternateRecipientInfo(mutableListOf(current, alternate))
            val row = adapter.getView(1, null, parent)
            fun copy(position: Int, expected: Recipient) {
                assertSame(row, adapter.getView(position, row, parent))
                assertEquals(expected.address.address, row.findViewById<TextView>(R.id.alternate_address).text.toString())
                assertTrue(row.findViewById<View>(R.id.button_copy_email_address).performClick())
            }
            copy(1, current)
            copy(2, alternate)
            copy(1, current)
            inOrder(listener) {
                verify(listener).onRecipientAddressCopy(current)
                verify(listener).onRecipientAddressCopy(alternate)
                verify(listener).onRecipientAddressCopy(current)
            }
            verifyNoMoreInteractions(listener)
            assertSame(current, adapter.getItem(1))

            // Equal mailbox data must not give an old, still-clickable row authority
            // over a replacement token. Nor may the adapter mutate the loader snapshot.
            val replacement = Recipient(current.address)
            val snapshot = listOf(current, alternate)
            adapter.setCurrentRecipient(replacement)
            adapter.setAlternateRecipientInfo(snapshot)
            assertEquals(2, snapshot.size)
            row.findViewById<View>(R.id.button_copy_email_address).performClick()
            row.findViewById<View>(R.id.alternate_container_item).performClick()
            verifyNoMoreInteractions(listener)
            adapter.getView(2, row, parent)
            row.findViewById<View>(R.id.alternate_container_item).performClick()
            org.mockito.kotlin.verify(listener).onRecipientChange(
                org.mockito.kotlin.same(replacement), org.mockito.kotlin.same(alternate),
            )
            adapter.clear()
            row.findViewById<View>(R.id.button_copy_email_address).performClick()
            verifyNoMoreInteractions(listener)
        }
    }
}
