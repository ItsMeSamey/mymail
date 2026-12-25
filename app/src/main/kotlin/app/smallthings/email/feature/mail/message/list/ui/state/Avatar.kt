package app.smallthings.email.feature.mail.message.list.ui.state

import android.widget.ImageView
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.target.Target

/**
 * Represents the different types of avatars that can be displayed for a message sender.
 */
sealed interface Avatar {
    /**
     * Represents a text-based avatar, typically composed of the sender's initials.
     *
     * @param value The string to be displayed in the monogram, e.g., "JO" for "John Doe".
     */
    data class Monogram(val value: String) : Avatar

    /**
     * A model resolved by the registered asynchronous image loader.
     *
     * The UI does not resolve contacts or render fallback bitmaps on the binding thread.
     */
    data class ImageRequest(val model: Any, val style: Style? = null) : Avatar {
        /** Resolve generated fallback paint at the target's current window palette. */
        fun interface Style {
            fun load(manager: RequestManager, model: Any, dark: Boolean, target: ImageView): Target<*>
        }
    }

    /**
     * Represents an avatar that is a vector graphic.
     *
     * @property drawableRes The drawable resource to be displayed as the avatar.
     */
    data class Icon(@DrawableRes val drawableRes: Int) : Avatar
}

/** Platform text and image payload; the Rust row projection owns presentation roles. */
data class MessageItemUi(
    val sender: CharSequence,
    val subject: String,
    val excerpt: String,
    val formattedReceivedAt: String,
    val threadCount: Int = 0,
    val avatar: Avatar? = null,
    @ColorInt val contactColor: Int? = null,
)
