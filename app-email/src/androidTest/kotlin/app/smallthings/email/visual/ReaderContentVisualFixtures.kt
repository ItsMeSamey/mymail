package app.smallthings.email.visual

import android.net.Uri
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.ViewAnimator
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelStore
import app.smallthings.email.compat.core.android.common.contact.Contact
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.internet.AddressHeaderBuilder
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.legacy.message.html.HtmlConverter
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.messageview.AttachmentViewCallback
import app.smallthings.email.legacy.ui.messageview.MessageHeaderClickListener
import app.smallthings.email.legacy.ui.messageview.MessageTopView
import app.smallthings.email.legacy.view.MessageWebView
import java.util.Date
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.koin.core.context.GlobalContext
import org.koin.core.qualifier.named

/**
 * Actual production message content, including the header and WebView; excludes outer Activity chrome.
 * No account/message is persisted. Both trees intentionally use contact names/photos OFF and compact
 * preferences. The caller guards an initially empty app and captures only the owned Activity window.
 * Methods run on the main thread. Detach [Session.view] before close; no global WebView state is reset.
 */
object ReaderContentVisualFixtures {
    val ids: Set<String> = setOf("reader-content-plain", "reader-content-html")

    fun create(host: FragmentActivity, id: String): Session {
        requireMainThread()
        require(id in ids)
        val session = Session(host, id)
        try {
            session.start()
            return session
        } catch (failure: Throwable) {
            try {
                session.close()
            } catch (cleanup: Throwable) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    class Session internal constructor(private val host: FragmentActivity, private val id: String) : AutoCloseable {
        private val koin = GlobalContext.get()
        private val originalPreferences = koin.get<MessageListPreferencesManager>()
        private val originalHelper = koin.get<MessageHelper>()
        private val preferences = FrozenReaderPreferences()
        private val helper = MessageHelper(koin.get<CoreResourceProvider>(), NoReaderContacts, preferences)
        private val models = ViewModelStore()
        private var preferencesOverrideAttempted = false
        private var helperOverrideAttempted = false
        private var top: MessageTopView? = null
        private var web: MessageWebView? = null
        private var closed = false
        private var visualRequested = false
        private var visualReady = false
        private var waitingForLocalLinkDocument = false
        private var firstReaderDocumentAllowed = true
        private val firstReaderDocument = "about:blank?email-reader=1"

        val view: View get() = checkNotNull(top)

        internal fun start() {
            requireMainThread()
            preferencesOverrideAttempted = true
            koin.declare<MessageListPreferencesManager>(preferences, allowOverride = true)
            helperOverrideAttempted = true
            koin.declare<MessageHelper>(helper, allowOverride = true)
            val root = LayoutInflater.from(host).inflate(R.layout.message, null, false) as MessageTopView
            top = root
            val vm = ReaderFixtureViewModel()
            models.put("reader-content", vm)
            root.setMessageReaderViewModel(vm)
            root.setAttachmentCallback(object : AttachmentViewCallback {
                override fun onViewAttachment(attachment: AttachmentViewInfo) = Unit
                override fun onSaveAttachment(attachment: AttachmentViewInfo) = Unit
            })
            root.setMessageHeaderClickListener(object : MessageHeaderClickListener {
                override fun onParticipantsContainerClick() = Unit
                override fun onMenuItemClick(itemId: Int) = Unit
                override fun onViewAllAttachmentsClick() = Unit
            })
            root.setOnDownloadButtonClickListener { }
            root.setOnToggleFlagClickListener { }
            root.setShowAccountIndicator(true)
            root.renderPlainFormat = id == "reader-content-plain"
            val message = readerMessage(id == "reader-content-html")
            val account = readerAccount()
            root.setHeaders(message, account, true)
            root.setSubject(SUBJECT)
            root.messageHeaderView.hideCryptoStatus()

            // The production hierarchy attaches this child BEFORE displayMessageViewContainer loads
            // content. Keep its real WebView/client; only constrain this owned instance's resources.
            val container = root.findViewById<ViewGroup>(R.id.message_container)
            container.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View, child: View) {
                    val content = checkNotNull(child.findViewById<MessageWebView>(R.id.message_content))
                    check(web == null) { "Unexpected additional reader WebView" }
                    web = content
                    harden(content)
                }
                override fun onChildViewRemoved(parent: View, child: View) = Unit
            })
            try {
                root.showMessage(account, readerInfo(message, koin.get(named("MessageView"))))
            } finally {
                container.setOnHierarchyChangeListener(null)
            }
            checkNotNull(web)
            assertSafe()
        }

