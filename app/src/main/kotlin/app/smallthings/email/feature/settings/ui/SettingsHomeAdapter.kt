package app.smallthings.email.legacy.ui.settings

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.ViewCompat
import androidx.core.view.isGone
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.ui.settings.general.ApplicationThemeView
import app.smallthings.email.legacy.ui.settings.general.ReverbSectionTitle
import app.smallthings.email.legacy.view.DraggableFrameLayout
import org.smallthingz.ui.SettingsHome
import org.smallthingz.ui.SettingsHome.Action
import org.smallthingz.ui.SettingsHome.Row

internal class SettingsHomeAdapter(
    private val list: RecyclerView,
    private val settings: DisplayCoreSettingsPreferenceManager,
    private val dropdowns: ReverbDropdownOwner,
    initialAccounts: List<SettingsAccount>,
    private val open: (Action, SettingsAccount?) -> Unit,
    private val selectTheme: (AppTheme) -> Boolean,
    private val saveMove: (AccountId, Int, List<AccountId>) -> Unit,
) : RecyclerView.Adapter<SettingsHomeAdapter.Holder>() {
    var accounts = initialAccounts.toList()
        private set
    private var model = project(accounts)
    var startDrag: ((RecyclerView.ViewHolder) -> Unit)? = null
    private var dragged: Row? = null
    private var dragHolder: Holder? = null
    private var origin = RecyclerView.NO_POSITION

    init { setHasStableIds(true) }

    private fun project(accounts: List<SettingsAccount>, previous: SettingsHome? = null): SettingsHome {
        val pairs = LongArray(accounts.size * 2)
        accounts.forEachIndexed { i, account ->
            account.id.value.toLongs { hi, lo ->
                pairs[2 * i] = hi
                pairs[2 * i + 1] = lo
            }
        }
        return SettingsHome(BuildConfig.FEATURE_DEBUG, pairs, previous)
    }

    fun publish(next: List<SettingsAccount>) {
        val snapshot = next.toList()
        model = project(snapshot, model)
        accounts = snapshot
        dragged = null
        dragHolder = null
        notifyDataSetChanged()
    }

    val toolbarAction: Action get() = model.toolbarAction()
    override fun getItemCount() = model.size()
    override fun getItemId(position: Int) = model.id(position)
    fun row(position: Int): Row = model.row(position)
    private fun current(row: Row, at: Int) = list.adapter === this && model.current(row, at)

    override fun getItemViewType(position: Int): Int = when (model.action(position)) {
        Action.Account -> R.layout.account_list_item
        Action.Accounts, Action.Backup -> R.layout.text_divider_list_item
        Action.Theme -> R.layout.preference_application_theme
        else -> R.layout.text_icon_list_item
    }

    internal abstract class Holder(view: View) : RecyclerView.ViewHolder(view) {
        var bound: Row? = null
        abstract fun bind(row: Row, same: Boolean)
        open fun clear() {}
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        if (viewType == R.layout.text_divider_list_item) {
            val section = ReverbSectionTitle(parent.context, "", R.id.text)
            section.layoutParams = RecyclerView.LayoutParams(-1, -2)
            return object : Holder(section) {
                override fun bind(row: Row, same: Boolean) {
                    val title = if (row.action == Action.Accounts) R.string.accounts_title else R.string.settings_list_backup_category
                    section.bind(section.context.getString(title))
                }
            }
        }
        val view = LayoutInflater.from(parent.context).inflate(viewType, parent, false) as ViewGroup
        if (viewType == R.layout.preference_application_theme) {
            val field = ApplicationThemeView(view.context, settings)
            view.findViewById<FrameLayout>(R.id.application_theme_selector).addView(field, FrameLayout.LayoutParams(-1, -2))
            return object : Holder(view) {
                override fun bind(row: Row, same: Boolean) {
                    field.bindOwner(enabled = true, owner = dropdowns) { current(row, bindingAdapterPosition) && selectTheme(it) }
                }
                override fun clear() { field.bindOwner(enabled = false, owner = null) { false } }
            }
        }
        view.isClickable = false
        return ActionHolder(view, viewType == R.layout.account_list_item)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = row(position)
        val same = model.current(holder.bound, position)
        if (!same) holder.bound = row
        holder.bind(row, same)
    }

    override fun onViewRecycled(holder: Holder) {
        holder.clear()
        holder.bound = null
    }

    private inner class ActionHolder(view: ViewGroup, accountRow: Boolean) : Holder(view) {
        private val handle = if (accountRow) view.findViewById<ImageView>(R.id.drag_handle) else null
        private val control = createNativeSettingsActionRow(view)
        private var up = View.NO_ID
        private var down = View.NO_ID

        init {
            handle?.let { handle ->
                (handle.parent as? ViewGroup)?.removeView(handle)
                val size = (48f * view.resources.displayMetrics.density).toInt()
                handle.setPadding(0, 0, 0, 0)
                handle.filterTouchesWhenObscured = true
                control.setAccessory(handle, FrameLayout.LayoutParams(size, size))
                handle.setOnTouchListener { _, event ->
                    val row = bound
                    if (event.action != MotionEvent.ACTION_DOWN || row == null || !current(row, bindingAdapterPosition)) false
                    else { startDrag?.invoke(this); true }
                }
            }
        }

        override fun bind(row: Row, same: Boolean) {
            val owner = checkNotNull(bound)
            bindNativeSettingsPanel(itemView, owner, row.first, row.last)
            if (!same) {
                val account = accounts.getOrNull(row.account)
                val (caption, icon) = when (row.action) {
                    Action.Account -> requireNotNull(account).let { (it.name ?: it.email) to Icons.Outlined.Mail }
                    Action.MessageList -> caption(R.string.messagelist_preferences, Icons.Outlined.Inbox)
                    Action.Interactions -> caption(R.string.interaction_preferences, Icons.Outlined.TouchApp)
                    Action.Storage -> caption(R.string.email_storage_preferences, Icons.Outlined.Save)
                    Action.Debug -> caption(R.string.debug_preferences, Icons.Outlined.BugReport)
                    Action.ConnectedApps -> caption(R.string.mcp_connected_apps, R.drawable.mcp_agent_access_icon)
                    Action.AddAccount -> caption(R.string.add_account_action, Icons.Outlined.Add)
                    Action.Export -> caption(R.string.settings_export_title, Icons.Outlined.Upload)
                    Action.Import -> caption(R.string.settings_import_title, Icons.Outlined.Download)
                    else -> error("Unexpected settings action: ${row.action}")
                }
                control.bind(caption, account?.email?.takeIf { account.name != null }, itemView.context.getDrawable(icon)) {
                    if (current(owner, bindingAdapterPosition)) open(owner.action, account)
                }
                handle?.contentDescription = itemView.context.getString(R.string.reverb_settings_reorder_account, caption)
            }
            if (handle != null) {
                handle.isGone = !row.up && !row.down
                clearActions()
                if (row.up) up = moveAction(owner, -1, R.string.reverb_settings_move_account_up)
                if (row.down) down = moveAction(owner, 1, R.string.reverb_settings_move_account_down)
            }
        }

        private fun caption(label: Int, icon: Int) = itemView.context.getString(label) to icon

        private fun moveAction(row: Row, offset: Int, label: Int) =
            ViewCompat.addAccessibilityAction(control, itemView.context.getString(label)) { _, _ ->
                commitMove(row, bindingAdapterPosition, offset)
            }

        private fun clearActions() {
            if (up != View.NO_ID) ViewCompat.removeAccessibilityAction(control, up)
            if (down != View.NO_ID) ViewCompat.removeAccessibilityAction(control, down)
            up = View.NO_ID
            down = View.NO_ID
        }

        override fun clear() {
            clearActions()
            control.unbindSettingsItem()
        }
    }

    fun commitMove(row: Row, at: Int, offset: Int): Boolean {
        if (!current(row, at)) return false
        val to = model.destination(row, at, offset)
        if (to < 0) return false
        saveMove(accounts[row.account].id, to, accounts.map { it.id })
        return true
    }

    fun moveRow(row: Row, from: Int, to: Int): Boolean {
        if (!current(row, from) || !model.move(row, from, to)) return false
        // Move neighbours around the attached handle, including when reversing direction.
        if (from < to) for (i in from + 1..to) notifyItemMoved(i, i - 1)
        if (to < from) for (i in from - 1 downTo to) notifyItemMoved(i, i + 1)
        if (from != to) notifyItemRangeChanged(minOf(from, to), kotlin.math.abs(from - to) + 1, Unit)
        return true
    }

    val drag = object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun getDragDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
            val at = viewHolder.bindingAdapterPosition
            val bound = (viewHolder as? Holder)?.bound ?: return 0
            if (!current(bound, at)) return 0
            val row = row(at)
            return (if (row.up) ItemTouchHelper.UP else 0) or (if (row.down) ItemTouchHelper.DOWN else 0)
        }
        override fun onSelectedChanged(holder: RecyclerView.ViewHolder?, state: Int) {
            super.onSelectedChanged(holder, state)
            if (dragHolder !== holder) {
                val previous = dragged
                val at = dragHolder?.bindingAdapterPosition ?: RecyclerView.NO_POSITION
                dragHolder = null
                dragged = null
                if (previous != null && at != origin) commitMove(previous, at, 0)
            }
            if (state == ItemTouchHelper.ACTION_STATE_DRAG && holder is Holder) {
                dragHolder = holder
                origin = holder.bindingAdapterPosition
                dragged = holder.bound
                (holder.itemView as? DraggableFrameLayout)?.isDragged = true
            }
        }
        override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val row = dragged ?: return false
            return moveRow(row, viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
        }
        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            (viewHolder.itemView as? DraggableFrameLayout)?.isDragged = false
        }
        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}
    }
}
