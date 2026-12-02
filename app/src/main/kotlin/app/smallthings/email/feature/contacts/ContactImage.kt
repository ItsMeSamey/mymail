package app.smallthings.email.legacy.contacts

import com.bumptech.glide.load.Key
import app.smallthings.email.legacy.mail.Address
import java.security.MessageDigest

/**
 * Contains all information necessary for [ContactImageBitmapDecoder] to load the contact picture in the desired format.
 */
class ContactImage(
    val contactLetterOnly: Boolean,
    val contactLetterBitmapCreator: ContactLetterBitmapCreator,
    val address: Address,
) : Key {
    private val contactLetterSignature = contactLetterBitmapCreator.signatureOf(address)

    override fun updateDiskCacheKey(messageDigest: MessageDigest) {
        messageDigest.update(toString().toByteArray(Key.CHARSET))
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as ContactImage

        if (contactLetterOnly != other.contactLetterOnly) return false
        if (address != other.address) return false
        if (contactLetterSignature != other.contactLetterSignature) return false

        return true
    }

    override fun hashCode(): Int {
        var result = contactLetterOnly.hashCode()
        result = 31 * result + address.hashCode()
        result = 31 * result + contactLetterSignature.hashCode()
        return result
    }

    override fun toString(): String {
        return "ContactImage(" +
            "contactLetterOnly=$contactLetterOnly, " +
            "address=$address, " +
            "contactLetterSignature='$contactLetterSignature'" +
            ")"
    }
}
