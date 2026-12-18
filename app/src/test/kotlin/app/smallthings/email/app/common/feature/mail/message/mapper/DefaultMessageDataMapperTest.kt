package app.smallthings.email.app.common.feature.mail.message.mapper

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.BoundaryGenerator
import app.smallthings.email.legacy.mail.internet.AddressHeaderBuilder
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper
import app.smallthings.email.legacy.mail.internet.MimeMultipart
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody
import java.io.File
import java.util.Date
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import app.smallthings.email.app.common.feature.mail.message.domain.model.LegacyMessageSource
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.Message
import app.smallthings.email.feature.mail.message.MessageAddress
import app.smallthings.email.feature.mail.message.MessageAttachment
import app.smallthings.email.feature.mail.message.MessageAttachmentContentId
import app.smallthings.email.feature.mail.message.MessageAttachmentDisplayName
import app.smallthings.email.feature.mail.message.MessageBody
import app.smallthings.email.feature.mail.message.MessageDownloadState
import app.smallthings.email.feature.mail.message.MessageEnvelope
import app.smallthings.email.feature.mail.message.MessageFlag
import app.smallthings.email.feature.mail.message.MessageHeaderId
import app.smallthings.email.feature.mail.message.MessageHeaders
import app.smallthings.email.feature.mail.message.MessageServerId
import app.smallthings.email.feature.mail.message.MimeType
import app.smallthings.email.feature.mail.message.mapper.MessageDataMapper
import org.robolectric.RuntimeEnvironment
import app.smallthings.email.legacy.mail.Message as LegacyMessage

class DefaultMessageDataMapperTest : RobolectricTest() {

    private val testLogger = TestLogger()
    private val context = RuntimeEnvironment.getApplication()
    private val testSubject: MessageDataMapper<LegacyMessage> = DefaultMessageDataMapper(
        logger = testLogger,
        attachmentResolver = AttachmentResolver(testLogger, context),
    )

    @Test
    fun `toDomain should map legacy envelope, headers, flags and body onto the domain message`() = runTest {
        // Arrange
        val dto = buildLegacyMessage()

        // Act
        val result = testSubject.toDomain(dto)

        // Assert
        assertThat(result).isEqualTo(
            buildDomainMessage(
                // A bare legacy message isn't backed by a LocalMessage, so these can't be recovered.
                downloadState = MessageDownloadState.ENVELOPE,
            ).copy(source = LegacyMessageSource(dto)),
        )
    }

    @Test
    fun `toDomain keeps all matching IDs independently in the first field of each kind`() = runTest {
        val dto = buildLegacyMessage()
        dto.setHeader("References", "<root@a> ignored <bad..id@a> <root@a>")
        dto.addHeader("References", "<ignored@a>")
        dto.setHeader("In-Reply-To", "<root@a> <\"two words\"@[literal]> <root@a>")
        dto.addHeader("In-Reply-To", "<ignored@b>")

        val headers = testSubject.toDomain(dto).headers

        assertThat(headers.references?.map { it.value }).isEqualTo(listOf("<root@a>", "<root@a>"))
        assertThat(headers.inReplyTo.map { it.value })
            .isEqualTo(listOf("<root@a>", "<\"two words\"@[literal]>", "<root@a>"))
    }

    @Test
    fun `toDomain should expose decoded bytes for a base64 encoded attachment`() = runTest {
        // Arrange
        val dto = buildLegacyMessage()
        val encodedBody = BinaryMemoryBody("QUJD".toByteArray(Charsets.US_ASCII), "base64")
        val attachment = MimeBodyPart.create(encodedBody, "application/octet-stream")
        attachment.setHeader("Content-Disposition", "attachment; filename=sample.bin")
        val mixed = MimeMultipart.newInstance().apply {
            addBodyPart(MimeBodyPart.create(dto.body))
            addBodyPart(attachment)
        }
        MimeMessageHelper.setBody(dto, mixed)

        // Act
        val result = testSubject.toDomain(dto)
        val mappedAttachment = requireNotNull(result.attachments).single()
        val file = File(requireNotNull(mappedAttachment.internalUri).toString().removePrefix("file:"))

        // Assert
        assertThat(file.readBytes()).isEqualTo("ABC".toByteArray(Charsets.US_ASCII))
        assertThat(mappedAttachment.size).isEqualTo(3L)
    }

    @Test
    fun `toDomain should not include case variant of known header in extra headers`() = runTest {
        // Arrange
        val dto = buildLegacyMessage()
        dto.setHeader("subject", SUBJECT)

        // Act
        val result = testSubject.toDomain(dto)

        // Assert
        assertThat(result.headers.extra).isEqualTo(mapOf(EXTRA_HEADER_NAME to EXTRA_HEADER_VALUE))
    }

    @Test
    fun `toDomain preserves inbound inline names and CIDs without downloading content`() = runTest {
        val dto = buildLegacyMessage()
        val inline = MimeBodyPart.create(null, "image/png; name=logo.png").apply {
            setHeader("Content-Disposition", "inline; filename=logo.png; size=0")
            setHeader("Content-ID", "<logo@example.com>")
        }
        MimeMessageHelper.setBody(dto, MimeMultipart.newInstance().apply {
            addBodyPart(MimeBodyPart.create(dto.body))
            addBodyPart(inline)
        })

        val mapped = requireNotNull(testSubject.toDomain(dto).attachments).single() as MessageAttachment.Inline
        assertThat(mapped.contentId).isEqualTo(MessageAttachmentContentId("logo@example.com"))
        assertThat(mapped.displayName).isEqualTo(MessageAttachmentDisplayName("logo.png"))
        assertThat(mapped.mimeType).isEqualTo(MimeType("image/png"))
        assertThat(mapped.size).isEqualTo(0L)
        assertThat(mapped.internalUri).isNull()
    }

