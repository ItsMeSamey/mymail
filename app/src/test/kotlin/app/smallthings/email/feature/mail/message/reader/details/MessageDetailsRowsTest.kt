package app.smallthings.email.legacy.ui.messagedetails

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.testing.RobolectricFrameRule
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.mailstore.MessageDate
import app.smallthings.email.legacy.view.MessageCryptoDisplayStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@Config(sdk = [28], qualifiers = "ar-rEG-ldrtl-w320dp-h480dp-mdpi")
class MessageDetailsRowsTest : LegacyUiRobolectricTest() {
    @get:Rule val visible = RobolectricVisibleWindowRule()
    @get:Rule val frames = RobolectricFrameRule()

    @Test fun duplicateAddressesKeepDistinctIdsAcrossContactAndHeaderChanges() {
        val first = Participant(null, "a@example.invalid", null)
        val other = Participant(null, "b@example.invalid", null)
        val details = MessageDetailsUi(
            MessageDate.MissingDate, null, emptyList(), emptyList(), emptyList(),
            listOf(first, other, first), emptyList(), emptyList(), null,
        )
        val oldIds = details.rows().filterIsInstance<MessageDetailsRow.Person>().map { it.id }
        val named = first.copy(displayName = "A", contactLookupUri = Uri.parse("content://fixture/contacts/1"))
        val rows = details.copy(from = listOf(first), to = listOf(other, named, first)).rows()
        assertEquals(rows.size, rows.map { it.id }.distinct().size)
        val newIds = rows.filterIsInstance<MessageDetailsRow.Person>().drop(1).map { it.id }
        assertEquals(listOf(oldIds[1], oldIds[0], oldIds[2]), newIds)
    }

    @Test fun actualSheetKeepsRecipientIdentityAndWrapsNamedContactsInRtl() {
        val person = Participant("صاحب الحساب ".repeat(10), "account@example.invalid", Uri.parse("content://fixture/contacts/1"))
        val other = Participant(null, "another@example.invalid", null)
        val empty = MessageDetailsUi(MessageDate.MissingDate, null, emptyList(), emptyList(), emptyList(),
            emptyList(), emptyList(), emptyList(), null)
        val details = empty.copy(from = listOf(person, other), to = listOf(other), bcc = listOf(person),
            cryptoDetails = CryptoDetails(MessageCryptoDisplayStatus.UNENCRYPTED_SIGN_INSECURE, false),
            folder = FolderInfoUi("أرشيف", FolderType.ARCHIVE))
        fun loaded(data: MessageDetailsUi) = MessageDetailsState.DataLoaded(showContactPicture = false, details = data)
        val states = MutableStateFlow<MessageDetailsState>(loaded(details))
        val model = mock<MessageDetailsViewModel>()
        whenever(model.uiState).thenReturn(states)
        whenever(model.uiEvents).thenReturn(emptyFlow())
        loadKoinModules(module { viewModel<MessageDetailsViewModel> { model } })

        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.Theme_Email_Light)
        controller.setup().visible().use {
            val host = controller.get()
            val fragment = MessageDetailsFragment.create(MessageReference(AccountIdFactory.create(), 9L, "details-fixture"))
            fragment.showNow(host.supportFragmentManager, "message_details")
            frames.advance(64)
            val window = fragment.requireDialog().window!!.decorView as ViewGroup
            val list = window.findViewById<RecyclerView>(R.id.message_details_list)
            val adapter = requireNotNull(list.adapter)
            fun layout() {
                window.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
                window.layout(0, 0, 320, 480)
            }
            fun row(position: Int): View {
                (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
                layout()
                return requireNotNull(list.findViewHolderForAdapterPosition(position)).itemView
            }
            assertTrue(adapter.hasStableIds())
            assertEquals(11, adapter.itemCount)
            val status = row(1)
            assertFalse(status.isClickable)
            assertNotNull(status.findViewById<ImageView>(R.id.crypto_status_icon).drawable)
            val heading = row(2)
            assertTrue(heading.isAccessibilityHeading)
            assertEquals("2", heading.findViewById<TextView>(R.id.extra).text.toString())
            val personId = adapter.getItemId(3)
            val named = row(3)
            assertTrue(named.isClickable)
            val name = named.findViewById<TextView>(R.id.name)
            assertEquals(person.displayName, name.text.toString())
            assertTrue(name.layout.lineCount > 1)
            assertEquals(View.LAYOUT_DIRECTION_RTL, named.layoutDirection)
            val contact = named.findViewById<ImageView>(R.id.menu_add_contact)
            val overflow = named.findViewById<ImageView>(R.id.menu_overflow)
            assertTrue(overflow.left < contact.left)
            assertEquals(host.getString(R.string.action_view_contact), contact.contentDescription)
            assertTrue(contact.isFocusable && overflow.isFocusable)
            val unnamed = row(4)
            assertFalse(unnamed.isClickable)
            assertEquals(View.GONE, unnamed.findViewById<View>(R.id.name).visibility)
            assertEquals(host.getString(R.string.action_add_to_contacts), unnamed.findViewById<View>(R.id.menu_add_contact).contentDescription)
            assertNotNull(row(10).findViewById<ImageView>(R.id.folder_icon).drawable)

            states.value = loaded(details.copy(from = listOf(other, person)))
            frames.advance(16)
            assertEquals(personId, adapter.getItemId(4))
            assertEquals(person.displayName, row(4).findViewById<TextView>(R.id.name).text.toString())
            states.value = loaded(empty)
            frames.advance(16)
            assertEquals(2, adapter.itemCount)
            assertEquals(host.getString(R.string.message_details_missing_date), (row(0) as TextView).text.toString())
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, row(1).importantForAccessibility)
            fragment.dismissNow()
        }
    }
}
