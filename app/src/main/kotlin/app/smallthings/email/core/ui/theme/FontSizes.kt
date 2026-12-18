package app.smallthings.email.legacy

import app.smallthings.email.core.preference.LiveSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import android.util.TypedValue
import android.widget.TextView
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor

/**
 * Manage font size of the information displayed in the message list and in the message view.
 */
class FontSizes {
    private val rowChanges = MutableStateFlow(0L)
    internal val messageListChanges = rowChanges.asStateFlow()

    private val schema = LiveSettings.fonts
    private val sizes = IntArray(schema.size) { schema[it].default }

    internal operator fun get(slot: Int): Int = sizes[slot]
    internal operator fun set(slot: Int, value: Int) {
        val old = sizes[slot]
        sizes[slot] = value
        if (old != value && schema[slot].affectsRow) rowChanges.update { it + 1 }
    }

    var messageListSubject: Int
        get() = sizes[0]
        set(value) { this[0] = value }
    var messageListSender: Int
        get() = sizes[1]
        set(value) { this[1] = value }
    var messageListDate: Int
        get() = sizes[2]
        set(value) { this[2] = value }
    var messageListPreview: Int
        get() = sizes[3]
        set(value) { this[3] = value }
    var messageViewAccountName: Int
        get() = sizes[4]
        set(value) { this[4] = value }
    var messageViewSender: Int
        get() = sizes[5]
        set(value) { this[5] = value }
    var messageViewRecipients: Int
        get() = sizes[6]
        set(value) { this[6] = value }
    var messageViewSubject: Int
        get() = sizes[7]
        set(value) { this[7] = value }
    var messageViewDate: Int
        get() = sizes[8]
        set(value) { this[8] = value }
    var messageViewContentAsPercent: Int
        get() = sizes[9]
        set(value) { this[9] = value }
    var messageComposeInput: Int
        get() = sizes[10]
        set(value) { this[10] = value }

    internal fun composerChipSp(input: Int): Int = LiveSettings.composerChipSp(input)

    fun save(editor: StorageEditor) {
        schema.forEachIndexed { index, slot -> editor.putInt(slot.storage, sizes[index]) }
    }

    fun load(storage: Storage) {
        schema.forEachIndexed { index, slot ->
            // Unlike all size entries, missing zoom resets rather than carrying forward.
            this[index] = storage.getInt(slot.storage, if (slot.zoom) slot.default else sizes[index])
        }
    }

    // This, arguably, should live somewhere in a view class, but since we call it from activities, fragments
    // and views, where isn't exactly clear.
    fun setViewTextSize(view: TextView, fontSize: Int) {
        if (fontSize != FONT_DEFAULT) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize.toFloat())
        }
    }

    companion object {
        const val FONT_DEFAULT = -1 // Don't force-reset the size of this setting
        const val SMALL = 14 // ?android:attr/textAppearanceSmall
        const val MEDIUM = 18 // ?android:attr/textAppearanceMedium
        const val FONT_20SP = 20
        const val LARGE = 22 // ?android:attr/textAppearanceLarge
    }
}
