package app.smallthings.email.backend

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.legacy.mailstore.SpecialFolderAssignment
import app.smallthings.email.legacy.mailstore.specialFolderAssignment
import app.smallthings.email.core.android.account.LegacyAccount

internal class AccountFolderPlan(
    val inbox: Long?, val choices: Array<SpecialFolderAssignment>, val effects: IntArray, val dirty: Boolean,
)

internal object FolderRoleBackend {
    // The five returned slots follow mail_backend::folder_roles::SELECTABLE.
    val selectable = listOf(FolderType.ARCHIVE, FolderType.DRAFTS, FolderType.SENT, FolderType.SPAM, FolderType.TRASH)

    private external fun planV1(packet: String, result: IntArray): Int

    private external fun discoverV2(packet: CharArray, result: IntArray): Int

    // One immutable rank pair per wire role. No folder data or per-row JNI.
    private val displayRanks by lazy {
        run(IntArray(FolderType.entries.size * 2)) { planV1("\u0005", it) }
    }

    fun displayRank(type: FolderType, topGroup: Boolean): Int =
        displayRanks[type.nativeRole * 2 + (if (topGroup) 1 else 0)]

    // Fold unread/starred/error triples into the first slot of this private snapshot.
    fun unifiedBadge(rows: IntArray) {
        run(rows) { planV1("\u0006", it) }
    }

    // Cache only the two projections, never account or folder identities.
    private val assignedRoles by lazy { run(IntArray(128)) { planV1("\u0007", it) } }

    fun assignedType(matches: Int, forTitle: Boolean): FolderType {
        val pair = assignedRoles[matches]
        return FolderType.fromNativeRole(if (forTitle) pair ushr 8 else pair and 255)
    }

    // Words 0..2 are the persistent, pending and presented masks; 8 returns effects.
    fun folderToggles(
        frame: IntArray, event: Int, slot: Int = 0, value: Boolean = false,
        current: Boolean = false, snapshot: Int = -1,
    ): Int {
        frame[3] = event
        frame[4] = slot
        frame[5] = if (value) 1 else 0
        frame[6] = if (current) 1 else 0
        frame[7] = snapshot
        return run(frame) { planV1("\u0008", it) }[8]
    }

    fun archiveSetup(kind: Int, facts: Int, event: Int = 0): Int =
        run(intArrayOf(kind, facts, event)) { planV1("\u000b", it) }[0]

    private val catalog by lazy { run(IntArray(20)) { planV1("\u000f", it) } }

    fun catalogSearch(event: Int, managed: Boolean, current: Boolean): Int =
        catalog[event + (if (managed) 4 else 0) + (if (current) 8 else 0)]

    fun catalogStatus(empty: Boolean, noMatch: Boolean): Int =
        catalog[16 + (if (empty) 1 else 0) + (if (noMatch) 2 else 0)]

    private val actions by lazy { run(IntArray(20)) { planV1("\u000e", it) } }

    enum class Direct { SKIP, SAVE, REVEAL }
    enum class Expand { CLEAR, INBOX, IMPORT, KEEP_OR_CLEAR, KEEP_OR_INBOX }

    fun direct(old: SpecialFolderAssignment, next: SpecialFolderAssignment): Direct {
        var facts = if (next.folderId != null) 1 else 0
        if (old.folderId == next.folderId && old.selection == next.selection) facts += 2
        if (old.importedServerId != null) facts += 4
        return Direct.entries[actions[facts]]
    }

    fun expand(imported: String?, id: Long?, first: Boolean): Expand {
        var facts = when (imported) { null -> 0; "" -> 4; else -> 8 }
        if (id != null) facts++
        if (first) facts += 2
        return Expand.entries[actions[8 + facts]]
    }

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

    fun refresh(prefix: String, old: List<FolderInfo>, listed: List<FolderInfo>): IntArray {
        val packet = buildString {
            append('\u0009')
            text(prefix)
            count(old.size)
            bit(listed.singleOrNull()?.fallbackInbox != true)
            for (rows in listOf(old, listed)) for (row in rows) {
                text(row.serverId)
                text(row.name)
                append(row.type.nativeRole.toChar())
            }
        }
        return run(IntArray(Math.addExact(old.size, listed.size))) { planV1(packet, it) }
    }

