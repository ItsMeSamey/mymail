package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.setting.dialog.ChoiceFlow
import app.smallthings.email.core.ui.setting.dialog.settingRadioSemantics
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarIcon
import app.smallthings.email.feature.account.avatar.AvatarIconCatalog
import app.smallthings.email.feature.account.avatar.ui.AvatarColors
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.accountAvatarIconTint
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateMonogramError
import app.smallthings.email.feature.account.settings.impl.ui.AccountProfileField
import app.smallthings.email.feature.account.settings.impl.ui.AccountProfileFields
import app.smallthings.email.feature.account.settings.impl.ui.general.AvatarEditorDraft
import app.smallthings.email.feature.account.settings.impl.ui.general.AvatarImageError
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountActivity
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import kotlin.math.roundToInt
import net.thunderbird.components.core.outcome.fold
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.ToolbarIconAction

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
    private val context = anchor.context
    private val activity = context.nativeAccountActivity()
    private val light = AppCompatR.attr.isLightTheme
    private var colors = context.mailParagraphColors()
    private val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        isFocusableInTouchMode = true
    }
    private val preview = NativeAvatarView(context).apply {
        contentDescription = context.getString(R.string.account_settings_avatar_preview)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private val cancel = MaterialActionButton(context, MaterialActionButton.Role.NEUTRAL_TEXT, ::requestCancel)
    private val save = MaterialActionButton(context, MaterialActionButton.Role.FILLED, ::requestSave)
    private val actions = object : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            cancel.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            save.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            orientation = if (cancel.measuredWidth + save.measuredWidth > MeasureSpec.getSize(widthMeasureSpec)) VERTICAL else HORIZONTAL
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        gravity = Gravity.END
        listOf(cancel, save).forEach {
            it.filterTouchesWhenObscured = true
            addView(it, LayoutParams(-2, -2))
        }
    }
    private val saveError = if (draft is AvatarEditorDraft.Image) null else MailParagraph(
        context, MailParagraphRole.BODY_SMALL, colors.error,
    ).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var bindEditor = {}
    private var disposeEditor = {}
    private var closed = false
    private var ready = false
    private val window = PortableDialogWindow(
        context, activity.window, context.getString(if (draft is AvatarEditorDraft.Color)
            R.string.account_settings_general_color_title else R.string.account_settings_avatar),
        "", "", null, light,
        takeover = ((anchor.rootView.findViewTreeLifecycleOwner() as? ReverbSheetWindowOwner)
            ?: activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
        contentSlots = SheetContentSlots(body, actions, ::refreshColors),
    ) { if (!closed && !draft.saving) onCancel() }

    init {
        body.addView(preview, LinearLayout.LayoutParams(dp(64), dp(64)))
        when (draft) {
            is AvatarEditorDraft.Color -> createColorEditor(draft, accountColors)
            is AvatarEditorDraft.Monogram -> createMonogramEditor(draft)
            is AvatarEditorDraft.Icon -> createIconEditor(draft, iconCatalog)
            is AvatarEditorDraft.Image -> createImageEditor(draft) { onChooseImage(draft) }
        }
        saveError?.let { addEditor(it, LinearLayout.LayoutParams.MATCH_PARENT) }
        window.setDismissalAdmission { !draft.saving }
        window.useEditorBackPriority()
        ready = true
        bindAppearance()
    }

    fun show() {
        body.requestFocus()
        window.setOwnerResumed(true)
        window.dialog.show()
    }

    fun bindAppearance() = window.rebindEnvironment()

    private fun refreshColors() {
        if (!ready || closed) return
        colors = context.mailParagraphColors()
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
        val surface = colors.surfaceContainerLow
        preview.bind(
            avatar, color, AvatarSize.LARGE,
            colors = AvatarColors(monogramSurface = surface, iconTint = accountAvatarIconTint(color, surface, colors.onSurface)),
        )
        bindEditor()
        saveError?.apply {
            animateTextColor(colors.error)
            setPlainText(context.getString(R.string.account_settings_general_avatar_save_error))
            visibility = if (draft.saveFailed) View.VISIBLE else View.GONE
        }
        cancel.bind(context.getString(R.string.account_settings_cancel_action), !draft.saving, context.nativeThemeIsDark())
        save.bind(context.getString(R.string.edit_identity_save), canSave(), context.nativeThemeIsDark())
        window.refreshDismissalAdmission()
    }

    fun setOwnerResumed(resumed: Boolean) = window.setOwnerResumed(resumed)

    private fun requestCancel() {
        if (!draft.saving && window.acceptsContentAction()) window.requestDismissal()
    }

    private fun requestSave() {
        if (window.acceptsContentAction() && canSave()) draft.toEvent()?.let(onSave)
    }

    override fun close() {
        if (closed) return
        closed = true
        disposeEditor()
        cancel.close()
        save.close()
        window.dialog.dismiss()
        window.close()
    }

    private fun createColorEditor(draft: AvatarEditorDraft.Color, accountColors: List<Int>) {
        val grid = ChoiceFlow(context, 48, 0, maxColumns = 6)
        val buttons = (accountColors + draft.color).distinct().associateWith { color ->
            ToolbarIconAction(context, null, String.format("#%06X", color and 0xFFFFFF), light).apply {
                accessibilityDelegate = settingRadioSemantics
                bindGlyph(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }, 36f)
                bindInk(color)
                grid.addView(this)
            }
        }
        addEditor(grid, LayoutParams.WRAP_CONTENT)
        bindEditor = {
            buttons.forEach { (color, button) ->
                button.isSelected = draft.selected == color
                button.background = if (button.isSelected) selectedOutline() else null
                button.bindAction(!draft.saving) {
                    if (window.acceptsContentAction() && !draft.saving) {
                        draft.selected = color
                        bindDraft()
                    }
                }
            }
        }
    }

    private fun selectedOutline() = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.TRANSPARENT)
        setStroke(dp(2), this@AccountAvatarEditorSheet.colors.onSurface)
    }

    private fun createMonogramEditor(draft: AvatarEditorDraft.Monogram) {
        val field = AccountProfileField(context, context.getString(R.string.account_settings_general_avatar_monogram_title))
        val group = AccountProfileFields(context, field)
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
            group.bindAppearance()
            editor.isEnabled = !draft.saving
            field.view.setError(monogramError(draft))
        }
        disposeEditor = {
            draft.selectionStart = editor.selectionStart
            draft.selectionEnd = editor.selectionEnd
            editor.removeTextChangedListener(watcher)
        }
    }

    private fun createIconEditor(draft: AvatarEditorDraft.Icon, catalog: AvatarIconCatalog<AvatarIcon<Drawable>>) {
        val grid = ChoiceFlow(context, 48, 8, maxColumns = 6)
        val buttons = catalog.all().associate { icon ->
            val button = ToolbarIconAction(context, null, icon.id.replaceFirstChar { it.titlecase() }, light).apply {
                accessibilityDelegate = settingRadioSemantics
                bindGlyph(icon.icon, 24f)
                grid.addView(this)
            }
            icon.id to button
        }
        addEditor(grid, LayoutParams.WRAP_CONTENT)
        bindEditor = {
            buttons.forEach { (id, button) ->
                button.isSelected = draft.selection == id
                button.bindInk(colors.onSurface)
                button.background = if (button.isSelected) selectedOutline() else null
                button.bindAction(!draft.saving) {
                    if (window.acceptsContentAction() && !draft.saving) {
                        draft.selection = id
                        bindDraft()
                    }
                }
            }
        }
    }

    private fun createImageEditor(draft: AvatarEditorDraft.Image, onChooseImage: () -> Unit) {
        val button = MaterialActionButton(context, MaterialActionButton.Role.TONAL) {
            if (window.acceptsContentAction() && !draft.saving && !draft.awaitingImage) onChooseImage()
        }.apply { filterTouchesWhenObscured = true }
        addEditor(button, LayoutParams.WRAP_CONTENT)
        val error = MailParagraph(context, MailParagraphRole.BODY_SMALL, colors.error).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addEditor(error, LinearLayout.LayoutParams.MATCH_PARENT)
        bindEditor = {
            button.bind(
                context.getString(R.string.account_settings_general_avatar_image_select),
                !draft.awaitingImage && !draft.saving,
                context.nativeThemeIsDark(),
            )
            error.animateTextColor(colors.error)
            val errorMessage = when (draft.error) {
                AvatarImageError.PICKER_UNAVAILABLE -> R.string.account_settings_general_avatar_image_picker_unavailable
                AvatarImageError.SAVE_FAILED -> R.string.account_settings_general_avatar_image_error
                null -> null
            }
            error.setPlainText(errorMessage?.let(context::getString).orEmpty())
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
                topMargin = dp(12)
            },
        )
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
}
