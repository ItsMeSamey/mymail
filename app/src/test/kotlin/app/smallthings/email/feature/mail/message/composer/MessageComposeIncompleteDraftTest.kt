package app.smallthings.email.legacy.activity

import android.content.Intent
import android.animation.ValueAnimator
import android.app.Application
import android.app.PendingIntent
import android.content.IntentSender
import android.provider.Settings
import app.smallthings.email.feature.mail.message.composer.signature.HtmlSignatureSanitizer
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.common.mail.html.HtmlSettingsProvider
import app.smallthings.email.core.common.inject.factoryListOf
import app.smallthings.email.feature.mail.message.reader.api.css.CssStyleProvider
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.ui.theme.api.ThemeProvider
import app.smallthings.email.feature.mail.message.composer.dialog.SentFolderNotFoundConfirmationDialogFragmentFactory
import app.smallthings.email.feature.notification.api.NotificationId
import app.smallthings.email.feature.notification.api.command.outcome.NotificationCommandOutcome
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.dismisser.NotificationDismisser
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.feature.notification.api.sender.NotificationSender
import app.smallthings.email.legacy.controller.push.PushController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import android.net.Uri
import android.os.AsyncTask
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import kotlin.math.roundToInt
import org.smallthingz.ui.ToolbarIconAction
import app.smallthings.email.legacy.ui.compose.ComposerTopBarLayout
import org.robolectric.RuntimeEnvironment
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.ancestors
import androidx.core.view.descendants
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.loader.app.LoaderManager
import androidx.loader.app.LoaderManager.LoaderCallbacks
import androidx.loader.content.Loader
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.usecase.GetDefaultAccountId
import app.smallthings.email.legacy.activity.compose.AttachmentPresenter
import app.smallthings.email.legacy.activity.compose.RecipientMvpView
import app.smallthings.email.legacy.activity.compose.RecipientMvpView.CryptoStatusDisplayType
import app.smallthings.email.legacy.activity.compose.RecipientPresenter
import app.smallthings.email.legacy.ui.compose.QuotedMessagePresenter
import app.smallthings.email.legacy.view.RecipientSelectView
import app.smallthings.email.legacy.activity.misc.Attachment as ComposerAttachment
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.CryptoResultAnnotation
import app.smallthings.email.legacy.mailstore.LocalBodyPart
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.helper.RetainFragment
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Multipart
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.message.Attachment.LoadingState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.message.SimpleMessageFormat
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.bodypart
import app.smallthings.email.legacy.mail.testing.message.TestMessageConstructionUtils.multipart
import app.smallthings.email.legacy.mailstore.MessageCryptoAnnotations
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import org.openintents.openpgp.OpenPgpDecryptionResult
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractor
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.html.HtmlProcessorFactory
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.crypto.MessageCryptoCallback
import app.smallthings.email.legacy.ui.crypto.MessageCryptoHelper
import java.io.IOException
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.koin.core.qualifier.named
import app.smallthings.email.legacy.LegacyUiTestApp
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.legacy.notification.NotificationController
import app.smallthings.email.legacy.readerStartupModule
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import smallthingz.ui.components.NativeDropdown
import org.smallthingz.ui.MailFormEditor
import app.smallthings.email.legacy.ui.compose.MailComposerForm.QuoteMode

/** Exercise notification startup before each Activity fixture replaces the account owner. */
class ComposerDraftTestApp : LegacyUiTestApp() {
    private val startup = SupervisorJob()
    private val failures = ConcurrentLinkedQueue<Throwable>()
    private val scope = CoroutineScope(startup + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
        failures.add(error)
    })

    override fun onCreate() {
        val appScope = module { single<CoroutineScope>(named("AppCoroutineScope")) { scope } }
        var existing = emptySet<kotlinx.coroutines.Job>()
        startTestApplication(listOf(readerStartupModule, appScope)) {
            DI.get<NotificationController>()
            existing = startup.children.toSet()
        }
        // Bind only children launched by Core.init. Earlier process-lifetime observers stay active.
        val children = startup.children.filterNot(existing::contains).toList()
        println("COMPOSE_STARTUP_JOBS earlier=" + existing.size + " new=" + children.size)
        runBlocking { withTimeout(10_000) { children.joinAll() } }
        failures.peek()?.let { throw AssertionError("Application notification startup failed", it) }
        println("COMPOSE_STARTUP_SETTLED")
    }

    override fun onTerminate() {
        scope.cancel()
        super.onTerminate()
    }
}

/**
 * Keeps database/network boundaries controlled, but exercises the actual composer,
 * loader callback, body binding, SimpleMessageBuilder and SaveMessageTask together.
 */
// Start Core with a finite account snapshot and the real notification controller before test overrides.
@Config(application = ComposerDraftTestApp::class, sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.LEGACY)
class MessageComposeIncompleteDraftTest : LegacyUiRobolectricTest() {
    private val accountId = AccountIdFactory.create()
    private val reference = MessageReference(accountId, 7L, "draft-11656")
    private val identity = Identity(name = "Draft author", email = "author@example.invalid")
    private val account = app.smallthings.email.legacy.UiFakeLegacyAccount.create(
        id = accountId,
        name = "Draft account",
        email = identity.email!!,
        identities = listOf(identity),
    ).copy(
        quoteStyle = QuoteStyle.PREFIX,
        draftsFolderId = 7L,
        openPgpProvider = null,
        isUploadSentMessages = false,
    )
    private val accounts = mock<LegacyAccountManager>()
    private val mail = mock<MessagingController>()
    private val sentWarning = mock<SentFolderNotFoundConfirmationDialogFragmentFactory>()
    private val factory = mock<MessageLoaderHelperFactory>()
    private val sessions = mutableListOf<LoadSession>()
    private var automaticFullDelivery = false
    private var originalAnimatorScaleSetting: String? = null
    private var previousAnimatorScale = 1f
    private var animatorScaleCaptured = false
    private val tail = "unique-tail-after-128KiB-11656"
    private val fullText = (1..3000).joinToString("\n") {
        "%04d ".format(it) + "A full draft must preserve every numbered line and its final tail."
    } + "\n" + tail
    private val partialText get() = fullText.take(128 * 1024)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val resolver = context.contentResolver
        val scaleKey = Settings.Global.ANIMATOR_DURATION_SCALE
        originalAnimatorScaleSetting = Settings.Global.getString(resolver, scaleKey)
        previousAnimatorScale = Settings.Global.getFloat(resolver, scaleKey, 1f)
        animatorScaleCaptured = true
        // These cases verify draft state, not decorative frames. Native color transitions
        // use real nanoTime while Robolectric's legacy choreographer advances virtual time.
        assertTrue(Settings.Global.putFloat(resolver, scaleKey, 0f))
        assertFalse(ValueAnimator.areAnimatorsEnabled())

