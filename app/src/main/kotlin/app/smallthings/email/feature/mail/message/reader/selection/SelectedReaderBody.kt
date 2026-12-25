package app.smallthings.email.legacy.activity

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.crypto.MessageCryptoStructureDetector
import app.smallthings.email.legacy.mail.internet.RawDataBody
import app.smallthings.email.legacy.mail.internet.SizeAware
import app.smallthings.email.legacy.mail.internet.charset
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody
import app.smallthings.email.legacy.mailstore.FileBackedBody
import app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.InputStream
import java.lang.ref.WeakReference

/** One visible selection. The coherent read's worker owns the message until its future publishes. */
internal class SelectedReaderBody(
    private val reference: MessageReference,
    private val generation: Long,
    private val trace: ReaderOpenQaTrace.Trace? = null,
) {
    private class Ready(
        val account: LegacyAccount,
        val stamp: ReaderBodyStamp,
        val body: BinaryMemoryBody,
        val policy: Any,
        val info: MessageViewInfo,
        val authored: Boolean,
    )

    @Volatile private var ready: Ready? = null

    private class Authored(val account: LegacyAccount, val stamp: ReaderBodyStamp, info: MessageViewInfo) {
        val info = WeakReference(info)
    }
    @Volatile private var authored: Authored? = null
    private var delivered: WeakReference<MessageViewInfo>? = null

    fun authoredInfoForProjection(): MessageViewInfo? = authored?.info?.get()

    fun matchesAuthored(account: LegacyAccount, stamp: ReaderBodyStamp, source: String): Boolean =
        authored?.let { it.account === account && it.stamp == stamp && it.info.get()?.text === source } == true

    fun deliveredToPage(info: MessageViewInfo): Boolean = delivered?.get() === info

    private fun eligible(message: LocalMessage, account: LegacyAccount): Boolean =
        generation == ReaderHtmlCache.shared.currentGeneration() && message.readerBodyStamp != null &&
            account.id == reference.accountId && account.isFinishedSetup && !account.isOpenPgpProviderConfigured() &&
            message.accountId == reference.accountId && message.uid == reference.uid &&
            message.folder.databaseId == reference.folderId && message.isSet(Flag.X_DOWNLOADED_FULL) &&
            !message.isSet(Flag.DELETED) && !message.isSet(Flag.DRAFT) && !message.hasAttachments() &&
            message.disposition == null && (message.isMimeType("text/html") || message.isMimeType("text/plain"))

    fun prepare(
        message: LocalMessage, account: LegacyAccount,
        createExtractor: () -> MessageViewInfoExtractor, isCurrent: () -> Boolean,
    ): Boolean {
        val body = message.body as? BinaryMemoryBody ?: return false
        if (body.size !in 1L..16_384L || !eligible(message, account) || !isCurrent()) return false
        if (MessageCryptoStructureDetector.findPrimaryEncryptedOrSignedPart(message, mutableListOf()) != null) return false
        val extractor = createExtractor().forReader().forHtmlDisplayOnly()
        val selectedOwner = extractor.beginReaderDocument(message, generation) ?: return false
        val owner = if (trace == null) selectedOwner else selectedOwner.withQaObserver(trace::mark)
        val policy = extractor.readerDisplayPolicy()
        val info = extractor.extractMessageForView(message, null, false, owner.forSelectedPreparation(isCurrent))
        if (!isCurrent() || info.message !== message || (info.text?.length ?: return false) > 65_536 ||
            info.cryptoResultAnnotation != null ||
            !info.attachments.isNullOrEmpty() || policy != extractor.readerDisplayPolicy()) return false
        val stamp = checkNotNull(message.readerBodyStamp)
        if (message.isMimeType("text/html")) authored = Authored(account, stamp, info)
        ready = Ready(account, stamp, body, policy, info, message.isMimeType("text/html"))
        return true
    }

    fun take(message: LocalMessage, account: LegacyAccount?, extractor: MessageViewInfoExtractor, includesPlain: Boolean): MessageViewInfo? {
        val found = ready
        ready = null
        if (found == null || includesPlain || account !== found.account || found.info.message !== message ||
            found.stamp != message.readerBodyStamp || found.body !== message.body || !eligible(message, account) || found.policy != extractor.readerDisplayPolicy()) return null
        if (found.authored) delivered = WeakReference(found.info)
        return found.info
    }
}

/** Owns an advisory source separate from the selected loader's mutable message. */
internal class SelectedReaderHtmlSource(
    val owner: ReaderHtmlCache.Message,
    private val input: InputStream,
    private val size: Int,
) : Closeable {
    fun readHtml(): String? {
        val bytes = ByteArray(size)
        val data = DataInputStream(input)
        try {
            data.readFully(bytes)
        } catch (_: EOFException) {
            return null
        }
        if (data.read() != -1) return null

        // The declared UTF-8 and identity transfer encoding require no MIME fixups.
        // The normal decoder applies format=flowed only to text/plain.
        val html = bytes.inputStream().reader(Charsets.UTF_8).use { it.readText() }
        return html.takeUnless { it.startsWith("-----BEGIN PGP ") }
    }

    override fun close() = input.close()

    internal class Candidate(val owner: ReaderHtmlCache.Message, private val body: RawDataBody) {
        fun open(): SelectedReaderHtmlSource? {
            val size = (body as SizeAware).size
            if (size !in 1L..ReaderHtmlCache.MAX_INPUT_CHARS.toLong()) return null

            // The authoritative extractor hashes its own source even if storage replaced the file.
            val input = body.inputStream
            var leased = false
            try {
                if (input is FileInputStream && input.channel.size() != size) return null
                return SelectedReaderHtmlSource(owner, input, size.toInt()).also { leased = true }
            } finally {
                if (!leased) input.close()
            }
        }
    }

    companion object {
        /** Capture metadata and the body reference before delivering the mutable LocalMessage. */
        fun capture(message: LocalMessage, generation: Long): Candidate? {
            val accountId = message.accountId ?: return null
            if (!message.isSet(Flag.X_DOWNLOADED_FULL) || message.isSet(Flag.DELETED) ||
                message.hasAttachments() || !message.isMimeType("text/html") ||
                message.disposition != null || !message.charset.equals("utf-8", ignoreCase = true)
            ) return null

            val body: RawDataBody = when (val loaded = message.body) {
                is BinaryMemoryBody -> loaded
                is FileBackedBody -> loaded
                else -> return null
            }
            if (!identityEncodings.any { it.equals(body.encoding, ignoreCase = true) }) return null
            val owner = ReaderHtmlCache.shared.messageAtGeneration(
                generation, accountId.toString(), message.folder.databaseId, message.databaseId, message.uid,
            ) ?: return null
            return Candidate(owner, body)
        }

        private val identityEncodings = listOf("7bit", "8bit", "binary")
    }
}

/** A selection can retire before its authoritative read or optional source is ready. */
internal class SelectedReaderPreparation : Closeable {
    @Volatile private var closed = false
    val isCurrent: Boolean get() = !closed
    private var pending: SelectedReaderHtmlSource.Candidate? = null

    @Synchronized
    fun offer(candidate: SelectedReaderHtmlSource.Candidate) {
        if (!closed && pending == null) pending = candidate
    }

    @Synchronized
    fun take(): SelectedReaderHtmlSource.Candidate? = pending.also { pending = null }

    @Synchronized
    override fun close() {
        closed = true
        pending = null
    }
}
