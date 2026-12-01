package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.android.R

import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.widget.RemoteViews
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeUiAppearance

/** The original widget has a light body and no appearance preference. The library owns all roles. */
internal fun Context.messageListWidgetPalette(): NativeColorScheme =
    NativeUiAppearance.Default.resolveColorScheme(this, darkTheme = false)

internal fun RemoteViews.bindMessageListWidgetHeader(colors: NativeColorScheme) {
    setInt(R.id.message_list_widget_root, "setBackgroundColor", colors.surface)
    setInt(R.id.top_controls, "setBackgroundColor", colors.surfaceContainerHighest)
    setInt(R.id.listView, "setBackgroundColor", colors.surface)
    setTextColor(R.id.folder, colors.onSurface)
    setInt(R.id.new_message, "setColorFilter", colors.onSurface)
}

internal fun RemoteViews.bindMessageListWidgetRow(colors: NativeColorScheme, isRead: Boolean) {
    val ink = if (isRead) colors.onSurfaceVariant else colors.onSurface
    setInt(R.id.message_list_widget_separator, "setBackgroundColor", colors.outlineVariant)
    for (id in intArrayOf(R.id.sender, R.id.mail_subject, R.id.mail_date, R.id.mail_preview)) {
        setTextColor(id, ink)
    }
    setInt(R.id.attachment, "setColorFilter", ink)
    setTextColor(R.id.thread_count, colors.onPrimaryContainer)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setColorStateList(R.id.thread_count, "setBackgroundTintList", ColorStateList.valueOf(colors.primaryContainer))
    }
    // API 28–30 uses the existing common Light theme's proven native fallback role in XML.
    // accountColor is data, not theme chrome; the caller retains its separate stripe binding.
}