    // First n slots are wire roles (-1 = discarded); live discovery adds
    // winner indices or LSUB membership followed by delimiter index and fallback.
    fun <T> discover(host: String, subscribed: Boolean, rows: List<T>, name: (T) -> String,
        attributes: (T) -> List<String>, delimiter: ((T) -> String?)? = null,
        listed: List<FolderInfo>? = null): IntArray {
        // Reuse the final result array for the dictionary indices while packing the batch.
        val output = IntArray(if (delimiter == null) rows.size else
            Math.addExact(Math.addExact(rows.size, listed?.size ?: rows.size), 2))
        val dictionary = LinkedHashMap<List<String>, Int>()
        var units = 6L + host.length
        if (delimiter != null) {
            units += 5L + rows.size
            if (listed != null) for (item in listed) units += 2L + item.serverId.length
        }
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
        packet[offset++] = if (delimiter == null) 4.toChar() else 12.toChar()
        text(host)
        packet[offset++] = if (subscribed) '\u0001' else '\u0000'
        count(dictionary.size)
        for (flags in dictionary.keys) {
            count(flags.size)
            for (flag in flags) text(flag)
        }
        if (delimiter != null) count(rows.size)
        for ((index, row) in rows.withIndex()) {
            text(name(row))
            count(output[index])
            if (delimiter != null) packet[offset++] = if (delimiter(row) != null) 1.toChar() else 0.toChar()
        }
        if (delimiter != null) {
            count(listed?.size ?: 0)
            packet[offset++] = if (listed?.singleOrNull()?.fallbackInbox == true) 1.toChar() else 0.toChar()
            if (listed != null) for (item in listed) text(item.serverId)
        }
        check(offset == packet.size)
        return run(output) { discoverV2(packet, it) }
    }

    fun reconcile(
        folders: List<RemoteFolder>, original: LegacyAccount, snapshot: LegacyAccount, pop3: Boolean,
    ): AccountFolderPlan {
        val choices = Array(selectable.size) { snapshot.specialFolderAssignment(selectable[it]) }
        val packet = buildString {
            append(13.toChar())
            bit(pop3)
            bit(snapshot.inboxFolderId != original.inboxFolderId)
            bit(snapshot.inboxFolderId != null)
            snapshot.inboxFolderId?.let { id(it) }
            for ((i, saved) in choices.withIndex()) {
                bit(snapshot !== original && saved != original.specialFolderAssignment(selectable[i]))
                bit(saved.selection == SpecialFolderSelection.MANUAL)
                bit(saved.folderId != null)
                saved.folderId?.let { id(it) }
                bit(saved.importedServerId != null)
                saved.importedServerId?.let { text(it) }
            }
            count(folders.size)
            for (folder in folders) {
                id(folder.id)
                append(folder.type.nativeRole.toChar())
                text(folder.serverId)
            }
        }
        val result = run(IntArray(18)) { planV1(packet, it) }
        val inbox = if (result[0] == -2) snapshot.inboxFolderId else folders.getOrNull(result[0])?.id
        var dirty = result[0] != -2
        for (i in choices.indices) {
            val row = result[i + 1]
            if (row == -2) continue
            dirty = true
            choices[i] = if (row == -3) choices[i].copy(importedServerId = null) else {
                val mode = if (result[i + 6] == 1) SpecialFolderSelection.MANUAL else SpecialFolderSelection.AUTOMATIC
                SpecialFolderAssignment(folders.getOrNull(row)?.id, mode)
            }
        }
        return AccountFolderPlan(inbox, choices, result, dirty)
    }

    fun <T> preview(folders: List<T>, role: (T) -> FolderType): Map<FolderType, T?> {
        val packet = buildString {
            append('\u0002')
            for (folder in folders) append(role(folder).nativeRole.toChar())
        }
        val result = run(IntArray(selectable.size)) { planV1(packet, it) }
        return buildMap {
            for ((index, kind) in selectable.withIndex()) {
                put(kind, folders.getOrNull(result[index]))
            }
        }
    }
}
