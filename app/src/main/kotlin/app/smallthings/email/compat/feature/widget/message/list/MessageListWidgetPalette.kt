package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.android.R

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Build
import android.widget.RemoteViews
import org.smallthingz.ui.NativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette

/** Project the system color mode into launcher-owned views through the shared palette. */
internal fun Context.messageListWidgetPalette(): NativeSemanticPalette =
    nativeSemanticPalette(
        dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES,
    )

internal fun RemoteViews.bindMessageListWidgetHeader(colors: NativeSemanticPalette) {
    setInt(R.id.message_list_widget_root, "setBackgroundColor", colors.surface)
    setInt(R.id.top_controls, "setBackgroundColor", colors.surfaceContainerHighest)
    setInt(R.id.listView, "setBackgroundColor", colors.surface)
    setInt(R.id.message_list_widget_empty, "setBackgroundColor", colors.surface)
    setTextColor(R.id.folder, colors.onSurface)
    setInt(R.id.new_message, "setColorFilter", colors.onSurface)
}

internal fun RemoteViews.bindMessageListWidgetRow(colors: NativeSemanticPalette, row: WidgetRowPresentation) {
    val ink = if (row.bold) colors.onSurface else colors.onSurfaceVariant
    setInt(R.id.message_list_widget_separator, "setBackgroundColor", colors.outlineVariant)
    for (id in intArrayOf(R.id.sender, R.id.mail_subject, R.id.mail_date, R.id.mail_preview)) {
        setTextColor(id, ink)
    }
    setInt(R.id.attachment, "setColorFilter", ink)
    setTextColor(R.id.thread_count, colors.onPrimaryContainer)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setColorStateList(R.id.thread_count, "setBackgroundTintList", ColorStateList.valueOf(colors.primaryContainer))
    }
    // API 28–30 uses the matching DayNight fallback role in XML.
    // accountColor is data, not theme chrome; the caller retains its separate stripe binding.
}
