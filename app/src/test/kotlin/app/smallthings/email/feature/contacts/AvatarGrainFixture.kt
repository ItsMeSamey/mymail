package app.smallthings.email.legacy.contacts

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import org.smallthingz.ui.NativeWindowBackdrop

/** Wait for publication of the full-period tile before comparing retained foreground pixels. */
internal fun prepareAvatarGrain() {
    NativeWindowBackdrop.releaseHiddenGrain()
    var published = false
    val surface = NativeWindowBackdrop.foreground(Color.GRAY, false)
    val callback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) { published = true }
        override fun scheduleDrawable(who: Drawable, what: Runnable, whenMillis: Long) = Unit
        override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
    }
    surface.setBounds(0, 0, 1, 1)
    surface.callback = callback
    val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    try {
        surface.draw(Canvas(bitmap))
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!published && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (!published) Thread.sleep(10)
        }
        check(published) { "Window paper did not publish its grain" }
    } finally {
        surface.callback = null
        bitmap.recycle()
    }
}
