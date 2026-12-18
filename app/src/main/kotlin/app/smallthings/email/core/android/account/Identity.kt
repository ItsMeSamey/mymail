package app.smallthings.email.core.android.account

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class Identity(
    val description: String? = null,
    val name: String? = null,
    val email: String? = null,
    val signature: String? = null,
    val signatureUse: Boolean = false,
    val signatureIsHtml: Boolean = false,
    val replyTo: String? = null,
) : Parcelable {
    // Display only: selection and persisted identity keep the original address.
    val senderAddressLabel: String get() = email.orEmpty().trim()
}
