package app.smallthings.email.feature.mcp.backend

import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.privacy.PrivacySettings
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.Multipart
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.mailstore.FileBackedBody
import app.smallthings.email.legacy.message.IdentityField
import app.smallthings.email.legacy.message.IdentityHeaderParser
import app.smallthings.email.legacy.message.mcpBuilderFixture
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

@Config(sdk = [28])
@LooperMode(LooperMode.Mode.LEGACY)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class MailMimeCodecTest : RobolectricTest() {
    private val settings = MutableSettings()
    private val resources = Mockito.mock(CoreResourceProvider::class.java)
    private var beforeBuilder: () -> Unit = {}
    private val codec = MailMimeCodec(
        builderFactory = { beforeBuilder(); mcpBuilderFixture(settings, resources) },
        textQuoteCreator = {
            app.smallthings.email.legacy.message.quote.ComposeQuote(
                app.smallthings.email.legacy.message.quote.QuoteDateFormatter(), resources,
            )
        },
        now = { Date(1_000_000) }, userAgent = { candidate ->
            candidate.incomingServerSettings.extra["clientIdCustomName"] ?: "Email test"
        })
    private val account = account()

    @Before fun setup() {
        Log.logger = TestLogger()
        Dispatchers.setMain(Dispatchers.Unconfined)
        Mockito.`when`(resources.userAgent()).thenReturn("Email test")
    }
    @After fun cleanup() {
        Dispatchers.resetMain()
        Log.logger = TestLogger()
    }

    @Test fun `HTML replies with cached CID resources require the editor`() {
        val source = full(listOf(
            "From: sender@example.org", "To: recipient@example.org", "Subject: Diagram",
            "MIME-Version: 1.0", "Content-Type: multipart/related; boundary=resource", "",
            "--resource", "Content-Type: text/html; charset=utf-8", "", """<img src="cid:figure@example.org">""",
            "--resource", "Content-Type: image/png", "Content-ID: <figure@example.org>",
            "Content-Disposition: inline", "Content-Transfer-Encoding: base64", "", "YWJj", "--resource--", "",
        ).joinToString("\r\n").toByteArray()).apply { uid = "synthetic-source" }
        beforeBuilder = { error("must reject before creating a lossy draft") }
        val owner = account.copy(messageFormat = app.smallthings.email.core.android.account.MessageFormat.HTML)
        for (mode in listOf(MailComposeMode.REPLY, MailComposeMode.REPLY_ALL)) {
            val command = MailMutation.CreateFromMessage(MailKey(owner.id.toString(), 1, 2), "v", mode, "reply")
            val error = assertThrows(MailBackendException::class.java) {
                build { codec.buildFromMessage(owner, command, source, codec.configurationVersion(owner)) }
            }
            assertEquals("inline_quote_requires_editor", error.code)
        }
    }

    @Test fun `quote strips both alternatives and keeps both source signatures for forwarding`() {
        val source = quoteFixture("alternative")
        val (plain, html) = codec.quoteBodies(source, stripSignature = true)
        assertTrue(plain.contains("Plain body"))
        assertTrue(requireNotNull(html).contains("HTML body"))
        assertFalse(plain.contains("Plain signature"))
        assertFalse(requireNotNull(html).contains("HTML signature"))
        val (forwardPlain, forwardHtml) = codec.quoteBodies(source, stripSignature = false)
        assertTrue(forwardPlain.contains("Plain signature"))
        assertTrue(requireNotNull(forwardHtml).contains("HTML signature"))
    }

    @Test fun `independent mixed inline bodies require the editor`() {
        val error = assertThrows(MailBackendException::class.java) {
            codec.quoteBodies(quoteFixture("mixed"), stripSignature = false)
        }
        assertEquals("multipart_quote_requires_editor", error.code)
    }

    private fun quoteFixture(type: String) = full(listOf(
        "MIME-Version: 1.0", "Content-Type: multipart/$type; boundary=q", "",
        "--q", "Content-Type: text/plain; charset=utf-8", "", "Plain body", "-- ", "Plain signature",
        "--q", "Content-Type: text/html; charset=utf-8", "", "HTML body<br>-- <br>HTML signature",
        "--q--", "",
    ).joinToString("\r\n").toByteArray())

    @Test fun `reply all and forward derive distinct thread chains recipients and attachments`() {
        val owner = account.copy(messageFormat = app.smallthings.email.core.android.account.MessageFormat.TEXT)
        val original = full(fixture()).apply {
            uid = "synthetic-uid"
            setHeader("References", "<older@example.org>")
            setHeader("Cc", "another@example.org")
            setHeader("Disposition-Notification-To", "sender@example.org")
        }
        fun draft(mode: MailComposeMode): MimeMessage {
            val mutation = MailMutation.CreateFromMessage(MailKey(account.id.toString(), 1, 2), "v", mode, "hello")
            return full(build { codec.buildFromMessage(owner, mutation, original, codec.configurationVersion(owner)) })
        }
        val reply = draft(MailComposeMode.REPLY_ALL)
        assertEquals("Re: Subject", reply.subject)
        assertEquals("<one@example.org>", reply.getHeader("In-Reply-To").single())
        assertTrue(reply.references.joinToString("").contains("<older@example.org>"))
        assertEquals(listOf("another@example.org"), codec.readDraft(account, reply).cc.map { it.email })
        assertEquals(listOf("audit@example.org"), codec.readDraft(account, reply).bcc.map { it.email })
        assertTrue(reply.getHeader("Disposition-Notification-To").isEmpty())
        assertTrue(codec.attachments(reply).isEmpty())
        assertTrue(codec.readDraft(account, draft(MailComposeMode.REPLY)).cc.isEmpty())
        val forward = draft(MailComposeMode.FORWARD)
        assertEquals("Fwd: Subject", forward.subject)
        assertEquals("<one@example.org>", forward.references.joinToString("").trim())
        assertTrue(codec.readDraft(account, forward).to.isEmpty())
        assertTrue(forward.getHeader("Disposition-Notification-To").isEmpty())
        assertEquals("data.bin", codec.attachments(forward).single().name)
    }

    @Test fun `fingerprint ignores generated fields but binds envelope body and attachments`() {
        val first = fixture()
        assertEquals(codec.finalSemanticDigest(first), codec.finalSemanticDigest(
            fixture(boundary = "different", date = "Tue, 02 Jan 2024 12:00:00 +0000", id = "two")))
        listOf(fixture(bcc = "other@example.org"), fixture(body = "Changed text"),
            fixture(attachment = "YWJk"), fixture(filename = "different.bin"),
            fixture().toString(Charsets.UTF_8).replace("From: Sender", "From: Other").toByteArray(),
        ).forEach { assertNotEquals(codec.finalSemanticDigest(first), codec.finalSemanticDigest(it)) }
    }

    @Test fun `preview uses decoded attachment bytes and actual separate bcc`() {
        val value = codec.inspect(fixture()).preview
        assertEquals("sender@example.org", value.from!!.email)
        assertEquals(listOf("hidden@example.org"), value.bcc.map { it.email })
        assertEquals("Body text", value.body)
        assertEquals("data.bin", value.attachments.single().name)
        assertEquals(3L, value.attachments.single().size)
        assertEquals(sha256("abc"), value.attachments.single().sha256)
        assertEquals(codec.finalSemanticDigest(fixture()), codec.finalSemanticDigest(codec.snapshot(codec.parse(fixture()))))
    }

    @Test fun `compose append and send uses actual builder and adds signature once`() {
        val draft = full(build { codec.buildDraft(account, command("Hello"), null) })
        assertEquals("Hello", codec.readDraft(account, draft).body)
        assertFalse(codec.readBody(draft).second.contains("Signature marker"))
        val appended = full(build { codec.buildDraft(account, command(" world", mode = MailBodyMode.APPEND), draft) })
        assertEquals("Hello world", codec.readDraft(account, appended).body)
        val sent = build { codec.buildSendDraft(account, appended) }
        val preview = codec.inspect(sent).preview
        assertEquals(listOf("audit@example.org"), preview.bcc.map { it.email })
        assertEquals(1, Regex("Signature marker").findAll(preview.body).count())
        assertTrue(preview.body.startsWith("Hello world"))
        assertTrue(codec.parse(sent).getHeader(LegacyMail.IDENTITY_HEADER).isEmpty())
    }

    @Test fun `binary attachment pages retain full digest and exact byte offsets`() {
        val message = full(fixture())
        val first = codec.attachmentBytes(message, index = 0, offset = 0, limit = 2)
        val last = codec.attachmentBytes(message, index = 0, offset = 2, limit = 2)
        assertArrayEquals("ab".toByteArray(), first.bytes)
        assertArrayEquals("c".toByteArray(), last.bytes)
        assertEquals(2, first.nextOffset)
        assertNull(last.nextOffset)
        assertEquals(sha256("abc"), first.attachment.sha256)
        assertEquals(first.attachment, last.attachment)
        val eof = codec.attachmentBytes(message, index = 0, offset = 3, limit = 2)
        assertArrayEquals(byteArrayOf(), eof.bytes)
        assertNull(eof.nextOffset)
        assertEquals("invalid_attachment_offset", assertThrows(MailBackendException::class.java) {
            codec.attachmentBytes(message, index = 0, offset = 4, limit = 2)
        }.code)
    }

    @Test fun `cancelled disk decode closes its input and never publishes a partial snapshot`() {
        val payload = ByteArray(9000) { it.toByte() }
        val file = Files.createTempFile("mcp-cancelled-attachment", ".bin")
        try {
            Files.write(file, payload)
            val message = full(fixture())
            val part = (message.body as Multipart).getBodyPart(1)
            val job = Job()
            var opened = 0
            var closed = 0
            var bytesRead = 0
            part.body = object : FileBackedBody(file.toFile(), "binary") {
                override fun getInputStream(): java.io.InputStream {
                    opened++
                    return object : java.io.FilterInputStream(super.getInputStream()) {
                        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                            val count = super.read(bytes, offset, length)
                            if (count > 0) bytesRead += count
                            job.cancel()
                            return count
                        }

                        override fun close() {
                            super.close()
                            closed++
                        }
                    }
                }
            }
            val locator = AttachmentSnapshotLocator(MailKey("owner", 1, 2), "a".repeat(64), 0)
            assertThrows(CancellationException::class.java) {
                codec.attachmentBytes(message, 0, 0, 4096, locator) { job.ensureActive() }
            }
            assertEquals(1, opened)
            assertEquals(1, closed)
            assertTrue("Cancelled decode consumed $bytesRead of ${payload.size} bytes", bytesRead in 1 until payload.size)
            val retry = codec.attachmentBytes(message, 0, 0, 4096, locator)
            assertEquals(2, opened)
            assertEquals(2, closed)
            assertArrayEquals(payload.copyOfRange(0, 4096), retry.bytes)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test fun `cached disk attachment decodes once across pages and invalidates on source replacement`() {
        val original = ByteArray(9000) { it.toByte() }
        val replacement = ByteArray(original.size) { (it + 1).toByte() }
        val file = Files.createTempFile("mcp-synthetic-attachment", ".bin")
        val staged = Files.createTempFile("mcp-synthetic-replacement", ".bin")
        try {
            Files.write(file, Base64.getEncoder().encode(original))
            val message = full(fixture())
            val part = (message.body as Multipart).getBodyPart(1)
            var streamOpens = 0
            part.body = object : FileBackedBody(file.toFile(), "base64") {
                override fun getInputStream(): java.io.InputStream {
                    streamOpens++
                    return super.getInputStream()
                }
            }
            val locator = AttachmentSnapshotLocator(MailKey("owner", 1, 2), "a".repeat(64), 0)
            val first = codec.attachmentBytes(message, 0, 0, 4096, locator)
            val second = codec.attachmentBytes(message, 0, 4096, 4096, locator)
            val last = codec.attachmentBytes(message, 0, 8192, 4096, locator)
            assertArrayEquals(original, first.bytes + second.bytes + last.bytes)
            assertEquals(first.attachment.sha256, last.attachment.sha256)
            assertEquals(1, streamOpens)

            // Native storage replaces the numeric part file atomically. The size and message version can stay the same.
            Files.write(staged, Base64.getEncoder().encode(replacement))
            Files.move(staged, file, StandardCopyOption.REPLACE_EXISTING)
            val reread = codec.attachmentBytes(message, 0, 0, 4096, locator)
            assertEquals(2, streamOpens)
            assertNotEquals(first.attachment.sha256, reread.attachment.sha256)
            assertArrayEquals(replacement.copyOfRange(0, 4096), reread.bytes)

            Files.delete(file)
            assertEquals("attachment_not_downloaded", assertThrows(MailBackendException::class.java) {
                codec.attachmentBytes(message, 0, 4096, 4096, locator)
            }.code)
            assertEquals(2, streamOpens)
        } finally {
            Files.deleteIfExists(staged)
            Files.deleteIfExists(file)
        }
    }

    @Test fun `add and remove attachments preserve native draft authoring and unrelated files`() {
        val original = full(build { codec.buildDraft(account, command("Draft & body", MailBodyFormat.HTML), null) })
        val authoring = codec.readDraft(account, original)
        val first = codec.editDraftAttachment(account, original,
            MailAttachmentEdit.Add("Synthetic 📎.bin", "application/octet-stream", byteArrayOf(0, 1, -1)))
        val second = codec.editDraftAttachment(account, full(first.payload),
            MailAttachmentEdit.Add("Keep.bin", "application/octet-stream", byteArrayOf(23)))
        val both = full(second.payload)
        val content = codec.readDraft(account, both)
        assertEquals(authoring.body, content.body)
        assertEquals(authoring.format, content.format)
        assertEquals(authoring.to, content.to)
        assertEquals(authoring.bcc, content.bcc)
        assertEquals(authoring.identityIndex, content.identityIndex)
        assertEquals(listOf("Synthetic 📎.bin", "Keep.bin"), content.attachments.map { it.name })
        assertArrayEquals(byteArrayOf(0, 1, -1), codec.attachmentBytes(both, 0, 0, 3).bytes)
        val removed = codec.editDraftAttachment(account, both, MailAttachmentEdit.Remove(0))
        assertEquals(first.changedAttachment, removed.changedAttachment)
        val updated = full(removed.payload)
        assertEquals(authoring.body, codec.readDraft(account, updated).body)
        assertEquals(listOf("Keep.bin"), codec.attachments(updated).map { it.name })
        assertEquals(listOf("Keep.bin"), codec.preview(build { codec.buildSendDraft(account, updated) }).attachments.map { it.name })
    }

    @Test fun `attachment content survives draft editing and final send`() {
        val original = full(fixture())
        val edited = full(build { codec.buildDraft(account, command("New body"), original) })
        assertEquals("New body", codec.readDraft(account, edited).body)
        val preview = codec.inspect(build { codec.buildSendDraft(account, edited) }).preview
        assertEquals(sha256("abc"), preview.attachments.single().sha256)
        assertEquals("data.bin", preview.attachments.single().name)
    }

    @Test fun `a saved receipt request survives MIME draft editing and sending`() {
        val original = full(fixture()).apply { setHeader("return-receipt-to", "old@example.org") }
        val edited = full(build { codec.buildDraft(account, command("New body"), original) })
        val outgoing = full(build { codec.buildSendDraft(account, edited) })
        for (message in listOf(edited, outgoing)) {
            val from = message.from.single().address
            for (name in listOf("Disposition-Notification-To", "X-Confirm-Reading-To", "Return-Receipt-To")) {
                val request = message.getHeader(name).single()
                assertEquals(name, from, Address.parse(request).single().address)
            }
        }
    }

    @Test fun `html draft exposes authored plain body and preserves output format`() {
        val draft = full(build { codec.buildDraft(account, command("A & B", MailBodyFormat.HTML), null) })
        val decoded = codec.readDraft(account, draft)
        assertEquals("A & B", decoded.body.trimEnd())
        assertEquals(MailBodyFormat.HTML, decoded.format)
        val preview = codec.inspect(build { codec.buildSendDraft(account, draft) }).preview
        assertTrue(preview.body.contains("A & B"))
        assertEquals(1, Regex("Signature marker").findAll(preview.body).count())
    }

    @Test fun `strict thaw rejects out-of-range HTML rather than recovering it as a quote`() {
        val draft = full(build { codec.buildDraft(account, command("A & B", MailBodyFormat.HTML), null) })
        for (offset in listOf("100000", "2147483647", "-1", "bad")) {
            draft.setHeader(LegacyMail.IDENTITY_HEADER, "!f=HTML&q=HIDE&qs=PREFIX&o=$offset&l=1")
            expectCode("invalid_draft_metadata") { codec.readDraft(account, draft) }
        }

        val parts = arrayOf("unchanged", "unchanged")
        assertEquals(-1, IdentityHeaderParser.restoreExact("abc", true, 3, 1, parts))
        assertEquals(listOf("unchanged", "unchanged"), parts.toList())
        assertEquals(0, IdentityHeaderParser.restore("abc", true, "3", "1", parts))
        assertEquals(listOf("", "abc"), parts.toList())
    }

    @Test fun `exact draft ranges count UTF16 and the secondary part only returns the quote`() {
        val parts = arrayOf("", "")
        assertEquals(1, IdentityHeaderParser.restoreExact("a💌b", false, 1, 2, parts))
        assertEquals(listOf("💌", "ab"), parts.toList())
        val quote = arrayOf("")
        assertEquals(0, IdentityHeaderParser.restoreExact("💌\r\n\r\ntop", false, 0, 2, quote))
        assertEquals("top", quote.single())
        assertEquals(8, IdentityHeaderParser.restoreExact("bottom\r\n💌", false, 8, 2, quote))
        assertEquals("bottom", quote.single())
        assertEquals(-1, IdentityHeaderParser.restoreExact("short", false, 0, 6, quote))
        assertEquals("bottom", quote.single())
    }

    @Test fun `strict body receipt stages no text on bad alternative metadata or footer`() {
        val parts = arrayOf<String?>("old editor", "old quote", "old alternative")
        val anchors = intArrayOf(7, 8)
        fun stage(
            format: String?, plain: String?, html: String?, footer: Int = -1, alternative: Int = -1, marked: Boolean = true,
        ) = IdentityHeaderParser.stageStrictV1(marked, true, format, plain, html, 0, 1, footer, alternative, -1, parts, anchors)

        assertEquals(-2, stage(null, "plain", "html"))
        assertEquals(-3, stage("HTML", "plain", null))
        assertEquals(-1, stage("HTML", null, "ab", footer = -2))
        assertEquals(-1, stage("HTML", null, "a", footer = -2, alternative = -2))
        assertEquals(listOf("old editor", "old quote", "old alternative"), parts.toList())
        assertEquals(listOf(7, 8), anchors.toList())

        assertEquals(0, stage(null, "", "<p>other</p>", marked = false))
        assertEquals(listOf("", null, null), parts.toList())
        assertEquals(1, stage("TEXT", "ab", "ignored", footer = -2, alternative = -2))
        assertEquals(listOf("a", "b", null), parts.toList())
        assertEquals(2, stage("HTML", null, "a", footer = -2))
        assertEquals("", parts[1])
        assertEquals(3, stage("HTML", null, "ab", footer = 1))
        assertEquals("b", parts[1])
        assertEquals(listOf(0, 1), anchors.toList())
    }

    @Test fun `old bottom posted HTML and current top posted HTML retain both alternatives through two saves`() {
        val owner = account
        val authored = "Draft & reply"
        // Match the HTML bytes already present in historical saved drafts.
        val fragment = """<div dir="auto">Draft &amp; reply</div>"""
        val plainQuote = "> Original 📎"
        val head = "<!doctype html><html><head><title>📎</title></head><body>"
        val wrapper = "<div class=\"gmail_quote\">Writer:<blockquote class=\"gmail_quote\" style=\"padding-left:1ex\">" +
            "<div class=\"gmail_quote\">Nested original</div><img src=\"cid:opaque@example.org\"></blockquote></div>"
        val tail = "</body></html>"
        val quoted = head + wrapper + tail
        fun text(message: MimeMessage, type: String): String =
            requireNotNull(MessageExtractor.getTextFromPart(MimeUtility.findFirstPartByMimeType(message, type)))

        for (below in listOf(true, false)) {
            val footer = head.length + wrapper.length
            val offset = if (below) footer else head.length
            val html = quoted.substring(0, offset) + fragment + quoted.substring(offset)
            val plain = if (below) "$plainQuote\r\n$authored" else "$authored\r\n\r\n$plainQuote"
            val plainOffset = if (below) plainQuote.length + 2 else 0
            val alt = listOf(
                "Content-Type: multipart/alternative; boundary=alt", "", "--alt",
                "Content-Type: text/plain; charset=utf-8", "Content-Transfer-Encoding: 8bit", "", plain, "--alt",
                "Content-Type: text/html; charset=utf-8", "Content-Transfer-Encoding: 8bit", "", html, "--alt--",
            ).joinToString("\r\n")
            val wire = fixture().toString(Charsets.UTF_8).replace(
                "Content-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\nBody text", alt)
            var draft = full(wire.toByteArray()).apply {
                setHeader(LegacyMail.IDENTITY_HEADER, "!f=HTML&q=SHOW&qs=PREFIX&o=$offset&l=${fragment.length}" +
                    "&fo=$footer&po=$plainOffset&pl=${authored.length}")
            }
            repeat(2) {
                assertEquals(authored, codec.readDraft(owner, draft).body)
                draft = full(build { codec.buildDraft(owner, command("", MailBodyFormat.HTML, MailBodyMode.APPEND, owner), draft) })
                assertEquals(head + fragment + wrapper + tail, text(draft, "text/html"))
                assertEquals("$authored\r\n\r\n$plainQuote", text(draft, "text/plain"))
                val metadata = IdentityHeaderParser.parse(draft.getHeader(LegacyMail.IDENTITY_HEADER).single())
                assertEquals(head.length.toString(), metadata[IdentityField.OFFSET])
                assertEquals(footer.toString(), metadata[IdentityField.FOOTER_OFFSET])
                val attachment = codec.inspect(codec.snapshot(draft)).preview.attachments.single()
                assertEquals("data.bin", attachment.name)
                assertEquals(sha256("abc"), attachment.sha256)
            }
            val final = codec.parse(build { codec.buildSendDraft(owner, draft) })
            val finalHtml = text(final, "text/html")
            assertTrue(finalHtml.contains(head + fragment + "<br><br>" + wrapper))
            assertTrue(text(final, "text/plain").startsWith("$authored\r\n\r\n$plainQuote"))
            assertEquals(1, Regex("Signature marker").findAll(finalHtml).count())
        }
    }

    @Test fun `frozen account privacy survives setting change inside asynchronous builder`() {
        val captured = account.copy(isHideUserAgent = true, isHideTimeZone = true)
        var current = captured
        val expected = codec.configurationVersion(captured)
        beforeBuilder = {
            current = captured.copy(isHideUserAgent = false, isHideTimeZone = false)
            settings.value = settings.value.copy(privacy = PrivacySettings(isHideUserAgent = false))
        }
        val draft = codec.parse(build { codec.buildDraft(captured, command("Body"), null, expected) })
        assertTrue(draft.getHeader("User-Agent").isEmpty())
        assertNotEquals(expected, codec.configurationVersion(current))
    }

    @Test fun `stale account configuration refuses before building`() {
        val expected = codec.configurationVersion(account)
        val changed = account.copy(isHideTimeZone = true)
        beforeBuilder = { fail("Builder must not run") }
        expectCode("configuration_changed") { build { codec.buildDraft(changed, command("Body"), null, expected) } }
    }

    @Test fun `hidden client identity changes still invalidate account configuration`() {
        val hidden = account.copy(isHideUserAgent = true)
        val expected = codec.configurationVersion(hidden)
        listOf("clientIdPresetKey", "clientIdCustomName", "clientIdCustomVersion",
            "clientIdOauthClientId", "clientIdOauthRedirectUri").forEach { key ->
            val changed = hidden.copy(incomingServerSettings = hidden.incomingServerSettings.copy(
                extra = hidden.incomingServerSettings.extra + (key to "changed")))
            assertNotEquals(expected, codec.configurationVersion(changed))
            expectCode("configuration_changed") { build { codec.buildDraft(changed, command("Body"), null, expected) } }
        }
    }

    @Test fun `account privacy ignores unrelated global keyboard and legacy header preferences`() {
        val expected = codec.configurationVersion(account)
        settings.value = settings.value.copy(privacy = PrivacySettings(
            isHideUserAgent = true, isHideTimeZone = true, isIncognitoKeyboardEnabled = true))
        assertEquals(expected, codec.configurationVersion(account))
    }

    @Test fun `opposite account privacy is preserved in draft and final send headers`() {
        val previousZone = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("GMT+05:30"))
        try {
            val visible = account.copy(isHideUserAgent = false, isHideTimeZone = false,
                incomingServerSettings = account.incomingServerSettings.copy(extra = mapOf("clientIdCustomName" to "Mailbox A")))
            val hiddenBase = account()
            val hidden = hiddenBase.copy(isHideUserAgent = true, isHideTimeZone = true,
                incomingServerSettings = hiddenBase.incomingServerSettings.copy(extra = mapOf("clientIdCustomName" to "Mailbox B")))
            val visibleVersion = codec.configurationVersion(visible)
            settings.value = settings.value.copy(privacy = PrivacySettings(isHideUserAgent = true, isHideTimeZone = true))
            val visibleDraft = full(build { codec.buildDraft(visible, command("Visible", owner = visible), null, visibleVersion) })
            val visibleSend = codec.parse(build { codec.buildSendDraft(visible, visibleDraft, visibleVersion) })
            listOf(visibleDraft, visibleSend).forEach { message ->
                assertEquals("Mailbox A", message.getHeader("User-Agent").single())
                assertTrue(message.getHeader("Date").single().trim().endsWith("+0530"))
            }
            settings.value = settings.value.copy(privacy = PrivacySettings(isHideUserAgent = false, isHideTimeZone = false))
            val hiddenDraft = full(build { codec.buildDraft(hidden, command("Hidden", owner = hidden), null) })
            val hiddenSend = codec.parse(build { codec.buildSendDraft(hidden, hiddenDraft) })
            listOf(hiddenDraft, hiddenSend).forEach { message ->
                assertTrue(message.getHeader("User-Agent").isEmpty())
                assertTrue(message.getHeader("Date").single().trim().endsWith("+0000"))
            }
            val changedOtherAccount = hidden.copy(isHideUserAgent = false, isHideTimeZone = false,
                incomingServerSettings = hidden.incomingServerSettings.copy(extra = mapOf("clientIdCustomName" to "Changed B")))
            assertNotEquals(codec.configurationVersion(hidden), codec.configurationVersion(changedOtherAccount))
            assertEquals(visibleVersion, codec.configurationVersion(visible))
        } finally {
            java.util.TimeZone.setDefault(previousZone)
        }
    }

    @Test fun `resolved account identity is frozen before asynchronous builder work`() {
        var resolved = "Original identity"
        val localCodec = MailMimeCodec(builderFactory = {
            resolved = "Changed identity"
            mcpBuilderFixture(settings, resources)
        }, now = { Date(1_000_000) }, userAgent = { resolved })
        val expected = localCodec.configurationVersion(account)
        val result = localCodec.parse(build { localCodec.buildDraft(account, command("Body"), null, expected) })
        assertEquals("Original identity", result.getHeader("User-Agent").single())
        assertNotEquals(expected, localCodec.configurationVersion(account))
    }

    @Test fun `invalid custom account identity omits header without global fallback`() {
        listOf<String?>(null, "").forEach { resolved ->
            val localCodec = MailMimeCodec(builderFactory = { mcpBuilderFixture(settings, resources) }, userAgent = { resolved })
            val result = localCodec.parse(build { localCodec.buildDraft(account, command("Body"), null) })
            assertTrue(result.getHeader("User-Agent").isEmpty())
        }
    }

    @Test fun `partial encrypted and oversized drafts fail without truncation`() {
        expectCode("draft_not_fully_downloaded") { codec.readDraft(account, codec.parse(fixture())) }
        val encrypted = full(fixture().toString(Charsets.UTF_8)
            .replace("multipart/mixed", "multipart/encrypted").toByteArray())
        expectCode("requires_interactive_crypto") { codec.readDraft(account, encrypted) }
        expectCode("draft_chunk_too_large") { build { codec.buildDraft(account, command("x".repeat(8193)), null) } }
    }

    @Test fun `legacy and incomplete metadata never silently expose hidden quotes`() {
        listOf("NQ==:c2lnbmF0dXJl", "!l=5&o=0&q=HIDE").forEach { header ->
            val original = full(fixture()).apply { setHeader(LegacyMail.IDENTITY_HEADER, header) }
            expectCode("unsupported_draft_metadata") { codec.readDraft(account, original) }
            expectCode("unsupported_draft_metadata") { build { codec.buildSendDraft(account, original) } }
        }
    }

    @Test fun `hidden quoted text remains hidden after editing and sending`() {
        val original = full(fixture(body = "Hello\r\n\r\nSecret quote")).apply {
            setHeader(LegacyMail.IDENTITY_HEADER, "!l=5&o=0&f=TEXT&q=HIDE&qs=PREFIX")
        }
        assertEquals("Hello", codec.readDraft(account, original).body)
        expectCode("draft_format_change_requires_editor") {
            build { codec.buildDraft(account, command("Updated", MailBodyFormat.HTML), original) }
        }
        val edited = full(build { codec.buildDraft(account, command("Updated"), original) })
        assertEquals("Updated", codec.readDraft(account, edited).body)
        assertTrue(codec.readBody(edited).second.contains("Secret quote"))
        val sent = codec.inspect(build { codec.buildSendDraft(account, edited) }).preview
        assertTrue(sent.body.startsWith("Updated"))
        assertFalse(sent.body.contains("Secret quote"))
    }

    @Test fun `same account reply reference round trips without dereferencing`() {
        val reference = app.smallthings.email.compat.legacy.message.controller.MessageReference(account.id, 7L, "synthetic-uid")
        val encoded = android.net.Uri.encode(reference.toIdentityString())
        val original = full(fixture(body = "Hello")).apply {
            setHeader(LegacyMail.IDENTITY_HEADER, "!l=5&o=0&f=TEXT&q=NONE&m=$encoded")
        }
        val edited = full(build { codec.buildDraft(account, command("Updated"), original) })
        val metadata = app.smallthings.email.legacy.message.IdentityHeaderParser.parse(
            edited.getHeader(LegacyMail.IDENTITY_HEADER).single())
        assertEquals(reference.toIdentityString(), metadata[app.smallthings.email.legacy.message.IdentityField.ORIGINAL_MESSAGE])
        val other = app.smallthings.email.compat.legacy.message.controller.MessageReference(AccountIdFactory.create(), 7L, "synthetic-uid")
        original.setHeader(LegacyMail.IDENTITY_HEADER, "!l=5&o=0&f=TEXT&q=NONE&m=${android.net.Uri.encode(other.toIdentityString())}")
        expectCode("cross_account_draft_reference") { codec.readDraft(account, original) }
    }

    @Test fun `read of a partial message returns the available text and permits an empty envelope`() {
        val envelope = MimeMessage().apply { setHeader("Content-Type", "text/plain") }
        assertEquals(MailBodyFormat.PLAIN to "", codec.readBody(envelope, cachedPartsOnly = true))
        val partial = MimeMessage().apply {
            app.smallthings.email.legacy.mail.internet.MimeMessageHelper.setBody(this, app.smallthings.email.legacy.mail.internet.TextBody("Cached portion"))
        }
        assertEquals(MailBodyFormat.PLAIN to "Cached portion", codec.readBody(partial, cachedPartsOnly = true))
    }

    @Test fun `multipart body rejects aggregate UTF8 overflow before reading later parts`() {
        val multipart = app.smallthings.email.legacy.mail.internet.MimeMultipart("multipart/mixed", "aggregate")
        // Each part is individually valid at 2 MiB. Together their separator exceeds 4 MiB.
        repeat(2) {
            multipart.addBodyPart(app.smallthings.email.legacy.mail.internet.MimeBodyPart.create(
                app.smallthings.email.legacy.mail.internet.TextBody("é".repeat(1024 * 1024)), "text/plain"))
        }
        val unread = object : app.smallthings.email.legacy.mail.internet.TextBody("unread") {
            override fun getRawText(): String = throw AssertionError("Read past the aggregate body budget")
            override fun getInputStream(): java.io.InputStream = throw AssertionError("Read past the aggregate body budget")
        }
        multipart.addBodyPart(app.smallthings.email.legacy.mail.internet.MimeBodyPart.create(unread, "text/plain"))
        val message = MimeMessage().apply {
            app.smallthings.email.legacy.mail.internet.MimeMessageHelper.setBody(this, multipart)
        }
        expectCode("body_too_large") { codec.readBody(message) }
    }

    private fun <T> build(block: suspend () -> T): T = runBlocking {
        val result = async(start = CoroutineStart.UNDISPATCHED) { block() }
        Robolectric.flushBackgroundThreadScheduler()
        Robolectric.flushForegroundThreadScheduler()
        assertTrue("Builder must complete without external data or network", result.isCompleted)
        result.await()
    }
    private fun full(bytes: ByteArray): MimeMessage = codec.parse(bytes).apply { setFlag(Flag.X_DOWNLOADED_FULL, true) }
    private fun command(body: String, format: MailBodyFormat = MailBodyFormat.PLAIN, mode: MailBodyMode = MailBodyMode.REPLACE, owner: LegacyAccount = account) =
        MailMutation.SaveDraft(accountId = owner.id.toString(), existing = null, expectedVersion = null, identityIndex = 0,
            subject = "Subject", to = listOf(MailAddress("recipient@example.org")), cc = emptyList(), bcc = emptyList(),
            body = body, format = format, bodyMode = mode)

    private fun fixture(boundary: String = "boundary", date: String = "Mon, 01 Jan 2024 12:00:00 +0000", id: String = "one",
        bcc: String = "hidden@example.org", body: String = "Body text", attachment: String = "YWJj", filename: String = "data.bin",
    ): ByteArray = listOf(
        "Date: $date", "Message-ID: <$id@example.org>", "From: Sender <sender@example.org>",
        "To: recipient@example.org", "Bcc: $bcc", "Subject: Subject", "MIME-Version: 1.0",
        "Content-Type: multipart/mixed; boundary=\"$boundary\"", "", "--$boundary",
        "Content-Type: text/plain; charset=utf-8", "Content-Transfer-Encoding: 8bit", "", body,
        "--$boundary", "Content-Type: application/octet-stream; name=\"$filename\"",
        "Content-Disposition: attachment; filename=\"$filename\"; size=999", "Content-ID: <opaque@example.org>",
        "Content-Transfer-Encoding: base64", "", attachment, "--$boundary--", "",
    ).joinToString("\r\n").toByteArray()

    private fun sha256(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private fun expectCode(code: String, block: () -> Unit) {
        try { block(); fail("Expected $code") } catch (error: MailBackendException) { assertEquals(code, error.code) }
    }
    private class MutableSettings : GeneralSettingsManager {
        var value = GeneralSettings(object : PlatformConfigProvider { override val isDebug = false })
        override fun getSettings() = value
        override fun getSettingsFlow() = flowOf(value)
        override fun getConfig() = value
        override fun getConfigFlow() = flowOf(value)
        override fun save(config: GeneralSettings) { value = config }
    }
    private fun account(): LegacyAccount {
        val id = AccountIdFactory.create()
        val server = ServerSettings("imap", "mail.example.org", 993, ConnectionSecurity.SSL_TLS_REQUIRED,
            AuthType.PLAIN, "synthetic", null, null)
        return LegacyAccount(id = id, name = "Synthetic", email = "sender@example.org",
            profile = ProfileDto(id, "Synthetic", -1, AvatarDto(id, AvatarTypeDto.MONOGRAM, "S", null, null)),
            incomingServerSettings = server, outgoingServerSettings = server.copy(type = "smtp", port = 465),
            identities = listOf(Identity(name = "Sender", email = "sender@example.org", signature = "Signature marker", signatureUse = true)),
            alwaysBcc = "audit@example.org")
    }
}
