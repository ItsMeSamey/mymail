package app.smallthings.email.legacy.contacts

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.legacy.logging.Log

private const val TAG = "ContactPhotoLoader"

internal class ContactPhotoLoader(
    private val contentResolver: ContentResolver,
    private val contactRepository: ContactRepository,
) {
    fun loadContactPhoto(emailAddress: String): Bitmap? {
        val photoUri = contactRepository.getPhotoUri(emailAddress = emailAddress) ?: return null
        return try {
            contentResolver.openInputStream(photoUri).use { inputStream ->
                BitmapFactory.decodeStream(inputStream)
            }
        } catch (_: Exception) {
            Log.e(TAG, "Could not load contact photo")
            null
        }
    }
}
