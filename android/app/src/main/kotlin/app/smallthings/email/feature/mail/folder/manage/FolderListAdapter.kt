package app.smallthings.email.legacy.ui.managefolders

import android.icu.text.ListFormatter
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.preference.PreferenceDataStore
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.compat.legacy.mailstore.FolderSettingsChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.legacy.helper.SingleLiveEvent
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import app.smallthings.email.legacy.ui.settings.bindNativeSettingsPanel
import app.smallthings.email.legacy.ui.settings.createNativeSettingsActionRow
import app.smallthings.email.legacy.ui.settings.unbindSettingsItem
import app.smallthings.email.piisafe.annotation.PiiSafe
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.fold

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

/** Android toolbar, saved state, and Back binding for both folder catalogs. */
internal class FolderCatalogSearch(private val managed: Boolean, private val changed: () -> Unit) {
    var query = ""
        private set
    private var expanded = false
    private var item: MenuItem? = null
    val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { item?.collapseActionView() }
    }

    fun restore(saved: Bundle?) {
        query = saved?.getString("folderQuery").orEmpty()
        expanded = saved?.getBoolean("folderSearchExpanded") == true
    }

    fun save(state: Bundle) {
        state.putString("folderQuery", query)
        state.putBoolean("folderSearchExpanded", expanded)
    }

    fun bind(menu: Menu, hint: CharSequence, postOn: () -> View, replay: () -> Boolean, current: () -> Boolean = { true }) {
        clear()
        val entry = menu.findItem(R.id.filter_folders)
        item = entry
        val field = entry.actionView as NativeSearchView
        if (!managed) field.maxWidth = Int.MAX_VALUE
        field.queryHint = hint
        field.setQuery(query, false)
        fun dispatch(event: Int, input: String = ""): Boolean {
            val admitted = (event == 1 || event == 2) && current()
            when (FolderRoleBackend.catalogSearch(event, managed, admitted)) {
                1 -> { expanded = true; back.isEnabled = true }
                2 -> { expanded = false; back.isEnabled = false; update("") }
                3 -> update(input)
            }
            return true
        }
        field.setOnQueryTextListener(object : NativeSearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String) = dispatch(2, newText)
            override fun onQueryTextSubmit(query: String) = dispatch(3, query)
        })
        entry.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem) = dispatch(0)
            override fun onMenuItemActionCollapse(item: MenuItem) = dispatch(1)
        })
        if (expanded) postOn().post { if (item === entry && replay()) entry.expandActionView() }
    }

    private fun update(value: String) {
        if (query == value) return
        query = value
        changed()
    }

    fun clear() {
        (item?.actionView as? NativeSearchView)?.setOnQueryTextListener(null)
        item?.setOnActionExpandListener(null)
        item = null
        back.isEnabled = false
    }
}

internal class FolderSettingsDataStore(
    private val writer: FolderSettingsWriter,
    private val accountId: AccountId,
    folder: FolderDetails,
) : PreferenceDataStore() {
    private val folderId = folder.folder.id
    private val owners = arrayOfNulls<Any>(5)
    private val frame = folder.bits().let { intArrayOf(it, 0, it, 0, 0, 0, 0, -1, 0) }
    private val writeUpdates = MutableLiveData<Unit>()
    val updates: LiveData<Unit> = writeUpdates
    private val writeFailures = SingleLiveEvent<Unit>()
    val saveFailures: LiveData<Unit> = writeFailures

    private fun slot(key: String?) = when (key) {
        "folder_settings_in_top_group" -> 0
        "folder_settings_sync" -> 1
        "folder_settings_notifications" -> 2
        "folder_settings_push" -> 3
        "folder_settings_visible" -> 4
        else -> error("Unknown key: $key")
    }

    private fun FolderDetails.bits(): Int =
        (if (isInTopGroup) 1 else 0) or (if (isSyncEnabled) 2 else 0) or
            (if (isNotificationsEnabled) 4 else 0) or (if (isPushEnabled) 8 else 0) or (if (isVisible) 16 else 0)

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        frame[2] and (1 shl slot(key)) != 0

    fun refresh(details: FolderDetails) {
        check(details.folder.id == folderId)
        publish(FolderRoleBackend.folderToggles(frame, event = 0, snapshot = details.bits()))
    }

    private fun publish(effects: Int) {
        if (effects and 1 != 0) writeUpdates.value = Unit
        if (effects and 2 != 0) writeFailures.value = Unit
    }

    override fun putBoolean(key: String?, value: Boolean) {
        val index = slot(requireNotNull(key))
        val update = when (index) {
            0 -> PartialUpdatableFolderDetails(folderId, inTopGroup = value)
            1 -> PartialUpdatableFolderDetails(folderId, syncEnabled = value)
            2 -> PartialUpdatableFolderDetails(folderId, notificationsEnabled = value)
            3 -> PartialUpdatableFolderDetails(folderId, isPushEnabled = value)
            4 -> PartialUpdatableFolderDetails(folderId, visible = value)
            else -> error("Unknown key: $key")
        }

        val ticket = Any()
        FolderRoleBackend.folderToggles(frame, 1, index, value)
        owners[index] = ticket
        writer.save(accountId, update) { result ->
            val effects = FolderRoleBackend.folderToggles(
                frame, 2, index, result.saved, owners[index] === ticket, result.details?.bits() ?: -1,
            )
            if (effects and 4 != 0) owners[index] = null
            publish(effects)
        }
    }
}

