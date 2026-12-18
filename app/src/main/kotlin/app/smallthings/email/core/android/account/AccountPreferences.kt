package app.smallthings.email.core.android.account

import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.notification.NotificationLight
import app.smallthings.email.legacy.ui.settings.general.SettingsSearchNative

/** Decoded once. No live account, identity or storage handle is cached. */
internal object AccountPreferences {
    private val values = buildMap<String, Any> {
        for (line in SettingsSearchNative.accountV1(0).lineSequence().filter(String::isNotEmpty)) {
            val (kind, key, raw) = line.split('\t')
            val value: Any = when (kind) {
                "b" -> raw.toBooleanStrict()
                "i" -> raw.toInt()
                "l" -> raw.toLong()
                "s" -> raw
                else -> error("Unknown account scalar")
            }
            check(put(key, value) == null)
        }
        check(size == 46)
    }
    fun flag(key: String) = values.getValue(key) as Boolean
    fun number(key: String) = values.getValue(key) as Int
    fun long(key: String) = values.getValue(key) as Long
    val ringtone = values.getValue("ringtone") as String
    val sort = SortType.entries[number("sortTypeEnum")]
    val pictures = ShowPictures.entries[number("showPicturesEnum")]
    val quote = QuoteStyle.entries[number("quoteStyle")]
    val expunge = Expunge.entries[number("expungePolicy")]
    val selection = SpecialFolderSelection.entries[number("folderSelection")]
    val light = NotificationLight.entries[number("notificationLight")]
    fun mode(key: String) = FolderMode.entries[number(key)]
}
