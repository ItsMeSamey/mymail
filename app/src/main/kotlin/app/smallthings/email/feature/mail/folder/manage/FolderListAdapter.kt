package app.smallthings.email.legacy.ui.managefolders

import android.icu.text.ListFormatter
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.settings.bindNativeSettingsPanel
import app.smallthings.email.legacy.ui.settings.createNativeSettingsActionRow
import app.smallthings.email.legacy.ui.settings.unbindSettingsItem
import java.util.Locale

internal data class FolderListItem(
    val folderId: Long,
    val folderIconResource: Int,
    val displayName: String,
    val first: Boolean = false,
    val last: Boolean = false,
    val roles: List<String> = emptyList(),
)

internal class FolderListAdapter(
    private val openFolder: (FolderListItem) -> Unit,
) : ListAdapter<FolderListItem, FolderListAdapter.ViewHolder>(FolderDiff) {
    init {
        setHasStableIds(true)
        stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
    }

    override fun getItemId(position: Int): Long = getItem(position).folderId

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val container = FrameLayout(parent.context).apply {
            id = R.id.folder_list_item_layout
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        return ViewHolder(container)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position)) {
            val currentPosition = holder.bindingAdapterPosition
            if (currentPosition != RecyclerView.NO_POSITION) {
                openFolder(getItem(currentPosition))
            }
        }
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.unbind()
        super.onViewRecycled(holder)
    }

    class ViewHolder(container: FrameLayout) : RecyclerView.ViewHolder(container) {
        private val row = createNativeSettingsActionRow(container).apply {
            titleView.id = R.id.folder_name
            filterTouchesWhenObscured = true
        }

        fun bind(item: FolderListItem, openFolder: () -> Unit) {
            bindNativeSettingsPanel(itemView, item, first = item.first, last = item.last)
            row.bind(
                caption = item.displayName,
                detail = item.roleDetail(row.resources.configuration.locales[0]),
                icon = row.context.getDrawable(item.folderIconResource),
                onClick = openFolder,
            )
        }

        fun unbind() {
            row.unbindSettingsItem()
        }
    }

    private object FolderDiff : DiffUtil.ItemCallback<FolderListItem>() {
        override fun areItemsTheSame(oldItem: FolderListItem, newItem: FolderListItem): Boolean =
            oldItem.folderId == newItem.folderId

        override fun areContentsTheSame(oldItem: FolderListItem, newItem: FolderListItem): Boolean =
            oldItem == newItem
    }
}

internal fun FolderListAdapter.submitFilteredFolders(
    folders: List<FolderListItem>,
    query: String,
    onListReady: (List<FolderListItem>) -> Unit,
) {
    val filtered = filterFolderRows(folders, query)
    submitList(filtered) { onListReady(filtered) }
}

internal fun filterFolderRows(
    folders: List<FolderListItem>,
    query: String,
    locale: Locale = Locale.getDefault(),
): List<FolderListItem> {
    val filtered = if (query.isBlank()) {
        folders
    } else {
        val terms = query.split(' ').filter(String::isNotEmpty).map { it.lowercase(locale) }
        folders.filter { folder ->
            val displayName = folder.displayName.lowercase(locale)
            terms.any { term -> term in displayName || folder.roles.any { term in it.lowercase(locale) } }
        }
    }
    return filtered.mapIndexed { index, folder ->
        folder.copy(first = index == 0, last = index == filtered.lastIndex)
    }
}


internal fun FolderListItem.roleDetail(locale: Locale): String? {
    if (roles.isEmpty()) return null
    if (roles.size == 1) return roles.first().takeUnless { it.equals(displayName, ignoreCase = true) }
    val distinct = roles.filterNot { it.equals(displayName, ignoreCase = true) }
    return when (distinct.size) {
        0 -> null
        1 -> distinct.first()
        else -> ListFormatter.getInstance(locale).format(distinct)
    }
}
