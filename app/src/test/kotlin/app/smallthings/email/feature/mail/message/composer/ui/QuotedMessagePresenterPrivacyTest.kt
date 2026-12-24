package app.smallthings.email.legacy.ui.compose

import android.os.Bundle
import androidx.core.os.BundleCompat
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.UiTestCoreResourceProvider
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Message.RecipientType
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.MimeMultipart
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.IdentityField
import app.smallthings.email.legacy.message.MessageBuilder
import app.smallthings.email.legacy.message.QuotedTextMode
import app.smallthings.email.legacy.message.SimpleMessageFormat
import app.smallthings.email.legacy.message.quote.HtmlQuoteCreator
import app.smallthings.email.legacy.message.quote.InsertableHtmlContent
import app.smallthings.email.legacy.message.quote.QuoteDateFormatter
import app.smallthings.email.legacy.message.quote.ComposeQuote
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import app.smallthings.email.legacy.ui.compose.MailComposerForm.QuoteMode
import app.smallthings.email.legacy.ui.compose.ComposerControls.Mode
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.Answers
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config

@Config(sdk = [28])
class QuotedMessagePresenterPrivacyTest : LegacyUiRobolectricTest() {
    private val view = mock<QuotedMessageMvpView>()
    private val composer = mock<MessageCompose>()
    private var quotedText = ""
    private var quotedHtml = ""
    private lateinit var originalLocale: Locale
    private lateinit var originalTimeZone: TimeZone

    @Before
    fun setUp() {
        originalLocale = Locale.getDefault()
        originalTimeZone = TimeZone.getDefault()
        Locale.setDefault(Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("GMT+02:00"))
        val resources = UiTestCoreResourceProvider()
        loadKoinModules(module {
            single<CoreResourceProvider> { resources }
            factory { ComposeQuote(QuoteDateFormatter(), resources) }
        })
        whenever(view.quotedText).thenAnswer { quotedText }
        doAnswer {
            quotedText = it.getArgument(0)
            null
        }.whenever(view).setQuotedText(any())
        doAnswer {
            quotedHtml = it.getArgument<CharSequence>(0).toString()
            null
        }.whenever(view).setQuotedHtml(any(), anyOrNull())
    }

    @After
    fun tearDown() {
        Locale.setDefault(originalLocale)
        TimeZone.setDefault(originalTimeZone)
    }

    @Test
    fun rotationRetainsLegacyQuoteStateAndMissingStateHidesTheQuote() {
        val presenter = QuotedMessagePresenter(composer, view, account(hidden = false))
        for (mode in QuoteMode.values()) {
            presenter.showOrHideQuotedText(mode)
            val saved = Bundle()
            presenter.onSaveInstanceState(saved)
            val legacy = QuotedTextMode.valueOf(mode.name)
            assertEquals(legacy, BundleCompat.getSerializable(saved, "state:quotedTextShown", QuotedTextMode::class.java))
            presenter.onRestoreInstanceState(saved)
            verify(view, times(2)).showOrHideQuotedText(mode, null)
        }
        presenter.showOrHideQuotedText(QuoteMode.SHOW)
        clearInvocations(view)
        presenter.onRestoreInstanceState(Bundle())
        verify(view).showOrHideQuotedText(QuoteMode.NONE, null)
        assertFalse(presenter.includeQuotedText())
    }

    @Test
    fun switchingAccountsReformatsUntouchedPlainQuoteDate() {
        val presenter = QuotedMessagePresenter(composer, view, account(hidden = false))
        presenter.onClickEditQuotedText()
        verify(composer).loadQuotedTextForEdit()
        presenter.initFromReplyToMessage(source(html = false), Mode.REPLY)
        verify(view).showOrHideQuotedText(QuoteMode.SHOW, SimpleMessageFormat.TEXT)
        assertTrue(quotedText.contains("GMT+02:00"))

        presenter.onSwitchAccount(account(hidden = true))

        assertTrue(quotedText.contains("UTC"))
        assertFalse(quotedText.contains("GMT+02:00"))
        assertTrue(quotedText.contains("\r\n>Original body"))
        assertTrue(presenter.includeQuotedText())
    }

    @Test
    fun switchingAccountsReformatsUntouchedHtmlAndPlainAlternatives() {
        val presenter = QuotedMessagePresenter(composer, view, account(hidden = false))
        presenter.initFromReplyToMessage(source(html = true), Mode.REPLY)
        assertTrue(quotedHtml.contains("GMT+02:00"))

        presenter.onSwitchAccount(account(hidden = true))

        assertTrue(quotedHtml.contains("UTC"))
        assertFalse(quotedHtml.contains("GMT+02:00"))
        assertTrue(quotedHtml.contains("Original body"))
        assertTrue(quotedText.contains("UTC"))
    }

