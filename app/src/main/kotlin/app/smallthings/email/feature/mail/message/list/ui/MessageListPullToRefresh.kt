package app.smallthings.email.legacy.ui.messagelist

import android.os.Bundle
import android.view.View
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.smallthings.email.android.R
import app.smallthings.email.compat.ui.utils.linearlayoutmanager.LinearLayoutManager

internal class MessageListLayoutManager : LinearLayoutManager() {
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
