package app.smallthings.email.legacy.contacts

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.widget.ImageView
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import app.smallthings.email.core.ui.theme.api.nativePalette
import androidx.annotation.WorkerThread
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.target.Target
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import smallthingz.ui.controls.ControlPalette
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.FutureTarget
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient

class ContactPictureLoader(
    private val context: Context,
    private val contactLetterBitmapCreator: ContactLetterBitmapCreator,
) {
    private val pictureSizeInPx: Int = PICTURE_SIZE.toDip(context)
    private val backgroundCacheId: String = with(contactLetterBitmapCreator.config) {
        if (hasDefaultBackgroundColor) defaultBackgroundColor.toString() else "*"
    }

    /** Creates a Glide model without querying contacts or decoding a bitmap on the calling thread. */
    fun contactImageModel(address: Address): ContactImage = createContactImage(address, contactLetterOnly = false)

    fun setContactPicture(avatar: NativeContactAvatarView, address: Address) {
        setNativeContactPicture(avatar, contactImageModel(address))
    }

    fun setReaderMonogram(avatar: NativeContactAvatarView, address: Address) {
        val background = contactLetterBitmapCreator.calcUnknownContactColor(address)
        val palette = avatar.context.nativePalette()
        val current = avatar.imageView.drawable as? ReaderMonogram
        if (current != null && current.address.address == address.address && current.address.personal == address.personal &&
            current.background == background && current.palette == palette) return
        val glyph = Bitmap.createBitmap(pictureSizeInPx, pictureSizeInPx, Bitmap.Config.ARGB_8888)
        contactLetterBitmapCreator.drawGlyph(glyph, pictureSizeInPx, address)
        val layers = arrayOf(
            smallthingz.ui.components.NativeForeground.foregroundBackground(palette, background),
            android.graphics.drawable.BitmapDrawable(avatar.resources, glyph),
        )
        avatar.setImageDrawable(ReaderMonogram(android.graphics.drawable.LayerDrawable(layers), address, background, palette))
    }

    fun setReaderContactPicture(avatar: NativeContactAvatarView, address: Address) {
        setContactPicture(avatar, address)
    }

    fun setContactPicture(avatar: NativeContactAvatarView, recipient: Recipient) {
        val uri = recipient.photoThumbnailUri
        if (uri != null) {
            setContactPicture(avatar.imageView, uri)
        } else {
            setNativeContactPicture(avatar, createContactImage(recipient.address, contactLetterOnly = true))
        }
    }

    private fun setNativeContactPicture(avatar: NativeContactAvatarView, model: ContactImage) {
        val imageView = avatar.imageView
        NativeContactAvatarRequestStyle.load(
            Glide.with(imageView.context), model, avatar.context.nativePalette(), imageView,
        )
    }

    fun setContactPicture(imageView: ImageView, address: Address) {
        Glide.with(imageView.context)
            .load(createContactImage(address, contactLetterOnly = false))
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .dontAnimate()
            .into(imageView)
    }

    fun setContactPicture(imageView: ImageView, recipient: Recipient) {
        val contactPictureUri = recipient.photoThumbnailUri
        if (contactPictureUri != null) {
            setContactPicture(imageView, contactPictureUri)
        } else {
            setFallbackPicture(imageView, recipient.address)
        }
    }

    private fun setContactPicture(imageView: ImageView, contactPictureUri: Uri) {
        Glide.with(imageView.context)
            .load(contactPictureUri)
            .placeholder(Icons.Outlined.AccountCircle)
            .error(Icons.Outlined.AccountCircle)
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .dontAnimate()
            .into(imageView)
    }

    private fun setFallbackPicture(imageView: ImageView, address: Address) {
        Glide.with(imageView.context)
            .load(createContactImage(address, contactLetterOnly = true))
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .dontAnimate()
            .into(imageView)
    }

    @WorkerThread
    fun getContactPicture(recipient: Recipient): Bitmap? {
        val contactPictureUri = recipient.photoThumbnailUri
        val address = recipient.address

        return if (contactPictureUri != null) {
            getContactPicture(contactPictureUri)
        } else {
            getFallbackPicture(address)
        }
    }

    private fun getContactPicture(contactPictureUri: Uri): Bitmap? {
        return Glide.with(context)
            .asBitmap()
            .load(contactPictureUri)
            .error(Icons.Outlined.AccountCircle)
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .dontAnimate()
            .submit(pictureSizeInPx, pictureSizeInPx)
            .getOrNull()
    }

    private fun getFallbackPicture(address: Address): Bitmap? {
        return Glide.with(context)
            .asBitmap()
            .load(createContactImage(address, contactLetterOnly = true))
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .dontAnimate()
            .submit(pictureSizeInPx, pictureSizeInPx)
            .getOrNull()
    }

    private fun createContactImage(address: Address, contactLetterOnly: Boolean): ContactImage {
        return ContactImage(
            contactLetterOnly = contactLetterOnly,
            backgroundCacheId = backgroundCacheId,
            contactLetterBitmapCreator = contactLetterBitmapCreator,
            address = address,
        )
    }

    private fun <T> FutureTarget<T>.getOrNull(): T? {
        return try {
            get()
        } catch (e: Exception) {
            null
        }
    }

    private fun Int.toDip(context: Context): Int = (this * context.resources.displayMetrics.density).toInt()

    companion object {
        /**
         * Resize the pictures to the following value (device-independent pixels).
         */
        private const val PICTURE_SIZE = 40
    }
}

private class ReaderMonogram(
    content: android.graphics.drawable.Drawable,
    val address: Address,
    val background: Int,
    val palette: ControlPalette,
) : NativeContactAvatarDrawable(content)

/** Reader and list contacts share a retained, photo-or-monogram Drawable request. */
internal object NativeContactAvatarRequestStyle : Avatar.ImageRequest.Style {
    override fun load(manager: RequestManager, model: Any, palette: ControlPalette, target: ImageView): Target<*> =
        manager.`as`(NativeContactAvatarDrawable::class.java)
            .load(model)
            .set(NativeContactAvatarDecoder.PALETTE, palette)
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .dontTransform()
            .dontAnimate()
            .into(target)
}