        whenever(accounts.findById(accountId)).thenReturn(account)
        whenever(mail.getId(any())).thenReturn(42L)
        whenever(mail.prepareComposerSend(any(), any(), any(), anyOrNull(), anyOrNull())).thenAnswer {
            app.smallthings.email.legacy.mailstore.ComposeAction(it.getArgument(1), it.getArgument(2), it.getArgument(3), "prepared")
        }
        whenever(mail.saveComposerDraft(eq(accountId), any(), anyOrNull(), anyOrNull(), any())).thenReturn(42L)
        whenever(factory.createForMessageCompose(any(), any(), any(), any())).thenAnswer {
            val activity = it.getArgument<MessageCompose>(0)
            val session = LoadSession(activity, it.getArgument(3))
            sessions += session
            session.helper
        }
        loadKoinModules(module {
            single<LegacyAccountManager> { accounts }
            single<GetDefaultAccountId> { GetDefaultAccountId { accountId } }
            single<MessagingController> { mail }
            single<MessageLoaderHelperFactory> { factory }
            factoryListOf<CssStyleProvider.Factory>()
            // No fixture identity uses an HTML signature; never silently bypass sanitization.
            single<HtmlSignatureSanitizer> {
                HtmlSignatureSanitizer { error("Unexpected HTML signature in plain-text draft fixture") }
            }
            single<HtmlSettingsProvider> {
                HtmlSettingsProvider { HtmlSettings(useDarkMode = false) }
            }
            // App-owned boundaries omitted by the legacy LegacyUiTestApp; draft components stay real.
            single<ThemeProvider> {
                object : ThemeProvider {
                    override val appThemeResourceId = R.style.Theme_Email_Light
                    override val dialogThemeResourceId = R.style.Theme_Email_DayNight_Dialog
                    override val translucentDialogThemeResourceId = R.style.Theme_Email_DayNight_Dialog_Translucent
                }
            }
            single<FeatureFlagProvider> { FeatureFlagProvider { FeatureFlagResult.Disabled } }
            single<PushController> { mock() }
            single<SentFolderNotFoundConfirmationDialogFragmentFactory> { sentWarning }
            single<NotificationSender> { NotificationSender { emptyFlow() } }
            single<NotificationDismisser> {
                object : NotificationDismisser {
                    override fun dismiss(id: NotificationId) = emptyFlow<NotificationCommandOutcome<Notification>>()
                    override fun dismiss(notification: Notification) = emptyFlow<NotificationCommandOutcome<Notification>>()
                }
            }
            single<InAppNotificationStream> {
                object : InAppNotificationStream {
                    override val notifications = MutableStateFlow(emptySet<InAppNotification>())
                }
            }
        })
        assertTrue(fullText.toByteArray().size > 128 * 1024)
        assertFalse(partialText.contains(tail))
    }

    @After
    fun restoreAnimatorScale() {
        if (!animatorScaleCaptured) return
        val resolver = ApplicationProvider.getApplicationContext<Application>().contentResolver
        val scaleKey = Settings.Global.ANIMATOR_DURATION_SCALE
        try {
            // Restore Robolectric's animator gate and the exact original setting,
            // including the distinction between an absent setting and numeric default.
            Settings.Global.putFloat(resolver, scaleKey, previousAnimatorScale)
        } finally {
            Settings.Global.putString(resolver, scaleKey, originalAnimatorScaleSetting)
        }
    }

    @Test
    fun liveToolbarMenuIsDisabledUntilCompleteDraftAndEnabledByQueuedRebuild() {
        val controller = start()
        val activity = controller.get()
        val toolbar = activity.findViewById<androidx.appcompat.widget.Toolbar>(
            app.smallthings.email.android.R.id.toolbar,
        )
        val menu = toolbar.menu
        val session = sessions.single()
        session.local(partial())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))

        assertNotNull(menu.findItem(R.id.save))
        assertNotNull(menu.findItem(R.id.send))
        assertNotNull(menu.findItem(R.id.openpgp_inline_enable))
        assertFalse(menu.findItem(R.id.save).isEnabled)
        assertFalse(menu.findItem(R.id.send).isEnabled)
        assertFalse(menu.findItem(R.id.openpgp_inline_enable).isVisible)

        session.finishDownload()
        session.local(complete())
        session.decoded(viewInfo(fullText))
        // Exercise the Activity's queued menu invalidation, not a hand-built menu
        // or a direct prepare call that bypasses ToolbarActionBar reinflation.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))

        assertSame(menu, toolbar.menu)
        assertTrue(menu.findItem(R.id.save).isEnabled)
        assertTrue(menu.findItem(R.id.send).isEnabled)
        assertFalse(menu.findItem(R.id.openpgp_inline_enable).isVisible)
        assertEquals(fullText, body(activity).text.toString())
        assertNoWrites()
        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "en-rUS-w760dp-h860dp")
    fun mountedDraftAtLargeTextKeepsStartTitleIconsFocusAndRecipientError() {
        val oldScale = RuntimeEnvironment.getFontScale()
        try {
            RuntimeEnvironment.setFontScale(2f)
            val controller = start()
            try {
                val activity = controller.get()
                val session = sessions.single()
                session.local(complete())
                session.decoded(viewInfo(fullText))
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
                assertEquals(2f, activity.resources.configuration.fontScale, 0f)
                val toolbar = activity.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
                assertEquals(activity.getString(R.string.compose_title_compose), toolbar.title.toString())
                val density = activity.resources.displayMetrics.density
                val width = (760 * density).roundToInt()
                toolbar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                toolbar.layout(0, 0, width, toolbar.measuredHeight)
                val header = toolbar.getChildAt(0) as ComposerTopBarLayout
                val gap = (4 * density).roundToInt()
                val inset = (12 * density).roundToInt()
                assertEquals(maxOf(inset, header.navigationView.right + gap), header.titleView.left)
                assertTrue(header.titleView.right <= header.actionView.left - gap)
                for (id in listOf(R.id.add_attachment, R.id.send)) {
                    val item = toolbar.menu.findItem(id)
                    val action = toolbar.findViewById<ToolbarIconAction>(id)
                    assertNotNull(item.icon)
                    assertNotNull(action.drawable)
                    assertEquals(item.title, action.contentDescription)
                    assertTrue(action.isShown && action.isEnabled)
                }
                assertTrue(body(activity).hasFocus())
                assertEquals(fullText, body(activity).text.toString())
                val subject = activity.findViewById<EditText>(R.id.subject)
                val initialSubject = subject.text.toString()
                assertTrue(subject.requestFocus())
                subject.setSelection(initialSubject.length)
                val editorInfo = EditorInfo()
                val input = requireNotNull(subject.onCreateInputConnection(editorInfo))
                assertEquals(EditorInfo.IME_ACTION_NEXT, editorInfo.imeOptions and EditorInfo.IME_MASK_ACTION)
                assertTrue(input.setComposingText(" dra", 1))
                assertTrue(input.commitText(" draft", 1))
                assertEquals("$initialSubject draft", subject.text.toString())
                assertSame(body(activity), subject.focusSearch(View.FOCUS_FORWARD))
                val callbacks = ReflectionHelpers.getField<Any>(activity, "messageLoaderCallbacks")
                val recipients = ReflectionHelpers.getField<RecipientMvpView>(callbacks, "recipientMvpView")
                recipients.showCcUncompletedError()
                val cc = activity.findViewById<View>(R.id.cc)
                assertTrue(cc.isShown && cc.hasFocus())
                val info = cc.createAccessibilityNodeInfo()
                assertTrue(info.isContentInvalid)
                assertEquals(activity.getString(R.string.compose_error_incomplete_recipient), info.error.toString())
                assertNoWrites()
            } finally {
                controller.pause().stop().destroy()
            }
        } finally {
            RuntimeEnvironment.setFontScale(oldScale)
        }
    }

    @Test
    fun visiblePlainQuoteAndInlinePgpOverrideFixedHtmlIndependently() {
        val controller = start()
        try {
            val activity = controller.get()
            val session = sessions.single()
            session.local(complete())
            session.decoded(viewInfo("Saved plain draft without format metadata"))
            val quote = ReflectionHelpers.getField<QuotedMessagePresenter>(activity, "quotedMessagePresenter")

            fun checkFormat(expected: SimpleMessageFormat) {
                activity.updateMessageFormat()
                assertEquals(expected, ReflectionHelpers.getField<SimpleMessageFormat>(activity, "currentMessageFormat"))
            }

            assertTrue(quote.isForcePlainText)
            checkFormat(SimpleMessageFormat.HTML)
            quote.showOrHideQuotedText(QuoteMode.SHOW)
            checkFormat(SimpleMessageFormat.TEXT)
            quote.showOrHideQuotedText(QuoteMode.HIDE)
            checkFormat(SimpleMessageFormat.HTML)

            activity.onOpenPgpInlineChange(true)
            checkFormat(SimpleMessageFormat.TEXT)
            activity.onOpenPgpInlineChange(false)
            checkFormat(SimpleMessageFormat.HTML)
            assertNoWrites()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun fullDraftTailAndUserEditReachSavedMimeWithoutSavingThePartialPrefix() {
        val controller = start()
        val activity = controller.get()
        val session = sessions.single()
        session.local(partial())
        assertEquals("", body(activity).text.toString())
        verify(mail).loadMessageRemote(accountId, reference.folderId, reference.uid, session.helper.downloadMessageListener)
        assertNoWrites()

        session.finishDownload()
        session.local(complete())
        session.decoded(viewInfo(fullText))
        assertEquals(fullText, body(activity).text.toString())
        body(activity).append("\nuser edit")
        activity.saveDraftEventually()
        controller.pause()
        drainTasks()

        val saved = argumentCaptor<Message>()
        verify(mail).saveComposerDraft(eq(accountId), saved.capture(), eq(42L), isNull(), any())
        assertNotNull(MimeUtility.findFirstPartByMimeType(saved.firstValue, "text/html"))
        val savedText = savedPlainText(saved.firstValue)
        assertEquals((fullText + "\nuser edit").replace("\n", "\r\n"), savedText)
        assertTrue(savedText.contains(tail))
        verify(mail, never()).deleteDraft(any(), any())
        verify(mail, never()).deleteDraftSkippingTrashFolder(any(), any())
        controller.stop().destroy()
    }

    @Test
    fun pendingDraftCannotSaveOrSendAndBackLeavesOriginalIntact() {
        val controller = start()
        val activity = controller.get()
        sessions.single().local(partial())
        body(activity).setText("Synthetic stale restored text")
        activity.saveDraftEventually()
        activity.performSendAfterChecks()
        activity.onOptionsItemSelected(menuItem(R.id.save))
        activity.onBackPressed()
        controller.pause()
        drainTasks()

        assertTrue(activity.isFinishing)
        assertNoWrites()
        controller.stop().destroy()
    }

    @Test
    fun initialFetchFailureFinishesWithoutSavingAndLateResultCannotBind() {
        val controller = start()
        val activity = controller.get()
        val session = sessions.single()
        session.local(partial())
        session.helper.downloadMessageListener.loadMessageRemoteFailed(
            accountId, reference.folderId, reference.uid, IOException("Synthetic offline"),
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(activity.isFinishing)
        // A queued decode callback must not revive a finishing initial editor.
        session.activityCallbacks.onMessageViewInfoLoadFinished(viewInfo(fullText))
        assertEquals("", body(activity).text.toString())
        controller.pause()
        drainTasks()
        assertNoWrites()
        controller.stop().destroy()
    }

    @Test
    fun completedFetchStillPartialCannotEstablishSaveableEditor() {
        val controller = start()
        val activity = controller.get()
        val session = sessions.single()
        session.local(partial())
        session.finishDownload()
        session.local(partial())
        assertTrue(activity.isFinishing)
        controller.pause()
        drainTasks()
        assertNoWrites()
        controller.stop().destroy()
    }

    @Test
    fun pendingRotationLoadsFullBodyAfterSavedViewHierarchyIsRestored() {
        val controller = start()
        sessions.single().local(partial())
        automaticFullDelivery = true

        controller.recreate()

        assertEquals(2, sessions.size)
        assertEquals(fullText, body(controller.get()).text.toString())
        assertNoWrites()
        controller.pause().stop().destroy()
    }

    @Test
    fun initializedRotationPreservesUnsavedEditsAndDoesNotBindServerSnapshotAgain() {
        val controller = start()
        val initial = sessions.single()
        initial.local(complete())
        initial.decoded(viewInfo(fullText))
        body(controller.get()).append("\nunsaved local edit")

        controller.recreate()

        assertEquals(1, sessions.size)
        assertEquals(fullText + "\nunsaved local edit", body(controller.get()).text.toString())
        assertNoWrites()
        controller.pause()
        drainTasks()
        val saved = argumentCaptor<Message>()
        verify(mail).saveComposerDraft(eq(accountId), saved.capture(), eq(42L), isNull(), any())
        assertTrue(savedPlainText(saved.firstValue)
            .contains(tail + "\r\nunsaved local edit"))
        controller.stop().destroy()
    }

    @Test
    fun laterAttachmentRefreshPreservesEditsAndFocusedSubject() {
        val controller = start()
        val session = sessions.single()
        session.local(complete())
        session.decoded(viewInfo(fullText))
        body(controller.get()).append("\nunsaved local edit")

        val subject = controller.get().findViewById<EditText>(R.id.subject)
        assertTrue(subject.requestFocus())
        session.activityCallbacks.onMessageViewInfoLoadFinished(viewInfo(fullText))

        assertEquals(fullText + "\nunsaved local edit", body(controller.get()).text.toString())
        assertTrue(subject.hasFocus())
        assertNoWrites()
        controller.pause()
        drainTasks()
        controller.stop().destroy()
    }


    @Test
    fun attachmentReloadFailureAllowsAnotherExplicitSaveAttempt() {
        assertAttachmentRefreshCanRetry { session, _ -> session.activityCallbacks.onMessageDataLoadFailed() }
    }

    @Test
    fun attachmentDecodeFailureAllowsAnotherExplicitSaveAttempt() {
        assertAttachmentRefreshCanRetry { session, info -> session.activityCallbacks.onMessageViewInfoLoadFailed(info) }
    }

    @Test
    fun encryptedRefreshWithoutProviderPreservesEditsAndAllowsAnotherSaveAttempt() {
        val encrypted = viewInfo("-----BEGIN PGP MESSAGE-----\nfixture").message
        val unreadable = draftExtractor().extractMessageForView(encrypted, null, false)
        assertNull(unreadable.attachments)
        assertEquals(CryptoResultAnnotation.CryptoError.OPENPGP_ENCRYPTED_NO_PROVIDER,
            unreadable.cryptoResultAnnotation.errorType)

        assertAttachmentRefreshCanRetry { session, _ -> session.activityCallbacks.onMessageViewInfoLoadFinished(unreadable) }
    }

    @Test
    fun undecodedEncryptedEnvelopeCannotSatisfyPendingDraftAttachments() {
        val envelope = viewInfo("-----BEGIN PGP MESSAGE-----\nfixture").message
        val raw = draftExtractor().extractMessageForView(envelope, null, true)
        assertFalse(raw.hasDecodedDraftAttachmentList)
        assertAttachmentRefreshCanRetry { session, _ -> session.activityCallbacks.onMessageViewInfoLoadFinished(raw) }
    }

    private fun draftExtractor(parts: AttachmentInfoExtractor = mock()): MessageViewInfoExtractor {
        val html = HtmlProcessor(emptySet(), mock { on { headHtml } doReturn "" })
        val processor = mock<HtmlProcessorFactory> { on { create(any()) } doReturn html }
        return MessageViewInfoExtractorFactory(parts, processor, mock())
            .create(HtmlSettings(useDarkMode = false))
    }

    @Test
    fun decryptedAttachmentRefreshResumesOneSaveWithEditedBodyAndExactBytes() {
        scheduleRecoveryOnTestWorker()
        val host = start()
        val activity = host.get()
        val session = sessions.single()
        val bytes = byteArrayOf(4, 2, 1, 3)
        val file = java.io.File.createTempFile("decrypted-part", null, activity.cacheDir)
        try {
            file.writeBytes(bytes)
            val loaders = mock<LoaderManager>()
            lateinit var copyCallback: LoaderCallbacks<ComposerAttachment>
            doAnswer { copyCallback = it.getArgument(2); null }.whenever(loaders)
                .initLoader(any(), any(), any<LoaderCallbacks<ComposerAttachment>>())
            val presenter = AttachmentPresenter(activity, activity.attachmentMvpView, loaders, activity)
            ReflectionHelpers.setField(activity, "attachmentPresenter", presenter)

            val encrypted = viewInfo("-----BEGIN PGP MESSAGE-----\nfixture").message.apply {
                setFlag(Flag.X_DOWNLOADED_FULL, true)
            }
            val part = bodypart("application/octet-stream", "part")
            val decrypted = multipart("mixed", bodypart("text/plain", "draft"), part)
            val result = CryptoResultAnnotation.createOpenPgpResultAnnotation(
                OpenPgpDecryptionResult(OpenPgpDecryptionResult.RESULT_ENCRYPTED), null, null, null, decrypted, false,
            )
            val annotations = MessageCryptoAnnotations().apply { put(encrypted, result) }
            val metadata = AttachmentViewInfo("application/octet-stream", "part.bin", bytes.size.toLong(),
                android.net.Uri.parse("content://fixture/decrypted"), false, part, false)
            val parts = mock<AttachmentInfoExtractor>()
            whenever(parts.extractAttachmentInfoForView(eq(listOf(part)))).thenReturn(listOf(metadata))
            val extractor = draftExtractor(parts)
            val initial = extractor.extractMessageForView(encrypted, annotations, true)
            assertTrue(initial.hasDecodedDraftAttachmentList)
            assertSame(metadata, initial.attachments.single())
            session.local(complete())
            session.decoded(initial)
            body(activity).setText("edited while downloading")
            activity.onOptionsItemSelected(menuItem(R.id.save))
            assertNoWrites()

            metadata.setContentAvailable()
            val refreshed = extractor.extractMessageForView(encrypted, annotations, true)
            session.activityCallbacks.onMessageViewInfoLoadFinished(refreshed)
            assertEquals("edited while downloading", body(activity).text.toString())
            assertNoWrites()
            val loaded = (presenter.attachments.single() as ComposerAttachment).deriveWithLoadComplete(file.absolutePath)
            shadowOf(Looper.getMainLooper()).runPaused {
                copyCallback.onLoadFinished(mock(), loaded)
                drainTasks()
            }
            val saved = argumentCaptor<Message>()
            verify(mail, times(1)).saveComposerDraft(eq(accountId), saved.capture(), eq(42L), anyOrNull(), any())
            val savedBody = saved.firstValue.body as app.smallthings.email.legacy.mail.Multipart
            val text = savedPlainText(savedBody.getBodyPart(0))
            assertEquals("edited while downloading", text.trimEnd())
            assertArrayEquals(bytes, savedBody.getBodyPart(1).body.inputStream.use { it.readBytes() })
            verify(mail, never()).deleteDraft(any(), any())
            verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
        } finally {
            host.pause().stop().destroy()
            file.delete()
        }
    }

    @Test
    fun synchronousAttachmentRetryFailureBlocksSaveAndSend() {
        assertAttachmentRefreshCanRetry(synchronousRetryFailure = true) { session, _ ->
            session.activityCallbacks.onMessageDataLoadFailed()
        }
    }

    class UnavailableCryptoPromptCompose : MessageCompose() {
        var launchAttempts = 0
            private set

        override fun startIntentSenderForResult(
            intent: IntentSender, requestCode: Int, fillInIntent: Intent?, flagsMask: Int,
            flagsValues: Int, extraFlags: Int, options: Bundle?,
        ) {
            launchAttempts++
            throw IntentSender.SendIntentException("synthetic provider launch failure")
        }
    }

    @Test
    fun initialCompleteEncryptedDraftWithoutProviderCannotInitializeOrWrite() {
        val result = initialWorkerDraft("-----BEGIN PGP MESSAGE-----\nfixture", providerConfigured = false)
        assertEquals(CryptoResultAnnotation.CryptoError.OPENPGP_ENCRYPTED_NO_PROVIDER, result.cryptoResultAnnotation.errorType)
        assertNull(result.attachments)
        assertInitialUnreadableDraftRejected(result)
    }

    @Test
    fun initialCompleteEncryptedDraftWithProviderAndNoDecryptionCannotInitializeOrWrite() {
        val result = initialWorkerDraft("-----BEGIN PGP MESSAGE-----\nfixture", providerConfigured = true)
        assertNull(result.cryptoResultAnnotation)
        assertNotNull(result.attachments)
        assertInitialUnreadableDraftRejected(result)
    }

    @Test
    fun initialCompletePlainDraftFromWorkerOpensWithItsBody() {
        val expected = "Readable saved draft"
        val result = initialWorkerDraft(expected, providerConfigured = false)
        assertFalse(result.isMessageIncomplete)
        assertTrue(result.hasDecodedDraftAttachmentList)
        val host = start()
        try {
            val session = sessions.single()
            session.local(complete())
            session.decoded(result)
            assertFalse(host.get().isFinishing)
            assertEquals(expected, body(host.get()).text.toString())
            assertTrue(ReflectionHelpers.getField(host.get(), "relatedMessageProcessed"))
        } finally {
            host.pause().stop().destroy()
        }
        drainTasks()
        assertNoWrites()
    }

    private fun initialWorkerDraft(text: String, providerConfigured: Boolean): MessageViewInfo {
        val saved = viewInfo(text).message.apply { setFlag(Flag.X_DOWNLOADED_FULL, true) }
        return draftExtractor().extractMessageForView(saved, null, providerConfigured)
    }

    private fun assertInitialUnreadableDraftRejected(result: MessageViewInfo) {
        assertFalse(result.isMessageIncomplete)
        assertFalse(result.hasDecodedDraftAttachmentList)
        val host = start()
        val activity = host.get()
        try {
            val session = sessions.single()
            session.local(complete())
            session.decoded(result)
            assertTrue(activity.isFinishing)
            assertEquals("", body(activity).text.toString())
            assertFalse(ReflectionHelpers.getField(activity, "relatedMessageProcessed"))
        } finally {
            host.pause().stop().destroy()
        }
        drainTasks()
        assertNoWrites()
    }

    @Test
    fun malformedAutoDraftDoesNotBindTheEnvelopeOrStartAttachmentWork() {
        val host = start()
        val activity = host.get()
        try {
            val session = sessions.single()
            session.local(complete())
            val invalid = viewInfo("Do not mount")
            invalid.message.setHeader("X-K9mail-Identity", "!f=AUTO")
            invalid.message.setHeader("Content-ID", "><")
            val attachments = mock<AttachmentPresenter>()
            ReflectionHelpers.setField(activity, "attachmentPresenter", attachments)
            session.decoded(invalid)
            assertTrue(activity.isFinishing)
            assertEquals("", activity.findViewById<EditText>(R.id.subject).text.toString())
            assertEquals("", body(activity).text.toString())
            assertNull(ReflectionHelpers.getField<Long?>(activity, "draftMessageId"))
            assertNull(ReflectionHelpers.getField<MessageViewInfo?>(activity, "currentMessageViewInfo"))
            assertFalse(ReflectionHelpers.getField(activity, "relatedMessageProcessed"))
            verify(attachments, never()).processDraftMessage(any())
        } finally {
            host.pause().stop().destroy()
        }
        drainTasks()
        assertNoWrites()
    }

    @Test
    fun unavailableCryptoPromptDoesNotInitializeAnIncompleteEditor() {
        val host = start(UnavailableCryptoPromptCompose::class.java)
        val activity = host.get()
        val session = sessions.single()
        try {
            session.local(complete())
            deliverUnavailableCryptoPrompt(session)
            assertEquals(1, activity.launchAttempts)
            assertTrue(activity.isFinishing)
            assertEquals("", body(activity).text.toString())
            drainTasks()
            assertNoWrites()
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test
    fun unavailableCryptoPromptCancelsThePendingSaveAndLeavesEditedDraftAvailableToRetry() {
        val host = start(UnavailableCryptoPromptCompose::class.java)
        val activity = host.get()
        val session = sessions.single()
        try {
            session.local(complete())
            val info = viewInfo("existing draft")
            val missing = AttachmentViewInfo("application/octet-stream", "part.bin", 1L,
                android.net.Uri.parse("content://fixture/missing"), false, null, false)
            session.decoded(MessageViewInfo(info.message, false, info.message, "Draft", false, "existing draft",
                null, listOf(missing), null, null, null, emptyList(), null))
            body(activity).append(" edited")
            val subject = activity.findViewById<EditText>(R.id.subject)
            assertTrue(subject.requestFocus())
            activity.onOptionsItemSelected(menuItem(R.id.save))
            verify(mail).loadMessageRemote(accountId, reference.folderId, reference.uid, session.helper.downloadMessageListener)
            ShadowToast.reset()
            deliverUnavailableCryptoPrompt(session)
            assertEquals(1, activity.launchAttempts)
            assertTrue(ShadowToast.showedToast(activity.getString(R.string.status_loading_error)))
            assertFalse(ShadowToast.showedToast(activity.getString(R.string.status_invalid_id_error)))
            assertFalse(activity.isFinishing)
            assertTrue(subject.hasFocus())
            assertEquals("existing draft edited", body(activity).text.toString())
            activity.onOptionsItemSelected(menuItem(R.id.save))
            verify(mail, times(2)).loadMessageRemote(accountId, reference.folderId, reference.uid,
                session.helper.downloadMessageListener)
            drainTasks()
            assertNoWrites()
        } finally {
            host.pause().stop().destroy()
        }
    }

    private fun deliverUnavailableCryptoPrompt(session: LoadSession) {
        val activity = session.owner
        val crypto = MessageCryptoHelper(activity, mock(), mock(), "fixture.provider")
        val callback = ReflectionHelpers.getField<MessageCryptoCallback>(session.helper, "messageCryptoCallback")
        ReflectionHelpers.setField(crypto, "callback", callback)
        ReflectionHelpers.setField(session.helper, "messageCryptoHelper", crypto)
        val fragmentManager = activity.supportFragmentManager
        val retain = RetainFragment.findOrCreate<MessageCryptoHelper>(fragmentManager, "crypto_helper_${reference.hashCode()}")
        retain.data = crypto
        fragmentManager.executePendingTransactions()
        val pending = PendingIntent.getActivity(activity, 1, Intent(activity, UnavailableCryptoPromptCompose::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        try {
            ReflectionHelpers.callInstanceMethod<Unit>(crypto, "callbackPendingIntent",
                ReflectionHelpers.ClassParameter.from(PendingIntent::class.java, pending))
            crypto.resumeCryptoOperationIfNecessary()
            assertNull(ReflectionHelpers.getField<MessageCryptoHelper?>(session.helper, "messageCryptoHelper"))
            assertFalse(retain.hasData())
        } finally {
            pending.cancel()
        }
    }

    private fun assertAttachmentRefreshCanRetry(
        synchronousRetryFailure: Boolean = false,
        fail: (LoadSession, MessageViewInfo) -> Unit,
    ) {
        val controller = start()
        val activity = controller.get()
        val session = sessions.single()
        session.local(complete())
        val info = viewInfo(fullText)
        val missing = AttachmentViewInfo("application/octet-stream", "part.bin", 1L,
            android.net.Uri.parse("content://fixture/missing"), false, null, false)
        session.decoded(MessageViewInfo(info.message, false, info.message, "Draft", false, fullText,
            null, listOf(missing), null, null, null, emptyList(), null))
        verify(mail).loadMessageRemote(accountId, reference.folderId, reference.uid, session.helper.downloadMessageListener)
        body(activity).append(" edited")
        activity.onOptionsItemSelected(menuItem(R.id.save))
        fail(session, info)
        if (synchronousRetryFailure) {
            doAnswer { session.activityCallbacks.onMessageDataLoadFailed(); null }.whenever(mail)
                .loadMessageRemote(accountId, reference.folderId, reference.uid, session.helper.downloadMessageListener)
        }
        activity.onOptionsItemSelected(menuItem(R.id.save))
        verify(mail, times(2)).loadMessageRemote(accountId, reference.folderId, reference.uid,
            session.helper.downloadMessageListener)
        if (synchronousRetryFailure) {
            drainTasks()
            assertNoWrites()
            activity.onOptionsItemSelected(menuItem(R.id.send))
            verify(mail, times(3)).loadMessageRemote(accountId, reference.folderId, reference.uid,
                session.helper.downloadMessageListener)
        }
        assertEquals(fullText + " edited", body(activity).text.toString())
        controller.pause()
        drainTasks()
        assertNoWrites()
        verify(mail, never()).prepareComposerSend(any(), any(), any(), anyOrNull(), anyOrNull())
        controller.stop().destroy()
    }

    @Test
    fun completedRetainedBuilderSavesUsingRestoredDraftIdExactlyOnce() {
        assertRetainedBuilderRestoration(completedBeforeRestore = true)
    }

    @Test
    fun pendingRetainedBuilderStillDeliversAfterRotationUsingRestoredDraftId() {
        assertRetainedBuilderRestoration(completedBeforeRestore = false)
    }

    private fun assertRetainedBuilderRestoration(completedBeforeRestore: Boolean) {
        val controller = start()
        val session = sessions.single()
        session.local(complete())
        session.decoded(viewInfo(fullText))
        val activity = controller.get()
        body(activity).append("\nretained edit")
        val builder = org.robolectric.util.ReflectionHelpers.callInstanceMethod<app.smallthings.email.legacy.message.MessageBuilder>(
            activity, "createMessageBuilder",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(java.lang.Boolean.TYPE, true),
        )
        org.robolectric.util.ReflectionHelpers.setField(activity, "currentMessageBuilder", builder)
        builder.detachCallback()
        // Queue at the real builder's worker/result boundary; no Activity callback is faked.
        val result = viewInfo(fullText + "\nretained edit").message as MimeMessage
        fun completeBuild() {
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                builder, "queueMessageBuildSuccess",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(MimeMessage::class.java, result),
            )
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(builder, "deliverResult")
        }
        if (completedBeforeRestore) completeBuild()

        controller.recreate()

        if (!completedBeforeRestore) completeBuild()
        drainTasks()
        verify(mail).saveComposerDraft(eq(accountId), same(result), eq(42L), isNull(), any())
        assertEquals(1, sessions.size)
        controller.pause()
        drainTasks()
        verify(mail, times(1)).saveComposerDraft(any(), any(), anyOrNull(), anyOrNull(), any())
        verify(mail, never()).deleteDraft(any(), any())
        verify(mail, never()).deleteDraftSkippingTrashFolder(any(), any())
        controller.stop().destroy()
    }


    @Test
    fun reopenedDraftHighlightsTheSavedAliasAndRetainsTheEditedSubject() {
        val sharedReplyTo = "shared@example.invalid"
        val draftReplyTo = listOf("project@example.invalid", sharedReplyTo)
        val defaultIdentity = identity.copy(replyTo = sharedReplyTo)
        val alias = identity.copy(
            description = "Project mailbox",
            name = "Project author",
            replyTo = draftReplyTo.joinToString(", "),
        )
        val owner = account.copy(identities = listOf(defaultIdentity, alias))
        whenever(accounts.findById(accountId)).thenReturn(owner)
        whenever(accounts.findAll()).thenReturn(listOf(owner))

        val first = start()
        val draft = try {
            val activity = first.get()
            sessions.single().local(complete())
            sessions.single().decoded(viewInfo("Draft body"))
            ReflectionHelpers.callInstanceMethod<Unit>(
                activity, "onAccountChosen",
                ReflectionHelpers.ClassParameter.from(app.smallthings.email.core.android.account.LegacyAccount::class.java, owner),
                ReflectionHelpers.ClassParameter.from(Identity::class.java, alias),
            )
            activity.findViewById<EditText>(R.id.subject).setText("Project notes")
            activity.onOptionsItemSelected(menuItem(R.id.save))
            drainTasks()
            val saved = argumentCaptor<Message>()
            verify(mail).saveComposerDraft(eq(accountId), saved.capture(), eq(42L), isNull(), any())
            saved.firstValue
        } finally {
            first.pause().stop().destroy()
        }
        assertEquals(alias.name, draft.from.single().personal)
        assertEquals(draftReplyTo, draft.replyTo.map { it.address })
        val reopened = start()
        try {
            sessions.last().local(complete())
            sessions.last().decoded(MessageViewInfo(draft, false, draft, draft.subject, false, "Draft body", null,
                emptyList(), null, null, null, emptyList(), null))
            val activity = reopened.get()
            assertEquals("Project notes", activity.findViewById<EditText>(R.id.subject).text.toString())
            val replyTo = activity.findViewById<RecipientSelectView>(R.id.reply_to)
            assertTrue(replyTo.isShown)
            assertEquals(draftReplyTo, replyTo.addresses.map { it.address })
            val from = activity.findViewById<ViewGroup>(R.id.identity_dropdown)
            val field = from.descendants.filterIsInstance<NativeDropdown<*>>().single()
            val content = ReflectionHelpers.getField<smallthingz.ui.common.DropdownContent<Any?>>(field, "content")
            val selectedIndex = content.options.indexOf(content.selected)
            assertEquals(1, selectedIndex)
        } finally {
            reopened.pause().stop().destroy()
        }
    }

    @Test
    fun ambiguousDraftIdentitySurvivesRecreationUntilAConfiguredSenderIsChosen() {
        val sharedReplyTo = "shared@example.invalid"
        val draftReplyTo = listOf("project@example.invalid", sharedReplyTo)
        val defaultIdentity = identity.copy(replyTo = sharedReplyTo)
        val alternate = identity.copy(replyTo = "alternate@example.invalid")
        val owner = account.copy(identities = listOf(defaultIdentity, alternate))
        whenever(accounts.findById(accountId)).thenReturn(owner)
        whenever(accounts.findAll()).thenReturn(listOf(owner))

        fun selectedIndex(activity: MessageCompose): Int {
            val host = activity.findViewById<ViewGroup>(R.id.identity_dropdown)
            val field = host.descendants.filterIsInstance<NativeDropdown<*>>().single()
            val content = ReflectionHelpers.getField<smallthingz.ui.common.DropdownContent<Any?>>(field, "content")
            val selectedIndex = content.options.indexOf(content.selected)
            return selectedIndex
        }

        val first = start()
        val intent = first.get().intent
        val state = Bundle()
        try {
            sessions.single().local(complete())
            val draft = viewInfo("Draft body")
            draft.message.setHeader("Reply-To", draftReplyTo.joinToString(", "))
            sessions.single().decoded(draft)
            assertEquals(-1, selectedIndex(first.get()))
        } finally {
            first.pause().saveInstanceState(state).stop().destroy()
        }

        val restored = Robolectric.buildActivity(MessageCompose::class.java, intent)
            .create(state).start().restoreInstanceState(state).postCreate(state).resume().visible()
        try {
            val activity = restored.get()
            assertEquals(-1, selectedIndex(activity))
            val replyTo = activity.findViewById<RecipientSelectView>(R.id.reply_to)
            assertEquals(draftReplyTo, replyTo.addresses.map { it.address })
            ReflectionHelpers.callInstanceMethod<Unit>(
                activity, "onAccountChosen",
                ReflectionHelpers.ClassParameter.from(app.smallthings.email.core.android.account.LegacyAccount::class.java, owner),
                ReflectionHelpers.ClassParameter.from(Identity::class.java, alternate),
            )
            assertEquals(1, selectedIndex(activity))
            assertEquals(draftReplyTo + "alternate@example.invalid", replyTo.addresses.map { it.address })
        } finally {
            restored.pause().stop().destroy()
        }
    }

    @Test
    fun pendingAccountChoiceCannotSaveOrDeleteTheOriginalDraft() {
        val controller = start()
        val activity = controller.get()
        sessions.single().local(partial())
        // Model an existing draft ID restored alongside an incomplete initial editor.
        org.robolectric.util.ReflectionHelpers.setField(activity, "draftMessageId", 42L)
        body(activity).setText("Incomplete restored editor")
        val alternate = account.copy(id = AccountIdFactory.create())
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
            activity, "onAccountChosen",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                app.smallthings.email.core.android.account.LegacyAccount::class.java, alternate,
            ),
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Identity::class.java, identity),
        )
        controller.pause()
        drainTasks()
        assertNoWrites()
        assertEquals(account, org.robolectric.util.ReflectionHelpers.getField<Any>(activity, "account"))
        controller.stop().destroy()
    }

    @Test
    fun pendingDiscardCallbackLeavesOriginalDraftUntouched() {
        val controller = start()
        val activity = controller.get()
        sessions.single().local(partial())
        org.robolectric.util.ReflectionHelpers.setField(activity, "draftMessageId", 42L)

        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(activity, "onDiscard")
        controller.pause()
        drainTasks()

        assertTrue(activity.isFinishing)
        assertNoWrites()
        controller.stop().destroy()
    }


    @Test
    fun initialDecodeFailureCallbackFinishesWithoutSavingOrDeleting() {
        val controller = start()
        val activity = controller.get()
        val session = sessions.single()
        session.local(complete())

        // Exercise the actual Activity failure callback, not the decoder implementation.
        session.activityCallbacks.onMessageViewInfoLoadFailed(viewInfo(fullText))
        controller.pause()
        drainTasks()

        assertTrue(activity.isFinishing)
        assertEquals("", body(activity).text.toString())
        assertNoWrites()
        controller.stop().destroy()
    }

    private fun start(): ActivityController<MessageCompose> = start(MessageCompose::class.java)

    private fun <T : MessageCompose> start(
        type: Class<T>,
        action: String = MessageCompose.ACTION_EDIT_DRAFT,
        source: MessageReference? = reference,
    ): ActivityController<T> {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val intent = Intent(context, type).setAction(action)
        if (source == null) {
            intent.putExtra(MessageCompose.EXTRA_ACCOUNT, accountId.toString())
        } else {
            intent.putExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE, source.toIdentityString())
        }
        return Robolectric.buildActivity(type, intent).setup().visible()
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun composeEncryptionStatusNamesTheClickableNodeAndTracksDisplayState() {
        val controller = start()
        try {
            val activity = controller.get()
            val callbacks = ReflectionHelpers.getField<Any>(activity, "messageLoaderCallbacks")
            val recipientView = ReflectionHelpers.getField<RecipientMvpView>(callbacks, "recipientMvpView")
            val presenter = mock<RecipientPresenter>()
            recipientView.setPresenter(presenter)
            val status = activity.findViewById<View>(R.id.crypto_status)

            val visibleStates = listOf(
                CryptoStatusDisplayType.AVAILABLE to "Available, off",
                CryptoStatusDisplayType.SIGN_ONLY to activity.getString(R.string.openpgp_dialog_sign_only_title),
                CryptoStatusDisplayType.ENABLED to "On",
                CryptoStatusDisplayType.ENABLED_TRUSTED to "On, recipient keys confirmed",
                CryptoStatusDisplayType.ENABLED_ERROR to activity.getString(R.string.openpgp_enabled_error_title),
                CryptoStatusDisplayType.ERROR to "Error",
            )
            visibleStates.forEach { (displayType, expectedDescription) ->
                recipientView.showCryptoStatus(displayType)
                val node = AccessibilityNodeInfoCompat.wrap(status.createAccessibilityNodeInfo())
                assertTrue(node.isClickable)
                assertTrue(status.isImportantForAccessibility)
                assertEquals(
                    displayType.name,
                    activity.getString(R.string.openpgp_encryption),
                    node.contentDescription?.toString(),
                )
                assertEquals(displayType.name, expectedDescription, node.stateDescription?.toString())
            }

            listOf(
                CryptoStatusDisplayType.UNCONFIGURED,
                CryptoStatusDisplayType.UNINITIALIZED,
                CryptoStatusDisplayType.UNAVAILABLE,
            ).forEach { displayType ->
                recipientView.showCryptoStatus(displayType)
                val node = AccessibilityNodeInfoCompat.wrap(status.createAccessibilityNodeInfo())
                assertFalse(displayType.name, status.isImportantForAccessibility)
                assertNull(displayType.name, node.stateDescription)
                recipientView.showCryptoStatus(CryptoStatusDisplayType.AVAILABLE)
                assertTrue(status.isImportantForAccessibility)
                val restoredNode = AccessibilityNodeInfoCompat.wrap(status.createAccessibilityNodeInfo())
                assertEquals("Available, off", restoredNode.stateDescription?.toString())
            }

            assertTrue(status.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            verify(presenter).onClickCryptoStatus()
            assertNoWrites()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun narrowComposerKeepsTheSubjectEditableAndDropsFullWidthEditorUnderlines() {
        val controller = start()
        try {
            val activity = controller.get()
            val subject = activity.findViewById<EditText>(R.id.subject)
            val field = subject.ancestors.filterIsInstance<MailFormEditor>().first()
            val text = "A long draft subject that needs to scroll horizontally. ".repeat(4)
            subject.setText(text)
            subject.setSelection(5, 12)

            val width = (220 * activity.resources.displayMetrics.density).toInt()
            field.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            field.layout(0, 0, width, field.measuredHeight)

            assertEquals(width - field.paddingLeft - field.paddingRight, subject.width)
            assertEquals(1, subject.maxLines)
            assertEquals(text, subject.text.toString())
            assertEquals(5, subject.selectionStart)
            assertEquals(12, subject.selectionEnd)
            assertEquals(EditorInfo.IME_ACTION_NEXT, subject.imeOptions and EditorInfo.IME_MASK_ACTION)
            assertEquals(R.id.message_content, subject.nextFocusForwardId)
            listOf(R.id.message_content, R.id.quoted_text, R.id.upper_signature, R.id.lower_signature).forEach { id ->
                assertNull(activity.findViewById<EditText>(id).background)
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun sentFolderConfirmationAppliesOnlyToOneAttemptForItsAccount() {
        scheduleRecoveryOnTestWorker()
        whenever(accounts.findById(accountId)).thenReturn(account.copy(isUploadSentMessages = true, sentFolderId = null))
        val controller = start()
        try {
            val activity = controller.get()
            sessions.single().local(complete())
            sessions.single().decoded(viewInfo("draft with no Sent folder"))
            whenever(mail.queueComposerSend(eq(accountId), any(), any(), any(), isNull())).thenReturn(false, true)
            val manager = activity.supportFragmentManager
            fun confirm(id: String?) {
                manager.setFragmentResult(
                    SentFolderNotFoundConfirmationDialogFragmentFactory.RESULT_CODE_SEND_AND_DELETE_REQUEST_KEY,
                    Bundle().apply { putString(SentFolderNotFoundConfirmationDialogFragmentFactory.ACCOUNT_UUID_ARG, id) },
                )
                drainTasks()
            }

            activity.performSendAfterChecks()
            verify(sentWarning).show(accountId.toString(), manager)
            confirm(AccountIdFactory.create().toString())
            confirm(null)
            verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
            confirm(accountId.toString())
            verify(mail).queueComposerSend(eq(accountId), any(), any(), any(), isNull())
            assertFalse(activity.isFinishing)

            activity.performSendAfterChecks()
            drainTasks()
            verify(sentWarning, times(2)).show(accountId.toString(), manager)
            verify(mail).queueComposerSend(eq(accountId), any(), any(), any(), isNull())
            confirm(accountId.toString())
            verify(mail, times(2)).queueComposerSend(eq(accountId), any(), any(), any(), isNull())
            assertTrue(activity.isFinishing)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun coldComposerShowsOutstandingUnsavedAttemptAndDoesNotSendOnReopenOrBack() {
        scheduleRecoveryOnTestWorker()
        val action = app.smallthings.email.legacy.mailstore.ComposeAction("orphan", "earlier editor", null, "prepared")
        whenever(mail.composerRecovery(eq(accountId), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(listOf(action))
        val controller = start()
        try {
            sessions.single().local(complete())
            sessions.single().decoded(viewInfo("restored draft"))
            drainTasks()
            val dialog = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
            assertTrue(dialog.isShowing)
            dialog.onBackPressed()
            controller.get().performSendAfterChecks()
            drainTasks()
            assertTrue(requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()).isShowing)
            verify(mail, never()).prepareComposerSend(any(), any(), any(), anyOrNull(), anyOrNull())
            verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
            verify(mail, never()).retireComposerSend(any(), any(), any())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun sendUsesRevisionOfTheDecodedReopenedDraft() {
        val activityController = start()
        val activity = activityController.get()
        val text = "Reopened draft body"
        val original = viewInfo(text).message as MimeMessage
        val local = mock<LocalMessage>(defaultAnswer = org.mockito.AdditionalAnswers.delegatesTo<Any>(original))
        doReturn("decoded revision").whenever(local).loadedDraftRevision
        doReturn(mock<app.smallthings.email.legacy.mailstore.LocalFolder>()).whenever(local).folder
        val info = MessageViewInfo(local, false, original, "Large draft", false, text, null, emptyList(),
            null, null, null, emptyList(), null)
        sessions.single().local(complete())
        sessions.single().decoded(info)
        activity.performSendAfterChecks()
        drainTasks()
        verify(mail).prepareComposerSend(eq(accountId), any(), any(), eq(42L), eq("decoded revision"))
        activityController.pause().stop().destroy()
    }

    @Test
    fun legacyProcessedForwardAsAttachmentRequiresRecoveryAndRetriesMetadataOnly() {
        scheduleRecoveryOnTestWorker()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val intent = Intent(context, MessageCompose::class.java).setAction(MessageCompose.ACTION_FORWARD_AS_ATTACHMENT)
            .putExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE, reference.toIdentityString())
        val first = Robolectric.buildActivity(MessageCompose::class.java, intent).setup().visible()
        body(first.get()).setText("retain on recovery")
        val state = Bundle()
        first.pause().saveInstanceState(state).stop().destroy()
        state.remove("composeSourceFailed")
        state.putBoolean("app.smallthings.email.legacy.activity.MessageCompose.stateKeySourceMessageProced", true)
        val restored = Robolectric.buildActivity(MessageCompose::class.java, intent)
            .create(state).start().restoreInstanceState(state).postCreate(state).resume().visible()
        try {
            val activity = restored.get()
            activity.performSendAfterChecks()
            drainTasks()
            assertNoWrites()
            assertTrue(requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()).isShowing)
            assertEquals("retain on recovery", body(activity).text.toString())
            ReflectionHelpers.callInstanceMethod<Unit>(activity, "resolveSourceRecovery",
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType!!, android.content.DialogInterface.BUTTON_POSITIVE))
            val mode = ReflectionHelpers.getField<Int>(sessions.last().helper, "state")
            assertTrue((mode and app.smallthings.email.legacy.ui.message.ReaderLoad.METADATA) != 0)
            sessions.last().local(null)
            activity.onOptionsItemSelected(menuItem(R.id.save))
            drainTasks()
            assertTrue(requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()).isShowing)
            assertNoWrites()
        } finally {
            restored.pause().stop().destroy()
        }
    }

    @Test
    fun shareWithUnsupportedMailboxRetainsEditorOnSaveAndSend() {
        scheduleRecoveryOnTestWorker()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val intent = Intent(context, MessageCompose::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_EMAIL, arrayOf("é@example.invalid"))
            .putExtra(MessageCompose.EXTRA_ACCOUNT, accountId.toString())
        val controller = Robolectric.buildActivity(MessageCompose::class.java, intent).setup().visible()
        try {
            val activity = controller.get()
            body(activity).setText("keep this draft")
            val to = activity.findViewById<app.smallthings.email.legacy.view.RecipientSelectView>(R.id.to)
            assertEquals(listOf("é@example.invalid"), to.addresses.map { it.address })
            activity.performSendAfterChecks()
            drainTasks()
            assertNoWrites()
            activity.onOptionsItemSelected(menuItem(R.id.save))
            drainTasks()
            assertFalse(activity.isFinishing)
            assertEquals("keep this draft", body(activity).text.toString())
            assertEquals(listOf("é@example.invalid"), to.addresses.map { it.address })
            assertNoWrites()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun recreatingSharedComposeKeepsOnlyAttachmentsStillInTheDraft() {
        scheduleRecoveryOnTestWorker()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val removed = Uri.parse("content://shared-compose-fixture/removed.bin")
        val retained = Uri.parse("content://shared-compose-fixture/retained.bin")
        val retainedBytes = byteArrayOf(4, 2, 1, 3)
        val resolver = shadowOf(context.contentResolver)
        resolver.registerInputStreamSupplier(removed) { byteArrayOf(9, 8, 7).inputStream() }
        resolver.registerInputStreamSupplier(retained) { retainedBytes.inputStream() }
        val intent = Intent(context, MessageCompose::class.java).setAction(Intent.ACTION_SEND_MULTIPLE)
            .setType("application/octet-stream")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(removed, retained))
            .putExtra(Intent.EXTRA_TEXT, "keep the body")
            .putExtra(MessageCompose.EXTRA_ACCOUNT, accountId.toString())
        val controller = Robolectric.buildActivity(MessageCompose::class.java, intent).setup().visible()
        fun attachments(activity: MessageCompose) =
            ReflectionHelpers.getField<AttachmentPresenter>(activity, "attachmentPresenter").createAttachmentList()
        fun attachmentRows(activity: MessageCompose) = activity.findViewById<ViewGroup>(R.id.attachments)
        fun attachmentNames(activity: MessageCompose): List<String> {
            val rows = attachmentRows(activity)
            return (0 until rows.childCount).map { index ->
                rows.getChildAt(index).findViewById<TextView>(R.id.attachment_name).text.toString()
            }
        }
        try {
            val original = controller.get()
            for (attempt in 1..200) {
                drainTasks()
                val files = attachments(original)
                if (files.size == 2 && files.all { it.state == LoadingState.COMPLETE }) break
                Thread.sleep(10)
            }
            assertEquals(listOf(removed, retained), attachments(original).map { it.uri })
            assertEquals(listOf(LoadingState.COMPLETE, LoadingState.COMPLETE), attachments(original).map { it.state })
            assertEquals(listOf("removed.bin", "retained.bin"), attachmentNames(original))
            assertTrue(attachmentRows(original).getChildAt(0).findViewById<View>(R.id.attachment_delete).performClick())
            assertEquals(listOf(retained), attachments(original).map { it.uri })

            controller.recreate()
            val restored = controller.get()
            assertNotSame(original, restored)
            assertEquals(listOf("retained.bin"), attachmentNames(restored))
            val row = attachmentRows(restored).getChildAt(0)
            assertTrue(row.isShown)
            assertEquals(View.GONE, row.findViewById<View>(R.id.progressBar).visibility)
            assertEquals(View.GONE, row.findViewById<View>(R.id.attachment_preview).visibility)
            assertTrue(row.findViewById<View>(R.id.attachment_delete).isShown)
            assertEquals(listOf(retained), attachments(restored).map { it.uri })
            assertEquals(LoadingState.COMPLETE, attachments(restored).single().state)
            assertEquals("keep the body", body(restored).text.toString())

            shadowOf(Looper.getMainLooper()).runPaused {
                restored.onOptionsItemSelected(menuItem(R.id.save))
                drainTasks()
            }
            val saved = argumentCaptor<Message>()
            verify(mail).saveComposerDraft(eq(accountId), saved.capture(), isNull(), isNull(), any())
            val parts = saved.firstValue.body as Multipart
            assertEquals(2, parts.count)
            assertArrayEquals(retainedBytes, parts.getBodyPart(1).body.inputStream.use { it.readBytes() })
            assertTrue(restored.isFinishing)
            verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun reopenedDraftPreservesAsciiDomainLiteralAfterBodyEdit() {
        scheduleRecoveryOnTestWorker()
        val controller = start()
        try {
            val activity = controller.get()
            val info = viewInfo("original text")
            (info.message as MimeMessage).setHeader("To", "chosen@[192.0.2.1]")
            sessions.single().local(complete())
            sessions.single().decoded(info)
            body(activity).append(" edited")
            activity.saveDraftEventually()
            assertNoWrites()
            activity.onOptionsItemSelected(menuItem(R.id.save))
            drainTasks()
            val saved = argumentCaptor<Message>()
            verify(mail).saveComposerDraft(eq(accountId), saved.capture(), eq(42L), isNull(), any())
            assertEquals(listOf("chosen@[192.0.2.1]"), saved.firstValue.getRecipients(Message.RecipientType.TO).map { it.address })
            assertEquals("original text edited", savedPlainText(saved.firstValue))
            verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun failedForwardRequiresARecoveryChoiceAndNeverSendsFromTheChoice() {
        scheduleRecoveryOnTestWorker()
        whenever(accounts.findById(accountId)).thenReturn(account.copy(alwaysBcc = "archive@example.invalid"))
        val context = ApplicationProvider.getApplicationContext<Application>()
        val intent = Intent(context, MessageCompose::class.java).setAction(MessageCompose.ACTION_FORWARD)
            .putExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE, reference.toIdentityString())
        val controller = Robolectric.buildActivity(MessageCompose::class.java, intent).setup().visible()
        try {
            val activity = controller.get()
            val subject = activity.findViewById<EditText>(R.id.subject)
            subject.setText("my notes")
            body(activity).setText("keep this text")
            activity.performSendAfterChecks()
            activity.onOptionsItemSelected(menuItem(R.id.save))
            drainTasks()
            assertNoWrites()
            val retired = sessions.single()
            retired.local(complete())
            retired.activityCallbacks.onMessageViewInfoLoadFailed(viewInfo("original"))
            fun requestRecovery() {
                activity.performSendAfterChecks()
                drainTasks()
                assertTrue(requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()).isShowing)
            }
            fun choose(button: Int) {
                ReflectionHelpers.callInstanceMethod<Unit>(activity, "resolveSourceRecovery",
                    ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType!!, button))
                drainTasks()
            }

            requestRecovery()
            requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()).onBackPressed()
            drainTasks()
            assertNoWrites()
            requestRecovery()
            choose(android.content.DialogInterface.BUTTON_POSITIVE)
            assertEquals(2, sessions.size)
            retired.decoded(viewInfo("old callback must be ignored"))
            activity.performSendAfterChecks()
            assertNoWrites()
            sessions.last().local(null)
            requestRecovery()
            choose(android.content.DialogInterface.BUTTON_NEGATIVE)
            assertEquals(MessageCompose.ACTION_COMPOSE, activity.intent.action)
            assertFalse(activity.intent.hasExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE))
            assertEquals("my notes", subject.text.toString())
            assertEquals("keep this text", body(activity).text.toString())
            activity.performSendAfterChecks()
            activity.onOptionsItemSelected(menuItem(R.id.save))
            drainTasks()
            assertNoWrites()

            controller.recreate()
            val restored = controller.get()
            restored.performSendAfterChecks()
            drainTasks()
            assertNoWrites()
            val to = restored.findViewById<app.smallthings.email.legacy.view.RecipientSelectView>(R.id.to)
            // Android defers error-popup layout until the chip edit returns to the main looper.
            val main = shadowOf(Looper.getMainLooper())
            val previouslyPaused = main.isPaused
            main.pause()
            try {
                to.addRecipients(app.smallthings.email.legacy.view.RecipientSelectView.Recipient(
                    app.smallthings.email.legacy.mail.Address("chosen@example.invalid")))
            } finally {
                if (!previouslyPaused) main.unPause()
            }
            restored.onOptionsItemSelected(menuItem(R.id.save))
            drainTasks()
            val saved = argumentCaptor<Message>()
            verify(mail).saveComposerDraft(eq(accountId), saved.capture(), isNull(), isNull(), any())
            assertEquals("my notes", saved.firstValue.subject)
            assertEquals(listOf("chosen@example.invalid"), saved.firstValue.getRecipients(Message.RecipientType.TO).map { it.address })
            assertTrue(saved.firstValue.getHeader("In-Reply-To").isEmpty())
            assertTrue(saved.firstValue.getHeader("References").isEmpty())
            verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun delayedReplyAllSourceCannotSendOrSaveDefaultBccAloneAndKeepsTypedEditsAcrossRotation() {
        scheduleRecoveryOnTestWorker()
        whenever(accounts.findById(accountId)).thenReturn(account.copy(alwaysBcc = "archive@example.invalid"))
        val context = ApplicationProvider.getApplicationContext<Application>()
        val intent = Intent(context, MessageCompose::class.java).setAction(MessageCompose.ACTION_REPLY_ALL)
            .putExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE, reference.toIdentityString())
        val controller = Robolectric.buildActivity(MessageCompose::class.java, intent).setup().visible()
        try {
            val activity = controller.get()
            body(activity).setText("typed before source")
            activity.findViewById<EditText>(R.id.subject).setText("my own subject")
            activity.performSendAfterChecks()
            activity.onOptionsItemSelected(menuItem(R.id.save))
            controller.recreate()
            val current = controller.get()
            current.performSendAfterChecks()
            drainTasks()
            assertFalse(current.isFinishing)
            assertNoWrites()
            verify(mail, never()).prepareComposerSend(any(), any(), any(), anyOrNull(), anyOrNull())

            val info = viewInfo("source body")
            (info.message as MimeMessage).apply {
                setHeader("From", "Sender <sender@example.invalid>")
                setHeader("To", identity.email)
                setHeader("Cc", "copy@example.invalid")
            }
            sessions.last().local(complete())
            sessions.last().decoded(info)
            assertEquals("typed before source", body(current).text.toString())
            assertEquals("my own subject", current.findViewById<EditText>(R.id.subject).text.toString())
            assertNoWrites()

            whenever(mail.queueComposerSend(eq(accountId), any(), any(), any(), isNull())).thenReturn(true)
            current.performSendAfterChecks()
            drainTasks()
            val queued = argumentCaptor<Message>()
            verify(mail).queueComposerSend(eq(accountId), any(), any(), queued.capture(), isNull())
            assertEquals(listOf("sender@example.invalid"), queued.firstValue.getRecipients(Message.RecipientType.TO).map { it.address })
            assertEquals(listOf("copy@example.invalid"), queued.firstValue.getRecipients(Message.RecipientType.CC).map { it.address })
            assertEquals(listOf("archive@example.invalid"), queued.firstValue.getRecipients(Message.RecipientType.BCC).map { it.address })
            assertTrue(current.isFinishing)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun failedOutboxWriteKeepsEditedDraftAndDoesNotMarkItReplied() {
        scheduleRecoveryOnTestWorker()
        val controller = start()
        val activity = controller.get()
        sessions.single().local(complete())
        sessions.single().decoded(viewInfo("existing draft"))
        body(activity).setText("existing draft with unsaved changes")
        org.robolectric.util.ReflectionHelpers.setField(activity, "relatedMessageReference", reference)
        org.robolectric.util.ReflectionHelpers.setField(activity, "relatedFlag", Flag.ANSWERED)
        whenever(mail.queueComposerSend(eq(accountId), any(), any(), any(), isNull())).thenReturn(false, true)

        activity.performSendAfterChecks()
        drainTasks()
        assertFalse(activity.isFinishing)
        assertEquals("existing draft with unsaved changes", body(activity).text.toString())
        verify(mail, never()).deleteDraftSkippingTrashFolder(any(), any())
        verify(mail, never()).setFlag(accountId, reference.folderId, reference.uid, Flag.ANSWERED, true)

        activity.performSendAfterChecks()
        drainTasks()
        assertTrue(activity.isFinishing)
        verify(mail, times(2)).queueComposerSend(eq(accountId), any(), any(), any(), isNull())
        verify(mail).setFlag(accountId, reference.folderId, reference.uid, Flag.ANSWERED, true)
        verify(mail).finishComposerSend(eq(accountId), any())
        controller.pause().stop().destroy()
    }

    @Test
    fun rotationDuringQueueHandoffConsumesOriginalResultWithoutEnqueuingAgain() {
        val controller = start()
        val activity = controller.get()
        sessions.single().local(complete())
        sessions.single().decoded(viewInfo("ready to send"))
        val result = viewInfo("ready to send").message as MimeMessage
        whenever(mail.queueComposerSend(eq(accountId), any(), any(), same(result), isNull())).thenReturn(true)
        drainTasks()
        val scheduler = Robolectric.getBackgroundThreadScheduler()
        scheduler.pause()
        try {
            activity.performSendAfterChecks()
            // Commit the durable prepare but leave MIME building on the paused worker.
            assertTrue(scheduler.runOneTask())
            Robolectric.flushForegroundThreadScheduler()
            // End the worker at the builder/result boundary, leaving the real Outbox worker queued across recreation.
            val builder = org.robolectric.util.ReflectionHelpers.getField<app.smallthings.email.legacy.message.MessageBuilder>(
                activity, "currentMessageBuilder",
            )
            builder.detachCallback()
            activity.onMessageBuildSuccess(result, false)
            assertFalse(activity.isFinishing)
            verify(mail, never()).deleteDraftSkippingTrashFolder(any(), any())
            controller.recreate()
            controller.get().performSendAfterChecks()
            drainTasks()
            assertTrue(controller.get().isFinishing)
            verify(mail).queueComposerSend(eq(accountId), any(), any(), same(result), isNull())
            verify(mail).finishComposerSend(eq(accountId), any())
        } finally {
            scheduler.unPause()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun sendBuildKeepsOriginalAccountAndDraftAcrossAccountChoiceBackAndRotation() {
        val controller = start()
        val activity = controller.get()
        sessions.single().local(complete())
        sessions.single().decoded(viewInfo("edited in the original account"))
        val alternate = account.copy(id = AccountIdFactory.create())
        whenever(mail.queueComposerSend(eq(accountId), any(), any(), any(), isNull())).thenReturn(true)

        drainTasks()
        val scheduler = Robolectric.getBackgroundThreadScheduler()
        scheduler.pause()
        try {
            activity.performSendAfterChecks()
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                activity, "onAccountChosen",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                    app.smallthings.email.core.android.account.LegacyAccount::class.java, alternate,
                ),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(Identity::class.java, identity),
            )
            activity.onBackPressedDispatcher.onBackPressed()
            activity.onOptionsItemSelected(menuItem(R.id.save))
            assertFalse(activity.isFinishing)
            assertNoWrites()

            controller.recreate()
            controller.get().performSendAfterChecks()
            drainTasks()

            verify(mail).queueComposerSend(eq(accountId), any(), any(), any(), isNull())
            verify(mail, never()).queueComposerSend(eq(alternate.id), any(), any(), any(), anyOrNull())
            verify(mail).finishComposerSend(eq(accountId), any())
            verify(mail, never()).deleteDraft(any(), any())
            assertTrue(controller.get().isFinishing)
        } finally {
            scheduler.unPause()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun explicitDraftSaveClosesOnlyAfterSuccessfulRetry() {
        val controller = start()
        val activity = controller.get()
        sessions.single().local(complete())
        sessions.single().decoded(viewInfo("original draft"))
        body(activity).append(" with edits")
        whenever(mail.saveComposerDraft(eq(accountId), any(), eq(42L), anyOrNull(), any()))
            .thenReturn(null).thenThrow(IllegalStateException("storage unavailable")).thenReturn(61L)

        repeat(2) {
            activity.onOptionsItemSelected(menuItem(R.id.save))
            drainTasks()
            assertFalse(activity.isFinishing)
            assertEquals("original draft with edits", body(activity).text.toString())
            verify(mail, never()).deleteDraft(any(), any())
        }
        activity.onOptionsItemSelected(menuItem(R.id.save))
        drainTasks()
        assertTrue(activity.isFinishing)
        verify(mail, times(3)).saveComposerDraft(eq(accountId), any(), eq(42L), anyOrNull(), any())
        verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
        controller.pause().stop().destroy()
    }

    @Test
    fun firstComposeStartsWithoutReceiptAndTheMenuChoiceSurvivesRotation() {
        for (requestReceipt in listOf(false, true)) {
            val controller = start(MessageCompose::class.java, MessageCompose.ACTION_COMPOSE, source = null)
            try {
                if (requestReceipt) {
                    assertTrue(controller.get().onOptionsItemSelected(menuItem(R.id.read_receipt)))
                    controller.recreate()
                }
                val activity = controller.get()
                body(activity).setText("Receipt fixture")
                activity.onOptionsItemSelected(menuItem(R.id.save))
                drainTasks()
                assertTrue(activity.isFinishing)
            } finally {
                controller.pause().stop().destroy()
            }
        }

        val saved = argumentCaptor<Message>()
        verify(mail, times(2)).saveComposerDraft(eq(accountId), saved.capture(), isNull(), isNull(), any())
        assertReceiptHeaders(saved.allValues[0], requested = false)
        assertReceiptHeaders(saved.allValues[1], requested = true)
        verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun reopeningDraftPreservesItsReceiptChoiceWithoutCopyingAnIncomingRequest() {
        val inbox = MessageReference(accountId, 8L, "receipt-source")
        val draftAction = MessageCompose.ACTION_EDIT_DRAFT
        val cases = listOf(
            Triple(draftAction, reference, null),
            Triple(draftAction, reference, "x-confirm-reading-to"),
            Triple(draftAction, inbox, "Disposition-Notification-To"),
            Triple(MessageCompose.ACTION_REPLY, inbox, "Disposition-Notification-To"),
            Triple(MessageCompose.ACTION_FORWARD, inbox, "Disposition-Notification-To"),
        )
        for ((action, source, receiptHeader) in cases) {
            val controller = start(MessageCompose::class.java, action, source)
            try {
                val info = viewInfo("Saved text")
                receiptHeader?.let { info.message.setHeader(it, "previous@example.invalid") }
                sessions.last().local(complete())
                sessions.last().decoded(info)
                val activity = controller.get()
                body(activity).setText("Updated draft")
                activity.onOptionsItemSelected(menuItem(R.id.save))
                drainTasks()
                assertTrue(activity.isFinishing)
            } finally {
                controller.pause().stop().destroy()
            }
        }

        val saved = argumentCaptor<Message>()
        verify(mail, times(cases.size)).saveComposerDraft(eq(accountId), saved.capture(), anyOrNull(), anyOrNull(), any())
        for ((index, message) in saved.allValues.withIndex()) {
            assertReceiptHeaders(message, requested = index == 1)
        }
        verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
    }

    private fun assertReceiptHeaders(message: Message, requested: Boolean) {
        val expected = if (requested) listOf(message.from.single().toEncodedString()) else emptyList()
        for (name in listOf("Disposition-Notification-To", "X-Confirm-Reading-To", "Return-Receipt-To")) {
            assertEquals(name, expected, message.getHeader(name).toList())
        }
    }

    @Test
    fun recipientExpanderOpensEmptyFieldsWithoutMovingFocusOrSaving() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val intent = Intent(context, MessageCompose::class.java).setAction(MessageCompose.ACTION_COMPOSE)
            .putExtra(MessageCompose.EXTRA_ACCOUNT, accountId.toString())
        val controller = Robolectric.buildActivity(MessageCompose::class.java, intent).setup().visible()
        try {
            val activity = controller.get()
            val cc = activity.findViewById<View>(R.id.cc_wrapper)
            val bcc = activity.findViewById<View>(R.id.bcc_wrapper)
            val expander = activity.findViewById<android.widget.ViewAnimator>(R.id.recipient_expander_container)
            assertEquals(View.GONE, cc.visibility)
            assertEquals(View.GONE, bcc.visibility)
            assertEquals(0, expander.displayedChild)

            assertTrue(activity.findViewById<View>(R.id.recipient_expander).performClick())
            assertEquals(View.VISIBLE, cc.visibility)
            assertEquals(View.VISIBLE, bcc.visibility)
            assertEquals(1, expander.displayedChild)
            assertTrue(activity.findViewById<View>(R.id.to).hasFocus())

            assertTrue(body(activity).requestFocus())
            assertEquals(View.GONE, cc.visibility)
            assertEquals(View.GONE, bcc.visibility)
            assertEquals(0, expander.displayedChild)
            assertNoWrites()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun pendingInitialSaveSurvivesRotationAndSendUsesAcknowledgedDraftId() {
        scheduleRecoveryOnTestWorker()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val intent = Intent(context, MessageCompose::class.java).setAction(MessageCompose.ACTION_COMPOSE)
            .putExtra(MessageCompose.EXTRA_ACCOUNT, accountId.toString())
        val controller = Robolectric.buildActivity(MessageCompose::class.java, intent).setup().visible()
        val activity = controller.get()
        body(activity).setText("first draft")
        val first = viewInfo("first draft").message as MimeMessage
        whenever(mail.saveComposerDraft(eq(accountId), same(first), isNull(), isNull(), any())).thenReturn(83L)
        whenever(mail.queueComposerSend(eq(accountId), any(), any(), any(), isNull())).thenReturn(true)

        drainTasks()
        val scheduler = Robolectric.getBackgroundThreadScheduler()
        scheduler.pause()
        try {
            activity.onMessageBuildSuccess(first, true)
            activity.performSendAfterChecks()
            controller.recreate()
            controller.get().performSendAfterChecks()
            drainTasks()
            assertFalse(controller.get().isFinishing)
            verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
            val savedRevision = argumentCaptor<String>()
            verify(mail).saveComposerDraft(eq(accountId), same(first), isNull(), isNull(), savedRevision.capture())

            controller.get().performSendAfterChecks()
            drainTasks()
            assertTrue(controller.get().isFinishing)
            verify(mail).prepareComposerSend(eq(accountId), any(), any(), eq(83L), eq(savedRevision.firstValue))
            verify(mail).queueComposerSend(eq(accountId), any(), any(), any(), isNull())
            verify(mail).finishComposerSend(eq(accountId), any())
        } finally {
            scheduler.unPause()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun accountSwitchWaitsForAttachmentBytesBeforeReplacingOldDraft() {
        checkSaveWithPendingAttachment(explicit = false, copyFails = false)
    }

    @Test
    fun failedAttachmentCopyPreventsImplicitReplacementEvenOnNextPause() {
        checkSaveWithPendingAttachment(explicit = false, copyFails = true)
    }

    @Test
    fun explicitSaveWhileCopyingFinishesAfterCompleteDraftCommits() {
        checkSaveWithPendingAttachment(explicit = true, copyFails = false)
    }

    private fun checkSaveWithPendingAttachment(explicit: Boolean, copyFails: Boolean) {
        scheduleRecoveryOnTestWorker()
        val controller = start()
        val activity = controller.get()
        val copy = java.io.File.createTempFile("draft-attachment", null, activity.cacheDir)
        val bytes = byteArrayOf(4, 2, 1, 3)
        copy.writeBytes(bytes)
        var paused = false
        try {
            sessions.single().local(complete())
            sessions.single().decoded(viewInfo("existing draft"))
            val loaders = mock<LoaderManager>()
            lateinit var callback: LoaderCallbacks<ComposerAttachment>
            doAnswer {
                callback = it.getArgument(2)
                null
            }.whenever(loaders).initLoader(any(), any(), any<LoaderCallbacks<ComposerAttachment>>())
            val presenter = AttachmentPresenter(activity, activity.attachmentMvpView, loaders, activity)
            ReflectionHelpers.setField(activity, "attachmentPresenter", presenter)
            val info = viewInfo("existing draft")
            val uri = android.net.Uri.parse("content://fixture/part")
            val size = bytes.size.toLong()
            val part = LocalBodyPart(accountId, mock(), 9L, size)
            val attachment = AttachmentViewInfo("application/octet-stream", "part.bin", size, uri, false, part, true)
            presenter.loadAllAvailableAttachments(MessageViewInfo(
                info.message, false, info.message, "Draft", false, "existing draft", null,
                listOf(attachment), null, null, null, emptyList(), null,
            ))
            val metadata = presenter.attachments.single() as ComposerAttachment
            assertEquals(app.smallthings.email.legacy.message.Attachment.LoadingState.METADATA, metadata.state)
            val alternate = account.copy(id = AccountIdFactory.create())
            val target = if (explicit) account else alternate
            if (explicit) {
                activity.onOptionsItemSelected(menuItem(R.id.save))
            } else {
                whenever(accounts.findById(alternate.id)).thenReturn(alternate)
                whenever(mail.saveComposerDraft(eq(alternate.id), any(), isNull(), anyOrNull(), any())).thenReturn(37L)
                ReflectionHelpers.callInstanceMethod<Unit>(
                    activity, "onAccountChosen",
                    ReflectionHelpers.ClassParameter.from(app.smallthings.email.core.android.account.LegacyAccount::class.java, alternate),
                    ReflectionHelpers.ClassParameter.from(Identity::class.java, identity),
                )
            }
            drainTasks()
            assertNoWrites()
            assertFalse(activity.isFinishing)
            val result = if (copyFails) metadata.deriveWithLoadCancelled() else metadata.deriveWithLoadComplete(copy.absolutePath)
            // Android queues the deferred save until the loader callback returns. Keep the
            // legacy test looper paused while draining so nested view inflation cannot dispatch
            // another FragmentManager action inside the active progress-sheet transaction.
            shadowOf(Looper.getMainLooper()).runPaused {
                callback.onLoadFinished(mock(), result)
                drainTasks()
            }
            if (copyFails) {
                controller.pause()
                paused = true
                drainTasks()
                assertNoWrites()
            } else {
                val message = argumentCaptor<Message>()
                verify(mail).saveComposerDraft(eq(target.id), message.capture(), anyOrNull(), anyOrNull(), any())
                val multipart = message.firstValue.body as app.smallthings.email.legacy.mail.Multipart
                val savedBytes = multipart.getBodyPart(1).body.inputStream.use { it.readBytes() }
                assertArrayEquals(bytes, savedBytes)
                assertEquals(explicit, activity.isFinishing)
                if (explicit) verify(mail, never()).deleteDraft(any(), any())
                else verify(mail).deleteDraft(accountId, 42L)
            }
        } finally {
            if (!paused) controller.pause()
            controller.stop().destroy()
            copy.delete()
        }
    }

    @Test
    fun unchangedDraftSurvivesAccountSwitchUntilReplacementIsSaved() {
        val controller = start()
        val activity = controller.get()
        sessions.single().local(complete())
        sessions.single().decoded(viewInfo("unchanged original"))
        val alternate = account.copy(id = AccountIdFactory.create())
        whenever(accounts.findById(alternate.id)).thenReturn(alternate)
        whenever(mail.saveComposerDraft(eq(alternate.id), any(), isNull(), anyOrNull(), any())).thenReturn(null, 37L)

        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
            activity, "onAccountChosen",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                app.smallthings.email.core.android.account.LegacyAccount::class.java, alternate,
            ),
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Identity::class.java, identity),
        )
        drainTasks()
        assertFalse(activity.isFinishing)
        verify(mail, never()).deleteDraft(any(), any())

        controller.recreate()
        controller.get().onOptionsItemSelected(menuItem(R.id.save))
        drainTasks()
        assertTrue(controller.get().isFinishing)
        verify(mail, times(2)).saveComposerDraft(eq(alternate.id), any(), isNull(), anyOrNull(), any())
        verify(mail).deleteDraft(accountId, 42L)
        verify(mail, never()).deleteDraft(eq(alternate.id), any())
        controller.pause().stop().destroy()
    }

    private fun body(activity: MessageCompose) = activity.findViewById<EditText>(R.id.message_content)
    private fun menuItem(id: Int): android.view.MenuItem = mock { on { itemId } doReturn id }

    private fun assertNoWrites() {
        verify(mail, never()).saveComposerDraft(any(), any(), anyOrNull(), anyOrNull(), any())
        verify(mail, never()).deleteDraft(any(), any())
        verify(mail, never()).deleteDraftSkippingTrashFolder(any(), any())
        verify(mail, never()).queueComposerSend(any(), any(), any(), any(), anyOrNull())
    }

    private var originalAsyncTaskExecutor: Executor? = null

    // SDK 28 uses this executor for static AsyncTask.execute(Runnable). Robolectric's legacy
    // shadow sends instance AsyncTasks to its background scheduler but leaves the static overload real.
    private fun scheduleRecoveryOnTestWorker() {
        originalAsyncTaskExecutor = ReflectionHelpers.getStaticField(AsyncTask::class.java, "sDefaultExecutor")
        val scheduler = Robolectric.getBackgroundThreadScheduler()
        ReflectionHelpers.setStaticField(AsyncTask::class.java, "sDefaultExecutor", Executor { scheduler.post(it) })
    }

    @After
    fun restoreAsyncTaskExecutor() {
        originalAsyncTaskExecutor?.let { ReflectionHelpers.setStaticField(AsyncTask::class.java, "sDefaultExecutor", it) }
    }

    private fun drainTasks() {
        repeat(3) {
            Robolectric.flushBackgroundThreadScheduler()
            Robolectric.flushForegroundThreadScheduler()
        }
    }

    private fun partial(): LocalMessage = mock { on { isSet(Flag.X_DOWNLOADED_PARTIAL) } doReturn true }
    private fun complete(): LocalMessage = mock { on { isSet(Flag.X_DOWNLOADED_FULL) } doReturn true }

    private fun savedPlainText(message: Part): String {
        val plainPart = checkNotNull(MimeUtility.findFirstPartByMimeType(message, "text/plain"))
        return checkNotNull(MessageExtractor.getTextFromPart(plainPart))
    }

    private fun viewInfo(text: String): MessageViewInfo {
        val message = MimeMessage().apply {
            setHeader("Content-Type", "text/plain; charset=utf-8")
            setHeader("From", "Draft author <author@example.invalid>")
            setHeader("To", "recipient@example.invalid")
            setSubject("Large draft")
            setBody(TextBody(text))
        }
        return MessageViewInfo(
            message, false, message, "Large draft", false, text, null, emptyList(),
            null, null, null, emptyList(), null,
        )
    }

    private inner class LoadSession(
        val owner: MessageCompose,
        val activityCallbacks: MessageLoaderHelper.MessageLoaderCallbacks,
    ) {
        private val loaders = mock<LoaderManager>()
        private lateinit var localCallbacks: LoaderCallbacks<LocalMessage?>
        private lateinit var decodeCallbacks: LoaderCallbacks<MessageViewInfo>
        val helper: MessageLoaderHelper

        init {
            doAnswer { invocation ->
                val id = invocation.getArgument<Int>(0)
                when (id) {
                    1 -> {
                        localCallbacks = invocation.getArgument(2)
                        if (automaticFullDelivery) afterStarted { local(complete()) }
                    }
                    2 -> {
                        decodeCallbacks = invocation.getArgument(2)
                        if (automaticFullDelivery) afterStarted { decoded(viewInfo(fullText)) }
                    }
                    else -> error("Unexpected loader $id")
                }
                loader<Any>(id)
            }.whenever(loaders).restartLoader<Any>(any(), isNull<Bundle>(), any())
            helper = MessageLoaderHelper(owner, loaders, owner.supportFragmentManager, activityCallbacks, mock(), accounts)
        }

        fun local(message: LocalMessage?) = localCallbacks.onLoadFinished(loader(1), message)
        fun decoded(info: MessageViewInfo) = decodeCallbacks.onLoadFinished(loader(2), info)
        fun finishDownload() {
            helper.downloadMessageListener.loadMessageRemoteFinished(accountId, reference.folderId, reference.uid)
            shadowOf(Looper.getMainLooper()).idle()
        }

        private fun <T> loader(id: Int) = Loader<T>(owner).apply { registerListener(id) { _, _ -> } }

        private fun afterStarted(action: () -> Unit) {
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                action()
            } else {
                owner.lifecycle.addObserver(object : LifecycleEventObserver {
                    override fun onStateChanged(source: androidx.lifecycle.LifecycleOwner, event: Lifecycle.Event) {
                        if (event == Lifecycle.Event.ON_START) {
                            owner.lifecycle.removeObserver(this)
                            action()
                        }
                    }
                })
            }
        }
    }
}
