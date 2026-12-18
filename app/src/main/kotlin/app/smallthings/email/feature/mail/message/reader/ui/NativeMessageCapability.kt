package app.smallthings.email.feature.mail.message.reader.ui

import android.view.Menu
import app.smallthings.email.android.R
import app.smallthings.email.backend.MailNativeLibrary

// reader_session::command wire order. ReplySheet and later are effects only.
internal enum class ReaderCommand {
    Ignore, Reply, DirectReply, ReplyAll, Forward, ForwardAttachment, Edit,
    Move, Copy, Archive, Spam, ToggleRead, ToggleStar,
    ReplySheet, CheckMove, CheckCopy, Unsynced, ConfirmSpam, Read, Unread, Star, Unstar,
}

// reader_session::delivery wire order. Each callback carries identity facts, never a message.
internal enum class DeliveryInput { Click, DownloadFailed, Header, HeaderFailed, Decoded, DecodeFailed }
internal enum class DeliveryOutcome {
    Ignore, Download, InlineFailure, LoadFailure, HoldHeader, BindHeader,
    FailRemainder, RestoreThenFail, Show, Replace, FormatFailure, ShowFailure,
}

@JvmInline
internal value class ReaderRefileActions(val mask: Int) {
    val canMove get() = mask and 1 != 0
    val canArchive get() = mask and 2 != 0
    val canSpam get() = mask and 4 != 0
    val canCopy get() = mask and 8 != 0

    fun bindTo(menu: Menu) {
        val refile = menu.findItem(R.id.refile)
        val submenu = checkNotNull(refile.subMenu)
        submenu.findItem(R.id.refile_move).isVisible = canMove
        submenu.findItem(R.id.refile_archive).isVisible = canArchive
        submenu.findItem(R.id.refile_spam).isVisible = canSpam
        submenu.findItem(R.id.refile_copy).isVisible = canCopy
        refile.isVisible = submenu.hasVisibleItems()
    }
}

/** Presentation only. Never substitute for a live reference or picker grant. */
@JvmInline
internal value class AttachmentBinding(private val bits: Int) {
    val canAct get() = (bits and 1) != 0
    val unlock get() = (bits and 2) != 0
    val directory get() = (bits and 4) != 0

    fun title(context: android.content.Context, name: String?): String = when {
        name == null -> context.getString(R.string.unnamed_attachment_title)
        unlock -> context.getString(R.string.encrypted_attachment_title)
        else -> name
    }
}

internal object NativeMessageCapability {
    // A reader can prepare its menu before its account and message reference are available.
    inline fun forReader(
        loaded: Boolean,
        outbox: Boolean,
        supportsMove: () -> Boolean,
        supportsCopy: () -> Boolean,
        archiveFolder: () -> Long?,
        spamFolder: () -> Long?,
        currentFolder: () -> Long,
    ): ReaderRefileActions {
        if (!loaded || outbox) return ReaderRefileActions(0)
        val move = supportsMove()
        val archive = if (move) archiveFolder() else null
        val spam = if (move) spamFolder() else null
        val current = if (archive != null || spam != null) currentFolder() else 0L
        MailNativeLibrary.load()
        return ReaderRefileActions(refile(move, supportsCopy(), current, archive ?: current, spam ?: current))
    }

    // The dialog owns the confirmed destination, not the account's current spam folder.
    inline fun canConfirmSpam(
        destination: Long,
        currentFolder: Long,
        outbox: Boolean,
        configuredSpam: () -> Long?,
        supportsMove: () -> Boolean,
    ): Boolean {
        if (destination <= 0 || outbox || configuredSpam() != destination) return false
        return forReader(
            loaded = true, outbox = false, supportsMove = supportsMove, supportsCopy = { false },
            archiveFolder = { null }, spamFolder = { destination }, currentFolder = { currentFolder },
        ).canSpam
    }

    private external fun attachmentPlansV1(): IntArray
    private object AttachmentTable {
        init { MailNativeLibrary.load() }
        val rules = NativeMessageCapability.attachmentPlansV1().also { check(it.size == 60) }
    }

    private fun bit(value: Boolean, mask: Int) = if (value) mask else 0

    private external fun headerPlansV1(): ByteArray
    private object HeaderPlans {
        init { MailNativeLibrary.load() }
        val rules = NativeMessageCapability.headerPlansV1().also { check(it.size == 12) }
    }
    fun headerPlan(group: Int, reply: Boolean, replyAll: Boolean) =
        HeaderPlans.rules[group * 4 + bit(reply, 1) + bit(replyAll, 2)].toInt()

