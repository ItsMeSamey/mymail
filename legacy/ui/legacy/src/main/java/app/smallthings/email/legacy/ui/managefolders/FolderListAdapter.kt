package app.smallthings.email.legacy.ui.managefolders

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.bindNativeSettingsPanel
import app.smallthings.email.legacy.ui.settings.createNativeSettingsActionRow
import java.util.Locale

internal data class FolderListItem(
    val folderId: Long,
    val folderIconResource: Int,
    val displayName: String,
    val first: Boolean = false,
    val last: Boolean = false,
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
            bindNativeSettingsPanel(itemView, first = item.first, last = item.last)
            row.bind(
                title = item.displayName,
                icon = row.context.getDrawable(item.folderIconResource),
                onClick = openFolder,
            )
        }

        fun unbind() {
            row.bind(title = "")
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
            terms.any { it in displayName }
        }
    }
    return filtered.mapIndexed { index, folder ->
        folder.copy(first = index == 0, last = index == filtered.lastIndex)
    }
}
