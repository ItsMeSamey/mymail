package app.smallthings.email.legacy.ui.settings.general

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class RemovalResult(val removed: Int, val skipped: Int)

internal data class StorageCategoryState(
    val usage: StorageOverview? = null,
    val group: StorageItem? = null,
    val items: List<StorageItem> = emptyList(),
    val next: String? = null,
    val loading: Boolean = true,
    val usageFailed: Boolean = false,
    val listFailed: Boolean = false,
    val failedMore: Boolean = false,
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
    val removing: Boolean = false,
    val result: RemovalResult? = null,
)

/** Retains the selected owner IDs and an admitted cleanup across view recreation. */
internal class StorageCategoryModel : ViewModel() {
    private val current = MutableStateFlow(StorageCategoryState())
    val state = current.asStateFlow()
    private var reading: Job? = null

    fun load(owner: LocalStorageManager, category: StorageCategory, more: Boolean = false, groupId: String? = null) {
        val before = current.value
        if (before.removing || (more && before.loading)) return
        val cursor = if (more) before.next ?: return else null
        reading?.cancel()
        current.update { it.copy(loading = true, listFailed = false) }
        reading = viewModelScope.launch {
            val totals = if (!more && groupId == null) async { attempt { owner.overview() } } else null
            val measureGroup = if (!more && groupId != null) async {
                attempt { owner.list(category).items.firstOrNull { it.id == groupId && it.browsable } }
            } else null
            val page = attempt {
                if (groupId == null) owner.list(category, cursor) else owner.listGroup(category, groupId, cursor)
            }
            val usage = totals?.await()
            val group = measureGroup?.await()
            current.update { old ->
                val items = when {
                    page == null -> old.items
                    more -> (old.items + page.items).distinctBy { it.id }
                    else -> page.items
                }
                val selected = if (!more && page != null) {
                    old.selected.intersect(items.filter { it.removable }.map { it.id }.toSet())
                } else old.selected
                old.copy(usage = usage ?: old.usage, group = group ?: old.group,
                    usageFailed = if (more) old.usageFailed else if (groupId != null) group == null else usage == null,
                    items = items, next = if (page == null) old.next else page.next,
                    loading = false, listFailed = page == null, failedMore = more && page == null, selected = selected)
            }
        }
    }

    fun select(id: String? = null) {
        current.update { old ->
            if (old.removing || (id != null && old.items.none { it.id == id && it.removable })) old
            else old.copy(selecting = true, selected = when {
                id == null -> old.selected
                id in old.selected -> old.selected - id
                else -> old.selected + id
            }, result = null)
        }
    }

    fun cancelSelection() {
        current.update { if (it.removing) it else it.copy(selecting = false, selected = emptySet()) }
    }

    fun remove(owner: LocalStorageManager, category: StorageCategory, confirmed: Set<String>, groupId: String? = null) {
        val before = current.value
        if (before.removing || confirmed.isEmpty() || confirmed != before.selected) return
        reading?.cancel()
        current.update { it.copy(removing = true, loading = false, result = null) }
        viewModelScope.launch {
            var removed = 0
            for (id in confirmed) {
                if (attempt { owner.remove(category, id) } == true) removed++
            }
            current.update { it.copy(removing = false, selecting = false, selected = emptySet(),
                result = RemovalResult(removed, confirmed.size - removed)) }
            load(owner, category, groupId = groupId)
        }
    }

    private suspend fun <T> attempt(action: suspend () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