    private external fun selectedStartPlansV1(): ByteArray
    private object SelectedStartPlans {
        init { MailNativeLibrary.load() }
        val rules = NativeMessageCapability.selectedStartPlansV1().also { check(it.size == 40) }
    }
    fun selectedStart(phase: Int, input: Int, found: Boolean) =
        SelectedStartPlans.rules[input * 8 + phase * 2 + bit(found, 1)].toInt()

    private external fun refileRepliesV1(): ByteArray
    private object RefileReplies {
        init { MailNativeLibrary.load() }
        val rules = NativeMessageCapability.refileRepliesV1().also { check(it.size == 22) }
    }
    fun refileReply(command: ReaderCommand, bound: Boolean) =
        (RefileReplies.rules.getOrNull(command.ordinal * 2 + bit(bound, 1))?.toInt() ?: 0) and 255

    private external fun readerActionPlansV1(): IntArray
    private object ReaderActionTable {
        init { MailNativeLibrary.load() }
        val rules = NativeMessageCapability.readerActionPlansV1().also { check(it.size == 65) }
    }

    fun actionObservation(state: Int, listed: Boolean) = ReaderActionTable.rules[state + bit(listed, 8)]
    fun actionDecoded(state: Int, matchingHeader: Boolean) = ReaderActionTable.rules[16 + state + bit(matchingHeader, 8)]
    fun actionBindingRevoked(state: Int) = state and 4 != 0
    fun actionLease(state: Int, rowPresent: Boolean) = ReaderActionTable.rules[32 + state + bit(rowPresent, 8)]

    fun actionEvidence(retained: Boolean, missingRoot: Boolean, noPart: Boolean) =
        ReaderActionTable.rules[48 + bit(retained, 1) + bit(missingRoot, 2) + bit(noPart, 4)]

    fun actionRetry(step: Int) = ReaderActionTable.rules[56 + step]
    fun actionMenu(loaded: Boolean, outbox: Boolean) = ReaderActionTable.rules[61 + bit(loaded, 1) + bit(outbox, 2)]

    fun card(unavailable: Boolean, image: Boolean, downloaded: Boolean, inlinePart: Boolean): Int =
        AttachmentTable.rules[bit(unavailable, 1) + bit(image, 2) + bit(downloaded, 4) + bit(inlinePart, 8)]

    fun sheetRow(unavailable: Boolean, hasUri: Boolean, locked: Boolean, inlinePart: Boolean) =
        AttachmentBinding(AttachmentTable.rules[16 + bit(unavailable, 1) + bit(hasUri, 2) + bit(locked, 4) + bit(inlinePart, 8)])

    fun cardRow(unavailable: Boolean, locked: Boolean) =
        AttachmentBinding(AttachmentTable.rules[32 + bit(unavailable, 1) + bit(locked, 2)])

    fun picker(kind: Int, failed: Boolean, manifest: Boolean, ready: Boolean): Int =
        AttachmentTable.rules[36 + 8 * kind + bit(failed, 1) + bit(manifest, 2) + bit(ready, 4)]

    fun directorySelection(fields: Array<String?>): ByteArray? {
        MailNativeLibrary.load()
        return checkpoint(fields)
    }

    fun viewerOrder(generic: Boolean, same: Boolean): Int {
        MailNativeLibrary.load()
        return viewerOrderV1(generic, same)
    }

    private external fun viewerOrderV1(generic: Boolean, same: Boolean): Int

    fun selectedPart(facts: ByteArray): Int {
        MailNativeLibrary.load()
        return pickerPart(facts)
    }

    fun contentMenu(linkScheme: String?, hasText: Boolean, imageScheme: String?, resolved: Boolean): Int {
        MailNativeLibrary.load()
        return contextPlan(linkScheme, hasText, imageScheme, resolved)
    }

    fun effect(input: ReaderCommand, mask: Int, outbox: Boolean, fact: Boolean, probe: Int = -1): ReaderCommand {
        MailNativeLibrary.load()
        return ReaderCommand.entries[route(input.ordinal, mask, outbox, fact, probe)]
    }

    fun delivery(state: Long, input: DeliveryInput, facts: Int, reason: Int): Long {
        MailNativeLibrary.load()
        return deliver(state, input.ordinal, facts, reason)
    }

    private external fun deliver(state: Long, event: Int, facts: Int, reason: Int): Long
    private external fun route(input: Int, mask: Int, outbox: Boolean, fact: Boolean, probe: Int): Int
    private external fun contextPlan(linkScheme: String?, hasText: Boolean, imageScheme: String?, resolved: Boolean): Int
    private external fun checkpoint(fields: Array<String?>): ByteArray?
    private external fun pickerPart(facts: ByteArray): Int
    private external fun refile(move: Boolean, copy: Boolean, current: Long, archive: Long, spam: Long): Int
}
