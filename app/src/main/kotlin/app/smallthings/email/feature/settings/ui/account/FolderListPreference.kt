package app.smallthings.email.legacy.ui.settings.account

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.style.StyleSpan
import android.util.AttributeSet
import androidx.core.content.res.TypedArrayUtils
import androidx.preference.ListPreference
import app.smallthings.email.legacy.ui.settings.general.ReverbDropdownPreference
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.android.R
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.legacy.ui.settings.account.FolderAssignments.Options
import app.smallthings.email.legacy.ui.settings.account.FolderAssignments.Summary
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.parameter.parametersOf

/**
 * A [ListPreference] that allows selecting one of an account's folders.
 */
@SuppressLint("RestrictedApi")
class FolderListPreference
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = TypedArrayUtils.getAttr(
        context,
        androidx.preference.R.attr.dialogPreferenceStyle,
        android.R.attr.dialogPreferenceStyle,
    ),
    defStyleRes: Int = 0,
) : ReverbDropdownPreference(context, attrs, defStyleAttr, defStyleRes), KoinComponent {
    private val folderNameFormatter: FolderNameFormatter by inject { parametersOf(context) }
    private val noFolderSelectedName = context.getString(R.string.account_settings_no_folder_selected).italicize()

    init {
        entries = emptyArray()
        entryValues = emptyArray()
        isEnabled = false
    }

    private var ids = longArrayOf()
    private var loaded = false
    private var special = false
    private var automatic: RemoteFolder? = null
    private var names: List<String> = emptyList()
    private var plan: Options? = null
    private var plannedValue: String? = null
    private var plannedEnabled = false

    internal fun clearFolders() {
        ids = longArrayOf()
        names = emptyList()
        automatic = null
        loaded = false
        plan = null
        entries = emptyArray()
        entryValues = emptyArray()
    }

    fun setFolders(folders: List<RemoteFolder>) = setFolders(folders, false, null)

    fun setFolders(folders: List<RemoteFolder>, automaticFolder: RemoteFolder?) =
        setFolders(folders, true, automaticFolder)

    private fun setFolders(folders: List<RemoteFolder>, special: Boolean, automatic: RemoteFolder?) {
        this.special = special
        this.automatic = automatic
        ids = LongArray(folders.size) { folders[it].id }
        names = folders.map { folderNameFormatter.displayName(it) }
        loaded = true
        plan = null
        val options = options()
        val labels = Array<CharSequence>(options.size) { row ->
            when (val source = options.source(row)) {
                Options.AUTOMATIC -> context.getString(R.string.account_settings_automatic_special_folder,
                    automatic?.let { folderNameFormatter.displayName(it) } ?: noFolderSelectedName).italicize()
                Options.NONE -> noFolderSelectedName
                else -> names[source]
            }
        }
        val values = Array(options.size) { row ->
            when (val source = options.source(row)) {
                Options.AUTOMATIC -> AUTOMATIC_PREFIX + (automatic?.id?.toString() ?: NO_FOLDER_VALUE)
                Options.NONE -> NO_FOLDER_SELECTED_VALUE
                else -> MANUAL_PREFIX + folders[source].id
            }
        }
        entries = labels
        entryValues = values
        isEnabled = true
        notifyChanged()
    }

    private fun options(): Options {
        val stored = value
        plan?.takeIf { plannedValue == stored && plannedEnabled == isEnabled }?.let { return it }
        plannedValue = stored
        plannedEnabled = isEnabled
        return Options(ids, loaded, special, automatic?.id, stored, isEnabled).also { plan = it }
    }

    override fun findIndexOfValue(value: String?): Int =
        if (loaded && value == this.value) options().selected else super.findIndexOfValue(value)

    override fun getSummary(): CharSequence? {
        if (value == null) return null
        if (!loaded) entry?.let { return it }
        val options = options()
        return when (options.summary) {
            Summary.Hidden -> null
            Summary.Pending -> context.getString(R.string.imported_auto_select_folder_pending)
            Summary.None -> noFolderSelectedName
            Summary.Entry -> entries.getOrNull(options.selected)
            Summary.Automatic -> context.getString(R.string.folder_selection_automatic)
            Summary.AutomaticFolder -> context.getString(R.string.account_settings_automatic_special_folder,
                names[options.summaryFolder])
            Summary.Unavailable -> context.getString(R.string.folder_selection_unavailable)
        }
    }

    private fun String.italicize(): CharSequence {
        return SpannableString(this).apply { setSpan(StyleSpan(Typeface.ITALIC), 0, this.length, 0) }
    }

    companion object {
        const val FOLDER_VALUE_DELIMITER = "|"
        const val AUTOMATIC_PREFIX = "AUTOMATIC|"
        const val MANUAL_PREFIX = "MANUAL|"
        const val NO_FOLDER_VALUE = ""
        internal const val PENDING_IMPORTED_FOLDER_VALUE = "PENDING_IMPORT"
        private const val NO_FOLDER_SELECTED_VALUE = MANUAL_PREFIX + NO_FOLDER_VALUE
    }
}
