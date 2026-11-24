package app.smallthings.email.feature.account.settings.impl.ui.general

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import kotlinx.collections.immutable.toImmutableList
import app.smallthings.email.core.ui.setting.SettingDecoration
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.settings.R
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.feature.account.settings.impl.ui.bindWithSettingTransition
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.SettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.State
import smallthingz.ui.components.NativeChoice

internal fun GeneralSettingsContent(
    context: Context,
    accountId: AccountId,
    state: State,
    onEvent: (Event) -> Unit,
    provider: SettingViewProvider,
    builder: SettingsBuilder,
    existingView: View? = null,
    onOpenAvatarEditor: (AvatarEditorTarget) -> Unit = {},
): View = bindWithSettingTransition(existingView, state.avatar?.javaClass ?: Unit) {
    val settings = builder.build(accountId = accountId, state = state, onEvent = onEvent).map { setting ->
        when {
            setting.id == GeneralSettingId.AVATAR_OPTIONS && setting is SettingValue.SegmentedButton<*> ->
                avatarTypeSelection(setting, onOpenAvatarEditor)
            setting.id == GeneralSettingId.AVATAR_MONOGRAM && setting is SettingValue.Text ->
                SettingValue.ActionText(
                    id = setting.id,
                    title = setting.title,
                    value = setting.value,
                    onClick = { onOpenAvatarEditor(AvatarEditorTarget.MONOGRAM) },
                )
            setting.id == GeneralSettingId.AVATAR_ICON && setting is SettingValue.IconList ->
                SettingValue.ActionText(
                    id = setting.id,
                    title = setting.title,
                    icon = setting.value.icon,
                    value = "",
                    onClick = { onOpenAvatarEditor(AvatarEditorTarget.ICON) },
                )
            else -> setting
        }
    }.toImmutableList()
    provider.bindView(
        existingView = existingView,
        context = context,
        title = context.getString(R.string.account_settings_general_avatar_title),
        subtitle = state.subtitle,
        settings = settings,
        onSettingValueChange = { setting ->
            if (setting is SettingValue.Color && setting.id == GeneralSettingId.COLOR) {
                onEvent(Event.OnColorChange(setting.value))
            }
        },
        onBack = { onEvent(Event.OnBackPressed) },
    )
}

private fun avatarTypeSelection(
    setting: SettingValue.SegmentedButton<*>,
    onOpenAvatarEditor: (AvatarEditorTarget) -> Unit,
): SettingDecoration.Custom = SettingDecoration.Custom(
    id = setting.id,
    bindUi = { view, context ->
        view is AvatarTypeSelection && view.context === context && view.bind(setting, onOpenAvatarEditor)
    },
) { context -> AvatarTypeSelection(context).apply { bind(setting, onOpenAvatarEditor) } }

/** Keeps the peer choices on their own line so long labels can wrap. */
private class AvatarTypeSelection(context: Context) : FrameLayout(context), AutoCloseable {
    private val initial = context.reverbUiEnvironment()
    private val selector = initial.appearance.settingsSelectors.createSegmentedControl(
        context, initial.colors.settingsControls, initial.textDensity.density,
    )
    private val target = ReverbSegmentedTouchTarget(context, selector)

    init {
        addView(target, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(setting: SettingValue.SegmentedButton<*>, onOpen: (AvatarEditorTarget) -> Unit): Boolean {
        val ui = context.reverbUiEnvironment()
        val targets = setting.options.mapNotNull { option ->
            val mode = when (option.value) {
                is Avatar.Monogram -> AvatarEditorTarget.MONOGRAM
                is Avatar.Icon -> AvatarEditorTarget.ICON
                is Avatar.Image -> AvatarEditorTarget.IMAGE
                else -> null
            }
            mode?.let { option to it }
        }.sortedBy { it.second.ordinal }
        selector.onSelectionRequest = { id ->
            val mode = targets.firstOrNull { it.first.id == id }?.second
            mode?.let(onOpen)
            mode != null
        }
        selector.bind(
            targets.map { NativeChoice(it.first.id, it.first.title()) },
            setting.value.id,
            ui.colors.settingsControls,
            ui.textDensity.density,
        )
        return true
    }

    override fun close() = target.close()
}
