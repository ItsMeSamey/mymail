package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.display.DisplayFolder

internal class FolderOpening : AutoCloseable {
    private data class Row(val id: String, val icon: Int, val label: String)
    private var rows = emptyList<Row>()
    private var owner: AccountId? = null
    private var canManage = false
    private var closed = false
    var choices = emptyMap<String, DisplayFolder>()
        private set
    var selectedId: String? = null
        private set
    val ids get() = choices.keys.toList().selectedFirst(selectedId)

    fun project(
        owner: AccountId,
        selected: String?,
        choices: Map<String, DisplayFolder>,
        manage: Boolean,
        label: (DisplayFolder) -> String,
    ): MenuChange {
        if (closed) return MenuChange.RETIRE
        val current = choices[selected]?.folderId
        val next = choices.values.map { Row(it.folderId, folderIcon(it), label(it)) }
        if (choices.any { (id, folder) -> id != folder.folderId || !folder.isChoiceFor(owner) } ||
            this.owner != null && (this.owner != owner || selectedId != current || canManage != manage || rows != next)
        ) {
            close()
            return MenuChange.RETIRE
        }
        if (this.owner != null && this.choices == choices) return MenuChange.UNCHANGED
        this.owner = owner
        this.choices = choices.toMap()
        rows = next
        selectedId = current
        canManage = manage
        return MenuChange.REFRESH
    }

    fun select(folder: DisplayFolder) = finish(folder.accountId == owner && folder.folderId in choices)
    fun manage() = finish(canManage)

    private fun finish(allowed: Boolean): Boolean {
        if (closed || owner == null) return false
        close()
        return allowed
    }

    override fun close() {
        closed = true
    }
}