    @Test
    fun ordinaryPlainSourceProducesHtmlQuoteAndTextAlternative() {
        val presenter = QuotedMessagePresenter(composer, view, account(hidden = false))
        presenter.initFromReplyToMessage(source(html = false), Mode.REPLY)

        verify(view).showOrHideQuotedText(QuoteMode.SHOW, SimpleMessageFormat.HTML)
        assertTrue(quotedHtml.contains("Original body"))
        assertTrue(quotedText.contains("Original body"))
    }

    @Test
    fun plainReplyStripsTheSourceSignatureAndPlainForwardRetainsIt() {
        val signed = source(html = false, body = "Original body\r\n-- \r\nOriginal signature")
        val reply = QuotedMessagePresenter(composer, view, account(hidden = false))
        reply.onClickEditQuotedText()
        reply.initFromReplyToMessage(signed, Mode.REPLY_ALL)
        assertTrue(quotedText.contains("\r\n>Original body"))
        assertFalse(quotedText.contains("Original signature"))
        assertTrue(reply.includeQuotedText())

        val forward = QuotedMessagePresenter(composer, view, account(hidden = false))
        forward.onClickEditQuotedText()
        forward.processMessageToForward(signed)
        assertTrue(quotedText.endsWith("Original body\r\n-- \r\nOriginal signature"))
        assertTrue(forward.includeQuotedText())
    }

    @Test
    fun switchingAccountsDoesNotOverwriteEditedQuoteText() {
        val presenter = QuotedMessagePresenter(composer, view, account(hidden = false))
        presenter.initFromReplyToMessage(source(html = false), Mode.REPLY)
        quotedText += "\nUser edit"
        val edited = quotedText

        presenter.onSwitchAccount(account(hidden = true))

        assertEquals(edited, quotedText)
    }

    @Test
    fun savedQuotePreservesTheLegacyFieldSchemaAndRawAnchors() {
        val descriptor = java.io.ObjectStreamClass.lookup(InsertableHtmlContent::class.java)
        assertEquals(2397327034L, descriptor.serialVersionUID)
        assertEquals(StringBuilder::class.java, descriptor.getField("quotedContent").type)
        assertEquals(StringBuilder::class.java, descriptor.getField("userContent").type)
        assertEquals("InsertionLocation", descriptor.getField("insertionLocation").type.simpleName)
        val source = "<p>🌙</p>"
        val saved = InsertableHtmlContent(source, 3, 5)
        val bytes = java.io.ByteArrayOutputStream()
        java.io.ObjectOutputStream(bytes).use { it.writeObject(saved) }
        val restored = java.io.ObjectInputStream(bytes.toByteArray().inputStream()).use {
            it.readObject() as InsertableHtmlContent
        }
        assertEquals(source, restored.quotedContent)
        assertEquals(3, restored.headerInsertionPoint)
        assertEquals(5, restored.footerInsertionPoint)
        assertTrue(restored.quotedContent === restored.quotedContent)
    }

    @Test
    fun restoringBottomPostedHtmlReplyKeepsOriginalQuoteAndUsesItsHeader() {
        val source = source(html = true)
        val original = "<p>Original &#x2603;</p><blockquote>Nested thread</blockquote>"
        val historical = HtmlQuoteCreator.quoteOriginalHtmlMessage(source.message, original, QuoteStyle.PREFIX, false)
        val quote = historical.quotedContent
        val top = historical.headerInsertionPoint
        val bottom = historical.footerInsertionPoint
        val authored = "Café & reply"
        // The authored fragment is saved on the historical wire, not synthesized by the restore path.
        val authoredHtml = """<div dir="auto">Café &amp; reply</div>"""
        val historicalBody = quote.substring(0, bottom) + authoredHtml + quote.substring(bottom)
        val part = MimeBodyPart.create(TextBody(historicalBody), "text/html")
        val draft = MessageViewInfo(source.message, false, part, "Draft", false,
            null, null, emptyList(), null, null, null, emptyList(), null)
        val presenter = QuotedMessagePresenter(composer, view, account(false))

        presenter.processDraftMessage(draft, mapOf(
            IdentityField.MESSAGE_FORMAT to "HTML", IdentityField.QUOTE_STYLE to "PREFIX",
            IdentityField.QUOTED_TEXT_MODE to "SHOW", IdentityField.OFFSET to bottom.toString(),
            IdentityField.FOOTER_OFFSET to bottom.toString(), IdentityField.LENGTH to authoredHtml.length.toString(),
            IdentityField.CURSOR_POSITION to "3",
        ))

        verify(view).setMessageContentCharacters(authored)
        verify(view).setMessageContentCursorPosition(3)
        assertEquals(quote, quotedHtml)
        val builder = mock<MessageBuilder>(defaultAnswer = Answers.RETURNS_SELF)
        assertTrue(presenter.builderSetProperties(builder))
        val captured = argumentCaptor<InsertableHtmlContent>()
        verify(builder).setQuotedHtmlContent(captured.capture())
        val restored = captured.firstValue
        assertEquals(bottom, restored.footerInsertionPoint)
        assertEquals(top, restored.headerInsertionPoint)
        assertEquals(quote, restored.quotedContent)
    }

