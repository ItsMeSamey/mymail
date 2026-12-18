package app.smallthings.email.legacy.ui.settings.general

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

internal enum class StorageCategory {
    APP_CODE, MAIL_DATABASES, ATTACHMENTS, OFFLINE_MESSAGES, REMOTE_IMAGES, OTHER_CACHE, OTHER_DATA, RENDERED_MESSAGES,
}

internal val visibleStorageCategories = StorageCategory.entries.filter { it != StorageCategory.APP_CODE }

internal data class StorageOverview(
    val totalBytes: Long?,
    val estimated: Boolean,
    val categories: Map<StorageCategory, Long?>,
    val cacheBytes: Long? = null,
    val eligibleBytes: Map<StorageCategory, Long?> = emptyMap(),
    val appBytes: Long? = null,
    val dataBytes: Long? = null,
    val breakdownMatchesTotal: Boolean = false,
    val unattributedBytes: Long? = null,
    val otherVolumesBytes: Long? = null,
    val installVolume: PackageBytes? = null,
    val installVolumeTotalBytes: Long? = null,
    val nonCacheDataBytes: Long? = null,
)

internal data class StorageItem(
    val id: String,
    val label: String,
    val detail: String?,
    val bytes: Long?,
    val removable: Boolean,
    val browsable: Boolean = false,
)

internal data class StoragePage(val items: List<StorageItem>, val next: String?)

internal interface LocalStorageManager {
    suspend fun overview(): StorageOverview
    fun overviewUpdates(): Flow<StorageOverview> = flow { emit(overview()) }
    fun cachedOverview(): StorageUsageReport? = null
    suspend fun readApprovedOverview(accounts: Set<String>): StorageOverview
    suspend fun list(category: StorageCategory, after: String? = null): StoragePage
    suspend fun listGroup(category: StorageCategory, id: String, after: String? = null): StoragePage = StoragePage(emptyList(), null)
    suspend fun remove(category: StorageCategory, id: String): Boolean
}

internal data class MailQuotaPlan(val eligibleBytes: Long, val candidates: List<StorageItem>)

internal interface MailPartQuotaStore {
    suspend fun plan(category: StorageCategory, limit: Int = 32, targetBytes: Long = 0L): MailQuotaPlan
    suspend fun remove(category: StorageCategory, id: String, stillAllowed: () -> Boolean = { true }): Boolean
}
