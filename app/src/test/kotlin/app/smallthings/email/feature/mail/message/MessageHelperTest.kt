package app.smallthings.email.legacy.helper

import android.graphics.Color
import app.smallthings.email.compat.core.android.common.contact.Contact
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.TestCoreResourceProvider
import app.smallthings.email.legacy.helper.MessageHelper.Companion.toFriendly
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.mail.toEmailAddressOrThrow
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class MessageHelperTest : RobolectricTest() {

    private val contactRepository: ContactRepository = mock()
    private val messageListPreferencesManager: MessageListPreferencesManager = mock()
    private val resourceProvider: CoreResourceProvider = TestCoreResourceProvider()
    private val messageHelper: MessageHelper =
        MessageHelper(resourceProvider, contactRepository, messageListPreferencesManager)

    @Before
    fun setUp() {
        val messageListSettings = DisplayMessageListSettings(
            isShowCorrespondentNames = true,
        )

        whenever(messageListPreferencesManager.getConfig()).thenReturn(messageListSettings)
    }

    @Test
    fun testToFriendlyShowsPersonalPartIfItExists() {
        val address = Address("test@testor.com", "Tim Testor")
        assertThat(
            toFriendly(
                address,
                messageListPreferencesManager.getConfig().isShowCorrespondentNames,
                contactRepository,
            ),
        ).isEqualTo("Tim Testor")
    }

    @Test
    fun testToFriendlyShowsEmailPartIfNoPersonalPartExists() {
        val address = Address("test@testor.com")
        assertThat(
            toFriendly(
                address,
                messageListPreferencesManager.getConfig().isShowCorrespondentNames,
                contactRepository,
            ),
        ).isEqualTo("test@testor.com")
    }

    @Test
    fun testToFriendlyArray() {
        val address1 = Address("test@testor.com", "Tim Testor")
        val address2 = Address("foo@bar.com", "Foo Bar")
        val addresses = arrayOf(address1, address2)
        assertThat(
            toFriendly(
                addresses,
                messageListPreferencesManager.getConfig().isShowCorrespondentNames,
                contactRepository,
            ).toString(),
        ).isEqualTo("Tim Testor,Foo Bar")
    }

    @Test
    fun testToFriendlyWithContactLookup() {
        val address = Address(EMAIL_ADDRESS.address)
        setupContactRepositoryWithFakeContact(EMAIL_ADDRESS)

        assertThat(
            toFriendly(
                address,
                messageListPreferencesManager.getConfig().isShowCorrespondentNames,
                contactRepository,
            ),
        ).isEqualTo("Tim Testor")
    }

    @Test
    fun testResolvedContactUsesThemeEvenWithCustomBackupColor() {
        val address = Address(EMAIL_ADDRESS.address)
        setupContactRepositoryWithFakeContact(EMAIL_ADDRESS)

        whenever(messageListPreferencesManager.getConfig()).thenReturn(
            DisplayMessageListSettings(
                isShowCorrespondentNames = true,
                isShowContactName = true,
                contactNameColor = Color.RED,
            ),
        )
        val friendly = messageHelper.getSenderDisplayName(address)
        assertThat(friendly).isInstanceOf<String>()
        assertThat(friendly.toString()).isEqualTo("Tim Testor")
    }

    @Test
    fun testToFriendlyWithoutCorrespondentNames() {
        val address = Address(EMAIL_ADDRESS.address, "Tim Testor")
        setupContactRepositoryWithFakeContact(EMAIL_ADDRESS)

        val friendly = toFriendly(
            address = address,
            contactRepository = contactRepository,
            isShowCorrespondentNames = false,
        )
        assertThat(friendly).isEqualTo("test@testor.com")
    }

    @Test
    fun toFriendly_spoofPreventionOverridesPersonal() {
        val address = Address("test@testor.com", "potus@whitehouse.gov")
        val friendly =
            toFriendly(
                address,
                messageListPreferencesManager.getConfig().isShowCorrespondentNames,
                contactRepository,
            )
        assertThat(friendly).isEqualTo("test@testor.com")
    }

    @Test
    fun toFriendly_atPrecededByOpeningParenthesisShouldNotTriggerSpoofPrevention() {
        val address = Address("gitlab@gitlab.example", "username (@username)")
        val friendly =
            toFriendly(
                address,
                messageListPreferencesManager.getConfig().isShowCorrespondentNames,
                contactRepository,
            )
        assertThat(friendly).isEqualTo("username (@username)")
    }

    @Test
    fun toFriendly_nameStartingWithAtShouldNotTriggerSpoofPrevention() {
        val address = Address("address@domain.example", "@username")
        val friendly =
            toFriendly(
                address,
                messageListPreferencesManager.getConfig().isShowCorrespondentNames,
                contactRepository,
            )
        assertThat(friendly).isEqualTo("@username")
    }

    @Test
    fun toFriendly_spoofPreventionDoesntOverrideContact() {
        val address = Address(EMAIL_ADDRESS.address, "Tim Testor")
        setupContactRepositoryWithSpoofContact(EMAIL_ADDRESS)

        val friendly = toFriendly(
            address = address,
            contactRepository = contactRepository,
            isShowCorrespondentNames = true,
        )
        assertThat(friendly).isEqualTo("Tim@Testor")
    }

    @Test
    fun `reader sender fallback skips contact lookup and still rejects spoof display names`() {
        whenever(messageListPreferencesManager.getConfig()).thenReturn(
            DisplayMessageListSettings(isShowCorrespondentNames = true, isShowContactName = true),
        )
        val sender = Address("actual@sender.example", "someone@else.example")

        val displayName = messageHelper.getSenderDisplayName(sender, lookupContact = false)

        assertThat(displayName).isEqualTo("actual@sender.example")
        verifyNoInteractions(contactRepository)
    }

    @Test
    fun testGetSenderDisplayNameWithShowContactNameShouldReturnCorrectOutput() {
        val address1 = Address("test@testor.com", "Tim Testor")
        val address2 = Address("foo@bar.com", "Foo Bar")
        val addresses = arrayOf(address1, address2)
        setupContactRepositoryWithFakeContact(EMAIL_ADDRESS)
        val displayName = messageHelper.getRecipientDisplayNames(addresses)
        assertThat(displayName.toString()).isEqualTo("To: Tim Testor,Foo Bar")
    }

    @Test
    fun testGetSenderDisplayNameWithoutShowContactNameShouldReturnCorrectOutput() {
        val address1 = Address("test@testor.com")
        val address2 = Address("foo@bar.com")
        val addresses = arrayOf(address1, address2)

        val displayName = messageHelper.getRecipientDisplayNames(addresses)
        assertThat(displayName.toString()).isEqualTo("To: test@testor.com,foo@bar.com")
    }

    @Test
    fun testGetSenderDisplayNameWithoutInputReturnCorrectOutput() {
        val displayName =
            messageHelper.getRecipientDisplayNames(null)
        assertThat(displayName.toString()).isEqualTo(resourceProvider.contactUnknownRecipient())
    }

    private fun setupContactRepositoryWithFakeContact(emailAddress: EmailAddress) {
        contactRepository.stub {
            on { getContactFor(emailAddress) } doReturn
                Contact(
                    id = 1L,
                    name = "Tim Testor",
                    emailAddress = emailAddress,
                    uri = mock(),
                    photoUri = null,
                )
        }
    }

    private fun setupContactRepositoryWithSpoofContact(emailAddress: EmailAddress) {
        contactRepository.stub {
            on { getContactFor(emailAddress) } doReturn
                Contact(
                    id = 1L,
                    name = "Tim@Testor",
                    emailAddress = emailAddress,
                    uri = mock(),
                    photoUri = null,
                )
        }
    }

    private companion object {
        val EMAIL_ADDRESS = "test@testor.com".toEmailAddressOrThrow()
    }
}
