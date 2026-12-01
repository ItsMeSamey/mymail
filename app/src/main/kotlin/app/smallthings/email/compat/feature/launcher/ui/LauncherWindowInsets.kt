package app.smallthings.email.compat.feature.launcher.ui

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.view.updatePadding
import kotlin.math.max

/** The activity root owns insets; nested destinations render inside this safe content area. */
internal fun View.installLauncherInsets() {
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, windowInsets ->
        val system = windowInsets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val keyboard = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
        view.updatePadding(
            left = system.left,
            top = system.top,
            right = system.right,
            bottom = max(system.bottom, keyboard.bottom),
        )
        WindowInsetsCompat.CONSUMED
    }
    doOnAttach { ViewCompat.requestApplyInsets(it) }
}
