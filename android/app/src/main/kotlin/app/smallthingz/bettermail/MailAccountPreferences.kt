package app.smallthingz.bettermail

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import java.security.MessageDigest

/** Preferences follow the account across list reordering. */
internal class MailAccountPreferences(context: Context, host: String, user: String) {
    private val store = context.getSharedPreferences("mail.preferences", Context.MODE_PRIVATE)
    internal val id = Base64.encodeToString(MessageDigest.getInstance("SHA-256")
        .digest("${host.trim().lowercase()}\u0000${user.trim()}".toByteArray()), Base64.NO_WRAP)
    var refreshMinutes: Int
        get() = store.getInt("$id.refresh", 15)
        set(value) { store.edit().putInt("$id.refresh", value).apply() }
    var hiddenFolders: Set<String>
        get() = store.getStringSet("$id.hidden", null).orEmpty().toSet()
        set(value) { store.edit().putStringSet("$id.hidden", value.toSet()).apply() }
    var label: String?
        get() = store.getString("$id.label", null)
        set(value) = synchronized(store) {
            require(value == null || validAccountLabel(value))
            store.edit().putString("$id.label", value).apply()
        }
    val monogram get() = store.getString("$id.initials", null)?.takeIf { it.isNotEmpty() }
    val photo get() = store.getString("$id.photo", null)

    // Keep existing photo/initials keys. A stored empty monogram explicitly
    // clears an avatar, while no keys means this device has made no choice.
    val avatar: String? get() = synchronized(store) {
        photo?.let { "jpeg:$it" } ?: store.getString("$id.initials", null)?.let {
            if (it.isEmpty()) "" else "initials:$it"
        }
    }

    fun setProfile(initials: String? = null, thumbnail: String? = null) = synchronized(store) {
        require(initials == null || thumbnail == null && validInitials(initials))
        store.edit().putString("$id.initials", if (thumbnail == null) initials.orEmpty() else null)
            .putString("$id.photo", thumbnail).apply()
    }

    fun adoptProfile(isAvatar: Boolean, before: String?, value: String): Boolean = synchronized(store) {
        if (value == before || (if (isAvatar) avatar else label) != before) return false
        when {
            !isAvatar -> label = value
            value.isEmpty() -> setProfile()
            value.startsWith("initials:") -> setProfile(initials = value.removePrefix("initials:"))
            else -> setProfile(thumbnail = value.removePrefix("jpeg:"))
        }
        true
    }

    fun clear() = synchronized(store) {
        store.edit().remove("$id.label").remove("$id.initials").remove("$id.photo")
            .remove("$id.refresh").remove("$id.hidden").remove("$id.receipt").apply()
    }
}

internal fun validAccountLabel(value: String) = value.length <= 60 && value.codePoints().allMatch {
    it !in 0xd800..0xdfff && !Character.isISOControl(it)
}

internal fun validInitials(value: String) = value.length <= 4 && value.codePointCount(0, value.length) in 1..2 &&
    value.trim() == value && validAccountLabel(value)

internal const val MAX_AVATAR_BYTES = 23500

// Inspect the encoded size, type and dimensions before allocating any pixels.
// Both the sync worker and the local thumbnail renderer use this gate.
internal fun decodeAccountPhoto(encoded: String) = runCatching {
    require(encoded.length in 4..((MAX_AVATAR_BYTES + 2) / 3 * 4) && encoded.length % 4 == 0)
    val bytes = Base64.decode(encoded, Base64.NO_WRAP)
    require(bytes.size in 4..MAX_AVATAR_BYTES && Base64.encodeToString(bytes, Base64.NO_WRAP) == encoded)
    require(bytes[0] == (-1).toByte() && bytes[1] == 0xd8.toByte() &&
        bytes[bytes.lastIndex - 1] == (-1).toByte() && bytes.last() == 0xd9.toByte())
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outMimeType == "image/jpeg" && bounds.outWidth == 144 && bounds.outHeight == 144)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.takeIf { it.width == 144 && it.height == 144 }
}.getOrNull()
