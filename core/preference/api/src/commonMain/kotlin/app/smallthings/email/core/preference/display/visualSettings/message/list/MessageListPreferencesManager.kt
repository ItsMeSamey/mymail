package app.smallthings.email.core.preference.display.visualSettings.message.list

import app.smallthings.email.core.preference.PreferenceManager

enum class DisplayMessageListSettingKey(val value: String) {

    ColorizeMissingContactPicture("colorizeMissingContactPictures"),
    ChangeRegisteredNameColor("changeRegisteredNameColor"),
    UseBackgroundAsUnreadIndicator("isUseBackgroundAsUnreadIndicator"),
    ShowCorrespondentNames("showCorrespondentNames"),
    ShowContactName("showContactName"),
    ShowContactPicture("showContactPicture"),
    MessageListPreviewLines("messageListPreviewLines"),
    MessageListDensity("messageListDensity"),
    RegisteredNameColor("registeredNameColor"),
    MessageListDateTimeFormat("messageListDateTimeFormat"),
}

interface MessageListPreferencesManager : PreferenceManager<DisplayMessageListSettings>
