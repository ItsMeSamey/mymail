package app.smallthings.email.legacy.ui.settings.account

import app.smallthings.email.legacy.ui.settings.account.FolderListPreference.Companion.AUTOMATIC_PREFIX
import app.smallthings.email.legacy.ui.settings.account.FolderListPreference.Companion.MANUAL_PREFIX
import app.smallthings.email.legacy.ui.settings.account.FolderListPreference.Companion.PENDING_IMPORTED_FOLDER_VALUE

/** Keep the selected assignment while search temporarily hides the editor. */
internal class FolderAssignments(private val canAssign: Boolean, expanded: Boolean, role: Role) {
    enum class Role { Archive, Drafts, Sent, Spam, Trash }
    enum class Load { Loading, Failed, Ready, Empty, NoMatches }
    enum class Status {
        Hidden, BothFailed, ChoicesFailed, ListFailed, Loading, Empty, NoMatches;

        fun retryChoices() = this == BothFailed || this == ChoicesFailed
        fun retryList() = this == BothFailed || this == ListFailed
    }
    enum class Summary { Hidden, Pending, None, Entry, Automatic, AutomaticFolder, Unavailable }

    var shown = true
    var expanded = canAssign && expanded
        private set
    var role = role
        private set
    val disclosureVisible get() = shown && canAssign
    val editing get() = shown && expanded
    private var choices = Load.Loading
    private var list = Load.Ready

    fun load(choices: Load, list: Load) {
        this.choices = choices
        this.list = list
    }

    fun toggle() {
        if (disclosureVisible) expanded = !expanded
    }

    fun selectRole(role: Role) {
        if (editing) this.role = role
    }

    val status: Status
        get() = when {
            shown && choices == Load.Failed && list == Load.Failed -> Status.BothFailed
            shown && choices == Load.Failed -> Status.ChoicesFailed
            list == Load.Failed -> Status.ListFailed
            (shown && choices == Load.Loading) || list == Load.Loading -> Status.Loading
            list == Load.Empty -> Status.Empty
            list == Load.NoMatches -> Status.NoMatches
            else -> Status.Hidden
        }

    class Options(ids: LongArray, loaded: Boolean, special: Boolean, automatic: Long?, stored: String?, enabled: Boolean) {
        companion object {
            const val AUTOMATIC = -2
            const val NONE = -1
        }

        private val offset = if (special) 2 else 1
        val size = if (loaded) ids.size + offset else 0
        fun source(row: Int) = row - offset

        val selected: Int
        val summary: Summary
        val summaryFolder: Int

        init {
            val key = stored.orEmpty()
            val suffix = key.substringAfter('|', "")
            // Match canonical persisted IDs only. A stale ID must not select a replacement.
            val id = suffix.toLongOrNull()?.takeIf { it.toString() == suffix }
            val auto = key.startsWith(AUTOMATIC_PREFIX) && (suffix.isEmpty() || id != null)
            val index = if (loaded && id != null) ids.lastIndexOf(id) else -1
            summaryFolder = if (auto) index else -1
            selected = when {
                !loaded -> -1
                auto && special && id == automatic -> 0
                key == MANUAL_PREFIX -> offset - 1
                key.startsWith(MANUAL_PREFIX) && index >= 0 -> offset + index
                else -> -1
            }
            summary = when {
                key.isEmpty() -> Summary.Hidden
                key == PENDING_IMPORTED_FOLDER_VALUE -> Summary.Pending
                key == MANUAL_PREFIX -> Summary.None
                selected >= 0 -> Summary.Entry
                summaryFolder >= 0 -> Summary.AutomaticFolder
                auto -> Summary.Automatic
                enabled -> Summary.Unavailable
                else -> Summary.Hidden
            }
        }
    }
}
