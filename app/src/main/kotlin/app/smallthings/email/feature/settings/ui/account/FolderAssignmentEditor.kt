package app.smallthings.email.legacy.ui.settings.account

import android.os.Bundle
import org.smallthingz.ui.FolderAssignments
import org.smallthingz.ui.FolderAssignments.Role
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

// The SDK supplies role identity and ordering. Mail supplies the persisted keys,
// domain types and localized field labels, never an enum ordinal or a display string.
private data class AssignmentField(val key: String, val type: FolderType, val label: Int)

private val assignmentFields = mapOf(
    Role.Archive to AssignmentField("archive_folder", FolderType.ARCHIVE, R.string.navigation_drawer_dropdown_unified_archive_title),
    Role.Drafts to AssignmentField("drafts_folder", FolderType.DRAFTS, R.string.special_mailbox_name_drafts),
    Role.Sent to AssignmentField("sent_folder", FolderType.SENT, R.string.special_mailbox_name_sent),
    Role.Spam to AssignmentField("spam_folder", FolderType.SPAM, R.string.navigation_drawer_dropdown_unified_spam_title),
    Role.Trash to AssignmentField("trash_folder", FolderType.TRASH, R.string.special_mailbox_name_trash),
)
// Preserve the role declaration order in captions for multiply assigned folders.
internal val folderCatalogTypeLabels = assignmentFields.values.map { it.type to it.label }
private val rolesByKey = assignmentFields.entries.associate { (role, field) -> field.key to role }

internal fun assignmentTypeForKey(key: String): FolderType? = rolesByKey[key]?.let { assignmentFields.getValue(it).type }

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
    private val ownerId: AccountId,
    canAssign: Boolean,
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
    private val fields = assignmentFields.mapValues { (_, field) -> requireNotNull(screen.findPreference<FolderListPreference>(field.key)) }
    private val saved = state?.takeIf { it.getString(STATE_ACCOUNT)?.let { owner -> owner == ownerId.toString() } != false }
    private val presentation = FolderAssignments(canAssign, saved?.getBoolean(STATE_EXPANDED) == true,
        rolesByKey[saved?.getString(STATE_ROLE)] ?: Role.Archive)
    private val selectedRole get() = presentation.role()
    val status get() = presentation.status()

    fun updateStatus(choices: FolderCatalogStatus, list: FolderCatalogStatus) {
        presentation.load(choices, list)
    }

    private var catalogReady = false
    private var catalogGeneration = 0L
    private var catalog: RemoteFolderInfo? = null
    private var account: LegacyAccount? = null
    // Retain choice arrays for Auto-select and the one visible assignment.
    private val boundCatalogs = mutableMapOf<FolderListPreference, Long>()

    init {
        val orderedRoles = presentation.roles().map(assignmentFields::getValue)
        selector.entries = orderedRoles.map { screen.context.getString(it.label) }.toTypedArray()
        selector.entryValues = orderedRoles.map { it.key }.toTypedArray()
        selector.value = fields.getValue(selectedRole).key
        selector.onBoundChoice = { version, key ->
            if (version === selector.boundChoiceVersion && selector.isVisible && canInteract()) {
                rolesByKey[key]?.let { role ->
                    presentation.selectRole(role)
                    selector.boundChoiceVersion = Any()
                    bind()
                }
            }
        }
        disclosure.onClick {
            if (presentation.disclosureVisible() && canInteract()) {
                presentation.toggle()
                bind()
                if (!presentation.expanded()) returnFocus()
            }
        }
        configure(initial, role = null)
        fields.forEach { (role, field) -> configure(field, assignmentFields.getValue(role).type) }
        bind()
    }

    private fun configure(field: FolderListPreference, role: FolderType?) {
        field.onBoundChoice = { version, value ->
            if (version is FolderChoiceRevision && version === field.boundChoiceVersion && version.accountId == ownerId && field.isVisible && field.isEnabled && canInteract() &&
                value != field.value && field.entryValues.any { it == value }
            ) {
                bindAccount(store.setFolderChoice(role, value, version.folderListRefresh, version.assignment))
            }
        }
    }

    fun show(visible: Boolean) {
        if (presentation.shown() == visible) return
        presentation.show(visible)
        bind()
    }

    fun bindAccount(latest: LegacyAccount) {
        if (latest.id != ownerId) return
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
        subscribed?.isVisible = presentation.shown()
        disclosure.isVisible = presentation.disclosureVisible()
        val disclosureTitle = if (presentation.expanded()) R.string.hide_folder_assignments else R.string.show_folder_assignments
        if (disclosure.title != disclosure.context.getString(disclosureTitle)) {
            disclosure.setTitle(disclosureTitle)
            disclosure.setIcon(if (presentation.expanded()) R.drawable.ic_expand_less else R.drawable.ic_expand_more)
        }
        val editing = presentation.editing()
        selector.isVisible = editing
        if (selector.value != fields.getValue(selectedRole).key) selector.value = fields.getValue(selectedRole).key
        if (!editing) selector.boundChoiceVersion = null
        else if (selector.boundChoiceVersion == null) selector.boundChoiceVersion = Any()
        bindField(initial, role = null, visible = presentation.shown())
        for ((role, field) in fields) bindField(field, assignmentFields.getValue(role).type, editing && selectedRole == role)
        disclosure.present(selector, fields.getValue(selectedRole).takeIf { editing })
    }

    private fun bindField(field: FolderListPreference, role: FolderType?, visible: Boolean) {
        field.isVisible = visible
        if (!visible) {
            field.boundChoiceVersion = null
            field.isEnabled = false
            if (boundCatalogs.remove(field) != null) {
                field.clearFolders()
            }
            return
        }
        val current = account ?: return
        val stored = store.getString(field.key, null)
        if (field.value != stored) field.value = stored
        catalog?.let { info ->
            if (boundCatalogs[field] != catalogGeneration) {
                if (role == null) field.setFolders(info.folders)
                else field.setFolders(info.folders, info.automaticSpecialFolders[role])
                boundCatalogs[field] = catalogGeneration
            }
        }
        field.isEnabled = catalogReady
        val assignment = if (role == null) {
            SpecialFolderAssignment(current.autoExpandFolderId, SpecialFolderSelection.MANUAL, current.importedAutoExpandFolder)
        } else {
            current.specialFolderAssignment(role)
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
        out.putString(STATE_ACCOUNT, ownerId.toString())
        out.putBoolean(STATE_EXPANDED, presentation.expanded())
        out.putString(STATE_ROLE, fields.getValue(selectedRole).key)
    }

    companion object {
        private const val STATE_ACCOUNT = "folderAssignmentsAccount"
        private const val STATE_EXPANDED = "folderAssignmentsExpanded"
        private const val STATE_ROLE = "folderAssignmentRole"
    }
}
