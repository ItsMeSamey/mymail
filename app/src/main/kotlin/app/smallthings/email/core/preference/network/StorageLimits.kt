package app.smallthings.email.core.preference.network

import app.smallthings.email.core.preference.LiveSettings

/** Zero disables the target or warning. All other choices are binary mebibytes. */
enum class StorageLimitKey {
    APP_CODE, MAIL_DATABASES, ATTACHMENTS, OFFLINE_MESSAGES,
    OTHER_CACHE, OTHER_DATA, EXPIRED_PREVIEWS, RENDERED_MESSAGES;

    val key: String get() = LiveSettings.limits[ordinal].key
    val defaultMiB: Int get() = LiveSettings.limits[ordinal].defaultMiB
    val isMailCacheTarget: Boolean get() = LiveSettings.limits[ordinal].mailTarget

    companion object {
        private val byKey = entries.associateBy { it.key }
        fun fromKey(key: String): StorageLimitKey? = byKey[key]
    }
}

class StorageLimits private constructor(private val values: Map<StorageLimitKey, Int>) {
    constructor() : this(emptyMap())

    fun value(key: StorageLimitKey): Int = values[key] ?: key.defaultMiB

    fun withValue(key: StorageLimitKey, mib: Int): StorageLimits {
        require(mib in CHOICES_MIB)
        return StorageLimits(if (mib == key.defaultMiB) values - key else values + (key to mib))
    }

    override fun equals(other: Any?): Boolean = other is StorageLimits && values == other.values
    override fun hashCode(): Int = values.hashCode()

    companion object {
        val CHOICES_MIB = LiveSettings.sizes
        const val BYTES_PER_MIB = 1024L * 1024L
    }
}
