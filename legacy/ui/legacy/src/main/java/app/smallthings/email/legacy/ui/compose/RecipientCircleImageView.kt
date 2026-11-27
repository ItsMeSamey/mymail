package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.util.AttributeSet
import app.smallthings.email.legacy.view.RecipientSelectView
import app.smallthings.email.legacy.ui.NativeContactAvatarView

/**
 * Custom [NativeContactAvatarView] used in recipient chip layout to allow us to invalidate the [RecipientSelectView].
 */
class RecipientCircleImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : NativeContactAvatarView(context, attrs, defStyleAttr) {
    var onSetImageDrawableListener: OnSetImageDrawableListener? = null
    var detachedAvatarInvalidation: Runnable? = null

    override fun onDetachedAvatarDrawableInvalidated() {
        detachedAvatarInvalidation?.run()
    }

    override fun onImageDrawableChanged() {
        super.onImageDrawableChanged()
        onSetImageDrawableListener?.onSetImageDrawable()
    }
}

interface OnSetImageDrawableListener {
    fun onSetImageDrawable()
}
