package app.smallthings.email.legacy.activity

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.crypto.MessageCryptoStructureDetector
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody
import app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor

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
