package app.smallthings.email.legacy.activity

import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.SplitViewMode
import app.smallthings.email.core.preference.SubTheme
import app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity

data class MessageListActivityConfig(
    val appTheme: AppTheme,
    val isShowUnifiedInbox: Boolean,
    val isShowMessageListStars: Boolean,
    val isShowCorrespondentNames: Boolean,
    val isMessageListSenderAboveSubject: Boolean,
    val isShowContactName: Boolean,
    val isChangeContactNameColor: Boolean,
    val isShowContactPicture: Boolean,
    val isColorizeMissingContactPictures: Boolean,
    val isUseBackgroundAsUnreadIndicator: Boolean,
    val isShowComposeButton: Boolean,
    val contactNameColor: Int,
    val messageViewTheme: SubTheme,
    val messageListPreviewLines: Int,
    val messageListDensity: UiDensity,
    val splitViewMode: SplitViewMode,
    val fontSizeMessageListSubject: Int,
    val fontSizeMessageListSender: Int,
    val fontSizeMessageListDate: Int,
    val fontSizeMessageListPreview: Int,
    val fontSizeMessageViewSender: Int,
    val fontSizeMessageViewRecipients: Int,
    val fontSizeMessageViewSubject: Int,
    val fontSizeMessageViewDate: Int,
    val fontSizeMessageViewContentAsPercent: Int,
    val swipeRightAction: SwipeAction,
    val swipeLeftAction: SwipeAction,
    val generalSettingsManager: GeneralSettingsManager,
) {

    companion object {
        fun create(
            generalSettingsManager: GeneralSettingsManager,
        ): MessageListActivityConfig {
            val settings = generalSettingsManager.getConfig()
            val interactionSettings = generalSettingsManager.getConfig().interaction
            val messageListPreferences = settings.display.visualSettings.messageListSettings
            return MessageListActivityConfig(
                appTheme = settings.display.coreSettings.appTheme,
                isShowUnifiedInbox = settings.display.inboxSettings.isShowUnifiedInbox,
                isShowMessageListStars = settings.display.inboxSettings.isShowMessageListStars,
                isShowCorrespondentNames = messageListPreferences.isShowCorrespondentNames,
                isMessageListSenderAboveSubject = settings.display.inboxSettings.isMessageListSenderAboveSubject,
                isShowContactName = messageListPreferences.isShowContactName,
                isChangeContactNameColor = messageListPreferences.isChangeContactNameColor,
                isShowContactPicture = messageListPreferences.isShowContactPicture,
                isColorizeMissingContactPictures = messageListPreferences.isColorizeMissingContactPictures,
                isUseBackgroundAsUnreadIndicator = messageListPreferences.isUseBackgroundAsUnreadIndicator,
                isShowComposeButton = settings.display.inboxSettings.isShowComposeButtonOnMessageList,
                contactNameColor = settings.display.visualSettings.messageListSettings.contactNameColor,
                messageViewTheme = settings.display.coreSettings.messageViewTheme,
                messageListPreviewLines = messageListPreferences.previewLines,
                messageListDensity = messageListPreferences.uiDensity,
                splitViewMode = settings.display.coreSettings.splitViewMode,
                fontSizeMessageListSubject = LegacyMail.fontSizes.messageListSubject,
                fontSizeMessageListSender = LegacyMail.fontSizes.messageListSender,
                fontSizeMessageListDate = LegacyMail.fontSizes.messageListDate,
                fontSizeMessageListPreview = LegacyMail.fontSizes.messageListPreview,
                fontSizeMessageViewSender = LegacyMail.fontSizes.messageViewSender,
                fontSizeMessageViewRecipients = LegacyMail.fontSizes.messageViewRecipients,
                fontSizeMessageViewSubject = LegacyMail.fontSizes.messageViewSubject,
                fontSizeMessageViewDate = LegacyMail.fontSizes.messageViewDate,
                fontSizeMessageViewContentAsPercent = LegacyMail.fontSizes.messageViewContentAsPercent,
                swipeRightAction = interactionSettings.swipeActions.rightAction,
                swipeLeftAction = interactionSettings.swipeActions.leftAction,
                generalSettingsManager = generalSettingsManager,
            )
        }
    }
}
