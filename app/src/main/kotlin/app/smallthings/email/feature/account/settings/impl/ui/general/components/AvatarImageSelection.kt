package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.android.R
import org.smallthingz.ui.MaterialActionButton

internal fun AvatarImageSelection(context: Context, onSelectImageClick: () -> Unit): View =
    NativeAvatarImageSelection(context).apply { bind(onSelectImageClick) }

internal fun bindAvatarImageSelection(
    existingView: View,
    context: Context,
    onSelectImageClick: () -> Unit,
): Boolean {
    val selection = existingView as? NativeAvatarImageSelection ?: return false
    if (selection.context !== context) return false
    selection.bind(onSelectImageClick)
    return true
}

/** Owns the action until logical retirement; rebinding keeps focus, input and current callbacks. */
private class NativeAvatarImageSelection(context: Context) : FrameLayout(context), AutoCloseable {
    private val selectButton = MaterialActionButton(context, MaterialActionButton.Role.TONAL, {})

    init {
        addView(selectButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun bind(onSelectImageClick: () -> Unit) {
        selectButton.bind(
            value = context.getString(R.string.account_settings_general_avatar_image_title),
            enabled = true,
            darkTheme = context.nativeThemeIsDark(),
            onClick = onSelectImageClick,
        )
    }

    override fun close() = selectButton.close()
}
