package app.smallthings.email.core.preference.interaction

import app.smallthings.email.core.preference.PreferenceManager

enum class InteractionSettingKey(val value: String) {

    UseVolumeKeysForNavigation("useVolumeKeysForNavigation"),
    MessageViewPostDeleteAction("messageViewPostDeleteAction"),
    SwipeActionLeft("swipeLeftAction"),
    SwipeActionRight("swipeRightAction"),
    ConfirmDelete("confirmDelete"),
    ConfirmDiscardMessage("confirmDiscardMessage"),
    ConfirmDeleteStarred("confirmDeleteStarred"),
    ConfirmSpam("confirmSpam"),
    ConfirmDeleteFromNotification("confirmDeleteFromNotification"),
    ConfirmMarkAllRead("confirmMarkAllRead"),
    MessageViewPostMarkAsRead("messageViewPostMarkAsReadAction"),
    ReaderReplyForwardMode("readerReplyForwardMode"),
}

interface InteractionSettingsPreferenceManager : PreferenceManager<InteractionSettings> {
    /** Update only the requested choice if its journal snapshot still represents the displayed value. */
    fun updateChoice(key: InteractionSettingKey, update: (InteractionSettings) -> InteractionSettings)
}
