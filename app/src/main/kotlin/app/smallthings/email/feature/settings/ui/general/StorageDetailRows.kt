package app.smallthings.email.legacy.ui.settings.general

internal object StorageDetailRows {
    enum class Size { Unknown, Known, Calculating }
    enum class Status { Listed, Loading, Failed, Empty, Aggregate, Removing }
    enum class Page { Hidden, More, RetryFirst, RetryMore }
    enum class Item { Disabled, Inspect, Browse, Select }

    data class Usage(
        val size: Size, val eligible: Boolean, val failed: Boolean, val policy: Boolean,
        val targetNote: Boolean, val unavailableLimit: Boolean, val aboveWarning: Boolean,
    )

    data class Rows(
        val status: Status, val page: Page, val select: Boolean, val cancelSelection: Boolean,
        val remove: Boolean, val itemsEnabled: Boolean, val editPolicy: Boolean,
        val refresh: Boolean, val retryUsage: Boolean,
    )

    fun usage(
        group: Boolean, hasReading: Boolean, measuring: Boolean, failed: Boolean, bytes: Long?,
        hasEligible: Boolean, warning: Boolean, target: Boolean, limitMiB: Int?,
    ) = Usage(
        size = when {
            measuring && !hasReading -> Size.Calculating
            bytes != null && bytes >= 0 -> Size.Known
            else -> Size.Unknown
        },
        eligible = !group && hasEligible,
        failed = failed,
        policy = !group,
        targetNote = !group && target,
        unavailableLimit = !group && limitMiB == null,
        aboveWarning = !group && warning && limitMiB != null && limitMiB > 0 &&
            bytes != null && bytes > limitMiB * (1L shl 20),
    )

    fun rows(
        group: Boolean, warning: Boolean, hasItems: Boolean, hasRemovable: Boolean, selecting: Boolean,
        hasSelection: Boolean, removing: Boolean, loading: Boolean, listFailed: Boolean, failedMore: Boolean,
        hasNext: Boolean, usageFailed: Boolean,
    ) = Rows(
        status = when {
            removing -> Status.Removing
            loading -> Status.Loading
            listFailed -> Status.Failed
            hasItems -> Status.Listed
            warning && !group -> Status.Aggregate
            else -> Status.Empty
        },
        page = when {
            loading || removing -> Page.Hidden
            listFailed && failedMore -> Page.RetryMore
            listFailed -> Page.RetryFirst
            hasNext -> Page.More
            else -> Page.Hidden
        },
        select = !selecting && hasRemovable,
        cancelSelection = selecting,
        remove = !removing && hasSelection,
        itemsEnabled = !removing,
        editPolicy = !removing && !group && !selecting,
        refresh = !removing && !usageFailed && !selecting,
        retryUsage = !removing && usageFailed,
    )

    fun item(group: Boolean, selecting: Boolean, removing: Boolean, removable: Boolean, browsable: Boolean) = when {
        removing -> Item.Disabled
        selecting && removable -> Item.Select
        browsable && !group -> Item.Browse
        else -> Item.Inspect
    }
}
