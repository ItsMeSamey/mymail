package app.smallthings.email.legacy.activity

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun LocalMessageSearch.resolveAccount(
    currentAccount: LegacyAccount?,
    accountManager: LegacyAccountManager,
): LegacyAccount? {
    return if (searchAllAccounts()) {
        null
    } else {
        accountIds.singleOrNull()
            ?.let { accountManager.findById(it) }
            ?: currentAccount
    }
}

/** View-local pixels for layout and input. Only the preferred widths survive density changes. */
internal class MailAdaptivePanes {
    private var folderDp = 64f
    private var feedDp = 320f
    private val widths = IntArray(5)
    private val starts = IntArray(5)
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var scale = 1f
    private var mirrored = false
    private var rail = true
    private var split = false
    private var folderMin = 0
    private var feedMin = 0
    private var readerMin = 0
    private var content = 0
    private var drag: Drag? = null

    private class Drag(val divider: Int, val origin: Int, var initial: Int? = null)

    fun left(part: Int) = starts[part]
    fun width(part: Int) = widths[part]
    fun savedWidths() = floatArrayOf(folderDp, feedDp)

    fun restoreWidths(folders: Float, feed: Float) {
        if (folders.isFinite() && folders > 0) folderDp = folders
        if (feed.isFinite() && feed > 0) feedDp = feed
        endDrag()
        if (split) positionPanes()
    }

    private fun px(dp: Float) = (dp * scale).roundToInt()

    fun layout(
        width: Int,
        height: Int,
        density: Float,
        fontScale: Float,
        rtl: Boolean,
        reader: Boolean,
        landscape: Boolean,
        folderRailEnabled: Boolean,
    ): Boolean {
        viewportWidth = width
        viewportHeight = height
        scale = validDensity(density)
        mirrored = rtl
        split = usesSplit(width, height, scale, fontScale, landscape)
        if (!split || rail != folderRailEnabled) endDrag()
        rail = folderRailEnabled
        if (!split) {
            starts.fill(0)
            widths.fill(0)
            widths[if (reader) READER else FEED] = width.coerceAtLeast(0)
            return false
        }

        val font = validFont(fontScale)
        val gap = px(6f).coerceAtLeast(1).coerceAtMost(width / 8)
        widths[FOLDER_DIVIDER] = if (rail) gap else 0
        widths[FEED_DIVIDER] = gap
        content = width - gap - widths[FOLDER_DIVIDER]
        folderMin = if (rail) minOf(px(48f), content / 3) else 0
        val remaining = content - folderMin
        feedMin = minOf(px(216f * font), remaining / 2)
        readerMin = minOf(px(280f * font), remaining - feedMin)
        positionPanes()
        return true
    }

    private fun positionPanes() {
        widths[FOLDERS] = if (rail) px(folderDp).coerceIn(folderMin, content - feedMin - readerMin) else 0
        val available = content - widths[FOLDERS]
        widths[FEED] = px(feedDp).coerceIn(feedMin, available - readerMin)
        widths[READER] = available - widths[FEED]
        var offset = 0
        for (part in widths.indices) {
            starts[part] = if (mirrored) viewportWidth - offset - widths[part] else offset
            offset += widths[part]
        }
    }

    fun hitDivider(x: Int, y: Int, touch: Boolean): Int {
        if (!split || x !in 0 until viewportWidth || y !in 0 until viewportHeight) return -1
        var nearest = -1
        var best = Int.MAX_VALUE
        for (divider in FOLDER_DIVIDER..FEED_DIVIDER step 2) {
            val width = widths[divider]
            if (width == 0) continue
            val start = starts[divider]
            val distance = abs(x - (start + width / 2))
            val hit = if (touch) distance <= px(24f) else x in start until start + width
            if (hit && distance < best) {
                nearest = divider
                best = distance
            }
        }
        return nearest
    }

    private fun canResize(divider: Int) = split && (divider == FEED_DIVIDER || divider == FOLDER_DIVIDER && rail)

    fun beginDrag(divider: Int, x: Int) {
        drag = if (canResize(divider)) Drag(divider, x) else null
    }

    fun endDrag() {
        drag = null
    }

    fun dragTo(x: Int) {
        val gesture = drag ?: return
        val initial = gesture.initial ?: displayed(gesture.divider).also { gesture.initial = it }
        resize(gesture.divider, initial, x.toLong() - gesture.origin)
    }

    fun nudge(divider: Int, delta: Int) {
        if (canResize(divider)) resize(divider, displayed(divider), delta.toLong())
    }

    private fun displayed(divider: Int) = widths[if (divider == FOLDER_DIVIDER) FOLDERS else FEED]

    private fun resize(divider: Int, initial: Int, delta: Long) {
        val desired = if (mirrored) initial - delta else initial + delta
        val folders = divider == FOLDER_DIVIDER
        val min = if (folders) folderMin else feedMin
        val max = content - readerMin - widths[if (folders) FEED else FOLDERS]
        val next = desired.coerceIn(min.toLong(), max.toLong()).toInt()
        // A constrained viewport must not overwrite a larger preference on a no-op drag.
        if (next == displayed(divider)) return
        if (folders) folderDp = next / scale else feedDp = next / scale
        positionPanes()
    }

    companion object {
        const val FOLDERS = 0
        const val FOLDER_DIVIDER = 1
        const val FEED = 2
        const val FEED_DIVIDER = 3
        const val READER = 4

        private fun validDensity(value: Float) = if (value.isFinite() && value > 0f) value else 1f
        private fun validFont(value: Float) = if (value.isFinite()) value.coerceAtLeast(1f) else 1f

        fun usesSplit(width: Int, height: Int, density: Float, fontScale: Float, landscape: Boolean): Boolean {
            // The keyboard can make portrait content wider than it is tall.
            val threshold = (840f * validFont(fontScale) * validDensity(density)).roundToInt().coerceAtLeast(1)
            return width > 0 && height > 0 && (landscape || width >= threshold)
        }
    }
}