        internal fun loadLocalLinkDocument(html: String) {
            requireMainThread()
            val content = checkNotNull(web)
            check(isReady() && firstReaderDocumentAllowed && !waitingForLocalLinkDocument)
            check(content.url == firstReaderDocument && content.committedReaderDocumentUrl == firstReaderDocument)
            // The reader must finish its real commit before the link fixture replaces the document.
            visualReady = false
            visualRequested = false
            waitingForLocalLinkDocument = true
            content.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
        }

        /** Poll from the runner's UI-thread block; never blocks the main looper. */
        fun isReady(): Boolean {
            requireMainThread()
            assertSafe()
            val root = checkNotNull(top)
            val content = checkNotNull(web)
            if (waitingForLocalLinkDocument) {
                if (content.url != "about:blank" || content.progress != 100) return false
                waitingForLocalLinkDocument = false
                firstReaderDocumentAllowed = false
            } else if (firstReaderDocumentAllowed) {
                if (content.url != firstReaderDocument || content.committedReaderDocumentUrl != firstReaderDocument) return false
            } else if (content.url != "about:blank") {
                return false
            }
            val animator = root.findViewById<ViewAnimator>(R.id.message_layout_animator)
            if (!root.isAttachedToWindow || !content.isAttachedToWindow ||
                animator.displayedChild != 2 || content.progress != 100 ||
                content.width <= 0 || content.height <= 0 || content.contentHeight <= 0
            ) return false
            if (!visualRequested) {
                visualRequested = true
                content.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (!closed) {
                            content.postOnAnimation {
                                if (!closed) content.postOnAnimation { if (!closed) visualReady = true }
                            }
                        }
                    }
                })
            }
            return visualReady && !root.isLayoutRequested && !content.isLayoutRequested
        }

        fun assertSafe() {
            requireMainThread()
            check(!closed)
            check(koin.get<MessageListPreferencesManager>() === preferences)
            check(koin.get<MessageHelper>() === helper)
            val content = checkNotNull(web)
            check(!content.settings.javaScriptEnabled && content.settings.blockNetworkLoads)
            check(!content.settings.allowFileAccess && !content.settings.allowContentAccess)
            @Suppress("DEPRECATION")
            check(!content.settings.allowFileAccessFromFileURLs && !content.settings.allowUniversalAccessFromFileURLs)
            val url = content.url
            check(url == null || url == "about:blank" || (firstReaderDocumentAllowed && url == firstReaderDocument)) {
                "Unexpected reader navigation"
            }
        }

        override fun close() {
            requireMainThread()
            if (closed) return
            closed = true
            var failure: Throwable? = null
            fun attempt(block: () -> Unit) {
                try { block() } catch (error: Throwable) {
                    if (failure == null) failure = error else failure!!.addSuppressed(error)
                }
            }
            attempt { top?.let { (it.parent as? ViewGroup)?.removeView(it) } }
            attempt { top?.findViewById<ViewGroup>(R.id.message_container)?.setOnHierarchyChangeListener(null) }
            attempt { web?.let { (it.parent as? ViewGroup)?.removeView(it) } }
            attempt { web?.stopLoading() }
            attempt { web?.destroy() }
            attempt { models.clear() }
            // Each restoration is attempted even when earlier cleanup or an override failed.
            if (helperOverrideAttempted) attempt {
                koin.declare<MessageHelper>(originalHelper, allowOverride = true)
            }
            if (preferencesOverrideAttempted) attempt {
                koin.declare<MessageListPreferencesManager>(originalPreferences, allowOverride = true)
            }
            failure?.let { throw it }
        }
    }

    private class ReaderFixtureViewModel :
        MessageReaderViewContract.ViewModel<Part>(MessageReaderViewContract.State()) {
        override fun event(event: MessageReaderViewContract.Event<Part>) = Unit
    }

    private class FrozenReaderPreferences : MessageListPreferencesManager {
        private val value = DisplayMessageListSettings(
            isShowCorrespondentNames = true,
            isShowContactName = false,
            isShowContactPicture = false,
            uiDensity = UiDensity.Compact,
        )
        override fun getConfig(): DisplayMessageListSettings = value
        override fun getConfigFlow(): Flow<DisplayMessageListSettings> = flowOf(value)
        override fun save(config: DisplayMessageListSettings): Unit = error("Fixture preferences cannot be persisted")
    }

    private object NoReaderContacts : ContactRepository {
        override fun getContactFor(emailAddress: EmailAddress): Contact? = null
        override fun hasContactFor(emailAddress: EmailAddress): Boolean = false
        override fun hasAnyContactFor(emailAddresses: List<EmailAddress>): Boolean = false
        override fun getPhotoUri(emailAddress: String): Uri? = null
    }

    @Suppress("DEPRECATION")
    private fun harden(web: MessageWebView) {
        web.settings.apply {
            javaScriptEnabled = false
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
        }
    }

    private fun readerMessage(html: Boolean) = MimeMessage().apply {
        subject = SUBJECT
        setFrom(Address("alex@example.invalid", "Alex Example"))
        val recipient = Address(EMAIL, "Preview User")
        setHeader("To", AddressHeaderBuilder.createHeaderValue(arrayOf(recipient)))
        check(getRecipients(Message.RecipientType.TO).single().toEncodedString() == recipient.toEncodedString())
        setSentDate(Date(1577880000000L), true)
        setMessageId("<visual-reader-content@example.invalid>")
        body = TextBody(if (html) HTML_BODY else PLAIN_BODY)
        setHeader("Content-Type", if (html) "text/html; charset=utf-8" else "text/plain; charset=utf-8")
    }

    private fun readerInfo(message: MimeMessage, html: DisplayHtml): MessageViewInfo {
        check(message.contentId == null && message.body is TextBody)
        // The public resolver walks this sole in-memory part, whose null Content-ID skips extraction.
        val resolver = AttachmentResolver.createFromPart(message)
        val formattedPlain = HtmlConverter.textToHtml(PLAIN_BODY)
        val renderedHtml = html.wrapMessageContent(HTML_BODY)
        // CSS produced by the real wrapper must remain self-contained, too.
        val trustedClearfix = """
            |  .clear:after {
            |    content: "";
            |    clear: both;
            |    display: block;
            |  }
        """.trimMargin()
        for (text in listOf(formattedPlain, renderedHtml)) {
            val inspected = text.replace(trustedClearfix, "")
            check(!Regex("(?i)(?:https?:|file:|content:|data:|javascript:|url\\s*\\(|@import|<(?:script|iframe|img|link)\\b)").containsMatchIn(inspected))
        }
        return MessageViewInfo(
            message, false, message, SUBJECT, false, renderedHtml, formattedPlain,
            emptyList(), null, resolver, null, emptyList(), null,
        )
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun readerAccount(): LegacyAccount {
        val id = AccountId(Uuid.parse("33333333-3333-4333-8333-333333333333"))
        fun server(type: String, port: Int) = ServerSettings(
            type, "$type.example.invalid", port, ConnectionSecurity.SSL_TLS_REQUIRED,
            AuthType.PLAIN, EMAIL, "synthetic-preview", null,
        )
        return LegacyAccount(
            id = id, name = "Preview account", email = EMAIL,
            profile = ProfileDto(
                id, "Preview account", 0xff4b6cb7.toInt(),
                AvatarDto(id, AvatarTypeDto.MONOGRAM, "PU", null, null),
            ),
            incomingServerSettings = server("imap", 993),
            outgoingServerSettings = server("smtp", 465),
            identities = listOf(Identity(name = "Preview User", email = EMAIL)),
            showPictures = ShowPictures.NEVER,
        )
    }

    private fun requireMainThread() = check(Looper.myLooper() == Looper.getMainLooper())

    private const val EMAIL = "preview@example.invalid"
    private const val SUBJECT = "Project update"
    private const val PLAIN_BODY = "Hello Preview User,\n\nThe draft is ready for review.\nPlease check the introduction and the final paragraph.\n\nThanks,\nAlex"
    private const val HTML_BODY = "<p>Hello Preview User,</p><p>The <strong>draft is ready</strong> for review.</p>" +
        "<p>Please check the introduction and the final paragraph.</p>" +
        "<blockquote>Keep the explanation clear and concise.</blockquote><p>Thanks,<br>Alex</p>"
}
