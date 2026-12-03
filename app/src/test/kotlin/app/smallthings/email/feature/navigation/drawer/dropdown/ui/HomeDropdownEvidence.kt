package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.core.view.descendants
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

internal fun recordHomeDropdownFrame(view: View, name: String) {
    val configured = System.getProperty("emailGraphicsEvidenceDir") ?: return
    val directory = Paths.get(configured)
    require(directory.isAbsolute && Files.isDirectory(directory))
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    try {
        view.draw(Canvas(bitmap))
        Files.newOutputStream(directory.toRealPath().resolve("$name.png"), StandardOpenOption.CREATE_NEW).use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally {
        bitmap.recycle()
    }
}

internal fun ViewGroup.choiceFooterCommand(): View =
    (getChildAt(2) as ViewGroup).descendants.single { it.isClickable && !it.contentDescription.isNullOrEmpty() }
