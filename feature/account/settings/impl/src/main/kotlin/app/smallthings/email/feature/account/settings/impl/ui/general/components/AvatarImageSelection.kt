package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.settings.R
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeMaterialButtonView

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
    private val initial = context.reverbUiEnvironment()
    private val selectButton = NativeMaterialButtonView(
        context,
        initial.appearance.buttons.tonal,
        initial.textDensity,
        initial.fontResolver,
        onClick = {},
    )
    private val selectTarget = NativeButtonTouchTarget(selectButton)

    init {
        addView(selectTarget, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun bind(onSelectImageClick: () -> Unit) {
        val ui = context.reverbUiEnvironment()
        selectButton.bindTypography(ui.textDensity, ui.fontResolver)
        selectButton.bind(
            text = context.getString(R.string.account_settings_general_avatar_image_title),
            enabled = true,
            palette = ui.colors.buttonPalette,
            onClick = onSelectImageClick,
        )
    }

    override fun close() = selectButton.close()
}
