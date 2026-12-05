package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Outline
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.widget.TooltipCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.ToolbarIconAction

/** A second presentation of the toolbar folder chooser, using the same account-scoped destinations. */
internal class HomeFolderRail(
    context: Context,
    private val model: DrawerContract.ViewModel,
) : RecyclerView(context) {
    private val names = HomeFolderNames(context)
    private val entries = Entries()
    private var folders: ImmutableList<DisplayFolder>? = null
    private var accountId: AccountId? = null
    private var selectedId: String? = null
    private var rows: List<Row> = emptyList()
    private var dark = context.nativeThemeIsDark()
    private var colors = context.nativeSemanticPalette(dark)
    private val pillOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val inset = (4 * resources.displayMetrics.density).roundToInt()
                .coerceAtMost(minOf(view.width, view.height) / 2)
            outline.setRoundRect(inset, inset, view.width - inset, view.height - inset, view.height / 2f)
        }
    }

    private data class Row(val folder: DisplayFolder, val label: String, val icon: Int, val selected: Boolean) {
        val id get() = folder.folderId
    }
    private class Holder(val button: ToolbarIconAction) : ViewHolder(button) {
        var boundId: String? = null
        var icon = 0
        var selection: NativeWindowBackdrop? = null
    }

    init {
        layoutManager = LinearLayoutManager(context)
        adapter = entries
        itemAnimator = null
    }

    fun bind(state: DrawerContract.State) {
        if (state.folders === folders && state.selectedAccountId == accountId) {
            if (state.selectedFolderId == selectedId) return
            rows = rows.map { row ->
                val selected = row.id == state.selectedFolderId
                if (row.selected == selected) row else row.copy(selected = selected)
            }
        } else {
            folders = state.folders
            accountId = state.selectedAccountId
            rows = project(state)
        }
        selectedId = state.selectedFolderId
        entries.submitList(rows)
    }

    private fun project(state: DrawerContract.State): List<Row> {
        val seen = HashSet<String>()
        val result = ArrayList<Row>()
        for (folder in state.folders) {
            if (!folder.isChoiceFor(state.selectedAccountId)) continue
            if (!seen.add(folder.folderId)) return emptyList()
            result.add(Row(folder, names.label(folder), folderIcon(folder), folder.folderId == state.selectedFolderId))
        }
        return result
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        dark = context.nativeThemeIsDark()
        colors = context.nativeSemanticPalette(dark)
        folders = null // Locale changes can change labels without changing the folder list.
        bind(model.state.value)
        entries.notifyItemRangeChanged(0, entries.itemCount)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            for (i in 0 until childCount) (getChildAt(i) as? ToolbarIconAction)?.cancelInput()
        }
    }

    private inner class Entries : ListAdapter<Row, Holder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(oldItem: Row, newItem: Row) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem === newItem ||
            oldItem.label == newItem.label && oldItem.icon == newItem.icon && oldItem.selected == newItem.selected
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val button = ToolbarIconAction(parent.context, null, "", AppCompatR.attr.isLightTheme).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (48 * resources.displayMetrics.density).roundToInt())
                outlineProvider = pillOutline
                clipToOutline = true
            }
            return Holder(button).also { holder ->
                button.bindAction(true) {
                    val position = holder.bindingAdapterPosition
                    val id = holder.boundId
                    if (id != null && position != NO_POSITION && getItem(position).id == id) {
                        // Resolve against current validated rows, even if ListAdapter hasn't applied their diff.
                        bind(model.state.value)
                        val row = rows.getOrNull(position)?.takeIf { it.id == id } ?: rows.firstOrNull { it.id == id }
                        if (row != null) model.event(DrawerContract.Event.OnFolderClick(row.folder))
                    }
                }
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = getItem(position)
            val button = holder.button
            if (holder.boundId != row.id) {
                if (holder.boundId != null) button.cancelInput()
                holder.boundId = row.id
            }
            if (holder.icon != row.icon) {
                button.bindGlyph(context.getDrawable(row.icon), 24f)
                holder.icon = row.icon
            }
            if (button.contentDescription != row.label) {
                button.contentDescription = row.label
                TooltipCompat.setTooltipText(button, row.label)
            }
            button.isSelected = row.selected
            button.background = if (row.selected) {
                holder.selection?.also { it.bind(colors.pageSelection, dark) }
                    ?: NativeWindowBackdrop.foreground(colors.pageSelection, dark).also { holder.selection = it }
            } else {
                null
            }
            button.bindInk(if (row.selected) colors.onPrimaryContainer else colors.onSurface)
        }

        override fun onViewRecycled(holder: Holder) {
            holder.button.cancelInput()
            holder.boundId = null
            super.onViewRecycled(holder)
        }
    }
}
