package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import java.text.NumberFormat
import app.smallthings.email.android.R
import app.smallthings.email.core.preference.network.NetworkSettingKey
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits

internal val StorageCategory.titleRes: Int get() = when (this) {
    StorageCategory.APP_CODE -> R.string.storage_app_code
    StorageCategory.MAIL_DATABASES -> R.string.email_storage_mail_database
    StorageCategory.ATTACHMENTS -> R.string.email_storage_attachments
    StorageCategory.OFFLINE_MESSAGES -> R.string.storage_offline_messages
    StorageCategory.RENDERED_MESSAGES -> R.string.storage_rendered_messages
    StorageCategory.REMOTE_IMAGES -> R.string.email_storage_remote_images
    StorageCategory.OTHER_CACHE -> R.string.storage_other_cache
    StorageCategory.OTHER_DATA -> R.string.storage_other_data
}
internal val StorageCategory.explanationRes: Int get() = when (this) {
    StorageCategory.APP_CODE -> R.string.storage_code_explanation
    StorageCategory.MAIL_DATABASES -> R.string.storage_database_explanation
    StorageCategory.ATTACHMENTS -> R.string.storage_attachment_explanation
    StorageCategory.OFFLINE_MESSAGES -> R.string.storage_offline_explanation
    StorageCategory.RENDERED_MESSAGES -> R.string.storage_rendered_explanation
    StorageCategory.REMOTE_IMAGES -> R.string.storage_image_explanation
    StorageCategory.OTHER_CACHE -> R.string.storage_other_cache_explanation
    StorageCategory.OTHER_DATA -> R.string.storage_other_data_explanation
}
internal val StorageCategory.targetsCopies: Boolean
    get() = this == StorageCategory.ATTACHMENTS || this == StorageCategory.OFFLINE_MESSAGES
internal val StorageCategory.warningOnly: Boolean get() = !targetsCopies && this != StorageCategory.REMOTE_IMAGES && this != StorageCategory.RENDERED_MESSAGES
internal val StorageCategory.policyLabel: Int get() = when {
    warningOnly -> R.string.storage_warning_label
    targetsCopies -> R.string.storage_target_label
    else -> R.string.storage_image_cap_label
}
internal val StorageCategory.policyKey: String get() = if (this == StorageCategory.REMOTE_IMAGES) {
    NetworkSettingKey.RemoteImageCacheSizeMiB.value
} else {
    StorageLimitKey.valueOf(name).key
}
internal fun StorageCategory.choices(context: Context): List<Int> = if (this == StorageCategory.REMOTE_IMAGES) {
    context.resources.getStringArray(R.array.remote_image_cache_size_values).map(String::toInt)
} else {
    StorageLimits.CHOICES_MIB
}
internal fun Context.storageSize(bytes: Long?): String {
    if (bytes == null) return getString(R.string.email_storage_unavailable)
    val units = listOf(R.string.storage_bytes, R.string.storage_kib, R.string.storage_mib_size,
        R.string.storage_gib, R.string.storage_tib)
    var size = bytes.toDouble()
    var unit = 0
    while (size >= 1024 && unit < units.lastIndex) {
        size /= 1024
        unit++
    }
    val number = NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply {
        maximumFractionDigits = if (unit == 0) 0 else 1
    }.format(size)
    return getString(units[unit], number)
}

internal fun Context.limitLabel(value: Int): String =
    if (value == 0) getString(R.string.storage_off) else getString(R.string.storage_mib, value)
internal fun Context.storagePolicy(category: StorageCategory, mib: Int, bytes: Long?): String {
    val label = limitLabel(mib)
    return when {
        category == StorageCategory.RENDERED_MESSAGES && mib == 0 -> getString(R.string.storage_off)
        !category.warningOnly && !category.targetsCopies -> getString(R.string.storage_limit_at, label)
        category.targetsCopies && mib == 0 -> getString(R.string.storage_target_off)
        category.targetsCopies -> getString(R.string.storage_target_at, label)
        mib == 0 -> getString(R.string.storage_warning_off)
        bytes != null && bytes > mib * 1_048_576L -> getString(R.string.storage_warning_exceeded, label)
        else -> getString(R.string.storage_warning_at, label)
    }
}

/** A missing category or an overlapping measurement cannot be represented as a share of the device total. */
internal fun StorageOverview.categorySlices(): List<Long>? {
    if (!breakdownMatchesTotal || totalBytes == null || totalBytes <= 0) return null
    val slices = StorageCategory.entries.map { categories[it] ?: return null }
    return slices.takeIf { it.sum() == totalBytes }
}
