package app.smallthings.email.legacy.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.widget.FrameLayout
import android.widget.ImageView
import app.smallthings.email.legacy.contacts.NativeContactAvatarDrawable
import com.bumptech.glide.Glide
import smallthingz.ui.components.NativeRoundedClipLayout

/**
 * Contact photo payload hosted by the native library's circular clipping surface.
 * The inner ImageView is retained as Glide's target; it owns no avatar shape or interaction.
 */
open class NativeContactAvatarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {
    private val surface = NativeRoundedClipLayout(context, radiusPx = null, softwareClip = true)

    // Glide bitmap payload; the native surface owns clipping and host XML binding.
    @SuppressLint("AppCompatCustomView")
    val imageView: ImageView = object : ImageView(context) {
        override fun setImageDrawable(drawable: Drawable?) {
            super.setImageDrawable(drawable)
            onImageDrawableChanged()
        }

        override fun invalidateDrawable(who: Drawable) {
            super.invalidateDrawable(who)
            if (who is NativeContactAvatarDrawable && who === drawable && !isAttachedToWindow) {
                onDetachedAvatarDrawableInvalidated()
            }
        }
    }.apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isDuplicateParentStateEnabled = true
    }

    init {
        surface.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        surface.isDuplicateParentStateEnabled = true
        surface.addView(imageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Read only the photo source. Host padding, background, identity and interaction stay on this view.
        val source = context.obtainStyledAttributes(attrs, intArrayOf(android.R.attr.src), defStyleAttr, 0)
        try {
            if (source.hasValue(0)) imageView.setImageDrawable(source.getDrawable(0))
        } finally {
            source.recycle()
        }
    }

    override fun getAccessibilityClassName(): CharSequence = ImageView::class.java.name

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val availableWidth = (right - left - paddingLeft - paddingRight).coerceAtLeast(0)
        val availableHeight = (bottom - top - paddingTop - paddingBottom).coerceAtLeast(0)
        val diameter = minOf(availableWidth, availableHeight)
        val x = paddingLeft + (availableWidth - diameter) / 2
        val y = paddingTop + (availableHeight - diameter) / 2
        // RecipientTokenLayout directly lays out detached token avatars without measuring them.
        // Measure the retained native surface here so Glide's target receives its actual square size.
        val spec = MeasureSpec.makeMeasureSpec(diameter, MeasureSpec.EXACTLY)
        surface.measure(spec, spec)
        surface.layout(x, y, x + diameter, y + diameter)
    }

    fun setImageDrawable(drawable: Drawable?) {
        clearImageRequest()
        imageView.setImageDrawable(drawable)
    }

    fun setImageResource(resourceId: Int) {
        clearImageRequest()
        imageView.setImageResource(resourceId)
    }

    fun setImageBitmap(bitmap: Bitmap?) {
        clearImageRequest()
        imageView.setImageBitmap(bitmap)
    }

    private fun clearImageRequest() {
        // Cancel a recycled row's previous request before a synchronous placeholder is assigned.
        Glide.with(context.applicationContext).clear(imageView)
    }

    protected open fun onImageDrawableChanged() = Unit

    protected open fun onDetachedAvatarDrawableInvalidated() = Unit

    /** Detached recipient token spans have no window traversal to deliver Glide's size callback. */
    fun dispatchImagePreDraw() {
        imageView.viewTreeObserver.dispatchOnPreDraw()
    }
}
