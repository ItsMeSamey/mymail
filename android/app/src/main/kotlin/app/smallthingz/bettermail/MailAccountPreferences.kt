package app.smallthingz.bettermail

import android.content.Context
import android.util.Base64
import java.security.MessageDigest

/** Device-local preferences follow the account across list reordering. */
internal class MailAccountPreferences(context: Context, host: String, user: String) {
    private val store = context.getSharedPreferences("mail.preferences", Context.MODE_PRIVATE)
    internal val id = Base64.encodeToString(MessageDigest.getInstance("SHA-256")
        .digest("${host.trim().lowercase()}\u0000${user.trim()}".toByteArray()), Base64.NO_WRAP)
    var refreshMinutes: Int
        get() = store.getInt("$id.refresh", 1)
        set(value) { store.edit().putInt("$id.refresh", value).apply() }
    var hiddenFolders: Set<String>
        get() = store.getStringSet("$id.hidden", null).orEmpty().toSet()
        set(value) { store.edit().putStringSet("$id.hidden", value.toSet()).apply() }
    val monogram get() = store.getString("$id.initials", null)
    val photo get() = store.getString("$id.photo", null)

    fun setProfile(initials: String? = null, thumbnail: String? = null) {
        store.edit().putString("$id.initials", initials).putString("$id.photo", thumbnail).apply()
    }

    fun clear() {
        store.edit().remove("$id.initials").remove("$id.photo").remove("$id.refresh").remove("$id.hidden").apply()
    }
}
