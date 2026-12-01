package app.smallthings.email.feature.widget.message.list

import app.smallthings.email.android.R

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Build
import android.widget.RemoteViews
import smallthingz.ui.components.NativeUiAppearance

/** Projects library-owned colors into the launcher-owned RemoteViews hierarchy. */
internal class MessageListWidgetPalette(context: Context) {
    // This widget has no independent theme preference. Keep its existing resource-configuration mode.
    private val colors = NativeUiAppearance.Default.resolveColorScheme(
        context,
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES,
    )

    fun bindWidget(views: RemoteViews) = with(views) {
        setInt(R.id.native_message_widget_surface, "setBackgroundColor", colors.surface)
        setInt(R.id.native_message_widget_header, "setBackgroundColor", colors.primaryContainer)
        setTextColor(R.id.native_message_widget_title, colors.onPrimaryContainer)
        setInt(R.id.native_message_widget_compose, "setColorFilter", colors.onPrimaryContainer)
        setInt(R.id.native_message_widget_list, "setBackgroundColor", colors.surface)
        setInt(R.id.native_message_widget_empty, "setBackgroundColor", colors.surface)
        setTextColor(R.id.native_message_widget_empty, colors.onSurfaceVariant)
    }

    fun bindItem(views: RemoteViews) = with(views) {
        // Keep the row transparent so the launcher list selector remains visible.
        setInt(R.id.native_message_widget_separator, "setBackgroundColor", colors.outlineVariant)
        setTextColor(R.id.native_message_widget_subject, colors.onSurface)
        setTextColor(R.id.native_message_widget_sender, colors.onSurface)
        setTextColor(R.id.native_message_widget_date, colors.onSurfaceVariant)
        setTextColor(R.id.native_message_widget_preview, colors.onSurfaceVariant)
        setTextColor(R.id.native_message_widget_thread_count, colors.onPrimaryContainer)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setColorStateList(
                R.id.native_message_widget_thread_count,
                "setBackgroundTintList",
                ColorStateList.valueOf(colors.primaryContainer),
            )
        }
        // Before API 31, the explicitly themed XML resolves the shared native fallback role.
    }

    fun bindLoading(views: RemoteViews) = with(views) {
        setInt(R.id.native_message_widget_loading_surface, "setBackgroundColor", colors.surface)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setColorStateList(
                R.id.native_message_widget_progress,
                "setIndeterminateTintList",
                ColorStateList.valueOf(colors.primary),
            )
        }
        // Before API 31, the explicitly themed XML resolves the shared native fallback role.
    }
}
