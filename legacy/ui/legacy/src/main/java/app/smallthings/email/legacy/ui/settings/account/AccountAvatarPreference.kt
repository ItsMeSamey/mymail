package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.AvatarColors
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.accountAvatarIconTint
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.SettingsRowAppearance
import app.smallthings.email.legacy.ui.settings.general.initialRowAppearance
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeStandardIconButtonView
import smallthingz.ui.text.view.NativeActionDescriptionView
import kotlin.math.roundToInt
import app.smallthings.email.compat.core.ui.legacy.designsystem.R as DesignR

class AccountAvatarPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {
    private var avatar: Avatar? = null
    private var color: Int = 0
    var onEditAvatar: ((AvatarEditorTarget) -> Unit)? = null

    init {
        isPersistent = false
        isSelectable = false
        layoutResource = R.layout.preference_reverb
    }

    fun bindAvatar(avatar: Avatar, color: Int) {
        if (this.avatar != avatar || this.color != color) {
            this.avatar = avatar
            this.color = color
            notifyChanged()
        }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.itemView.isClickable = false
        holder.itemView.isFocusable = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false

        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val binding = (container.tag as? AccountAvatarHeader) ?: AccountAvatarHeader(
            container.context, holder.initialRowAppearance(container.context),
        ).also {
            container.removeAllViews()
            container.addView(
                it,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
            )
            container.tag = it
        }
        binding.bind(avatar, color) { target ->
            val edit = onEditAvatar ?: return@bind false
            edit(target)
            true
        }
    }
}

private class AccountAvatarHeader(context: Context, initialUi: ReverbUiEnvironment?) :
    LinearLayout(context), DefaultLifecycleObserver {
    private val appearance = SettingsRowAppearance(context, initialUi)
    private val ui get() = appearance.ui
    private var hasBound = false
    private val editLabel = context.getString(R.string.account_settings_avatar)
    private val colorLabel = context.getString(R.string.account_settings_notification_light_account_color)
    private val colorSwatch = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val colorGlyph = View(context).apply { background = colorSwatch }
    private val editGlyph = ImageView(context).apply { setImageResource(DesignR.drawable.ic_edit) }
    private val colorAction = iconAction(colorGlyph, colorLabel)
    private val editAction = iconAction(editGlyph, editLabel)
    private val preview = NativeAvatarView(context).apply {
        contentDescription = context.getString(R.string.account_settings_avatar_preview)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private val types = linkedMapOf(
        AvatarEditorTarget.MONOGRAM to R.string.account_settings_avatar_mode_monogram,
        AvatarEditorTarget.ICON to R.string.account_settings_avatar_mode_icon,
        AvatarEditorTarget.IMAGE to R.string.account_settings_avatar_mode_image,
    )
    private val selector = ui.appearance.settingsSelectors.createSegmentedControl(
        context,
        ui.colors.settingsControls,
    )
    private val selectorTarget = ReverbSegmentedTouchTarget(context, selector)
    private var owner: LifecycleOwner? = null
    private var avatar: Avatar? = null
    private var color = 0
    private var onEdit: (AvatarEditorTarget) -> Boolean = { false }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPaddingRelative(dp(16), dp(16), dp(16), dp(12))
        val hero = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(colorAction, LayoutParams(dp(48), dp(48)))
            addView(preview, LayoutParams(dp(64), dp(64)).apply { marginStart = dp(16) })
            addView(editAction, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(16) })
        }
        addView(hero, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(selectorTarget, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })
        selector.onSelectionRequest = { id ->
            types.keys.firstOrNull { it.name == id }?.let(onEdit) == true
        }
    }

    fun bind(avatar: Avatar?, color: Int, onEdit: (AvatarEditorTarget) -> Boolean) {
        this.onEdit = onEdit
        val appearanceChanged = hasBound && appearance.refresh(checkColors = true)
        if (hasBound && !appearanceChanged && this.avatar == avatar && this.color == color) return
        hasBound = true
        this.avatar = avatar
        this.color = color
        bindAppearance()
    }

    private fun bindAppearance() {
        val selected = when (avatar) {
            is Avatar.Image -> AvatarEditorTarget.IMAGE
            is Avatar.Icon -> AvatarEditorTarget.ICON
            else -> AvatarEditorTarget.MONOGRAM
        }
        colorSwatch.setColor(color)
        colorSwatch.setStroke(dp(1), ui.colors.border)
        editGlyph.setColorFilter(ui.colors.ink)
        colorAction.bindAction(ui.textDensity.density, colorLabel, avatar != null, ui.colors.ink) {
            onEdit(AvatarEditorTarget.COLOR)
        }
        editAction.bindAction(ui.textDensity.density, editLabel, avatar != null, ui.colors.ink) {
            onEdit(AvatarEditorTarget.CURRENT)
        }
        avatar?.let {
            preview.bind(
                it, color, AvatarSize.LARGE,
                colors = AvatarColors(
                    monogramSurface = ui.colors.surface,
                    iconTint = accountAvatarIconTint(color, ui.colors.surface, ui.colors.ink),
                ),
            )
        }
        selector.bind(
            options = types.map { (target, label) ->
                NativeChoice(target.name, context.getString(label), enabled = avatar != null)
            },
            selectedId = selected.name,
            palette = ui.colors.settingsControls,
            density = ui.textDensity.density,
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val next = findViewTreeLifecycleOwner()
        if (owner !== next) {
            owner?.lifecycle?.removeObserver(this)
            owner = next
            next?.lifecycle?.addObserver(this)
        }
    }

    override fun onResume(owner: LifecycleOwner) {
        if (appearance.refresh(checkColors = true)) bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (appearance.refresh(checkColors = true)) bindAppearance()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        owner.lifecycle.removeObserver(this)
        this.owner = null
        onEdit = { false }
        selectorTarget.close()
    }

    private fun iconAction(glyph: View, label: String): NativeStandardIconButtonView {
        val description = NativeActionDescriptionView(context, label)
        val content = FrameLayout(context).apply {
            addView(glyph, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(description, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        return NativeStandardIconButtonView(
            context,
            ui.textDensity.density,
            ui.colors.ink,
            content,
            { cursor, node -> description.bindAccessibility(cursor) { node(content) } },
            inputRoot = { null },
            actionSizeDp = 48f,
        ).apply { visual.filterTouchesWhenObscured = true }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
