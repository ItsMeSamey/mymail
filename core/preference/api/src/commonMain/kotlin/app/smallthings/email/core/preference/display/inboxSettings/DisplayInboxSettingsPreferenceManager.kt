package app.smallthings.email.core.preference.display.inboxSettings

import app.smallthings.email.core.preference.PreferenceManager

enum class DisplayInboxSettingKey(val value: String) {

    MessageListSenderAboveSubject("messageListSenderAboveSubject"),
    ShowComposeButtonOnMessageList("showComposeButtonOnMessageList"),
    ShowMessageListStars("messageListStars"),
    ShowStarCount("showStarredCount"),
    ShowUnifiedInbox("showUnifiedInbox"),
    ThreadViewEnabled("isThreadedViewEnabled"),
}

interface DisplayInboxSettingsPreferenceManager : PreferenceManager<DisplayInboxSettings>
