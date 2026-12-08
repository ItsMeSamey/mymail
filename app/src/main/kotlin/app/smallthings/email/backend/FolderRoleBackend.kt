package app.smallthings.email.backend

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.legacy.mail.FolderType as LegacyType
import app.smallthings.email.legacy.mailstore.SpecialFolderAssignment

/** Wire order is shared with mail_backend::folder_roles::Role. Domain enums have different ordinals. */
internal enum class ProviderRole(val type: FolderType, val legacy: LegacyType) {
    Regular(FolderType.REGULAR, LegacyType.REGULAR),
    Inbox(FolderType.INBOX, LegacyType.INBOX),
    Archive(FolderType.ARCHIVE, LegacyType.ARCHIVE),
    Drafts(FolderType.DRAFTS, LegacyType.DRAFTS),
    Sent(FolderType.SENT, LegacyType.SENT),
    Spam(FolderType.SPAM, LegacyType.SPAM),
    Trash(FolderType.TRASH, LegacyType.TRASH),
    Outbox(FolderType.OUTBOX, LegacyType.OUTBOX);

    companion object {
        val selectable = listOf(Archive, Drafts, Sent, Spam, Trash)
        private val fromType = FolderType.entries.map { type -> entries.single { it.type == type } }
        private val fromLegacy = LegacyType.entries.map { type -> entries.single { it.legacy == type } }

        fun from(type: FolderType) = fromType[type.ordinal]
        fun from(type: LegacyType) = fromLegacy[type.ordinal]
    }
}

internal data class AccountFolderPlan(val inbox: Long?, val choices: Map<FolderType, SpecialFolderAssignment>)

internal object FolderRoleBackend {
    private external fun planV1(packet: String, result: IntArray): Int

    private external fun discoverV2(packet: CharArray, result: IntArray): Int

    private inline fun run(output: IntArray, fill: (IntArray) -> Int): IntArray {
        val status = try {
            MailNativeLibrary.load()
            fill(output)
        } catch (error: UnsatisfiedLinkError) {
            throw MessagingException("Folder role resolver unavailable", error)
        }
        when (status) {
            0 -> return output
            2 -> throw OutOfMemoryError("Allocating folder role plan")
            else -> error("Invalid folder role request")
        }
    }

    private fun StringBuilder.count(value: Int) {
        append(value.toChar()).append((value ushr 16).toChar())
    }
    private fun StringBuilder.text(value: String) {
        count(value.length)
        append(value)
    }
    private fun StringBuilder.bit(value: Boolean) = append(if (value) '\u0001' else '\u0000')
    private fun StringBuilder.id(value: Long) {
        count(value.toInt())
        count((value ushr 32).toInt())
    }

    /** Each returned slot is a provider role or -1 for a discarded LIST record. */
    fun <T> discover(host: String, subscribed: Boolean, rows: List<T>, name: (T) -> String,
        attributes: (T) -> List<String>): IntArray {
        // Reuse the final result array for the dictionary indices while packing the batch.
        val output = IntArray(rows.size)
        val dictionary = LinkedHashMap<List<String>, Int>()
        var units = 6L + host.length
        for ((index, row) in rows.withIndex()) {
            units += 4L + name(row).length
            val flags = attributes(row)
            output[index] = dictionary.getOrPut(flags) {
                units += 2
                for (flag in flags) units += 2L + flag.length
                dictionary.size
            }
        }
        if (units > Int.MAX_VALUE) throw OutOfMemoryError("Folder role batch too large")
        val packet = CharArray(units.toInt())
        var offset = 0
        fun count(value: Int) {
            packet[offset++] = value.toChar()
            packet[offset++] = (value ushr 16).toChar()
        }
        fun text(value: String) {
            count(value.length)
            value.toCharArray(packet, offset)
            offset += value.length
        }
        packet[offset++] = '\u0004'
        text(host)
        packet[offset++] = if (subscribed) '\u0001' else '\u0000'
        count(dictionary.size)
        for (flags in dictionary.keys) {
            count(flags.size)
            for (flag in flags) text(flag)
        }
        for ((index, row) in rows.withIndex()) {
            text(name(row))
            count(output[index])
        }
        return run(output) { discoverV2(packet, it) }
    }

    fun reconcile(folders: List<RemoteFolder>, assignment: (FolderType) -> SpecialFolderAssignment): AccountFolderPlan {
        val packet = buildString {
            append('\u0001')
            for (role in ProviderRole.selectable) {
                val saved = assignment(role.type)
                bit(saved.selection == SpecialFolderSelection.MANUAL)
                bit(saved.folderId != null)
                saved.folderId?.let { id(it) }
                bit(saved.importedServerId != null)
                saved.importedServerId?.let { text(it) }
            }
            count(folders.size)
            for (folder in folders) {
                id(folder.id)
                append(ProviderRole.from(folder.type).ordinal.toChar())
                text(folder.serverId)
            }
        }
        val result = run(IntArray(1 + 2 * ProviderRole.selectable.size)) { planV1(packet, it) }
        val choices = ProviderRole.selectable.mapIndexed { index, role ->
            val offset = 1 + 2 * index
            val selection = if (result[offset + 1] == 1) SpecialFolderSelection.MANUAL else SpecialFolderSelection.AUTOMATIC
            role.type to SpecialFolderAssignment(folders.getOrNull(result[offset])?.id, selection)
        }.toMap()
        return AccountFolderPlan(folders.getOrNull(result[0])?.id, choices)
    }

    fun <T> preview(folders: List<T>, role: (T) -> ProviderRole): Map<FolderType, T?> {
        val packet = buildString {
            append('\u0002')
            for (folder in folders) append(role(folder).ordinal.toChar())
        }
        val result = run(IntArray(ProviderRole.selectable.size)) { planV1(packet, it) }
        return buildMap {
            for ((index, kind) in ProviderRole.selectable.withIndex()) {
                put(kind.type, folders.getOrNull(result[index]))
            }
        }
    }
}
