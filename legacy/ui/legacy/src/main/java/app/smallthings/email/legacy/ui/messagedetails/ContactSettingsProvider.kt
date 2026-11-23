package app.smallthings.email.legacy.ui.messagedetails

import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager

class ContactSettingsProvider(private val messageListPreferencesManager: MessageListPreferencesManager) {
    val isShowContactPicture: Boolean
        get() = messageListPreferencesManager.getConfig().isShowContactPicture
}
