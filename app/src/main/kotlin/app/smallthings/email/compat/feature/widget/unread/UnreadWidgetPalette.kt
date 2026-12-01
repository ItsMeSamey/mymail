package app.smallthings.email.compat.feature.widget.unread

import app.smallthings.email.android.R

import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.widget.RemoteViews
import smallthingz.ui.components.NativeUiAppearance

/** Keep the established light-on-transparent launcher label, artwork and red badge semantics. */
internal fun RemoteViews.bindUnreadWidgetPalette(context: Context) {
    val colors = NativeUiAppearance.Default.resolveColorScheme(context, darkTheme = true)
    setTextColor(R.id.title, colors.onSurface)
    setTextColor(R.id.unread_count, colors.onError)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setColorStateList(R.id.unread_count, "setBackgroundTintList", ColorStateList.valueOf(colors.error))
    }
    // Earlier Android releases inherit exact common Dark fallback roles from the root XML theme.
    // Transparent background, title shadow and stateful app-icon artwork remain unchanged.
}