    @Test
    fun `toDomain should not leave multiple cached copies when mapping the same attachment twice`() = runTest {
        // Arrange
        val dto = buildLegacyMessage()
        val attachment = MimeBodyPart.create(
            BinaryMemoryBody("ABC".toByteArray(Charsets.US_ASCII), "8bit"),
            "application/octet-stream",
        )
        attachment.setHeader("Content-Disposition", "attachment; filename=sample.bin")
        MimeMessageHelper.setBody(dto, MimeMultipart.newInstance().apply { addBodyPart(attachment) })
        // Act
        val first = testSubject.toDomain(dto)
        val second = testSubject.toDomain(dto)
        val firstUri = requireNotNull(first.attachments).single().internalUri
        val secondUri = requireNotNull(second.attachments).single().internalUri
        val cached = context.cacheDir.listFiles { f -> f.name.startsWith("attachment") }.orEmpty()

        // Assert
        assertThat(firstUri).isEqualTo(secondUri)
        assertThat(cached.size).isEqualTo(1)
    }

    private fun buildDomainMessage(
        downloadState: MessageDownloadState = MessageDownloadState.FULL,
    ): Message = Message(
        id = null,
        serverId = MessageServerId(SERVER_ID),
        accountId = AccountId,
        folderId = null,
        threadRoot = null,
        receivedAt = ReceivedAt,
        envelope = MessageEnvelope(
            subject = SUBJECT,
            from = listOf(From),
            sender = null,
            replyTo = listOf(ReplyTo),
            to = listOf(To),
            cc = emptyList(),
            bcc = emptyList(),
            sentAt = SentAt,
        ),
        headers = MessageHeaders(
            messageId = MessageId,
            references = References,
            inReplyTo = listOf(InReplyTo),
            // A header with no dedicated field on Message, so it's preserved verbatim.
            extra = mapOf(EXTRA_HEADER_NAME to EXTRA_HEADER_VALUE),
        ),
        body = MessageBody(preview = PLAIN_TEXT, html = HTML, plainText = PLAIN_TEXT),
        downloadState = downloadState,
        flags = setOf(MessageFlag.Read, MessageFlag.Starred),
        attachments = null,
        size = null,
    )

    private fun buildLegacyMessage(): LegacyMessage {
        val message = MimeMessage.create()
        message.setAccountId(AccountId)
        message.uid = SERVER_ID
        message.internalDate = ReceivedAt.toLegacyDate()
        message.setSubject(SUBJECT)
        message.setFrom(From.toLegacyAddress())
        message.replyTo = arrayOf(ReplyTo.toLegacyAddress())
        message.setHeader("To", AddressHeaderBuilder.createHeaderValue(arrayOf(To.toLegacyAddress())))
        message.setSentDate(SentAt.toLegacyDate(), false)
        message.setMessageId(MessageId.value)
        message.setInReplyTo(InReplyTo.value)
        message.setReferences(References.joinToString(" ") { it.value })
        message.setHeader(EXTRA_HEADER_NAME, EXTRA_HEADER_VALUE)
        message.setFlag(Flag.SEEN, true)
        message.setFlag(Flag.FLAGGED, true)

        val body = MimeMultipart(BoundaryGenerator.getInstance().generateBoundary()).apply {
            setSubType("alternative")
            addBodyPart(MimeBodyPart.create(TextBody(PLAIN_TEXT), "text/plain"))
            addBodyPart(MimeBodyPart.create(TextBody(HTML), "text/html"))
        }
        MimeMessageHelper.setBody(message, body)

        return message
    }

    private fun MessageAddress.toLegacyAddress(): Address = Address(value, label, false)

    private fun LocalDateTime.toLegacyDate(): Date =
        Date(toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds())

    private companion object {
        const val SERVER_ID = "100"
        const val SUBJECT = "Test subject"
        const val PLAIN_TEXT = "Hello, this is a test message body."
        const val HTML = "<p>Hello, this is a test message body.</p>"

        const val EXTRA_HEADER_NAME = "X-Original-To"
        const val EXTRA_HEADER_VALUE = "someone@example.com"

        val AccountId = AccountIdFactory.of("11111111-1111-1111-1111-111111111111")
        val ReceivedAt = LocalDateTime(2024, 1, 15, 10, 30, 0)
        val SentAt = LocalDateTime(2024, 1, 15, 10, 25, 0)

        val From = MessageAddress(value = "alice@example.com", label = "Alice")
        val To = MessageAddress(value = "bob@example.com", label = "Bob")
        val ReplyTo = MessageAddress(value = "reply@example.com", label = "Reply")

        val MessageId = MessageHeaderId("<msg1@example.com>")
        val InReplyTo = MessageHeaderId("<parent1@example.com>")
        val References = listOf(MessageHeaderId("<root1@example.com>"), MessageHeaderId("<root2@example.com>"))
    }
}
