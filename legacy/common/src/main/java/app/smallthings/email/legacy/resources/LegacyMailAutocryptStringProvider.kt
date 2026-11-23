package app.smallthings.email.legacy.resources

import android.content.Context
import app.smallthings.email.legacy.autocrypt.AutocryptStringProvider
import app.smallthings.email.legacy.ui.R

class LegacyMailAutocryptStringProvider(private val context: Context) : AutocryptStringProvider {
    override fun transferMessageSubject(): String = context.getString(R.string.ac_transfer_msg_subject)
    override fun transferMessageBody(): String = context.getString(R.string.ac_transfer_msg_body)
}
