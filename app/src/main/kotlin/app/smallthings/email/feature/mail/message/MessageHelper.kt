package app.smallthings.email.legacy.helper

import android.text.SpannableStringBuilder
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.mail.Address
import java.util.regex.Pattern
import app.smallthings.email.core.common.mail.toEmailAddressOrNull
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager

class MessageHelper(
    private val resourceProvider: CoreResourceProvider,
    private val contactRepository: ContactRepository,
    private val messageListPreferencesManager: MessageListPreferencesManager,
) {
    @JvmOverloads
    fun getSenderDisplayName(address: Address?, lookupContact: Boolean = true): CharSequence {
        if (address == null) {
            return resourceProvider.contactUnknownSender()
        }
        val preferences = messageListPreferencesManager.getConfig()
        val repository = if (lookupContact && preferences.isShowContactName) {
            contactRepository
        } else {
            null
        }
        return toFriendly(address, preferences.isShowCorrespondentNames, repository)
    }

    fun getRecipientDisplayNames(addresses: Array<Address>?): CharSequence {
        if (addresses == null || addresses.isEmpty()) {
            return resourceProvider.contactUnknownRecipient()
        }
        val preferences = messageListPreferencesManager.getConfig()
        val repository = if (preferences.isShowContactName) contactRepository else null
        val recipients = toFriendly(addresses, preferences.isShowCorrespondentNames, repository)
        return SpannableStringBuilder(resourceProvider.contactDisplayNamePrefix()).append(' ').append(recipients)
    }

    companion object {
        /**
         * If the number of addresses exceeds this value the addresses aren't
         * resolved to the names of Android contacts.
         *
         * TODO: This number was chosen arbitrarily and should be determined by performance tests.
         *
         * @see .toFriendly
         */
        private const val TOO_MANY_ADDRESSES = 50
        private val SPOOF_ADDRESS_PATTERN = Pattern.compile("[^(]@")

        fun toFriendly(
            addresses: Array<Address>?,
            isShowCorrespondentNames: Boolean,
            contactRepository: ContactRepository?,
        ): CharSequence? {
            var repository = contactRepository
            if (addresses == null) {
                return null
            }
            if (addresses.size >= TOO_MANY_ADDRESSES) {
                // Don't look up contacts if the number of addresses is very high.
                repository = null
            }
            val stringBuilder = SpannableStringBuilder()
            for (i in addresses.indices) {
                stringBuilder.append(toFriendly(addresses[i], isShowCorrespondentNames, repository))
                if (i < addresses.size - 1) {
                    stringBuilder.append(',')
                }
            }
            return stringBuilder
        }

        fun toFriendly(
            address: Address,
            isShowCorrespondentNames: Boolean,
            contactRepository: ContactRepository?,
        ): String {
            if (!isShowCorrespondentNames) {
                return address.address
            }
            contactRepository?.getContactName(address)?.let { return it }
            val personal = address.personal
            return if (!personal.isNullOrEmpty() && !isSpoofAddress(personal)) {
                personal
            } else {
                address.address
            }
        }

        private fun ContactRepository.getContactName(address: Address): String? {
            return address.address.toEmailAddressOrNull()?.let { emailAddress ->
                getContactFor(emailAddress)?.name
            }
        }

        private fun isSpoofAddress(displayName: String): Boolean {
            return displayName.contains("@") && SPOOF_ADDRESS_PATTERN.matcher(displayName).find()
        }
    }
}
