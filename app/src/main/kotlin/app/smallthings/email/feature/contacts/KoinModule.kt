package app.smallthings.email.legacy.contacts

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import android.view.ContextThemeWrapper
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.legacy.mail.Address
import com.bumptech.glide.load.Option
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.ResourceDecoder
import com.bumptech.glide.load.engine.Resource
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapResource
import com.bumptech.glide.load.resource.bitmap.TransformationUtils
import kotlin.math.max
import org.koin.dsl.module
import org.smallthingz.ui.NativeWindowBackdrop

val contactsModule = module {
    single { ContactLetterExtractor() }
    factory {
        val context = ContextThemeWrapper(get<Context>(), get<ThemeManager>().appThemeResourceId)
        ContactLetterBitmapCreator(letterExtractor = get(), context = context)
    }
    factory { ContactPhotoLoader(contentResolver = get(), contactRepository = get()) }
    factory { ContactPictureLoader(context = get(), contactLetterBitmapCreator = get()) }
    factory { ContactImageBitmapDecoderFactory(contactPhotoLoader = get()) }
}

/**
 * Contains all information necessary for [ContactImageBitmapDecoder] to load the contact picture in the desired format.
 */
class ContactImage(
    val contactLetterOnly: Boolean,
    val contactLetterBitmapCreator: ContactLetterBitmapCreator,
    val address: Address,
) {
    private val contactLetterSignature = contactLetterBitmapCreator.signatureOf(address)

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

/**
 * [ResourceDecoder] implementation that takes a [ContactImage] and fetches the corresponding contact photo using
 * [ContactPhotoLoader] or generates a fallback image using [ContactLetterBitmapCreator].
 */
internal class ContactImageBitmapDecoder(
    private val contactPhotoLoader: ContactPhotoLoader,
    private val bitmapPool: BitmapPool,
) : ResourceDecoder<ContactImage, Bitmap> {

    override fun decode(contactImage: ContactImage, width: Int, height: Int, options: Options): Resource<Bitmap>? {
        val size = max(width, height)

        val bitmap = loadContactPhoto(contactImage) ?: createContactLetterBitmap(contactImage, size)

        return BitmapResource.obtain(bitmap, bitmapPool)
    }

    private fun loadContactPhoto(contactImage: ContactImage): Bitmap? {
        if (contactImage.contactLetterOnly) return null

        return contactPhotoLoader.loadContactPhoto(contactImage.address.address)
    }

    private fun createContactLetterBitmap(contactImage: ContactImage, size: Int): Bitmap {
        val bitmap = bitmapPool.getDirty(size, size, Bitmap.Config.ARGB_8888)
        return contactImage.contactLetterBitmapCreator.drawBitmap(bitmap, size, contactImage.address)
    }

    override fun handles(source: ContactImage, options: Options) = true
}

internal class ContactImageBitmapDecoderFactory(private val contactPhotoLoader: ContactPhotoLoader) {
    fun createNative(resources: Resources, bitmapPool: BitmapPool): NativeContactAvatarDecoder =
        NativeContactAvatarDecoder(resources, contactPhotoLoader, bitmapPool)

    fun create(bitmapPool: BitmapPool): ContactImageBitmapDecoder {
        return ContactImageBitmapDecoder(contactPhotoLoader, bitmapPool)
    }
}

class ContactLetterExtractor {
    fun extractContactLetter(address: Address): String {
        val displayName = address.personal ?: address.address

        val matchResult = EXTRACT_LETTER_PATTERN.find(displayName)
        return matchResult?.value?.uppercase() ?: FALLBACK_CONTACT_LETTER
    }

    companion object {
        private val EXTRACT_LETTER_PATTERN = Regex("\\p{L}\\p{M}*")
        private const val FALLBACK_CONTACT_LETTER = "?"
    }
}

/** Typed Glide output used by the reader. The existing native view clips its contents. */
internal open class NativeContactAvatarDrawable(drawable: Drawable) : DrawableWrapper(drawable)

internal class NativeContactAvatarDecoder(
    private val resources: Resources,
    private val contactPhotoLoader: ContactPhotoLoader,
    private val bitmapPool: BitmapPool,
) : ResourceDecoder<ContactImage, NativeContactAvatarDrawable> {
    override fun handles(source: ContactImage, options: Options): Boolean = options.get(DARK) != null

    override fun decode(
        source: ContactImage,
        width: Int,
        height: Int,
        options: Options,
    ): Resource<NativeContactAvatarDrawable> {
        val dark = checkNotNull(options.get(DARK))
        val photo = if (source.contactLetterOnly) null else contactPhotoLoader.loadContactPhoto(source.address.address)
        val background = if (photo == null) source.contactLetterBitmapCreator.calcUnknownContactColor(source.address) else null
        val bitmap = if (photo != null) {
            val cropped = TransformationUtils.centerCrop(bitmapPool, photo, width, height)
            if (cropped !== photo) bitmapPool.put(photo)
            cropped
        } else {
            val size = maxOf(width, height)
            val glyph = bitmapPool.getDirty(size, size, Bitmap.Config.ARGB_8888)
            // Pooled ARGB bitmaps may retain the opaque flag of their previous owner.
            glyph.setHasAlpha(true)
            source.contactLetterBitmapCreator.drawGlyph(glyph, size, source.address)
        }
        return AvatarResource(resources, BitmapResource.obtain(bitmap, bitmapPool)!!, dark, background)
    }

    companion object {
        val DARK: Option<Boolean> = Option.memory("app.smallthings.email.reader.contact-avatar-dark")
    }
}

private class AvatarResource(
    private val resources: Resources,
    private val bitmap: BitmapResource,
    private val dark: Boolean,
    private val background: Int?,
) : Resource<NativeContactAvatarDrawable> {
    override fun getResourceClass(): Class<NativeContactAvatarDrawable> = NativeContactAvatarDrawable::class.java
    override fun getSize(): Int = bitmap.size
    override fun recycle() = bitmap.recycle()

    override fun get(): NativeContactAvatarDrawable {
        // Each target needs its own Drawable callbacks. The payload bitmap is still pooled by Glide.
        val image = BitmapDrawable(resources, bitmap.get())
        val drawable = if (background == null) image
            else LayerDrawable(arrayOf(NativeWindowBackdrop.foreground(background, dark), image))
        return NativeContactAvatarDrawable(drawable)
    }
}