    @Test
    fun unrelatedMarkupWithTheSameFooterDoesNotMoveTheReply() {
        val prefix = "<html><body><div class=\"gmail_quote\">Original</div><!-- "
        val footer = "</blockquote></div>"
        val tail = " --></body></html>"
        val point = prefix.length + footer.length
        val authored = """<div dir="auto">Saved</div>"""
        val part = MimeBodyPart.create(TextBody(prefix + footer + authored + tail), "text/html")
        val draft = MessageViewInfo(mock(), false, part, "Draft", false,
            null, null, emptyList(), null, null, null, emptyList(), null)
        val presenter = QuotedMessagePresenter(composer, view, account(false))
        presenter.processDraftMessage(draft, mapOf(
            IdentityField.MESSAGE_FORMAT to "HTML", IdentityField.QUOTE_STYLE to "PREFIX",
            IdentityField.OFFSET to point.toString(), IdentityField.FOOTER_OFFSET to point.toString(),
            IdentityField.LENGTH to authored.length.toString(),
        ))

        val builder = mock<MessageBuilder>(defaultAnswer = Answers.RETURNS_SELF)
        assertTrue(presenter.builderSetProperties(builder))
        val captured = argumentCaptor<InsertableHtmlContent>()
        verify(builder).setQuotedHtmlContent(captured.capture())
        assertEquals(point, captured.firstValue.headerInsertionPoint)
        assertEquals(prefix + footer + tail, captured.firstValue.quotedContent)
    }

    @Test
    fun blankReplyRetainsItsEntirePlainQuoteInBothDraftPlacements() {
        val plainQuote = "> Original text"
        val html = "<p>Original text</p>"
        for (below in listOf(true, false)) {
            quotedText = ""
            val plain = if (below) "$plainQuote\r\n" else "\r\n\r\n$plainQuote"
            val alternative = MimeMultipart("multipart/alternative", "fixture").apply {
                addBodyPart(MimeBodyPart.create(TextBody(plain), "text/plain"))
                addBodyPart(MimeBodyPart.create(TextBody(html), "text/html"))
            }
            val draft = MessageViewInfo(mock(), false, MimeBodyPart.create(alternative), "Draft", false,
                null, null, emptyList(), null, null, null, emptyList(), null)
            val presenter = QuotedMessagePresenter(composer, view, account(false))
            presenter.processDraftMessage(draft, mapOf(
                IdentityField.MESSAGE_FORMAT to "HTML", IdentityField.LENGTH to "0", IdentityField.OFFSET to "0",
                IdentityField.PLAIN_LENGTH to "0", IdentityField.PLAIN_OFFSET to if (below) plain.length.toString() else "0",
            ))
            assertEquals(plainQuote, quotedText)
            assertEquals(html, quotedHtml)
        }
    }

    @Test
    fun unusableSignedOrOverflowingHtmlRangesFailBeforePublishingAnEmptyReply() {
        val draft = source(html = true)
        for (range in listOf("-1" to "1", "2" to "-1", "2147483647" to "1")) {
            val presenter = QuotedMessagePresenter(composer, view, account(false))
            try {
                presenter.processDraftMessage(draft, mapOf(
                    IdentityField.MESSAGE_FORMAT to "HTML", IdentityField.OFFSET to range.first,
                    IdentityField.LENGTH to range.second,
                ))
                throw AssertionError("Unusable draft range was accepted")
            } catch (_: MessagingException) {
                assertEquals("", quotedHtml)
            }
        }
    }

