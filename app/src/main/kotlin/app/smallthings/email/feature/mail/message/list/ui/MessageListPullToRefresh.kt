package app.smallthings.email.legacy.ui.messagelist

import android.os.Bundle
import android.view.View
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.smallthings.email.android.R
import androidx.recyclerview.widget.LinearLayoutManager
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.ui.utils.linearlayoutmanager.LinearLayoutManager.SavedState as LegacyInboxPosition

internal class MessageListLayoutManager(context: android.content.Context) : LinearLayoutManager(context) {
    init { MailNativeLibrary.load() }

    private var atStart = false
    private var requested = RecyclerView.NO_POSITION
    private var restoring = false
    private var legacy: LegacyInboxPosition? = null

    private external fun pinStart(
        top: Boolean, prelayout: Boolean, restoring: Boolean, count: Int, children: Int,
        target: Int, focused: Int, removed: Boolean,
    ): Boolean

    override fun scrollToPosition(position: Int) {
        requested = position
        legacy = null
        super.scrollToPosition(position)
    }

    override fun scrollToPositionWithOffset(position: Int, offset: Int) {
        requested = position
        legacy = null
        super.scrollToPositionWithOffset(position, offset)
    }

    override fun onRestoreInstanceState(state: android.os.Parcelable?) {
        if (state is LegacyInboxPosition) {
            if (requested == RecyclerView.NO_POSITION && state.position >= 0 && state.fromEnd == 0) {
                legacy = state
                super.scrollToPositionWithOffset(state.position, state.offset)
            }
        } else {
            legacy = null
            restoring = state != null
            super.onRestoreInstanceState(state)
        }
    }

    override fun onSaveInstanceState(): android.os.Parcelable? = legacy ?: super.onSaveInstanceState()

    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        val focus = focusedChild?.layoutParams as? RecyclerView.LayoutParams
        if (pinStart(atStart, state.isPreLayout, restoring || legacy != null, state.itemCount, childCount,
                requested, focus?.viewLayoutPosition ?: RecyclerView.NO_POSITION, focus?.isItemRemoved == true)) {
            // RecyclerView intercepts requests during the real layout pass. The
            // pin takes effect before fill, never via an asynchronous second jump.
            super.scrollToPositionWithOffset(0, 0)
        }
        super.onLayoutChildren(recycler, state)
    }

    override fun onLayoutCompleted(state: RecyclerView.State) {
        super.onLayoutCompleted(state)
        requested = RecyclerView.NO_POSITION
        restoring = false
        legacy = null
        captureStart()
    }

    override fun scrollVerticallyBy(dy: Int, recycler: RecyclerView.Recycler, state: RecyclerView.State): Int {
        val distance = super.scrollVerticallyBy(dy, recycler, state)
        if (dy != 0 && childCount > 0) captureStart()
        return distance
    }

    // Record physical geometry before the next adapter update shifts row IDs.
    private fun captureStart() {
        val first = if (childCount == 0) null else getChildAt(0)
        atStart = childCount == 0 || (first != null && getPosition(first) == 0 &&
            getDecoratedTop(first) - (first.layoutParams as RecyclerView.LayoutParams).topMargin == paddingTop)
    }

    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        super.calculateExtraLayoutSpace(state, extraLayoutSpace)
        // Include a zero-height notification row when restoring the first message exactly at the start.
        extraLayoutSpace[0] = maxOf(extraLayoutSpace[0], 1)
    }
}

internal fun SwipeRefreshLayout.bindMessageListRefresh(list: RecyclerView, actionLabel: String, refresh: () -> Unit) {
    // The direct child is the inset protection container. The message list owns the scroll position.
    setOnChildScrollUpCallback { _, _ ->
        val manager = list.layoutManager
        val first = list.findViewHolderForAdapterPosition(0)?.itemView
        if (manager != null && first != null && !list.hasPendingAdapterUpdates() &&
            manager.findViewByPosition(0) === first && list.getChildAdapterPosition(first) == 0
        ) {
            // A collapsed notification row contributes an item, but no pixels, to scrollbar estimates.
            val margin = (first.layoutParams as RecyclerView.LayoutParams).topMargin
            manager.getDecoratedTop(first) - margin < list.paddingTop
        } else {
            list.canScrollVertically(-1)
        }
    }
    setOnRefreshListener { refresh() }
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    val action = AccessibilityNodeInfoCompat.AccessibilityActionCompat(R.id.message_list_pull_to_refresh, actionLabel)
    ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            if (isEnabled && !isRefreshing) info.addAction(action)
        }

        override fun performAccessibilityAction(host: View, actionId: Int, args: Bundle?): Boolean {
            if (actionId != action.id) return super.performAccessibilityAction(host, actionId, args)
            if (!isEnabled || isRefreshing) return false
            isRefreshing = true
            refresh()
            return true
        }
    })
}
