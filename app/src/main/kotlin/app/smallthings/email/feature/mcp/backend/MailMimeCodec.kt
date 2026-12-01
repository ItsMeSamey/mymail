package app.smallthings.email.feature.mcp.backend

import android.app.PendingIntent
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.MessageFormat
import app.smallthings.email.legacy.helper.IdentityHelper
import app.smallthings.email.legacy.helper.ReplyToParser
import app.smallthings.email.legacy.message.quote.TextQuoteCreator
import app.smallthings.email.legacy.message.signature.HtmlSignatureRemover
import app.smallthings.email.legacy.message.signature.TextSignatureRemover
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Body
import app.smallthings.email.legacy.mail.BodyFactory
import app.smallthings.email.legacy.mail.BodyPart
import app.smallthings.email.legacy.mail.BoundaryGenerator
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Multipart
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper
import app.smallthings.email.legacy.mail.internet.MimeHeaderEncoder
import app.smallthings.email.legacy.mail.internet.MimeMultipart
import app.smallthings.email.legacy.mail.internet.MimeParameterDecoder
import app.smallthings.email.legacy.mail.internet.MimeParameterEncoder
import app.smallthings.email.legacy.mail.internet.RawDataBody
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.mail.internet.Viewable
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody
import app.smallthings.email.legacy.mailstore.FileBackedBody
import app.smallthings.email.legacy.mailstore.LocalBodyPart
import app.smallthings.email.legacy.mailstore.LocalPart
import app.smallthings.email.legacy.message.IdentityField
import app.smallthings.email.legacy.message.IdentityHeaderParser
import app.smallthings.email.legacy.message.MessageBuilder
import app.smallthings.email.legacy.message.QuotedTextMode
import app.smallthings.email.legacy.message.SimpleMessageBuilder
import app.smallthings.email.legacy.message.SimpleMessageFormat
import app.smallthings.email.legacy.message.html.HtmlConverter
import app.smallthings.email.legacy.message.quote.HtmlQuoteCreator
import app.smallthings.email.legacy.message.quote.InsertableHtmlContent
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Only MIME conversion; no store, transport, network, user interaction or logging. */
class MailMimeCodec(
    private val builderFactory: () -> MessageBuilder = { SimpleMessageBuilder.newInstance() },
    private val now: () -> Date = { Date() },
    private val userAgent: (LegacyAccount) -> String? = { DI.get(CoreResourceProvider::class.java).userAgent(it) },
    private val textQuoteCreator: () -> TextQuoteCreator = { DI.get(TextQuoteCreator::class.java) },
    attachmentCacheScope: CoroutineScope? = null,
) {
    internal val attachmentSnapshots = AttachmentSnapshotCache(attachmentCacheScope)

    suspend fun buildFromMessage(
        account: LegacyAccount,
        command: MailMutation.CreateFromMessage,
        original: Message,
        expectedConfigurationVersion: String,
    ): ByteArray {
        val configuration = captureConfiguration(account, expectedConfigurationVersion)
        requireDraftCryptoAllowed(account)
        requireEditable(original)
        val forward = command.mode == MailComposeMode.FORWARD
        val identity = IdentityHelper.getRecipientIdentityFromMessage(account, original)
        val recipients = when (command.mode) {
            MailComposeMode.REPLY -> ReplyToParser().getRecipientsToReplyTo(original, account)
            MailComposeMode.REPLY_ALL -> ReplyToParser().getRecipientsToReplyAllTo(original, account)
            MailComposeMode.FORWARD -> null
        }
        val to = recipients?.to.orEmpty().validated()
        val cc = recipients?.cc.orEmpty().validated()
        val bcc = withAlwaysBcc(emptyList(), account)
        if (to.size + cc.size + bcc.size > MAX_RECIPIENTS) fail("too_many_recipients")
        val rawSubject = original.subject
        val subject = when {
            rawSubject == null -> ""
            forward -> if (rawSubject.startsWith("Fwd:", true)) rawSubject else "Fwd: $rawSubject"
            else -> rawSubject.replaceFirst(Regex("^AW[:\\s]\\s*", RegexOption.IGNORE_CASE), "").let {
                if (it.startsWith("Re:", true)) it else "Re: $it"
            }
        }.also(::validateHeader)
        val style = if (forward) QuoteStyle.HEADER else account.quoteStyle
        val (plainContent, htmlContent) = quoteBodies(original, stripSignature = !forward && account.isStripSignature)
        val html = account.messageFormat == MessageFormat.HTML ||
            (account.messageFormat == MessageFormat.AUTO && htmlContent != null)
        // A reply retains the source HTML but intentionally drops ordinary attachments. Until
        // the composer can track which related resources belong to a visible quote at send time,
        // route CID-bearing sources to the editor, including quotes initially hidden in a draft.
        if (!forward && html && htmlContent != null && attachmentParts(original).any { !it.contentId.isNullOrBlank() }) {
            fail("inline_quote_requires_editor")
        }
        val format = if (html) MailBodyFormat.HTML else MailBodyFormat.PLAIN
        val quote = textQuoteCreator().quoteOriginalTextMessage(
            original, plainContent, style, account.quotePrefix ?: AccountDefaultsProvider.DEFAULT_QUOTE_PREFIX,
            account.isHideTimeZone,
        )
        val htmlQuote = if (html) {
            HtmlQuoteCreator.quoteOriginalHtmlMessage(
                original, htmlContent ?: HtmlConverter.textToHtml(plainContent), style, account.isHideTimeZone,
            )
        } else null
        val uid = original.uid?.takeIf { it.isNotEmpty() } ?: fail("invalid_message_reference")
        val reference = MessageReference(account.id, command.key.folderId, uid)
        val source = ThawedDraft(
            account.identities.indexOf(identity), identity, command.body, format, quote, htmlQuote,
            if (forward || account.isDefaultQuotedTextShown) QuotedTextMode.SHOW else QuotedTextMode.HIDE, style, reference,
        )
        val parentId = original.messageId?.takeIf { it.isNotEmpty() }?.let(::safeHeader)
        val references = parentId?.let {
            val prior = if (forward) "" else original.references.orEmpty().joinToString("").let(::safeHeader)
            if (prior.isEmpty()) it else safeHeader("$prior $it")
        }
        val message = build(
            account, identity, subject, to, cc, bcc, identity.replyTo?.let(::parseAddressList)?.validated().orEmpty(),
            command.body, format, source, null, true, configuration, parentId, references,
        )
        if (forward) preserveAttachments(message, original, format)
        return snapshot(message)
    }

    internal fun quoteBodies(message: Message, stripSignature: Boolean): Pair<String, String?> {
        val bodies = mutableListOf<Viewable>()
        MessageExtractor.findViewablesAndAttachments(message, bodies, null)
        if (bodies.isEmpty()) return "" to null
        val body = bodies.singleOrNull() ?: fail("multipart_quote_requires_editor")
        val parts = when (body) {
            is Viewable.Textual -> listOf(body)
            is Viewable.Alternative -> body.text + body.html
            else -> fail("multipart_quote_requires_editor")
        }
        val plainParts = parts.filterIsInstance<Viewable.Text>()
        val htmlParts = parts.filterIsInstance<Viewable.Html>()
        if (plainParts.size > 1 || htmlParts.size > 1 || plainParts.size + htmlParts.size != parts.size) {
            fail("multipart_quote_requires_editor")
        }
        val html = htmlParts.singleOrNull()?.let { decodedText(it.part) }?.let {
            if (stripSignature) HtmlSignatureRemover.stripSignature(it) else it
        }
        val plain = plainParts.singleOrNull()?.let { decodedText(it.part) }?.let {
            if (stripSignature) TextSignatureRemover.stripSignature(it) else it
        } ?: html?.let(HtmlConverter::htmlToText).orEmpty()
        return plain to html
    }

    suspend fun buildDraft(
        account: LegacyAccount,
        command: MailMutation.SaveDraft,
        original: Message?,
        expectedConfigurationVersion: String? = null,
    ): ByteArray {
        val configuration = captureConfiguration(account, expectedConfigurationVersion)
        requireDraftCryptoAllowed(account)
        original?.let(::requireEditable)
        if (command.body.toByteArray(Charsets.UTF_8).size > MAX_CHUNK_BYTES) fail("draft_chunk_too_large")
        val identity = account.identities.getOrNull(command.identityIndex) ?: fail("identity_not_found")
        validateMailbox(identity.email ?: fail("identity_not_found"))
        validateHeader(command.subject)
        val source = original?.let { thaw(it, account) }
        if (source != null && source.format != command.format &&
            (source.quotedText.isNotEmpty() || source.quotedHtml != null)
        ) fail("draft_format_change_requires_editor")
        val authored = if (command.bodyMode == MailBodyMode.APPEND) {
            if (source == null) fail("draft_not_found")
            source.text + command.body
        } else {
            command.body
        }
        requireDraftSize(authored)
        identity.name?.let(::validateHeader)
        val configuredIdentity = source?.takeIf {
            it.identityIndex == command.identityIndex
        }?.identity ?: identity
        val result = build(
            account = account,
            identity = configuredIdentity,
            subject = command.subject,
            to = addresses(command.to),
            cc = addresses(command.cc),
            bcc = withAlwaysBcc(addresses(command.bcc), account),
            replyTo = original?.replyTo?.validated()
                ?: configuredIdentity.replyTo?.let(::parseAddressList)?.validated().orEmpty(),
            text = authored,
            format = command.format,
            source = source,
            original = original,
            draft = true,
            configuration = configuration,
        )
        preserveAttachments(result, original, command.format)
        return snapshot(result)
    }

    suspend fun buildSendDraft(
        account: LegacyAccount,
        original: Message,
        expectedConfigurationVersion: String? = null,
    ): ByteArray {
        val configuration = captureConfiguration(account, expectedConfigurationVersion)
        requireEditable(original)
        requireDraftCryptoAllowed(account)
        if (!account.openPgpProvider.isNullOrBlank() || account.openPgpKey != 0L ||
            account.autocryptPreferEncryptMutual
        ) fail("requires_interactive_crypto")
        val source = thaw(original, account)
        val to = original.getRecipients(Message.RecipientType.TO).orEmpty().validated()
        val cc = original.getRecipients(Message.RecipientType.CC).orEmpty().validated()
        val bcc = withAlwaysBcc(original.getRecipients(Message.RecipientType.BCC).orEmpty().validated(), account)
        if (to.isEmpty() && cc.isEmpty() && bcc.isEmpty()) fail("recipients_required")
        val message = build(
            account = account,
            identity = source.identity,
            subject = original.subject.orEmpty().also(::validateHeader),
            to = to,
            cc = cc,
            bcc = bcc,
            replyTo = original.replyTo.orEmpty().validated(),
            text = source.text,
            format = source.format,
            source = source,
            original = original,
            draft = false,
            configuration = configuration,
        )
        preserveAttachments(message, original, source.format)
        message.removeHeader(LegacyMail.IDENTITY_HEADER)
        message.setFlag(Flag.DRAFT, false)
        return snapshot(message)
    }

    fun snapshot(message: Message): ByteArray {
        walk(message)
        return LimitedBytes(MAX_MIME_BYTES).also(message::writeTo).toByteArray()
    }

    /** Uses the existing parser with memory bodies, avoiding temporary-file ownership leaks. */
    fun parse(bytes: ByteArray): MimeMessage {
        if (bytes.size > MAX_MIME_BYTES) fail("message_too_large")
        var remaining = MAX_MIME_BYTES
        val factory = BodyFactory { encoding, _, input ->
            val part = LimitedBytes(remaining)
            input.copyTo(part)
            val raw = part.toByteArray()
            remaining -= raw.size
            BinaryMemoryBody(raw, encoding)
        }
        return MimeMessage.parseMimeMessage(bytes.inputStream(), false, factory).also { walk(it) }
    }

    /** Local cached body only. Never fetches attachments or marks a message as read. */
    fun readBody(message: Message, cachedPartsOnly: Boolean = false): Pair<MailBodyFormat, String> {
        walk(message)
        val parts = MessageExtractor.getTextParts(message)
        // Keep cached portions readable when the server has supplied only an envelope or partial body.
        val ordered = walk(message).filter { it in parts && (!cachedPartsOnly || it.body != null) }
        val plain = ordered.filter { it.isMimeType("text/plain") }
        val chosen = plain.ifEmpty { ordered.filter { it.isMimeType("text/html") } }
        val format = if (plain.isNotEmpty() || chosen.isEmpty()) MailBodyFormat.PLAIN else MailBodyFormat.HTML
        val text = StringBuilder()
        var remainingBytes = MAX_BODY_BYTES
        chosen.forEachIndexed { index, part ->
            val separatorBytes = if (index == 0) 0 else 1
            if (separatorBytes > remainingBytes) fail("body_too_large")
            val decoded = decodedText(part)
            val decodedBytes = decoded.toByteArray(Charsets.UTF_8).size
            if (decodedBytes > remainingBytes - separatorBytes) fail("body_too_large")
            if (index != 0) text.append('\n')
            text.append(decoded)
            remainingBytes -= separatorBytes + decodedBytes
        }
        return format to text.toString()
    }

    fun readDraft(account: LegacyAccount, original: Message): DecodedDraft {
        val source = thaw(original, account)
        return DecodedDraft(
            source.identityIndex, original.subject.orEmpty(),
            original.getRecipients(Message.RecipientType.TO).orEmpty().map(::mailAddress),
            original.getRecipients(Message.RecipientType.CC).orEmpty().map(::mailAddress),
            original.getRecipients(Message.RecipientType.BCC).orEmpty().map(::mailAddress),
            source.text, source.format, attachments(original),
        )
    }

    fun attachments(message: Message): List<MailAttachment> = attachmentParts(message).map { part ->
        MailAttachment(attachmentName(part), part.mimeType ?: "application/octet-stream", attachmentSize(part))
    }

    /** Read the current MIME part before reusing a bounded process-local decode. */
    internal fun attachmentBytes(
        message: Message,
        index: Int,
        offset: Int,
        limit: Int,
        locator: AttachmentSnapshotLocator? = null,
        checkActive: () -> Unit = {},
    ): DecodedAttachmentPage {
        checkActive()
        val part = attachmentParts(message).getOrNull(index) ?: fail("attachment_not_found")
        val body = part.body ?: fail("attachment_not_downloaded")
        val encoding = (body as? RawDataBody)?.encoding.orEmpty().lowercase(Locale.ROOT)
        if (encoding !in ATTACHMENT_ENCODINGS) fail("unsupported_attachment_encoding")
        val localPart = part as? LocalPart
        // Server-supplied Content-Disposition size can be inaccurate; trust the store's decoded count only.
        val expectedSize = (part as? LocalBodyPart)?.size?.takeIf { it >= 0 }
        val metadata = MailAttachment(attachmentName(part), part.mimeType ?: "application/octet-stream", expectedSize)
        val snapshot = if (locator == null) {
            decodeAttachment(body, metadata, checkActive)
        } else {
            val revision = attachmentPayloadRevision(body)
            val key = AttachmentSnapshotKey(locator, localPart?.partId, metadata, encoding, revision)
            attachmentSnapshots.getOrLoad(key) {
                val decoded = decodeAttachment(body, metadata, checkActive)
                // A disk-backed part can be atomically replaced or removed by the native store.
                if (body is FileBackedBody && attachmentPayloadRevision(body) != revision) fail("attachment_changed")
                decoded
            }
        }
        checkActive()
        return snapshot.page(offset, limit)
    }

    private fun attachmentPayloadRevision(body: Body): AttachmentPayloadRevision = when (body) {
        is FileBackedBody -> {
            val attributes = try {
                Files.readAttributes(body.file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                fail("attachment_not_downloaded")
            }
            if (!attributes.isRegularFile) fail("attachment_not_downloaded")
            if (attributes.size() > MAX_MIME_BYTES) fail("attachment_too_large")
            val fileKey = attributes.fileKey() ?: fail("unsupported_attachment_storage")
            AttachmentPayloadRevision.File(fileKey, attributes.size(), attributes.lastModifiedTime())
        }
        is BinaryMemoryBody -> {
            // The native store keeps encoded bodies in SQLite only up to 16 KiB.
            // Hash that bounded raw value to detect in-place replacement of the same part ID.
            if (body.size > MAX_DATABASE_ATTACHMENT_BYTES) fail("attachment_too_large")
            val digest = MessageDigest.getInstance("SHA-256")
            body.inputStream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    digest.update(buffer, 0, count)
                }
            }
            AttachmentPayloadRevision.Memory(digest.digest().hex())
        }
        else -> fail("unsupported_attachment_storage")
    }

    private fun decodeAttachment(
        body: Body,
        metadata: MailAttachment,
        checkActive: () -> Unit,
    ): AttachmentSnapshot {
        val bytes = ByteArrayOutputStream(8192)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        val stream = MimeUtility.decodeBody(body)
        try {
            while (true) {
                checkActive()
                val count = stream.read(buffer)
                if (count == -1) break
                if (count > MailAttachmentLimits.MAX_READ_BYTES - bytes.size()) fail("attachment_too_large")
                digest.update(buffer, 0, count)
                bytes.write(buffer, 0, count)
            }
        } finally {
            MimeUtility.closeInputStreamWithoutDeletingTemporaryFiles(stream)
        }
        checkActive()
        if (metadata.size != null && metadata.size != bytes.size().toLong()) fail("attachment_not_downloaded")
        return AttachmentSnapshot(metadata.copy(size = bytes.size().toLong(), sha256 = digest.digest().hex()), bytes.toByteArray())
    }

    /** Edit a detached complete draft. Reuse MIME parts so authoring metadata and body stay intact. */
    internal fun editDraftAttachment(
        account: LegacyAccount,
        message: MimeMessage,
        edit: MailAttachmentEdit,
    ): EditedDraftAttachment {
        requireDraftCryptoAllowed(account)
        requireEditable(message)
        val body = message.body ?: fail("draft_body_missing")
        val mixed = (body as? MimeMultipart)?.takeIf { message.isMimeType("multipart/mixed") }

        val changed = when (edit) {
            is MailAttachmentEdit.Add -> {
                val bytes = edit.bytesCopy()
                validateAttachmentInput(edit, bytes.size)
                val encoded = Base64.getMimeEncoder().encode(bytes)
                val part = MimeBodyPart.create(BinaryMemoryBody(encoded, "base64"), edit.contentType)
                part.setHeader("Content-Disposition", MimeParameterEncoder.encode("attachment", mapOf("filename" to edit.name)))
                if (mixed != null) {
                    mixed.addBodyPart(part)
                } else {
                    val contentHeaders = message.headers.filter { it.name.startsWith("Content-", ignoreCase = true) }
                    val preserved = MimeBodyPart()
                    preserved.body = body
                    if (body is Multipart) body.parent = preserved
                    contentHeaders.forEach { preserved.addHeader(it.name, it.value) }
                    contentHeaders.forEach { message.removeHeader(it.name) }
                    val wrapper = MimeMultipart("multipart/mixed", boundary())
                    wrapper.addBodyPart(preserved)
                    wrapper.addBodyPart(part)
                    MimeMessageHelper.setBody(message, wrapper)
                }
                MailAttachment(edit.name, edit.contentType, bytes.size.toLong(), MessageDigest.getInstance("SHA-256").digest(bytes).hex())
            }
            is MailAttachmentEdit.Remove -> {
                val target = attachmentParts(message).getOrNull(edit.index) ?: fail("attachment_not_found")
                if (mixed == null || mixed.bodyParts.none { it === target } || mixed.bodyParts.firstOrNull() === target ||
                    !target.contentId.isNullOrBlank() || target.body is Multipart || target.body is Message
                ) fail("attachment_requires_editor")
                val (length, digest) = decodedDigest(target)
                val replacement = MimeMultipart(mixed.mimeType, mixed.boundary)
                replacement.preamble = mixed.preamble
                replacement.epilogue = mixed.epilogue
                mixed.bodyParts.filterNot { it === target }.forEach(replacement::addBodyPart)
                replacement.parent = message
                message.body = replacement
                MailAttachment(attachmentName(target), target.mimeType ?: "application/octet-stream", length, digest)
            }
        }
        return EditedDraftAttachment(snapshot(message), changed)
    }

    private fun validateAttachmentInput(edit: MailAttachmentEdit.Add, size: Int) {
        MailTextPages.requireUnicode(edit.name)
        if (!MailAttachmentLimits.validName(edit.name) || !MailAttachmentLimits.validContentType(edit.contentType) ||
            size > MailAttachmentLimits.MAX_CHUNK_BYTES
        ) fail("invalid_attachment")
    }

    fun configurationVersion(account: LegacyAccount): String = captureConfiguration(account).version

    private fun captureConfiguration(account: LegacyAccount, expected: String? = null): MimeConfiguration {
        // Resolve only this immutable account snapshot; no global header-privacy fallback.
        val resolvedAgent = userAgent(account)?.takeIf { it.isNotEmpty() }?.also(::validateHeader)
        val value = ByteArrayOutputStream()
        DataOutputStream(value).use { output ->
            output.framed("account-message-privacy-v1")
            output.framed(account.id.toString())
            output.writeBoolean(account.isHideUserAgent)
            output.writeBoolean(account.isHideTimeZone)
            CLIENT_IDENTITY_KEYS.forEach { key ->
                val configured = account.incomingServerSettings.extra[key]
                output.writeBoolean(configured != null)
                if (configured != null) output.framed(configured)
            }
            // Bind selected identity even when hidden; changing it invalidates prior consent.
            output.writeBoolean(resolvedAgent != null)
            if (resolvedAgent != null) output.framed(resolvedAgent)
        }
        val version = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).hex()
        if (expected != null && expected != version) fail("configuration_changed")
        return MimeConfiguration(
            account.isHideTimeZone,
            if (account.isHideUserAgent) null else resolvedAgent,
            version,
        )
    }

    private class MimeConfiguration(
        val hideTimeZone: Boolean,
        val userAgent: String?,
        val version: String,
    )

    fun inspect(bytes: ByteArray): MimeInspection {
        val message = parse(bytes)
        val decoded = mutableMapOf<Part, Pair<Long, String>>()
        return MimeInspection(previewMessage(message, decoded), semanticDigestMessage(message, decoded))
    }

    fun preview(bytes: ByteArray): MimePreview = inspect(bytes).preview

    /** All values shown in consent come from the final bytes that will be queued. */
    private fun previewMessage(message: Message, decoded: MutableMap<Part, Pair<Long, String>>): MimePreview {
        val renderedBody = readBody(message)
        val text = if (renderedBody.first == MailBodyFormat.HTML) {
            HtmlConverter.htmlToText(renderedBody.second)
        } else renderedBody.second
        val digests = attachmentParts(message).map { part ->
            val data = decoded.getOrPut(part) { decodedDigest(part) }
            MailAttachment(attachmentName(part), part.mimeType ?: "application/octet-stream", data.first, sha256 = data.second)
        }
        return MimePreview(
            message.from.orEmpty().singleOrNull()?.let(::mailAddress),
            message.getRecipients(Message.RecipientType.TO).orEmpty().map(::mailAddress),
            message.getRecipients(Message.RecipientType.CC).orEmpty().map(::mailAddress),
            message.getRecipients(Message.RecipientType.BCC).orEmpty().map(::mailAddress),
            message.subject.orEmpty(), text, digests,
        )
    }

    /** Stable across builder Date/Message-ID/boundary regeneration; includes every final part. */
    fun finalSemanticDigest(bytes: ByteArray): String = inspect(bytes).semanticDigest

    private fun semanticDigestMessage(message: Message, decoded: MutableMap<Part, Pair<Long, String>>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val output = DataOutputStream(DigestOutputStream(object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(buffer: ByteArray, offset: Int, length: Int) = Unit
        }, digest))
        fun visit(part: Part, root: Boolean) {
            val headers = semanticHeaders(part, root)
            output.writeInt(headers.size)
            headers.forEach { (name, value) -> output.framed(name); output.framed(value) }
            when (val body = part.body) {
                is Multipart -> {
                    output.writeByte(1)
                    output.writeInt(body.count)
                    output.framed(body.preamble ?: byteArrayOf())
                    body.bodyParts.forEach { visit(it, false) }
                    output.framed(body.epilogue ?: byteArrayOf())
                }
                is Message -> { output.writeByte(2); visit(body, false) }
                null -> { output.writeByte(3) }
                else -> {
                    output.writeByte(4)
                    val (length, hash) = decoded.getOrPut(part) { decodedDigest(part) }
                    output.writeLong(length)
                    output.framed(hash)
                }
            }
        }
        visit(message, true)
        output.flush()
        return digest.digest().hex()
    }

    private suspend fun build(
        account: LegacyAccount,
        identity: Identity,
        subject: String,
        to: List<Address>,
        cc: List<Address>,
        bcc: List<Address>,
        replyTo: List<Address>,
        text: String,
        format: MailBodyFormat,
        source: ThawedDraft?,
        original: Message?,
        draft: Boolean,
        configuration: MimeConfiguration,
        parentId: String? = null,
        references: String? = null,
    ): MimeMessage = withContext(Dispatchers.Main.immediate) {
        validateMailbox(identity.email ?: fail("identity_not_found"))
        identity.name?.let(::validateHeader)
        suspendCancellableCoroutine { continuation ->
            val builder = builderFactory()
                .setIdentity(identity)
                .setIdentityChanged(true)
                .setSignatureChanged(true)
                .setSignature(identity.signature.orEmpty())
                .setSubject(subject)
                .setSentDate(now())
                .setHideTimeZone(configuration.hideTimeZone)
                .setUserAgent(configuration.userAgent)
                .setTo(to)
                .setCc(cc)
                .setBcc(bcc)
                .setReplyTo(replyTo.toTypedArray())
                .setText(text)
                .setMessageFormat(if (format == MailBodyFormat.HTML) SimpleMessageFormat.HTML else SimpleMessageFormat.TEXT)
                .setAttachments(emptyList())
                .setInlineAttachments(emptyMap())
                .setDraft(draft)
                .setMessageReference(source?.messageReference)
                .setQuoteStyle(source?.quoteStyle ?: account.quoteStyle)
                .setQuotedTextMode(source?.quotedMode ?: QuotedTextMode.NONE)
                .setQuotedText(source?.quotedText.orEmpty())
                .setQuotedHtmlContent(source?.quotedHtml)
                .setReplyAfterQuote(false)
                .setSignatureBeforeQuotedText(account.isSignatureBeforeQuotedText)
                .setRequestReadReceipt(
                    original?.let { message -> RECEIPT_HEADERS.any { message.getHeader(it).isNotEmpty() } }
                        ?: account.isMessageReadReceipt,
                )
            parentId?.let(builder::setInReplyTo)
            references?.let(builder::setReferences)
            original?.getHeader("In-Reply-To")?.firstOrNull()?.let { builder.setInReplyTo(safeHeader(it)) }
            original?.getHeader("References")?.firstOrNull()?.let { builder.setReferences(safeHeader(it)) }
            continuation.invokeOnCancellation { builder.detachCallback() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            builder.buildAsync(object : MessageBuilder.Callback {
                override fun onMessageBuildSuccess(message: MimeMessage, isDraft: Boolean) {
                    if (!continuation.isActive) return
                    // Final MIME remains bound to the account snapshot admitted at preparation.
                    if (configuration.userAgent == null) message.removeHeader("User-Agent") else {
                        message.setHeader("User-Agent", MimeHeaderEncoder.encode("User-Agent", configuration.userAgent))
                    }
                    continuation.resume(message)
                }
                override fun onMessageBuildCancel() {
                    if (continuation.isActive) continuation.resumeWithException(MailBackendException("compose_cancelled"))
                }
                override fun onMessageBuildException(exception: MessagingException) {
                    if (continuation.isActive) continuation.resumeWithException(MailBackendException("compose_failed"))
                }
                override fun onMessageBuildReturnPendingIntent(pendingIntent: PendingIntent, requestCode: Int) {
                    if (continuation.isActive) continuation.resumeWithException(MailBackendException("requires_interactive_crypto"))
                }
            })
        }
    }

    private fun thaw(message: Message, account: LegacyAccount): ThawedDraft {
        requireEditable(message)
        val from = message.from.orEmpty()
        if (from.size != 1) fail("draft_identity_mismatch")
        val raw = message.getHeader(LegacyMail.IDENTITY_HEADER)
        if (raw.size > 1 || raw.any { it.toByteArray(Charsets.UTF_8).size > MAX_HEADER_BYTES }) {
            fail("invalid_draft_metadata")
        }
        // Reuse the application's parser after its payload logging is removed in the coordinated patch.
        val metadata = try {
            raw.firstOrNull()?.let(IdentityHeaderParser::parse).orEmpty()
        } catch (_: Exception) { fail("invalid_draft_metadata") }
        val candidates = account.identities.withIndex().filter { sameMailbox(it.value.email, from.single().address) }
        val selected = if (candidates.size == 1) candidates.single() else {
            candidates.singleOrNull { it.value.name == (metadata[IdentityField.NAME] ?: from.single().personal) }
                ?: fail("draft_identity_mismatch")
        }
        val identity = selected.value
        metadata[IdentityField.EMAIL]?.let {
            if (!sameMailbox(it, identity.email)) fail("draft_identity_mismatch")
        }
        val thawedIdentity = identity.copy(
            name = metadata[IdentityField.NAME] ?: from.single().personal ?: identity.name,
            signature = metadata[IdentityField.SIGNATURE] ?: identity.signature,
            signatureUse = if (IdentityField.SIGNATURE in metadata) true else identity.signatureUse,
            signatureIsHtml = metadata[IdentityField.SIGNATURE_IS_HTML]?.let {
                it.toBooleanStrictOrNull() ?: fail("invalid_draft_metadata")
            } ?: identity.signatureIsHtml,
        )
        val mode = metadata[IdentityField.QUOTED_TEXT_MODE]?.let {
            runCatching { QuotedTextMode.valueOf(it) }.getOrElse { fail("invalid_draft_metadata") }
        } ?: QuotedTextMode.NONE
        val style = metadata[IdentityField.QUOTE_STYLE]?.let {
            runCatching { QuoteStyle.valueOf(it) }.getOrElse { fail("invalid_draft_metadata") }
        } ?: account.quoteStyle
        val plain = firstTextPart(message, "text/plain")?.let(::decodedText)
        val html = firstTextPart(message, "text/html")?.let(::decodedText)
        val messageReference = metadata[IdentityField.ORIGINAL_MESSAGE]?.let { encoded ->
            val reference = runCatching { MessageReference.parse(encoded) }.getOrNull()
                ?: fail("invalid_draft_metadata")
            if (reference.accountId != account.id) fail("cross_account_draft_reference")
            if (reference.folderId < 0 || reference.uid.isBlank() || reference.toIdentityString() != encoded) {
                fail("invalid_draft_metadata")
            }
            reference
        }
        val format = metadata[IdentityField.MESSAGE_FORMAT]
        if (raw.isNotEmpty() && format == null) fail("unsupported_draft_metadata")
        if (format == null) {
            val authored = plain ?: html?.let(HtmlConverter::htmlToText).orEmpty()
            return ThawedDraft(selected.index, thawedIdentity, authored, MailBodyFormat.PLAIN, "", null, QuotedTextMode.NONE, style)
        }
        fun number(field: IdentityField): Int? = metadata[field]?.let {
            it.toIntOrNull()?.takeIf { value -> value >= 0 } ?: fail("invalid_draft_metadata")
        }
        val length = number(IdentityField.LENGTH) ?: fail("invalid_draft_metadata")
        val offset = number(IdentityField.OFFSET) ?: 0
        if (format == "TEXT") {
            val (authored, quoted) = splitPlain(plain ?: fail("draft_body_missing"), offset, length)
            return ThawedDraft(selected.index, thawedIdentity, authored, MailBodyFormat.PLAIN, quoted, null, mode, style, messageReference)
        }
        if (format != "HTML") fail("invalid_draft_metadata")
        val body = html ?: fail("draft_body_missing")
        checkRange(body, offset, length)
        val authored = HtmlConverter.htmlToText(body.substring(offset, offset + length))
        val quoted = body.removeRange(offset, offset + length)
        val quotedHtml = if (quoted.isNotEmpty()) {
            val footer = number(IdentityField.FOOTER_OFFSET)
            if (footer != null && footer > quoted.length) fail("invalid_draft_metadata")
            HtmlQuoteCreator.restoreDraftQuote(quoted, offset, footer, style)
        } else null
        val plainOffset = number(IdentityField.PLAIN_OFFSET)
        val plainLength = number(IdentityField.PLAIN_LENGTH)
        val quotedPlain = if (plain != null && plainOffset != null && plainLength != null) {
            splitPlain(plain, plainOffset, plainLength).second
        } else ""
        return ThawedDraft(selected.index, thawedIdentity, authored, MailBodyFormat.HTML, quotedPlain, quotedHtml, mode, style, messageReference)
    }

    private fun splitPlain(text: String, offset: Int, length: Int): Pair<String, String> {
        checkRange(text, offset, length)
        // The v1 builder adds a separator between the reply and its quote in either placement.
        val quoted = when {
            offset == 0 && text.startsWith("\r\n\r\n", length) -> text.substring(length + 4)
            offset >= 2 && offset + length == text.length && text.startsWith("\r\n", offset - 2) ->
                text.substring(0, offset - 2)
            else -> text.substring(0, offset) + text.substring(offset + length)
        }
        return text.substring(offset, offset + length) to quoted
    }

    private fun preserveAttachments(message: MimeMessage, original: Message?, format: MailBodyFormat) {
        if (original == null) return
        val parts = attachmentParts(original).map { it as? BodyPart ?: fail("requires_editor") }
        if (parts.isEmpty()) return
        val inline = if (format == MailBodyFormat.HTML) parts.filter { !it.contentId.isNullOrBlank() } else emptyList()
        if (inline.isNotEmpty()) {
            val alternative = message.body as? Multipart ?: fail("compose_failed")
            val replacement = MimeMultipart("multipart/alternative", boundary())
            var inserted = false
            alternative.bodyParts.forEach { part ->
                if (part.isMimeType("text/html")) {
                    val related = MimeMultipart("multipart/related", boundary())
                    related.addBodyPart(part)
                    inline.forEach(related::addBodyPart)
                    replacement.addBodyPart(MimeBodyPart.create(related))
                    inserted = true
                } else replacement.addBodyPart(part)
            }
            if (!inserted) fail("compose_failed")
            MimeMessageHelper.setBody(message, replacement)
        }
        val regular = parts.filterNot { it in inline }
        if (regular.isNotEmpty()) {
            val mixed = MimeMultipart("multipart/mixed", boundary())
            val body = message.body ?: fail("draft_body_missing")
            mixed.addBodyPart(
                if (body is Multipart) MimeBodyPart.create(body) else MimeBodyPart.create(body, "text/plain"),
            )
            regular.forEach(mixed::addBodyPart)
            MimeMessageHelper.setBody(message, mixed)
        }
    }

    private fun requireEditable(message: Message) {
        if (message.isSet(Flag.X_DRAFT_OPENPGP_INLINE)) fail("requires_interactive_crypto")
        if (!message.isSet(Flag.X_DOWNLOADED_FULL) || MessageExtractor.hasMissingParts(message)) {
            fail("draft_not_fully_downloaded")
        }
        walk(message)
        val protectedParts = ArrayDeque<Part>()
        protectedParts.add(message)
        while (protectedParts.isNotEmpty()) {
            val part = protectedParts.removeLast()
            // An opaque encrypted/signed attachment is data, not a request to decrypt/re-sign it.
            if (part !== message && MimeUtility.getHeaderParameter(part.disposition, null).equals("attachment", true)) {
                continue
            }
            if (part.mimeType?.lowercase(Locale.ROOT) in PROTECTED_TYPES) fail("requires_interactive_crypto")
            when (val body = part.body) {
                is Multipart -> body.bodyParts.forEach(protectedParts::addLast)
                is Message -> protectedParts.addLast(body)
            }
        }
        val text = firstTextPart(message, "text/plain")?.let(::decodedText)?.trimStart()
        if (text?.startsWith("-----BEGIN PGP MESSAGE-----") == true ||
            text?.startsWith("-----BEGIN PGP SIGNED MESSAGE-----") == true
        ) fail("requires_interactive_crypto")
    }

    private fun requireDraftCryptoAllowed(account: LegacyAccount) {
        if (account.isOpenPgpEncryptAllDrafts) fail("requires_interactive_crypto")
    }

    private class ThawedDraft(
        val identityIndex: Int,
        val identity: Identity,
        val text: String,
        val format: MailBodyFormat,
        val quotedText: String,
        val quotedHtml: InsertableHtmlContent?,
        val quotedMode: QuotedTextMode,
        val quoteStyle: QuoteStyle,
        val messageReference: MessageReference? = null,
    )

    private fun attachmentParts(message: Message): List<Part> {
        walk(message)
        return mutableListOf<Part>().also { MessageExtractor.findViewablesAndAttachments(message, null, it) }
    }

    private fun attachmentName(part: Part): String? =
        MimeUtility.getHeaderParameter(part.disposition, "filename")
            ?: MimeUtility.getHeaderParameter(part.contentType, "name")

    private fun attachmentSize(part: Part): Long? = when (part) {
        is LocalPart -> part.size.takeIf { it >= 0 }
        else -> MimeUtility.getHeaderParameter(part.disposition, "size")?.toLongOrNull()?.takeIf { it >= 0 }
    }

    private fun firstTextPart(message: Message, mimeType: String): Part? {
        val textual = MessageExtractor.getTextParts(message)
        return walk(message).firstOrNull { it in textual && it.isMimeType(mimeType) }
    }

    private fun decodedText(part: Part): String {
        if (part.body == null) fail("body_not_downloaded")
        // Check before the existing decoder to distinguish a too-large body from truncated text.
        if (part.body !is TextBody) {
            val stream = MimeUtility.decodeBody(part.body)
            try {
                val buffer = ByteArray(8192)
                var count = 0L
                while (true) {
                    val read = stream.read(buffer)
                    if (read == -1) break
                    count += read
                    if (count > MAX_BODY_BYTES.toLong() * 4) fail("body_too_large")
                }
            } finally { MimeUtility.closeInputStreamWithoutDeletingTemporaryFiles(stream) }
        }
        val text = MessageExtractor.getTextFromPart(part) ?: fail("body_decode_failed")
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) fail("body_too_large")
        return text
    }

    private fun decodedDigest(part: Part): Pair<Long, String> {
        val body = part.body ?: fail("attachment_not_downloaded")
        val digest = MessageDigest.getInstance("SHA-256")
        var length = 0L
        val stream = MimeUtility.decodeBody(body)
        try {
            val buffer = ByteArray(8192)
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                length += read
                if (length > MAX_MIME_BYTES) fail("message_too_large")
                digest.update(buffer, 0, read)
            }
        } finally { MimeUtility.closeInputStreamWithoutDeletingTemporaryFiles(stream) }
        return length to digest.digest().hex()
    }

    private fun semanticHeaders(part: Part, root: Boolean): List<Pair<String, String>> {
        val bytes = LimitedBytes(MAX_HEADER_BYTES).also(part::writeHeaderTo).toByteArray()
        val fields = mutableListOf<StringBuilder>()
        bytes.toString(Charsets.UTF_8).lineSequence().forEach { line ->
            if (line.isEmpty()) return@forEach
            if (line.first() == ' ' || line.first() == '\t') {
                if (fields.isEmpty()) fail("invalid_message_headers")
                fields.last().append(' ').append(line.trimStart())
            } else fields.add(StringBuilder(line))
        }
        return fields.mapNotNull { field ->
            val delimiter = field.indexOf(":")
            if (delimiter <= 0) fail("invalid_message_headers")
            val name = field.substring(0, delimiter).lowercase(Locale.ROOT)
            if (name == "content-transfer-encoding" || root && name in VOLATILE_HEADERS) return@mapNotNull null
            val raw = field.substring(delimiter + 1).trim()
            val value = if (name == "content-type") {
                val type = MimeParameterDecoder.decode(raw)
                buildString {
                    val mime = type.value.lowercase(Locale.ROOT)
                    append(mime.length).append(':').append(mime)
                    val parameters = type.parameters.entries
                        .filterNot { part.body is Multipart && it.key.equals("boundary", ignoreCase = true) }
                        .sortedBy { it.key.lowercase(Locale.ROOT) }
                    append(parameters.size).append(':')
                    parameters.forEach {
                        val key = it.key.lowercase(Locale.ROOT)
                        append(key.length).append(':').append(key)
                        append(it.value.length).append(':').append(it.value)
                    }
                }
            } else raw
            name to value
        }
    }

    private fun walk(root: Part): List<Part> {
        val result = mutableListOf<Part>()
        val pending = ArrayDeque<Pair<Part, Int>>()
        pending.addLast(root to 0)
        while (pending.isNotEmpty()) {
            val (part, depth) = pending.removeLast()
            if (depth > MAX_DEPTH || result.size >= MAX_PARTS) fail("message_structure_too_large")
            result.add(part)
            when (val body = part.body) {
                is Multipart -> body.bodyParts.asReversed().forEach { pending.addLast(it to depth + 1) }
                is Message -> pending.addLast(body to depth + 1)
            }
        }
        return result
    }

    private fun addresses(values: List<MailAddress>): List<Address> {
        if (values.size > MAX_RECIPIENTS) fail("too_many_recipients")
        return values.map {
            validateMailbox(it.email)
            it.name?.let(::validateHeader)
            Address(it.email, it.name, false)
        }
    }

    private fun Array<out Address>.validated(): List<Address> {
        if (size > MAX_RECIPIENTS) fail("too_many_recipients")
        return map { value ->
            validateMailbox(value.address)
            value.personal?.let(::validateHeader)
            Address(value.address, value.personal, false)
        }
    }

    private fun parseAddressList(value: String): Array<Address> {
        validateHeader(value)
        val parsed = try {
            org.apache.james.mime4j.field.address.DefaultAddressParser.DEFAULT.parseAddressList(value).flatten()
        } catch (_: Exception) { fail("invalid_address") }
        if (parsed.size > MAX_RECIPIENTS) fail("too_many_recipients")
        return parsed.map { Address(it.address, it.name, false) }.toTypedArray()
    }

    private fun withAlwaysBcc(existing: List<Address>, account: LegacyAccount): List<Address> {
        val additions = account.alwaysBcc?.takeIf { it.isNotBlank() }?.let(::parseAddressList).orEmpty()
        val result = existing.toMutableList()
        additions.forEach { candidate ->
            if (result.none { sameMailbox(it.address, candidate.address) }) result.add(candidate)
        }
        if (result.size > MAX_RECIPIENTS) fail("too_many_recipients")
        return result
    }

    private fun validateMailbox(value: String) {
        validateHeader(value)
        if (value.length !in 3..320) fail("invalid_address")
        val mailbox = try {
            org.apache.james.mime4j.field.address.DefaultAddressParser.DEFAULT.parseMailbox(value)
        } catch (_: Exception) { fail("invalid_address") }
        if (mailbox.address != value || mailbox.domain.isNullOrBlank()) fail("invalid_address")
    }

    private fun validateHeader(value: String) {
        if (value.length > MAX_HEADER_BYTES || value.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            fail("invalid_header")
        }
    }

    private fun safeHeader(value: String): String = MimeUtility.unfold(value).also(::validateHeader)
    private fun sameMailbox(first: String?, second: String?): Boolean =
        first != null && second != null && first.equals(second, ignoreCase = true)
    private fun mailAddress(value: Address) = MailAddress(value.address, value.personal)
    private fun requireDraftSize(value: String) {
        if (value.toByteArray(Charsets.UTF_8).size > MAX_DRAFT_BYTES) fail("draft_too_large")
    }
    private fun checkRange(value: String, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > value.length || length > value.length - offset) fail("invalid_draft_metadata")
    }
    private fun boundary(): String = BoundaryGenerator.getInstance().generateBoundary()
    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private fun DataOutputStream.framed(value: String) = framed(value.toByteArray(Charsets.UTF_8))
    private fun DataOutputStream.framed(value: ByteArray) { writeInt(value.size); write(value) }
    private fun fail(code: String): Nothing = throw MailBackendException(code)

    private class LimitedBytes(private val limit: Int) : OutputStream() {
        private val bytes = ByteArrayOutputStream(minOf(limit, 8192))
        override fun write(value: Int) {
            if (bytes.size() >= limit) throw MailBackendException("message_too_large")
            bytes.write(value)
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (length < 0 || length > limit - bytes.size()) throw MailBackendException("message_too_large")
            bytes.write(buffer, offset, length)
        }
        fun toByteArray(): ByteArray = bytes.toByteArray()
    }

    companion object {
        const val MAX_MIME_BYTES = 32 * 1024 * 1024
        private const val MAX_BODY_BYTES = 4 * 1024 * 1024
        private const val MAX_DRAFT_BYTES = 256 * 1024
        private const val MAX_CHUNK_BYTES = 8 * 1024
        private const val MAX_HEADER_BYTES = 64 * 1024
        private const val MAX_RECIPIENTS = 200
        private const val MAX_DEPTH = 32
        private const val MAX_PARTS = 1024
        // Wire-compatible keys shared with ImapStoreSettings; avoid an IMAP module dependency.
        private val CLIENT_IDENTITY_KEYS = listOf(
            "clientIdPresetKey", "clientIdCustomName", "clientIdCustomVersion",
            "clientIdOauthClientId", "clientIdOauthRedirectUri",
        )
        private const val MAX_DATABASE_ATTACHMENT_BYTES = 16 * 1024L
        private val ATTACHMENT_ENCODINGS = setOf("7bit", "8bit", "binary", "base64", "quoted-printable")
        private val VOLATILE_HEADERS = setOf("date", "message-id")
        private val RECEIPT_HEADERS = setOf("Disposition-Notification-To", "X-Confirm-Reading-To", "Return-Receipt-To")
        private val PROTECTED_TYPES = setOf(
            "multipart/encrypted", "multipart/signed", "application/pkcs7-mime",
            "application/x-pkcs7-mime", "application/pgp",
        )
    }
}

internal class EditedDraftAttachment(val payload: ByteArray, val changedAttachment: MailAttachment)

class MimePreview(
    val from: MailAddress?,
    val to: List<MailAddress>,
    val cc: List<MailAddress>,
    val bcc: List<MailAddress>,
    val subject: String,
    val body: String,
    val attachments: List<MailAttachment>,
)

class MimeInspection(val preview: MimePreview, val semanticDigest: String)

class DecodedDraft(
    val identityIndex: Int,
    val subject: String,
    val to: List<MailAddress>,
    val cc: List<MailAddress>,
    val bcc: List<MailAddress>,
    val body: String,
    val format: MailBodyFormat,
    val attachments: List<MailAttachment>,
)
