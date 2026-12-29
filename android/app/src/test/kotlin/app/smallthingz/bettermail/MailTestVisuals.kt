package app.smallthingz.bettermail

import android.view.ViewGroup

/** Optional snapshots use only the synthetic mail and accounts mounted by these tests. */
internal fun captureMailScreen(owner: MainActivity, name: String) {
    val out = System.getenv("BETTERMAIL_UI_RECORD") ?: return
    val view = owner.findViewById<ViewGroup>(android.R.id.content)
    val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
    try {
        view.draw(android.graphics.Canvas(bitmap))
        java.io.File(out, "$name.png").outputStream().use {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally { bitmap.recycle() }
}
