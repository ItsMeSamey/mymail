package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import net.thunderbird.components.core.outcome.fold
import app.smallthings.email.core.ui.theme.api.reverbActionSheet
import app.smallthings.email.core.ui.theme.api.ReverbSheetActionRow
import app.smallthings.email.core.ui.theme.api.nativeSheetCloseIcon
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarIcon
import app.smallthings.email.feature.account.avatar.AvatarIconCatalog
import app.smallthings.email.feature.account.avatar.ui.AvatarColors
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.accountAvatarIconTint
import app.smallthings.email.feature.account.settings.R
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateMonogramError
import app.smallthings.email.feature.account.settings.impl.ui.general.AvatarImageError
import app.smallthings.email.feature.account.settings.impl.ui.general.AvatarEditorDraft
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import smallthingz.ui.components.ChoiceArrangement
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeChoiceStyle
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSegmentedChoice
import smallthingz.ui.components.NativeSwatchChoice
import smallthingz.ui.components.NativeSwatchGrid
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt
import app.smallthings.email.legacy.ui.R as LegacyR

internal class AccountAvatarEditorSheet(
    anchor: View,
    private val draft: AvatarEditorDraft,
    accountColors: List<Int>,
    iconCatalog: AvatarIconCatalog<AvatarIcon<Drawable>>,
    private val validator: GeneralSettingsContract.Validator,
    onChooseImage: (AvatarEditorDraft.Image) -> Unit,
    private val onSave: (GeneralSettingsContract.Event) -> Unit,
    onCancel: () -> Unit,
) : AutoCloseable {
    private var ui = anchor.context.reverbUiEnvironment()
    private val dialog = reverbActionSheet(
        anchor,
        ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors),
        anchor.context.getString(
            if (draft is AvatarEditorDraft.Color) R.string.account_settings_general_color_title
            else LegacyR.string.account_settings_avatar,
        ),
        { if (!draft.saving) onCancel() },
        anchor.context.nativeSheetCloseIcon(anchor.context.getString(R.string.account_settings_cancel_action)),
    )
    private val context get() = dialog.context
    private val body = EditorColumn(context, ::bindAppearance).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        isFocusableInTouchMode = true
    }
    private val preview = NativeAvatarView(context).apply {
        contentDescription = context.getString(LegacyR.string.account_settings_avatar_preview)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private val actions = EditorColumn(context).apply { gravity = Gravity.END }
    private val cancel = NativeMaterialButtonView(
        context, ui.appearance.buttons.neutralText, ui.textDensity, ui.fontResolver,
        onClick = dialog::requestAnimatedDismiss,
    )
    private val save = NativeMaterialButtonView(
        context, ui.appearance.buttons.filled, ui.textDensity, ui.fontResolver,
        onClick = { if (canSave()) draft.toEvent()?.let(onSave) },
    )
    private val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    private val actionsInput = NativeAndroidInteropNode(actions, actions.nativeInteropRequests)
    private val saveError = if (draft is AvatarEditorDraft.Image) null else ParagraphView(
        context, ui.appearance.typography[NativeTypographyRole.BODY_SMALL],
        ui.textDensity, ui.fontResolver, ui.colors.error,
    ).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var bindEditor = {}
    private var disposeEditor = {}
    private var closed = false

    init {
        body.addView(preview, LinearLayout.LayoutParams(dp(64), dp(64)))
        when (draft) {
            is AvatarEditorDraft.Color -> createColorEditor(draft, accountColors)
            is AvatarEditorDraft.Monogram -> createMonogramEditor(draft)
            is AvatarEditorDraft.Icon -> createIconEditor(draft, iconCatalog)
            is AvatarEditorDraft.Image -> createImageEditor(draft) { onChooseImage(draft) }
        }
        saveError?.let { addEditor(it, LinearLayout.LayoutParams.MATCH_PARENT) }
        val footerButtons = listOf(cancel, save)
        footerButtons.forEach { it.filterTouchesWhenObscured = true }
        actions.addView(ReverbSheetActionRow(context, footerButtons), LinearLayout.LayoutParams(-1, -2))
        val content = dialog.contentContext
        dialog.setDismissalAdmission { !draft.saving }
        dialog.setContent(
            body,
            actions,
            listOf(
                content.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
                content.hit(actions, listOf(actionsInput), minimumTouchTarget = Size.Zero),
            ),
            scrollable = true,
        )
        bindAppearance()
    }

    fun show() {
        body.requestFocus()
        dialog.show()
    }

    fun bindAppearance() {
        if (closed) return
        ui = context.reverbUiEnvironment()
        dialog.updateStyle(ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        cancel.bindTypography(ui.textDensity, ui.fontResolver)
        save.bindTypography(ui.textDensity, ui.fontResolver)
        bindDraft()
    }

    fun bindDraft() {
        if (closed) return
        val avatar = when (draft) {
            is AvatarEditorDraft.Color -> draft.avatar
            is AvatarEditorDraft.Monogram -> Avatar.Monogram(draft.avatar.accountId, draft.value)
            is AvatarEditorDraft.Icon -> Avatar.Icon(draft.avatar.accountId, draft.selection)
            is AvatarEditorDraft.Image -> draft.selectedImage?.let { Avatar.Image(draft.avatar.accountId, it.toString()) }
                ?: draft.avatar as? Avatar.Image
                ?: Avatar.Image(draft.avatar.accountId, AvatarDto.PLACEHOLDER_IMAGE_URI)
        }
        val color = (draft as? AvatarEditorDraft.Color)?.selected ?: draft.color
        val surface = dialog.style.palette.surfaceContainerLow
        preview.bind(
            avatar, color, AvatarSize.LARGE,
            colors = AvatarColors(monogramSurface = surface, iconTint = accountAvatarIconTint(color, surface, ui.colors.ink)),
        )
        bindEditor()
        saveError?.apply {
            setTypography(ui.appearance.typography[NativeTypographyRole.BODY_SMALL], ui.textDensity, ui.fontResolver)
            animateTextColor(ui.colors.error)
            setText(context.getString(R.string.account_settings_general_avatar_save_error))
            visibility = if (draft.saveFailed) View.VISIBLE else View.GONE
        }
        cancel.bind(context.getString(R.string.account_settings_cancel_action), !draft.saving, ui.colors.buttonPalette)
        save.bind(context.getString(LegacyR.string.edit_identity_save), canSave(), ui.colors.buttonPalette)
        dialog.refreshDismissalAdmission()
    }

    override fun close() {
        if (closed) return
        closed = true
        disposeEditor()
        bodyInput.close()
        actionsInput.close()
        cancel.close()
        save.close()
        dialog.dismiss()
    }

    private fun createColorEditor(draft: AvatarEditorDraft.Color, accountColors: List<Int>) {
        val swatches = (accountColors + draft.color).distinct().map { color ->
            NativeSwatchChoice(color.toString(), "", background = color, foreground = Color.TRANSPARENT)
        }
        val grid = NativeSwatchGrid(context, ui.colors.pageControls, swatchSizeDp = 36f, maxColumns = 6)
        grid.activateOnFocusNavigation = false
        grid.onSelectionRequest = { id ->
            val selection = swatches.find { dialog.acceptsContentActions && !draft.saving && it.id == id }
            if (selection != null) {
                draft.selected = selection.background
                bindDraft()
            }
            selection != null
        }
        addEditor(grid, LinearLayout.LayoutParams.WRAP_CONTENT)
        bindEditor = {
            grid.applyPalette(ui.colors.pageControls)
            grid.bindSwatches(swatches, draft.selected.toString())
            swatches.forEach { swatch ->
                grid.choiceView(swatch.id)?.contentDescription = String.format("#%06X", swatch.background and 0xFFFFFF)
            }
        }
        disposeEditor = grid::close
    }

    private fun createMonogramEditor(draft: AvatarEditorDraft.Monogram) {
        val recipe = ui.appearance.joinedFields
        val field = recipe.createField(
            context, ui.colors, context.getString(R.string.account_settings_general_avatar_monogram_title),
        )
        val group = recipe.createGroup(context, ui.colors, field)
        val editor = field.editor.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            setText(draft.value)
            setSelection(draft.selectionStart.coerceIn(0, length()), draft.selectionEnd.coerceIn(0, length()))
        }
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                draft.value = s?.toString().orEmpty()
                bindDraft()
            }
        }
        editor.addTextChangedListener(watcher)
        addEditor(group.view, LinearLayout.LayoutParams.MATCH_PARENT)
        bindEditor = {
            group.bindPalette(ui.colors)
            editor.isEnabled = !draft.saving
            field.setError(monogramError(draft))
        }
        disposeEditor = {
            draft.selectionStart = editor.selectionStart
            draft.selectionEnd = editor.selectionEnd
            editor.removeTextChangedListener(watcher)
        }
    }

    private fun createIconEditor(draft: AvatarEditorDraft.Icon, catalog: AvatarIconCatalog<AvatarIcon<Drawable>>) {
        val icons = catalog.all().map { icon ->
            NativeChoice(
                id = icon.id,
                label = "",
                icon = icon.icon,
                contentDescription = icon.id.replaceFirstChar { it.titlecase() },
            )
        }
        val grid = NativeSegmentedChoice(
            context, ui.colors.pageControls,
            NativeChoiceStyle(horizontalPaddingDp = 12f, iconSizeDp = 24f, iconGapDp = 0f, outlined = false),
            gapDp = 8f,
            arrangement = ChoiceArrangement.Wrap,
            maxColumns = 6,
            activateOnFocusNavigation = false,
        )
        grid.onSelectionRequest = { id ->
            if (dialog.acceptsContentActions && !draft.saving) {
                draft.selection = id
                bindDraft()
                true
            } else false
        }
        addEditor(grid, LinearLayout.LayoutParams.WRAP_CONTENT)
        bindEditor = {
            grid.applyPalette(ui.colors.pageControls)
            grid.bind(icons, draft.selection)
        }
        disposeEditor = grid::close
    }

    private fun createImageEditor(draft: AvatarEditorDraft.Image, onChooseImage: () -> Unit) {
        val button = NativeMaterialButtonView(
            context, ui.appearance.buttons.tonal, ui.textDensity, ui.fontResolver, onClick = onChooseImage,
        ).apply { filterTouchesWhenObscured = true }
        addEditor(NativeButtonTouchTarget(button), LinearLayout.LayoutParams.WRAP_CONTENT)
        val error = ParagraphView(
            context, ui.appearance.typography[NativeTypographyRole.BODY_SMALL],
            ui.textDensity, ui.fontResolver, ui.colors.error,
        ).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addEditor(error, LinearLayout.LayoutParams.MATCH_PARENT)
        bindEditor = {
            button.bindTypography(ui.textDensity, ui.fontResolver)
            button.bind(
                context.getString(R.string.account_settings_general_avatar_image_select),
                !draft.awaitingImage && !draft.saving,
                ui.colors.buttonPalette,
            )
            error.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_SMALL], ui.textDensity, ui.fontResolver)
            error.animateTextColor(ui.colors.error)
            val errorMessage = when (draft.error) {
                AvatarImageError.PICKER_UNAVAILABLE -> R.string.account_settings_general_avatar_image_picker_unavailable
                AvatarImageError.SAVE_FAILED -> R.string.account_settings_general_avatar_image_error
                null -> null
            }
            if (errorMessage != null) error.setText(context.getString(errorMessage))
            error.visibility = if (errorMessage != null) View.VISIBLE else View.GONE
        }
        disposeEditor = button::close
    }

    private fun monogramError(draft: AvatarEditorDraft.Monogram): String? =
        validator.validateMonogram(draft.value.uppercase()).fold(
            onSuccess = { null },
            onFailure = {
                context.getString(
                    when (it) {
                        is ValidateMonogramError.EmptyMonogram -> R.string.account_settings_general_avatar_monogram_error_empty
                        is ValidateMonogramError.TooLongMonogram ->
                            R.string.account_settings_general_avatar_monogram_error_too_long
                    },
                )
            },
        )

    private fun canSave(): Boolean = !draft.saving && when (draft) {
        is AvatarEditorDraft.Monogram -> monogramError(draft) == null
        is AvatarEditorDraft.Image -> draft.selectedImage != null && !draft.awaitingImage
        else -> true
    }

    private fun addEditor(view: View, width: Int) {
        body.addView(
            view,
            LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(ui.appearance.modals.sheet.bodyGapDp.toInt())
            },
        )
    }

    private fun dp(value: Int) = (value * ui.textDensity.density).roundToInt()

    private class EditorColumn(context: Context, private val onAppearanceChanged: () -> Unit = {}) :
        LinearLayout(context), NativeAndroidInteropHost {
        override val nativeInteropRequests = NativeAndroidInteropRequests()

        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            nativeInteropRequests.request(disallowIntercept)
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            onAppearanceChanged()
        }
    }
}
