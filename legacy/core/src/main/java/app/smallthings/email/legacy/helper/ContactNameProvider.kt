package app.smallthings.email.legacy.helper

import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.core.common.mail.toEmailAddressOrNull

interface ContactNameProvider {
    fun getNameForAddress(address: String): String?
}

class RealContactNameProvider(
    private val contactRepository: ContactRepository,
) : ContactNameProvider {
    override fun getNameForAddress(address: String): String? {
        return address.toEmailAddressOrNull()?.let { emailAddress ->
            contactRepository.getContactFor(emailAddress)?.name
        }
    }
}
