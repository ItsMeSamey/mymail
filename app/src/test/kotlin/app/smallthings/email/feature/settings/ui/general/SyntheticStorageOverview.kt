package app.smallthings.email.legacy.ui.settings.general

internal fun syntheticOverview(database: Long?, attachments: Long?, images: Long?): StorageOverview {
    val readings = StorageCategory.entries.associateWith {
        when (it) {
            StorageCategory.MAIL_DATABASES -> database
            StorageCategory.ATTACHMENTS -> attachments
            StorageCategory.REMOTE_IMAGES -> images
            else -> 0L
        }
    }
    val total = readings.values.filterNotNull().sum()
    val complete = readings.values.none { it == null }
    return StorageOverview(total, false, readings, cacheBytes = images, appBytes = 0L,
        dataBytes = total.takeIf { complete }, breakdownMatchesTotal = complete,
        nonCacheDataBytes = if (complete && images != null) total - images else null)
}
