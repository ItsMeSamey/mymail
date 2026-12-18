package app.smallthings.email.legacy.contacts

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import com.bumptech.glide.load.Option
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.ResourceDecoder
import com.bumptech.glide.load.engine.Resource
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapResource
import com.bumptech.glide.load.resource.bitmap.TransformationUtils
import org.smallthingz.ui.NativeWindowBackdrop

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
