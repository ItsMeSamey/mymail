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

    fun setFolders(folders: List<RemoteFolder>) {
        entries = (listOf(noFolderSelectedName) + getFolderDisplayNames(folders)).toTypedArray()
        entryValues = (listOf(NO_FOLDER_SELECTED_VALUE) + getFolderValues(folders)).toTypedArray()
        isEnabled = true
        notifyChanged()
    }

    fun setFolders(folders: List<RemoteFolder>, automaticFolder: RemoteFolder?) {
        val automaticFolderName = if (automaticFolder != null) {
            folderNameFormatter.displayName(automaticFolder)
        } else {
            context.getString(R.string.account_settings_no_folder_selected)
        }
        val automaticFolderValue = AUTOMATIC_PREFIX + (automaticFolder?.id?.toString() ?: NO_FOLDER_VALUE)

        val automaticOption = context.getString(
            R.string.account_settings_automatic_special_folder,
            automaticFolderName,
        ).italicize()

        entries = (listOf(automaticOption) + noFolderSelectedName + getFolderDisplayNames(folders)).toTypedArray()
        entryValues =
            (listOf(automaticFolderValue) + NO_FOLDER_SELECTED_VALUE + getFolderValues(folders)).toTypedArray()

        isEnabled = true
        notifyChanged()
    }

    override fun getSummary(): CharSequence? {
        val stored = value ?: return null
        if (stored == PENDING_IMPORTED_FOLDER_VALUE) return context.getString(R.string.imported_auto_select_folder_pending)
        if (stored == NO_FOLDER_SELECTED_VALUE) return noFolderSelectedName
        entry?.let { return it }

        if (stored.startsWith(AUTOMATIC_PREFIX)) {
            val id = stored.removePrefix(AUTOMATIC_PREFIX)
            val manualIndex = findIndexOfValue(MANUAL_PREFIX + id)
            if (manualIndex >= 0) {
                return context.getString(R.string.account_settings_automatic_special_folder, entries[manualIndex])
            }
            return context.getString(R.string.folder_selection_automatic)
        }
        // The account's ID can arrive before its label, or outlive the provider's folder.
        return if (isEnabled) context.getString(R.string.folder_selection_unavailable) else null
    }

    private fun getFolderDisplayNames(folders: List<RemoteFolder>) = folders.map { folderNameFormatter.displayName(it) }

    private fun getFolderValues(folders: List<RemoteFolder>) = folders.map { MANUAL_PREFIX + it.id.toString() }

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
