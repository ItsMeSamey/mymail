package app.smallthings.email.legacy.ui.messagelist

import android.os.Bundle
import android.view.View
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.smallthings.email.android.R

internal fun SwipeRefreshLayout.bindMessageListRefresh(list: RecyclerView, actionLabel: String, refresh: () -> Unit) {
    // The direct child is the inset protection container. The message list owns the scroll position.
    setOnChildScrollUpCallback { _, _ -> list.canScrollVertically(-1) }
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
