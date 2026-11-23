package app.smallthings.email.feature.account.settings.impl.ui.sendingMail

import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.settings.R
import app.smallthings.email.feature.account.settings.impl.ui.sendingMail.SendingMailSettingContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.sendingMail.SendingMailSettingContract.SettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.sendingMail.SendingMailSettingContract.State
import android.content.Context
import android.view.View
import app.smallthings.email.feature.account.settings.impl.ui.nativeRemoveAccountAction

internal fun SendingMailSettingsContent(
    context: Context,
    state: State,
    onEvent: (Event) -> Unit,
    onAccountRemove: () -> Unit,
    provider: SettingViewProvider,
    builder: SettingsBuilder,
    appNameProvider: AppNameProvider,
    existingView: View? = null,
): View = provider.bindView(
        existingView = existingView,
        context = context,
        title = context.getString(R.string.account_settings_composition),
        subtitle = state.subtitle,
        settings = builder.buildSettings(state = state, onEvent = onEvent),
        onSettingValueChange = { setting -> handleSettingChange(setting, onEvent) },
        onBack = { onEvent(Event.OnBackPressed) },
        actions = listOf(nativeRemoveAccountAction(context, state.subtitle, appNameProvider, onAccountRemove)),
    )

private fun handleSettingChange(
    setting: Setting,
    onEvent: (Event) -> Unit,
) {
    when (setting) {
        is SettingValue.Switch -> {
            when (setting.id) {
                SendingMailSettingsId.ALWAYS_SHOW_CC_BCC -> {
                    onEvent(Event.OnAlwaysShowCcBccToggle(setting.value))
                }

                SendingMailSettingsId.READ_RECEIPT -> {
                    onEvent(Event.OnReadReceiptToggle(setting.value))
                }

                SendingMailSettingsId.QUOTE_MESSAGE_WHEN_REPLYING -> {
                    onEvent(Event.OnQuoteMessageWhenReplyingToggle(setting.value))
                }

                SendingMailSettingsId.REPLY_AFTER_QUOTED_TEXT -> {
                    onEvent(Event.OnReplyAfterQuotedTextToggle(setting.value))
                }

                SendingMailSettingsId.STRIP_SIGNATURE_ON_REPLY -> {
                    onEvent(Event.OnStripSignatureOnReplyToggle(setting.value))
                }

                SendingMailSettingsId.UPLOAD_SENT_MESSAGES -> {
                    onEvent(Event.OnUploadSentMessagesToggle(setting.value))
                }

                else -> Unit
            }
        }

        is SettingValue.Text -> {
            when (setting.id) {
                SendingMailSettingsId.QUOTED_TEXT_PREFIX -> {
                    onEvent(Event.OnQuotedTextPrefixChange(setting.value))
                }

                else -> Unit
            }
        }

        is SettingValue.ActionText -> {
            when (setting.id) {
                SendingMailSettingsId.COMPOSITION_DEFAULT -> {
                    onEvent(Event.OnCompositionDefaultsClick)
                }

                SendingMailSettingsId.MANAGE_IDENTITIES -> {
                    onEvent(Event.OnManageIdentitiesClick)
                }

                SendingMailSettingsId.OUTGOING_SERVER -> {
                    onEvent(Event.OnOutgoingServerClick)
                }
            }
        }

        is SettingValue.Select -> {
            when (setting.id) {
                SendingMailSettingsId.MESSAGE_FORMAT -> {
                    onEvent(Event.OnMessageFormatChange(setting.value))
                }

                SendingMailSettingsId.REPLY_QUOTING_STYLE -> {
                    onEvent(Event.OnReplyQuotingStyleChange(setting.value))
                }

                else -> Unit
            }
        }

        else -> Unit
    }
}
