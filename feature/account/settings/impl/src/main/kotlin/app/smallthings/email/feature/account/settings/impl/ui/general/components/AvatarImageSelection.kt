package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.settings.R
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSettingsRow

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
    private val recipe = initial.appearance.groupSurfaces.settingsGroup
    private val group = recipe.create(context)
    private val row = NativeSettingsRow(context, initial.colors.settingsControls)
    private val selectButton = NativeMaterialButtonView(
        context,
        initial.appearance.buttons.tonal,
        initial.textDensity,
        initial.fontResolver,
        onClick = {},
    )
    private val selectTarget = NativeButtonTouchTarget(selectButton)

    init {
        row.setAccessory(selectTarget)
        group.addRow(row, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(group, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(onSelectImageClick: () -> Unit) {
        val ui = context.reverbUiEnvironment()
        recipe.bind(group, ui.colors)
        row.applyPalette(ui.colors.settingsControls)
        row.bind(
            title = context.getString(R.string.account_settings_general_avatar_image_title),
            detail = context.getString(R.string.account_settings_general_avatar_image_description),
        )
        selectButton.bindTypography(ui.textDensity, ui.fontResolver)
        selectButton.bind(
            text = context.getString(R.string.account_settings_general_avatar_image_select),
            enabled = true,
            palette = ui.colors.buttonPalette,
            onClick = onSelectImageClick,
        )
    }

    override fun close() = selectButton.close()
}
