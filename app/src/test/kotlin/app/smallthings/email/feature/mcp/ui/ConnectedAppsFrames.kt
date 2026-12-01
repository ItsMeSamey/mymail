package app.smallthings.email.feature.mcp.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import java.io.File
import java.time.Duration
import org.robolectric.Shadows.shadowOf

/** Optional capture of the mounted synthetic native window in the focused UI tests. */
internal fun captureConnectedApps(name: String, view: View) {
    val directory = System.getenv("MAIL_CONNECTED_APPS_FRAMES") ?: return
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
    check(view.isShown && view.width > 0 && view.height > 0)
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    try {
        view.draw(Canvas(bitmap))
        val output = File(directory, "$name.png")
        output.parentFile?.mkdirs()
        output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally {
        bitmap.recycle()
    }
}