    @Test
    fun accountPreferenceInsteadOfWireFormatRecoversOnlyAnUnambiguousDraft() {
        val presenter = QuotedMessagePresenter(composer, view, account(false))
        val fields = mapOf(IdentityField.MESSAGE_FORMAT to "AUTO")
        presenter.processDraftMessage(source(false, "Keep this"), fields)
        verify(view).setMessageContentCharacters("Keep this")

        val parts = MimeMultipart("multipart/alternative", "fixture").apply {
            addBodyPart(MimeBodyPart.create(TextBody("plain"), "text/plain"))
            addBodyPart(MimeBodyPart.create(TextBody("<p>html</p>"), "text/html"))
        }
        fun draft(root: app.smallthings.email.legacy.mail.Part) =
            MessageViewInfo(mock(), false, root, "Draft", false,
                null, null, emptyList(), null, null, null, emptyList(), null)
        val rootCid = app.smallthings.email.legacy.mail.internet.MimeMessage().apply {
            setBody(TextBody("hidden"))
            setHeader("Content-Type", "text/plain")
            setHeader("Content-ID", "<id>")
        }
        val childCid = MimeMultipart("multipart/mixed", "fixture").apply {
            addBodyPart(MimeBodyPart.create(TextBody("hidden"), "text/plain").apply {
                setHeader("Content-ID", "><")
            })
        }
        for (invalid in listOf(
            draft(MimeBodyPart.create(parts)), draft(rootCid), draft(MimeBodyPart.create(childCid)), source(false, ""),
            source(false).also { it.rootPart.addHeader("content-type", "text/html") },
            source(false).also { it.rootPart.setHeader("Content-Type", "text/plain; name=attachment") },
            source(false).also { it.rootPart.setHeader("Content-Type", "text/plain; filename*=UTF-8''file") },
            source(false).also { it.rootPart.setHeader("Content-Disposition", "attachment") },
            source(false).also {
                it.rootPart.addHeader("Content-Disposition", "inline")
                it.rootPart.addHeader("Content-Disposition", "attachment")
            },
        )) {
            try {
                presenter.processDraftMessage(invalid, fields)
                throw AssertionError("Ambiguous or empty draft was accepted")
            } catch (_: MessagingException) { }
        }
        verify(view, times(1)).setMessageContentCharacters(any())
    }

    @Test(expected = MessagingException::class)
    fun malformedQuoteStyleFollowsTheDraftLoadErrorPath() {
        QuotedMessagePresenter(composer, view, account(false)).processDraftMessage(
            source(false), mapOf(IdentityField.MESSAGE_FORMAT to "TEXT", IdentityField.QUOTE_STYLE to "UNKNOWN"),
        )
    }

    @Test(expected = MessagingException::class)
    fun plainTextDraftRequiresItsAuthoredMimePart() {
        QuotedMessagePresenter(composer, view, account(false))
            .processDraftMessage(source(html = true), mapOf(IdentityField.MESSAGE_FORMAT to "TEXT"))
    }

    @Test(expected = MessagingException::class)
    fun unreadableHtmlDraftUsesTheInitialDraftLoadFailurePath() {
        val part = MimeBodyPart().apply { setHeader("Content-Type", "text/html") }
        val draft = MessageViewInfo(mock(), false, part, "Draft", false,
            null, null, emptyList(), null, null, null, emptyList(), null)
        QuotedMessagePresenter(composer, view, account(false))
            .processDraftMessage(draft, mapOf(IdentityField.MESSAGE_FORMAT to "HTML"))
    }

    private fun account(hidden: Boolean) =
        UiFakeLegacyAccount.create(id = AccountIdFactory.create()).copy(
            quoteStyle = QuoteStyle.PREFIX,
            isHideTimeZone = hidden,
        )

    private fun source(
        html: Boolean,
        body: String = if (html) "<p>Original body</p>" else "Original body",
    ): MessageViewInfo {
        val date = Date.from(ZonedDateTime.parse("2020-09-19T20:00:00Z").toInstant())
        val message = mock<Message> {
            on { sentDate } doReturn date
            on { from } doReturn arrayOf(Address("sender@example.invalid", "Sender"))
            on { getRecipients(RecipientType.TO) } doReturn emptyArray<Address>()
            on { getRecipients(RecipientType.CC) } doReturn emptyArray<Address>()
        }
        val part = MimeBodyPart.create(TextBody(body), if (html) "text/html" else "text/plain")
        return MessageViewInfo(
            message, false, part, "Subject", false,
            null, null, emptyList(), null, null, null, emptyList(), null,
        )
    }
}
