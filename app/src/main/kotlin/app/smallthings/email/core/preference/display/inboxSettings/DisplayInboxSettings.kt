package app.smallthings.email.core.preference.display.inboxSettings

const val DISPLAY_SETTINGS_DEFAULT_IS_SHOW_UNIFIED_INBOX = true
const val DISPLAY_SETTINGS_DEFAULT_IS_SHOW_STAR_COUNT = true
const val DISPLAY_SETTINGS_DEFAULT_IS_SHOW_MESSAGE_LIST_STAR = true
const val DISPLAY_SETTINGS_DEFAULT_IS_MESSAGE_LIST_SENDER_ABOVE_SUBJECT = false
const val DISPLAY_SETTINGS_DEFAULT_IS_SHOW_COMPOSE_BUTTON_ON_MESSAGE_LIST = true
const val DISPLAY_SETTINGS_DEFAULT_IS_THREAD_VIEW_ENABLED = true

// Retain the historical wire entries without making them configurable presentation state.
internal val fixedInboxKeys = setOf(
    DisplayInboxSettingKey.ShowComposeButtonOnMessageList.value,
    DisplayInboxSettingKey.ShowStarCount.value,
    DisplayInboxSettingKey.ShowMessageListStars.value,
)

data class DisplayInboxSettings(
    val isMessageListSenderAboveSubject: Boolean = DISPLAY_SETTINGS_DEFAULT_IS_MESSAGE_LIST_SENDER_ABOVE_SUBJECT,
    val isThreadedViewEnabled: Boolean = DISPLAY_SETTINGS_DEFAULT_IS_THREAD_VIEW_ENABLED,
)
