package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.DisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.MailDisplayFolder
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.entity.UnifiedDisplayFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.smallthingz.ui.NativeAccountMenu
import smallthingz.ui.components.NativeDropdownOptionContent

/** IDs are account-local signed 64-bit folder IDs, or stable Unified role IDs. */
private fun DisplayFolder.localKey(): Long = when (this) {
    is MailDisplayFolder -> folder.id
    is UnifiedDisplayFolder -> folderIconCode(this).toLong()
    else -> error("Unsupported folder choice")
}

internal class PortableFolderOpening : AutoCloseable {
    private var handle = 0L
    private var words = IntArray(0)
    private var offsets = emptyMap<String, Int>()
    val ids get() = offsets.keys.toList()
    val selectedId get() = offsets.entries.firstOrNull { (_, i) -> words[i + 1] and 8 != 0 }?.key

    fun project(owner: AccountId, selected: String?, choices: Map<String, DisplayFolder>, manage: Boolean,
                label: (DisplayFolder) -> String): Int {
        val rows = choices.values.toList()
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeByte(3)
            out.id(owner)
            val current = choices[selected]
            out.writeBoolean(current != null)
            if (current != null) out.writeLong(current.localKey())
            out.writeBoolean(manage)
            for (folder in rows) {
                out.writeLong(folder.localKey())
                out.writeByte(folderIconCode(folder))
                out.text(label(folder))
                out.writeInt(folder.unreadMessageCount)
                out.writeInt(folder.starredMessageCount)
            }
        }
        val size = Math.multiplyExact(rows.size, NativeAccountMenu.ROW_WORDS)
        val frame = if (words.size == size) words else IntArray(size)
        val result = NativeAccountMenu.project(handle, buffer.toByteArray(), frame)
        if (result < 0) return result.toInt()
        val change = if (handle == 0L) {
            handle = result
            NativeAccountMenu.REFRESH
        } else result.toInt()
        if (change == NativeAccountMenu.REFRESH) {
            words = frame
            offsets = words.indices.step(NativeAccountMenu.ROW_WORDS).associateBy { rows[words[it]].folderId }
        }
        return change
    }

    fun option(context: Context, id: String?, previous: NativeDropdownOptionContent?): NativeDropdownOptionContent? {
        val at = offsets[id] ?: return null
        val leading = previous?.leading ?: context.homeOptionIcon(folderIcon(words[at + 1] and 7))
        return context.homeOptionContent(leading, words[at + 2], words[at + 4], previous,
            unreadForm = words[at + 3], starredForm = words[at + 5])
    }

    fun select(folder: DisplayFolder) =
        NativeAccountMenu.finish(handle, NativeAccountMenu.SELECT_FOLDER, 0, folder.localKey(), true)

    fun manage() = NativeAccountMenu.finish(handle, NativeAccountMenu.MANAGE_FOLDERS, 0, 0, true)

    override fun close() {
        if (handle != 0L) NativeAccountMenu.close(handle)
        handle = 0
    }
}
