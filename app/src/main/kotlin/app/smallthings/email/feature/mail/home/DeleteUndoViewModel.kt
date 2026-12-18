package app.smallthings.email.legacy.activity

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.smallthings.email.legacy.controller.UiDeleteRow
import app.smallthings.email.legacy.controller.UiMessageDeletion
import kotlinx.coroutines.launch

/** Only live window state. Process recreation cannot replay an uncommitted deletion. */
internal class DeleteUndoViewModel : ViewModel() {
    class Group(val entries: List<UiMessageDeletion>) {
        val count = entries.flatMap { it.rows }.toSet().size
        val holdsOutbox = entries.any { it.holdsOutbox }
    }

    var current: Group? = null
        private set

    fun add(ticket: UiMessageDeletion) {
        ticket.publish()
        current = Group(current?.entries.orEmpty() + ticket)
    }

    val failures = MutableLiveData(0)

    fun recordFailures(count: Int) {
        if (count > 0) failures.value = (failures.value ?: 0) + count
    }

    fun consumeFailures(): Int {
        if (current != null) return 0
        val count = failures.value ?: 0
        if (count != 0) failures.value = 0
        return count
    }

    fun undo() {
        val group = current ?: return
        current = null
        group.entries.forEach { ticket ->
            ticket.undo { failed -> if (failed > 0) viewModelScope.launch { recordFailures(failed) } }
        }
    }

    fun abandon() {
        val group = current ?: return
        current = null
        group.entries.forEach { it.abandon() }
    }

    fun submit() {
        val group = current ?: return
        current = null
        val submitted = mutableSetOf<UiDeleteRow>()
        group.entries.forEach { ticket ->
            val selected = ticket.rows.filterTo(mutableSetOf(), submitted::add)
            ticket.submit(selected) { failed -> if (failed > 0) viewModelScope.launch { recordFailures(failed) } }
        }
    }

    fun hostStopped(changingConfigurations: Boolean) {
        if (!changingConfigurations && current?.holdsOutbox == true) abandon()
    }

    override fun onCleared() = abandon()
}
