package app.smallthings.email.legacy.activity

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.ui.R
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
import app.smallthings.email.legacy.ui.test.R as TestR

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
class AlternateRecipientCopyTest : LegacyMailRobolectricTest() {
    @Test fun copyUsesTheAddressShownOnTheReboundRow() {
        Robolectric.buildActivity(Activity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(TestR.style.Theme_ComposerDraftTest_Light)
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
        }
    }
}
