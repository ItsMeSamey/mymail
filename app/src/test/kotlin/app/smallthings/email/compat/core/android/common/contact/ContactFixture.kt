package app.smallthings.email.compat.core.android.common.contact

import android.Manifest
import android.net.Uri
import app.smallthings.email.core.common.mail.toEmailAddressOrThrow
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.test.verify.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows

const val CONTACT_ID = 123L
const val CONTACT_NAME = "user name"
const val CONTACT_LOOKUP_KEY = "0r1-4F314D4F2F294F29"
val CONTACT_EMAIL_ADDRESS = "user@example.com".toEmailAddressOrThrow()
val CONTACT_URI: Uri = Uri.parse("content://com.android.contacts/contacts/lookup/$CONTACT_LOOKUP_KEY/$CONTACT_ID")
val CONTACT_PHOTO_URI: Uri = Uri.parse("content://com.android.contacts/display_photo/$CONTACT_ID")

val CONTACT = Contact(
    id = CONTACT_ID,
    name = CONTACT_NAME,
    emailAddress = CONTACT_EMAIL_ADDRESS,
    uri = CONTACT_URI,
    photoUri = CONTACT_PHOTO_URI,
)

@RunWith(RobolectricTestRunner::class)
class AndroidContactPermissionResolverTest {
    private val application = RuntimeEnvironment.getApplication()
    private val testSubject = AndroidContactPermissionResolver(context = application)

    @Test
    fun `hasPermission() with contact permission`() {
        grantContactPermission()

        val result = testSubject.hasContactPermission()

        assertThat(result).isTrue()
    }

    @Test
    fun `hasPermission() without contact permission`() {
        denyContactPermission()

        val result = testSubject.hasContactPermission()

        assertThat(result).isFalse()
    }

    private fun grantContactPermission() {
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_CONTACTS)
    }

    private fun denyContactPermission() {
        Shadows.shadowOf(application).denyPermissions(Manifest.permission.READ_CONTACTS)
    }
}

internal class ContactKoinModuleKtTest {

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun `should have a valid di module`() {
        contactModule.verify()
    }
}

class TestContactPermissionResolver(hasPermission: Boolean) : ContactPermissionResolver {
    var hasContactPermission = hasPermission

    override fun hasContactPermission(): Boolean {
        return hasContactPermission
    }
}
