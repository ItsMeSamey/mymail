package app.smallthings.email.legacy.ui.settings.account

import android.os.Bundle
import androidx.preference.PreferenceScreen
import androidx.preference.TwoStatePreference
import app.smallthings.email.android.R
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.legacy.mailstore.SpecialFolderAssignment
import app.smallthings.email.legacy.mailstore.specialFolderAssignment
import app.smallthings.email.legacy.ui.settings.general.ReverbDropdownPreference
import app.smallthings.email.legacy.ui.settings.onClick

internal enum class FolderRole(val key: String, val type: FolderType, val label: Int) {
    Archive("archive_folder", FolderType.ARCHIVE, R.string.navigation_drawer_dropdown_unified_archive_title),
    Drafts("drafts_folder", FolderType.DRAFTS, R.string.special_mailbox_name_drafts),
    Sent("sent_folder", FolderType.SENT, R.string.special_mailbox_name_sent),
    Spam("spam_folder", FolderType.SPAM, R.string.navigation_drawer_dropdown_unified_spam_title),
    Trash("trash_folder", FolderType.TRASH, R.string.special_mailbox_name_trash),
}

private data class FolderChoiceRevision(
    val accountId: AccountId,
    val key: String,
    val folderListRefresh: Long,
    val catalogGeneration: Long,
    val assignment: SpecialFolderAssignment,
)

/** Library dropdowns own browsing. The account owner receives only an activation from a current field. */
internal class FolderAssignmentEditor(
    screen: PreferenceScreen,
    private val canAssign: Boolean,
    private val store: AccountSettingsDataStore,
    state: Bundle?,
    private val canInteract: () -> Boolean,
    private val returnFocus: () -> Unit,
    private val assignmentsChanged: (LegacyAccount) -> Unit,
) {
    private val subscribed = screen.findPreference<TwoStatePreference>("subscribed_folders_only")
    private val initial = requireNotNull(screen.findPreference<FolderListPreference>("auto_select_folder"))
    private val disclosure = requireNotNull(screen.findPreference<FolderAssignmentsPreference>("folder_assignments"))
    private val selector = requireNotNull(screen.findPreference<ReverbDropdownPreference>("folder_role_selector"))
    private val fields = FolderRole.entries.associateWith { requireNotNull(screen.findPreference<FolderListPreference>(it.key)) }
    private var selectedRole = FolderRole.entries.firstOrNull { it.key == state?.getString(STATE_ROLE) } ?: FolderRole.Archive
    private var expanded = canAssign && state?.getBoolean(STATE_EXPANDED) == true
    private var shown = true
    private var catalogReady = false
    private var catalogGeneration = 0L
    private var catalog: RemoteFolderInfo? = null
    private var account: LegacyAccount? = null
    // Retain choice arrays for Auto-select and the one visible assignment.
    private val boundCatalogs = mutableMapOf<FolderListPreference, Long>()

    init {
        selector.entries = FolderRole.entries.map { screen.context.getString(it.label) }.toTypedArray()
        selector.entryValues = FolderRole.entries.map { it.key }.toTypedArray()
        selector.value = selectedRole.key
        selector.onBoundChoice = { version, key ->
            if (version === selector.boundChoiceVersion && selector.isVisible && canInteract()) {
                FolderRole.entries.firstOrNull { it.key == key }?.let { role ->
                    selectedRole = role
                    selector.boundChoiceVersion = Any()
                    bind()
                }
            }
        }
        disclosure.onClick {
            if (canAssign && shown && canInteract()) {
                expanded = !expanded
                bind()
                if (!expanded) returnFocus()
            }
        }
        configure(initial, role = null)
        fields.forEach { (role, field) -> configure(field, role) }
        bind()
    }

    private fun configure(field: FolderListPreference, role: FolderRole?) {
        field.onBoundChoice = { version, value ->
            if (version is FolderChoiceRevision && version === field.boundChoiceVersion && field.isVisible && field.isEnabled && canInteract() &&
                value != field.value && field.entryValues.any { it == value }
            ) {
                bindAccount(store.setFolderChoice(role?.type, value, version.folderListRefresh, version.assignment))
            }
        }
    }

    fun show(visible: Boolean) {
        if (shown == visible) return
        shown = visible
        bind()
    }

    fun bindAccount(latest: LegacyAccount) {
        account = latest
        subscribed?.let { field ->
            if (field.isChecked != latest.isSubscribedFoldersOnly) {
                val persistent = field.isPersistent
                field.isPersistent = false
                try {
                    field.isChecked = latest.isSubscribedFoldersOnly
                } finally {
                    field.isPersistent = persistent
                }
            }
        }
        assignmentsChanged(latest)
        bind()
    }

    fun bindCatalog(state: RemoteFolderLoadState) {
        catalogReady = state is RemoteFolderLoadState.Loaded
        if (state is RemoteFolderLoadState.Loaded) {
            catalog = state.info
            catalogGeneration++
        }
        bind()
    }

    private fun bind() {
        subscribed?.isVisible = shown
        disclosure.isVisible = shown && canAssign
        val disclosureTitle = if (expanded) R.string.hide_folder_assignments else R.string.show_folder_assignments
        if (disclosure.title != disclosure.context.getString(disclosureTitle)) {
            disclosure.setTitle(disclosureTitle)
            disclosure.setIcon(if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more)
        }
        val editing = shown && canAssign && expanded
        selector.isVisible = editing
        if (selector.value != selectedRole.key) selector.value = selectedRole.key
        if (!editing) selector.boundChoiceVersion = null
        else if (selector.boundChoiceVersion == null) selector.boundChoiceVersion = Any()
        bindField(initial, role = null, visible = shown)
        for ((role, field) in fields) bindField(field, role, editing && selectedRole == role)
        disclosure.present(selector, fields.getValue(selectedRole).takeIf { editing })
    }

    private fun bindField(field: FolderListPreference, role: FolderRole?, visible: Boolean) {
        field.isVisible = visible
        if (!visible) {
            field.boundChoiceVersion = null
            field.isEnabled = false
            if (boundCatalogs.remove(field) != null) {
                field.entries = emptyArray()
                field.entryValues = emptyArray()
            }
            return
        }
        val current = account ?: return
        val stored = store.getString(field.key, null)
        if (field.value != stored) field.value = stored
        catalog?.let { info ->
            if (boundCatalogs[field] != catalogGeneration) {
                if (role == null) field.setFolders(info.folders)
                else field.setFolders(info.folders, info.automaticSpecialFolders[role.type])
                boundCatalogs[field] = catalogGeneration
            }
        }
        field.isEnabled = catalogReady
        val assignment = if (role == null) {
            SpecialFolderAssignment(current.autoExpandFolderId, SpecialFolderSelection.MANUAL, current.importedAutoExpandFolder)
        } else {
            current.specialFolderAssignment(role.type)
        }
        field.boundChoiceVersion = if (catalogReady) {
            FolderChoiceRevision(current.id, field.key, current.lastFolderListRefreshTime, catalogGeneration, assignment)
        } else null
    }

    fun retireView() {
        disclosure.release()
        catalogReady = false
        selector.boundChoiceVersion = null
        initial.boundChoiceVersion = null
        fields.values.forEach { it.boundChoiceVersion = null }
    }

    fun saveState(out: Bundle) {
        out.putBoolean(STATE_EXPANDED, expanded)
        out.putString(STATE_ROLE, selectedRole.key)
    }

    companion object {
        private const val STATE_EXPANDED = "folderAssignmentsExpanded"
        private const val STATE_ROLE = "folderAssignmentRole"
    }
}
