package app.smallthings.email.legacy.ui.compose

import app.smallthings.email.core.android.account.MessageFormat
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.TestCoreResourceProvider
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.quote.QuoteDateFormatter
import app.smallthings.email.legacy.message.quote.TextQuoteCreator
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
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config

@Config(sdk = [28])
class QuotedMessagePresenterPrivacyTest : LegacyMailRobolectricTest() {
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
        val resources = TestCoreResourceProvider()
        loadKoinModules(module {
            single<CoreResourceProvider> { resources }
            factory { TextQuoteCreator(QuoteDateFormatter(), resources) }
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
    fun switchingAccountsReformatsUntouchedPlainQuoteDate() {
        val presenter = QuotedMessagePresenter(composer, view, account(hidden = false))
        presenter.initFromReplyToMessage(source(html = false), MessageCompose.Action.REPLY)
        assertTrue(quotedText.contains("GMT+02:00"))

        presenter.onSwitchAccount(account(hidden = true))

        assertTrue(quotedText.contains("UTC"))
        assertFalse(quotedText.contains("GMT+02:00"))
        assertTrue(quotedText.contains("Original body"))
        assertTrue(presenter.includeQuotedText())
    }

    @Test
    fun switchingAccountsReformatsUntouchedHtmlAndPlainAlternatives() {
        val presenter = QuotedMessagePresenter(composer, view, account(hidden = false, html = true))
        presenter.initFromReplyToMessage(source(html = true), MessageCompose.Action.REPLY)
        assertTrue(quotedHtml.contains("GMT+02:00"))

        presenter.onSwitchAccount(account(hidden = true, html = true))

        assertTrue(quotedHtml.contains("UTC"))
        assertFalse(quotedHtml.contains("GMT+02:00"))
        assertTrue(quotedHtml.contains("Original body"))
        assertTrue(quotedText.contains("UTC"))
    }

    @Test
    fun switchingAccountsDoesNotOverwriteEditedQuoteText() {
        val presenter = QuotedMessagePresenter(composer, view, account(hidden = false))
        presenter.initFromReplyToMessage(source(html = false), MessageCompose.Action.REPLY)
        quotedText += "\nUser edit"
        val edited = quotedText

        presenter.onSwitchAccount(account(hidden = true))

        assertEquals(edited, quotedText)
    }

    private fun account(hidden: Boolean, html: Boolean = false) =
        FakeLegacyAccount.create(id = AccountIdFactory.create()).copy(
            messageFormat = if (html) MessageFormat.HTML else MessageFormat.TEXT,
            quoteStyle = QuoteStyle.PREFIX,
            quotePrefix = "> ",
            isDefaultQuotedTextShown = true,
            isHideTimeZone = hidden,
        )

    private fun source(html: Boolean): MessageViewInfo {
        val date = Date.from(ZonedDateTime.parse("2020-09-19T20:00:00Z").toInstant())
        val message = mock<Message> {
            on { sentDate } doReturn date
            on { from } doReturn arrayOf(Address("sender@example.invalid", "Sender"))
        }
        val body = if (html) "<p>Original body</p>" else "Original body"
        val part = MimeBodyPart.create(TextBody(body), if (html) "text/html" else "text/plain")
        return MessageViewInfo(
            message, false, part, "Subject", false,
            null, null, emptyList(), null, null, null, emptyList(), null,
        )
    }
}
