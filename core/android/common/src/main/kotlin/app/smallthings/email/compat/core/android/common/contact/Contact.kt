package app.smallthings.email.compat.core.android.common.contact

import android.net.Uri
import app.smallthings.email.core.common.mail.EmailAddress

data class Contact(
    val id: Long,
    val name: String?,
    val emailAddress: EmailAddress,
    val uri: Uri,
    val photoUri: Uri?,
)
