package app.smallthings.email.legacy.ui.settings

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.isGone
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.android.R
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.drag.IDraggable
import com.mikepenz.fastadapter.items.AbstractItem
import com.mikepenz.fastadapter.listeners.TouchEventHook

internal class AccountItem(
    val account: SettingsAccount,
    override var isDraggable: Boolean,
    val moveBy: (Int) -> Boolean = { false },
) : AbstractItem<AccountItem.ViewHolder>(), IDraggable, NativeSettingsPanelItem {
    override var panelFirst = true
    override var panelLast = true
    var canMoveUp = false
    var canMoveDown = false
    override var identifier = 200L + account.accountNumber

    override val type = R.id.settings_list_account_item

    override val layoutRes = R.layout.account_list_item

    override fun getViewHolder(v: View) = ViewHolder(v)

    class ViewHolder(view: View) : FastAdapter.ViewHolder<AccountItem>(view) {
        val dragHandle: ImageView = view.findViewById(R.id.drag_handle)
        private val row = createNativeSettingsActionRow(view as ViewGroup).also { native ->
            (dragHandle.parent as? ViewGroup)?.removeView(dragHandle)
            val size = (48f * view.resources.displayMetrics.density).toInt()
            dragHandle.setPadding(0, 0, 0, 0)
            dragHandle.filterTouchesWhenObscured = true
            native.setAccessory(dragHandle, FrameLayout.LayoutParams(size, size))
        }
        var boundItem: AccountItem? = null
            private set
        private var moveUpAction = View.NO_ID
        private var moveDownAction = View.NO_ID
        val name = row.titleView
        val email = row.detailView

        override fun bindView(item: AccountItem, payloads: List<Any>) {
            bindNativeSettingsPanel(itemView, item, item.panelFirst, item.panelLast)
            val orderOnly = boundItem === item && payloads.isNotEmpty() && payloads.all { it === ORDER_CHANGED }
            if (!orderOnly) bindAccount(item)
            boundItem = item
            clearMoveActions()
            moveUpAction = if (item.canMoveUp) androidx.core.view.ViewCompat.addAccessibilityAction(
                row, row.context.getString(R.string.reverb_settings_move_account_up),
            ) { _, _ -> item.moveBy(-1) } else View.NO_ID
            moveDownAction = if (item.canMoveDown) androidx.core.view.ViewCompat.addAccessibilityAction(
                row, row.context.getString(R.string.reverb_settings_move_account_down),
            ) { _, _ -> item.moveBy(1) } else View.NO_ID
        }

        private fun bindAccount(item: AccountItem) {
            row.bind(
                caption = item.account.name ?: item.account.email,
                detail = item.account.email.takeIf { item.account.name != null },
                icon = row.context.getDrawable(Icons.Outlined.Mail),
            ) { itemView.performClick() }
            dragHandle.isGone = !item.isDraggable
            dragHandle.contentDescription = row.context.getString(
                R.string.reverb_settings_reorder_account, item.account.name ?: item.account.email,
            )
        }

        override fun unbindView(item: AccountItem) {
            boundItem = null
            clearMoveActions()
            row.unbindSettingsItem()
        }

        private fun clearMoveActions() {
            if (moveUpAction != View.NO_ID) androidx.core.view.ViewCompat.removeAccessibilityAction(row, moveUpAction)
            if (moveDownAction != View.NO_ID) androidx.core.view.ViewCompat.removeAccessibilityAction(row, moveDownAction)
            moveUpAction = View.NO_ID
            moveDownAction = View.NO_ID
        }
    }

    companion object {
        val ORDER_CHANGED = Any()
    }
}

internal class DragHandleTouchEvent(val action: (position: Int) -> Unit) : TouchEventHook<AccountItem>() {
    override fun onBind(viewHolder: RecyclerView.ViewHolder): View? {
        return if (viewHolder is AccountItem.ViewHolder) viewHolder.dragHandle else null
    }

    override fun onTouch(
        v: View,
        event: MotionEvent,
        position: Int,
        fastAdapter: FastAdapter<AccountItem>,
        item: AccountItem,
    ): Boolean {
        return if (event.action == MotionEvent.ACTION_DOWN) {
            action(position)
            true
        } else {
            false
        }
    }
}
