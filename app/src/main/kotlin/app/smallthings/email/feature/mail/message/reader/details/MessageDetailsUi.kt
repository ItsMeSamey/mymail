package app.smallthings.email.legacy.ui.messagedetails

import android.net.Uri
import app.smallthings.email.legacy.mailstore.MessageDate
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.view.MessageCryptoDisplayStatus
import app.smallthings.email.feature.mail.folder.FolderType

data class MessageDetailsUi(
    val date: MessageDate,
    val cryptoDetails: CryptoDetails?,
    val from: List<Participant>,
    val sender: List<Participant>,
    val replyTo: List<Participant>,
    val to: List<Participant>,
    val cc: List<Participant>,
    val bcc: List<Participant>,
    val folder: FolderInfoUi?,
)

data class CryptoDetails(
    val cryptoStatus: MessageCryptoDisplayStatus,
    val isClickable: Boolean,
)

data class Participant(
    val displayName: CharSequence?,
    val emailAddress: String,
    val contactLookupUri: Uri?,
) {
    val isInContacts: Boolean
        get() = contactLookupUri != null

    val address: Address
        get() = Address(emailAddress, displayName?.toString())
}

data class FolderInfoUi(
    val displayName: String,
    val type: FolderType,
)
