package app.smallthings.email.compat.core.android.common.contact

import android.content.ContentResolver
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import kotlin.test.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
internal class ContentResolverContactDataSourceTest {
    private val contactPermissionResolver = TestContactPermissionResolver(hasPermission = true)
    private val contentResolver = mock<ContentResolver>()

    private val testSubject = ContentResolverContactDataSource(
        contentResolver = contentResolver,
        contactPermissionResolver = contactPermissionResolver,
    )

    @Test
    fun `getContactForEmail() returns null if permission is not granted`() {
        contactPermissionResolver.hasContactPermission = false

        val result = testSubject.getContactFor(CONTACT_EMAIL_ADDRESS)

        assertThat(result).isNull()
    }

    @Test
    fun `getContactForEmail() returns null if no contact is found`() {
        setupContactProvider(setupEmptyContactCursor())

        val result = testSubject.getContactFor(CONTACT_EMAIL_ADDRESS)

        assertThat(result).isNull()
    }

    @Test
    fun `getContactForEmail() uses the contact ID instead of the email row ID`() {
        setupContactProvider(setupContactCursor(), matchProjection = false)

        val result = testSubject.getContactFor(CONTACT_EMAIL_ADDRESS)

        assertThat(result).isEqualTo(CONTACT)
    }

    @Test
    fun `hasContactForEmail() returns false if permission is not granted`() {
        contactPermissionResolver.hasContactPermission = false

        val result = testSubject.hasContactFor(CONTACT_EMAIL_ADDRESS)

        assertThat(result).isFalse()
    }

    @Test
    fun `hasContactForEmail() returns false if no contact is found`() {
        setupContactProvider(setupEmptyContactCursor())

        val result = testSubject.hasContactFor(CONTACT_EMAIL_ADDRESS)

        assertThat(result).isFalse()
    }

    @Test
    fun `hasContactForEmail() returns true if a contact is found`() {
        setupContactProvider(setupContactCursor())

        val result = testSubject.hasContactFor(CONTACT_EMAIL_ADDRESS)

        assertThat(result).isTrue()
    }

    @Test
    fun `lookup falls back when the provider rejects contact access after permission check`() {
        contentResolver.stub {
            on {
                query(any(), any(), anyOrNull(), anyOrNull(), anyOrNull())
            } doThrow SecurityException("Contact access revoked")
        }

        assertThat(testSubject.getContactFor(CONTACT_EMAIL_ADDRESS)).isNull()
        assertThat(testSubject.hasContactFor(CONTACT_EMAIL_ADDRESS)).isFalse()
    }

    private fun setupContactProvider(contactCursor: Cursor, matchProjection: Boolean = true) {
        val emailUri = Uri.withAppendedPath(
            ContactsContract.CommonDataKinds.Email.CONTENT_LOOKUP_URI,
            Uri.encode(CONTACT_EMAIL_ADDRESS.address),
        )

        contentResolver.stub {
            on {
                query(
                    eq(emailUri),
                    if (matchProjection) eq(PROJECTION) else any<Array<String>>(),
                    anyOrNull(),
                    anyOrNull(),
                    eq(SORT_ORDER),
                )
            } doReturn contactCursor
        }
    }

    private fun setupEmptyContactCursor(): Cursor {
        return MatrixCursor(PROJECTION)
    }

    private fun setupContactCursor(): Cursor {
        return MatrixCursor(PROJECTION + ContactsContract.CommonDataKinds.Email._ID).apply {
            addRow(arrayOf(CONTACT_ID, CONTACT_NAME, CONTACT_PHOTO_URI, CONTACT_LOOKUP_KEY, CONTACT_ID + 1))
        }
    }

    private companion object {
        val PROJECTION = arrayOf(
            ContactsContract.CommonDataKinds.Email.CONTACT_ID,
            ContactsContract.CommonDataKinds.Identity.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Photo.PHOTO_URI,
            ContactsContract.Contacts.LOOKUP_KEY,
        )

        const val SORT_ORDER = ContactsContract.Contacts.DISPLAY_NAME +
            ", " + ContactsContract.CommonDataKinds.Email._ID
    }
}
