package app.smallthings.email.core.preference.network

/** Zero disables the target or warning. All other choices are binary mebibytes. */
enum class StorageLimitKey(val key: String, val defaultMiB: Int = 0) {
    APP_CODE("appCodeWarningMiB"),
    MAIL_DATABASES("mailDatabasesWarningMiB"),
    ATTACHMENTS("attachmentCacheTargetMiB"),
    OFFLINE_MESSAGES("offlineMessageCacheTargetMiB"),
    OTHER_CACHE("otherCacheWarningMiB"),
    OTHER_DATA("otherDataWarningMiB"),
    EXPIRED_PREVIEWS("expiredPreviewCacheTargetMiB"),
    RENDERED_MESSAGES("renderedMessageCacheSizeMiB", 512);

    val isMailCacheTarget: Boolean get() = this == ATTACHMENTS || this == OFFLINE_MESSAGES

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
        val CHOICES_MIB = listOf(0, 64, 128, 256, 512, 1024, 2048, 4096)
        const val BYTES_PER_MIB = 1024L * 1024L
    }
}
