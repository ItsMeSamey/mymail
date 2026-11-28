package app.smallthings.email.visual

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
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
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.impl.ui.MessageReaderViewModel
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.internet.AddressHeaderBuilder
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper
import app.smallthings.email.legacy.mail.internet.MimeMultipart
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.DefaultAttachmentViewInfoMapper
import app.smallthings.email.legacy.mailstore.DeferredFileBody
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalPart
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.legacy.mailstore.util.FileFactory
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.legacy.message.html.HtmlConverter
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.ui.messageview.AttachmentViewCallback
import app.smallthings.email.legacy.ui.messageview.MessageHeaderClickListener
import app.smallthings.email.legacy.ui.messageview.MessageTopView
import app.smallthings.email.legacy.view.MessageWebView
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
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
    const val attachmentRecoveryId = "reader-content-attachment-recovery"
    const val newsletterId = "reader-content-newsletter-root"
    const val blockedImageId = "reader-content-blocked-image"
    const val newsletterCardId = "reader-content-newsletter-card"
    const val proseResetId = "reader-content-prose-reset"
    const val proseInsetControlId = "reader-content-prose-inset-control"
    const val classPaperId = "reader-content-class-paper"
    const val inlinePaperId = "reader-content-inline-paper"
    const val darkMediaPaperId = "reader-content-dark-media-paper"
    const val noInsetPaperId = "reader-content-inline-paper-no-inset"
    const val emptyStyleProseId = "reader-content-empty-style-prose"
    const val emptyStyleSpacingId = "reader-content-empty-style-spacing"
    val emptyStyleIds = setOf(emptyStyleProseId, emptyStyleSpacingId)
    val paperIds = setOf(classPaperId, inlinePaperId, darkMediaPaperId, noInsetPaperId)
    val ids: Set<String> = setOf(
        "reader-content-plain", "reader-content-html", attachmentRecoveryId, newsletterId, newsletterCardId, blockedImageId,
        proseResetId, proseInsetControlId,
    ) + paperIds + emptyStyleIds
    val proseIds = setOf(proseResetId, proseInsetControlId)

    fun create(
        host: FragmentActivity,
        id: String,
        extractedInfo: MessageViewInfo? = null,
        stressPlainWrapping: Boolean = false,
        badgeColor: Int? = null,
    ): Session {
        requireMainThread()
        require(id in ids && (id == attachmentRecoveryId || id == newsletterId || id == newsletterCardId || id == blockedImageId || id in proseIds || id in paperIds || id in emptyStyleIds) == (extractedInfo != null))
        val session = Session(host, id, extractedInfo, stressPlainWrapping, badgeColor)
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

    class Session internal constructor(
        private val host: FragmentActivity,
        private val id: String,
        private val extractedInfo: MessageViewInfo?,
        private val stressPlainWrapping: Boolean,
        private val badgeColor: Int?,
    ) : AutoCloseable {
        internal val openClicks = mutableListOf<AttachmentViewInfo>()
        internal val saveClicks = mutableListOf<AttachmentViewInfo>()
        internal var flagClicks = 0
            private set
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
            val vm = if (extractedInfo == null) {
                ReaderFixtureViewModel()
            } else {
                MessageReaderViewModel(
                    attachmentViewInfoMapper = DefaultAttachmentViewInfoMapper(SizeFormatter(host.resources)::formatSize),
                    initialState = MessageReaderViewContract.State(),
                )
            }
            models.put("reader-content", vm)
            root.setMessageReaderViewModel(vm)
            root.setAttachmentCallback(object : AttachmentViewCallback {
                override fun onViewAttachment(attachment: AttachmentViewInfo) {
                    openClicks += attachment
                }

                override fun onSaveAttachment(attachment: AttachmentViewInfo) {
                    saveClicks += attachment
                }
            })
            root.setMessageHeaderClickListener(object : MessageHeaderClickListener {
                override fun onParticipantsContainerClick() = Unit
                override fun onMenuItemClick(itemId: Int) = Unit
                override fun onViewAllAttachmentsClick() = Unit
            })
            root.setOnDownloadButtonClickListener { }
            root.setOnToggleFlagClickListener { flagClicks++ }
            root.setShowAccountIndicator(true)
            root.renderPlainFormat = id == "reader-content-plain"
            val plainBody = if (stressPlainWrapping) "${"Wrap".repeat(48)}\n\n$PLAIN_BODY" else PLAIN_BODY
            val info = extractedInfo ?: readerInfo(
                readerMessage(id == "reader-content-html", plainBody),
                koin.get(named("MessageView")),
                plainBody,
            )
            val account = readerAccount(badgeColor)
            root.setHeaders(info.message, account, true)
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
                root.showMessage(account, info)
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
                content.width <= 0 || (id != attachmentRecoveryId && (content.height <= 0 || content.contentHeight <= 0))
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
            attempt { top?.releaseMessageContent() }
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

    internal enum class AttachmentPhase(val suffix: String) {
        ATTACHMENT_ONLY("attachment-only"),
        MIXED("mixed"),
        REOPENED("reopened"),
    }

    /** Test-owned bodies and files. Re-extraction uses the exact same deferred data and MIME parts. */
    internal class AttachmentRecovery(context: Context, useDarkMode: Boolean) : AutoCloseable {
        private val decryptedCache = File(context.cacheDir, "decrypted")
        private val exported = mutableListOf<File>()
        private var exportAllowed = false
        private val factory = FileFactory {
            if (!exportAllowed) throw IOException("Synthetic attachment export failure")
            check(decryptedCache.isDirectory || decryptedCache.mkdirs())
            File.createTempFile("visual-reader-recovery-", ".tmp", decryptedCache).also { exported += it }
        }
        private val extractor = GlobalContext.get().get<MessageViewInfoExtractorFactory>()
            .create(HtmlSettings(useDarkMode = useDarkMode, useFixedWidthFont = false))
        private val reportBytes = ByteArray(256)
        private val inlineBytes = ByteArrayOutputStream().use { buffer ->
            val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.rgb(237, 107, 41))
                check(image.compress(Bitmap.CompressFormat.PNG, 100, buffer))
                buffer.toByteArray()
            } finally {
                image.recycle()
            }
        }
        private val report = deferredPart("Preview report.pdf", "application/pdf", reportBytes)
        private val inline = deferredPart("Preview diagram.png", "image/png", inlineBytes, "fixture-diagram")
        private val remote = RemoteAttachment(readerAccount().id)
        private val mixedMessage by lazy { message(mixed = true) }

        fun extract(phase: AttachmentPhase): MessageViewInfo {
            exportAllowed = phase == AttachmentPhase.REOPENED
            val mixed = phase != AttachmentPhase.ATTACHMENT_ONLY
            val message = if (mixed) mixedMessage else message(mixed = false)
            val info = extractor.extractMessageForView(message, null, false)
            val expectedParts = if (mixed) listOf(report, inline, remote) else listOf(report, inline)
            val attachments = info.attachments.orEmpty()
            check(attachments.size == expectedParts.size)
            expectedParts.zip(attachments).forEach { (part, attachment) -> check(attachment.part === part) }
            val exportedParts = attachments.take(2)
            check(exportedParts.map { it.size } == listOf(reportBytes.size.toLong(), inlineBytes.size.toLong()))
            val cid = info.attachmentResolver.getAttachmentUriForContentId("fixture-diagram")
            if (exportAllowed) {
                check(exportedParts.all { !it.isUnavailable && it.isContentAvailable && it.internalUri != Uri.EMPTY })
                check(exportedParts.last().inlineAttachment && cid == exportedParts.last().internalUri)
                check(exported.size == 2 && exported.all { it.isFile })
            } else {
                check(exportedParts.all { it.isUnavailable && !it.isContentAvailable && it.internalUri == Uri.EMPTY })
                check(exportedParts.none { it.inlineAttachment } && cid == null && exported.isEmpty())
            }
            if (mixed) {
                val downloadable = attachments.last()
                check(!downloadable.isUnavailable && !downloadable.isContentAvailable && downloadable.internalUri != Uri.EMPTY)
            }
            return info
        }

        private fun deferredPart(name: String, mimeType: String, bytes: ByteArray, cid: String? = null): MimeBodyPart {
            val body = DeferredFileBody(factory, "8bit")
            body.outputStream.use { it.write(bytes) }
            return MimeBodyPart(body, mimeType).apply {
                val disposition = if (cid == null) "attachment" else "inline"
                setHeader("Content-Disposition", "$disposition; filename=\"$name\"")
                if (cid != null) setHeader("Content-ID", "<$cid>")
            }
        }

        private fun message(mixed: Boolean) = readerMessage(html = false).apply {
            setFlag(Flag.X_DOWNLOADED_FULL, true)
            val parts = MimeMultipart("visual-reader-attachment-boundary").apply {
                if (mixed) {
                    val html = "<p>Attachment preview</p><img src=\"cid:fixture-diagram\" width=\"32\" height=\"32\" alt=\"Diagram\">"
                    addBodyPart(MimeBodyPart(TextBody(html), "text/html; charset=utf-8"))
                }
                addBodyPart(report)
                addBodyPart(inline)
                if (mixed) addBodyPart(remote)
            }
            MimeMessageHelper.setBody(this, parts)
        }

        override fun close() {
            val remaining = exported.filter { it.exists() && !it.delete() }
            check(remaining.isEmpty()) { "Synthetic attachment exports were not removed" }
        }
    }

    private class RemoteAttachment(private val owner: AccountId) : MimeBodyPart(null, "application/pdf"), LocalPart {
        init {
            setHeader("Content-Disposition", "attachment; filename=\"Preview download.pdf\"")
        }

        override fun getAccountId(): AccountId = owner
        override fun getPartId(): Long = 1L
        override fun getSize(): Long = 384L
        override fun getMessage(): LocalMessage = error("Fixture attachments have no stored message")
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

    internal fun extractNewsletter(dark: Boolean, bothEdges: Boolean = false, authoredCard: Boolean = false): MessageViewInfo {
        val card = if (authoredCard) {
            """<div style="background:#533b63;color:#fff2ce;padding:12px;margin:0 24px">Card total</div>"""
        } else ""
        val trailingParagraph = if (bothEdges) """<p style="text-align:right">Dispatch confirmation MMMM</p>""" else ""
        val message = readerMessage(html = true).apply {
            setFlag(Flag.X_DOWNLOADED_FULL, true)
            body = TextBody(
                """<!doctype html><html class="newsletter"><head><meta name="color-scheme" content="light dark"><style>
                    |body { color: #202124 } .newsletter body {background: #fafafa}
                    |@media(prefers-color-scheme:dark) { .newsletter body {background: #213344; color: #f1f6fa} }
                    |</style></head><body><p>Delivery update</p>$card$trailingParagraph</body></html>""".trimMargin(),
            )
        }
        val extractor = GlobalContext.get().get<MessageViewInfoExtractorFactory>()
            .create(HtmlSettings(useDarkMode = dark, useFixedWidthFont = false))
        return extractor.extractMessageForView(message, null, false).also {
            check(!it.isMessageIncomplete && it.attachments.orEmpty().isEmpty())
        }
    }

    internal fun extractWhiteSurface(id: String, dark: Boolean): MessageViewInfo {
        val sheet = ".paper{background:#fff;color:#000;padding:16px}"
        val blue = "<span style='color:#0000ff'>MMMM BLUE MMMM</span>"
        val (styles, htmlBody) = when (id) {
            classPaperId -> sheet to "<body><div class='paper'>Class paper MMMM<br><a href='#local'>$blue</a></div></body>"
            noInsetPaperId -> "" to "<body style='background:#fff;color:#000'><p dir='ltr'>Left MMMM</p>" +
                "<p dir='rtl'>Right MMMM</p>$blue</body>"
            inlinePaperId -> "" to "<body style='background:#fff;color:#000;padding:16px'>Inline paper MMMM<br>$blue</body>"
            darkMediaPaperId -> (sheet + ".paper span{color:#0000ff}" +
                "@media(prefers-color-scheme:dark){.paper{background:#22354a;color:#ffe9bb}.paper span{color:#ffa24d}}") to
                "<body><div class='paper'>Media paper MMMM<br><span>MMMM MEDIA MMMM</span></div></body>"
            else -> error("Unexpected white surface fixture")
        }
        val css = if (styles.isEmpty()) "" else "<style>$styles</style>"
        val message = readerMessage(html = true).apply {
            setFlag(Flag.X_DOWNLOADED_FULL, true)
            this.body = TextBody("<!doctype html><html><head><meta name='color-scheme' content='light dark'>" +
                "$css</head>$htmlBody</html>")
        }
        val extractor = GlobalContext.get().get<MessageViewInfoExtractorFactory>()
            .create(HtmlSettings(useDarkMode = dark, useFixedWidthFont = false))
        return extractor.extractMessageForView(message, null, false).also {
            check(!it.isMessageIncomplete && it.attachments.orEmpty().isEmpty() && !it.hasExternalImages)
            val cleaned = checkNotNull(it.text)
            // This fixture must exercise the real Android parser and its bounded stylesheet proof.
            when (id) {
                classPaperId -> {
                    check(cleaned.contains("data-email-reader-neutral=\"backdrop\""))
                    check(cleaned.contains("data-email-reader-neutral=\"accent\""))
                }
                inlinePaperId, noInsetPaperId -> {
                    if (id == noInsetPaperId) check(cleaned.contains("data-email-reader-prose"))
                    check(cleaned.contains("data-email-reader-neutral=\"canvas\""))
                    check(cleaned.contains("data-email-reader-neutral=\"accent\""))
                }
                darkMediaPaperId -> check(!cleaned.contains("data-email-reader-neutral="))
            }
        }
    }

    internal fun extractBlockedImage(dark: Boolean, rtl: Boolean): MessageViewInfo {
        val message = readerMessage(html = true).apply {
            setFlag(Flag.X_DOWNLOADED_FULL, true)
            // Normal scale matches the compact pager exactly. At 2x, exercise the opposite inline edge.
            val paragraph = if (rtl) {
                """<p dir="rtl" style="text-align:right">עדכון על תמונה חיצונית חסומה</p>"""
            } else {
                "<p>${PerfMail.BLOCKEDIMAGE.text}</p>"
            }
            body = TextBody("""<html><body>$paragraph<img src="https://reader-action.invalid/sentinel.png" alt=""></body></html>""")
        }
        val extractor = GlobalContext.get().get<MessageViewInfoExtractorFactory>()
            .create(HtmlSettings(useDarkMode = dark, useFixedWidthFont = false))
        return extractor.extractMessageForView(message, null, false).also {
            check(!it.isMessageIncomplete && it.attachments.orEmpty().isEmpty() && it.hasExternalImages)
        }
    }

    internal fun extractEmptyStyleProse(id: String, dark: Boolean): MessageViewInfo {
        require(id in emptyStyleIds)
        val authored = if (id == emptyStyleSpacingId) " style='margin:0 20px;padding:0 12px'" else ""
        val message = readerMessage(html = true).apply {
            setFlag(Flag.X_DOWNLOADED_FULL, true)
            body = TextBody("<!doctype html><html><head><style></style></head><body$authored>" +
                "<p style='text-align:left'>MMMM left</p><p style='text-align:right'>Right MMMM</p></body></html>")
        }
        val extractor = GlobalContext.get().get<MessageViewInfoExtractorFactory>()
            .create(HtmlSettings(useDarkMode = dark, useFixedWidthFont = false))
        return extractor.extractMessageForView(message, null, false).also {
            check(!it.isMessageIncomplete && it.attachments.orEmpty().isEmpty() && !it.hasExternalImages)
        }
    }

    internal fun extractProse(dark: Boolean, authoredInset: Boolean): MessageViewInfo {
        val horizontalPadding = if (authoredInset) "3px" else "0"
        val message = readerMessage(html = true).apply {
            body = TextBody(
                """<!doctype html><html><head><style>body { margin: 0; padding: 0 $horizontalPadding; }</style></head>
                    |<body><p style="text-align:left">MMMM left edge</p>
                    |<p style="text-align:right">Right edge MMMM</p></body></html>""".trimMargin(),
            )
        }
        val extractor = GlobalContext.get().get<MessageViewInfoExtractorFactory>()
            .create(HtmlSettings(useDarkMode = dark, useFixedWidthFont = false))
        return extractor.extractMessageForView(message, null, false).also { check(it.attachments.orEmpty().isEmpty()) }
    }

    private fun readerMessage(html: Boolean, plainBody: String = PLAIN_BODY) = MimeMessage().apply {
        subject = SUBJECT
        setFrom(Address("alex@example.invalid", "Alex Example"))
        val recipient = Address(EMAIL, "Preview User")
        setHeader("To", AddressHeaderBuilder.createHeaderValue(arrayOf(recipient)))
        check(getRecipients(Message.RecipientType.TO).single().toEncodedString() == recipient.toEncodedString())
        setSentDate(Date(1577880000000L), true)
        setMessageId("<visual-reader-content@example.invalid>")
        body = TextBody(if (html) HTML_BODY else plainBody)
        setHeader("Content-Type", if (html) "text/html; charset=utf-8" else "text/plain; charset=utf-8")
    }

    private fun readerInfo(message: MimeMessage, html: DisplayHtml, plainBody: String): MessageViewInfo {
        check(message.contentId == null && message.body is TextBody)
        // The public resolver walks this sole in-memory part, whose null Content-ID skips extraction.
        val resolver = AttachmentResolver.createFromPart(message)
        val formattedPlain = HtmlConverter.textToHtml(plainBody)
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
    private fun readerAccount(badgeColor: Int? = null): LegacyAccount {
        val id = AccountId(Uuid.parse("33333333-3333-4333-8333-333333333333"))
        fun server(type: String, port: Int) = ServerSettings(
            type, "$type.example.invalid", port, ConnectionSecurity.SSL_TLS_REQUIRED,
            AuthType.PLAIN, EMAIL, "synthetic-preview", null,
        )
        return LegacyAccount(
            id = id, name = "Preview account", email = EMAIL,
            profile = ProfileDto(
                id, "Preview account", badgeColor ?: 0xff4b6cb7.toInt(),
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
