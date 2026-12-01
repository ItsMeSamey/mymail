package app.smallthings.email.core.preference.display.coreSettings

import app.smallthings.email.core.preference.PreferenceManager
import app.smallthings.email.core.preference.storage.StorageProvider

enum class DisplayCoreSettingKey(val value: String) {

    FixedMessageViewTheme("fixedMessageViewTheme"),
    MessageViewTheme("messageViewTheme"),
    MessageComposeTheme("messageComposeTheme"),
    AppLanguage("language"),
    SplitViewMode("splitViewMode"),
    Theme("theme"),
}

interface DisplayCoreSettingsPreferenceManager : PreferenceManager<DisplayCoreSettings> {
    /** Apply committed backup properties while retaining any pending edits to omitted properties. */
    fun reloadImported(keys: Set<DisplayCoreSettingKey>)
}

/** Serialize stored display changes with backup import's commit and scoped reload. Never held by the theme picker. */
fun <T> StorageProvider.withDisplayCoreWrite(block: () -> T): T = synchronized(this, block)