internal class FolderSettingsWriter(
    private val repository: FolderDetailsRepository,
    private val appScope: CoroutineScope,
    private val stores: MessageStoreManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    private val operations = Mutex()

    suspend fun load(accountId: AccountId, folderId: Long): FolderDetails? = operations.withLock {
        withContext(ioDispatcher) { loadDetails(accountId, folderId) }
    }

    /** Register before the first load so a commit racing initial display always produces another read. */
    suspend fun observe(accountId: AccountId, folderId: Long, receive: suspend (FolderDetails?) -> Unit) {
        callbackFlow {
            val listener = FolderSettingsChangedListener { trySend(Unit) }
            var retryDelay = 1_000L
            while (true) {
                val store = onRepositoryFailure(null) {
                    stores.getMessageStore(accountId).also { it.addFolderSettingsChangedListener(listener) }
                }
                trySend(Unit)
                if (store != null) {
                    awaitClose { store.removeFolderSettingsChangedListener(listener) }
                    return@callbackFlow
                }
                delay(retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(30_000L)
            }
        }.buffer(Channel.CONFLATED).flowOn(ioDispatcher).firstOrNull {
            // Keep delivery in the same order as native write callbacks. A suspended old read
            // must not overwrite the readback of a newer native save.
            var retryDelay = 1_000L
            var read: FolderRead?
            do {
                read = operations.withLock {
                    val result = withContext(ioDispatcher) { readFolder(accountId, folderId) }
                    if (result != null) receive(result.details)
                    result
                }
                if (read == null) {
                    delay(retryDelay)
                    retryDelay = (retryDelay * 2).coerceAtMost(30_000L)
                }
            } while (read == null)
            read.details == null
        }
    }

    fun save(
        accountId: AccountId,
        update: PartialUpdatableFolderDetails,
        onComplete: (FolderSettingWriteResult) -> Unit,
    ) {
        // Take the lock or join its queue in admission order, before dispatching any database work.
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            operations.withLock {
                val result = withContext(ioDispatcher) { saveAndReload(accountId, update) }
                withContext(mainDispatcher) { onComplete(result) }
            }
        }
    }

    private suspend fun saveAndReload(
        accountId: AccountId,
        update: PartialUpdatableFolderDetails,
    ): FolderSettingWriteResult {
        val saved = onRepositoryFailure(false) {
            repository.update(accountId, update).fold(onSuccess = { true }, onFailure = { false })
        }
        val details = loadDetails(accountId, update.folderId)
        return FolderSettingWriteResult(details, saved && details != null)
    }

    private suspend fun loadDetails(accountId: AccountId, folderId: Long): FolderDetails? =
        readFolder(accountId, folderId)?.details

    // A successful missing-row lookup closes the screen; a transient refresh failure retains its current values.
    private suspend fun readFolder(accountId: AccountId, folderId: Long): FolderRead? = onRepositoryFailure(null) {
        repository.findById(accountId, folderId).fold(onSuccess = { FolderRead(it) }, onFailure = { error ->
            if (error is FolderError.AccountNotFound || error == FolderError.NotFound) FolderRead(null) else null
        })
    }

    @PiiSafe.HasPii
    private data class FolderRead(val details: FolderDetails?)

    @Suppress("TooGenericExceptionCaught")
    private inline fun <T> onRepositoryFailure(fallback: T, operation: () -> T): T = try {
        operation()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Log.w("FolderSettingsWriter", "Folder settings operation failed")
        fallback
    }
}

@PiiSafe.HasPii
internal data class FolderSettingWriteResult(val details: FolderDetails?, val saved: Boolean)
