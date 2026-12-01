package app.smallthings.email.feature.mail.message.list.ui.state

import android.widget.ImageView
import androidx.annotation.DrawableRes
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.target.Target
import smallthingz.ui.controls.ControlPalette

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
     * Represents an avatar that is an image loaded from a URL.
     *
     * @property url The URL of the image to display.
     */
    data class Image(val url: String) : Avatar

    /**
     * A model resolved by the registered asynchronous image loader.
     *
     * The UI does not resolve contacts or render fallback bitmaps on the binding thread.
     */
    data class ImageRequest(val model: Any, val style: Style? = null) : Avatar {
        /** Resolve generated fallback paint at the target's current window palette. */
        fun interface Style {
            fun load(manager: RequestManager, model: Any, palette: ControlPalette, target: ImageView): Target<*>
        }
    }

    /**
     * Represents an avatar that is a vector graphic.
     *
     * @property drawableRes The drawable resource to be displayed as the avatar.
     */
    data class Icon(@DrawableRes val drawableRes: Int) : Avatar
}
