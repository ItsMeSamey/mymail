package app.smallthings.email.legacy.activity.compose

import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.loader.app.LoaderManager
import androidx.loader.app.LoaderManager.LoaderCallbacks
import androidx.loader.content.Loader
import androidx.test.core.app.ApplicationProvider
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.activity.compose.AttachmentPresenter.AttachmentMvpView
import app.smallthings.email.legacy.activity.compose.AttachmentPresenter.AttachmentsChangedListener
import app.smallthings.email.legacy.activity.compose.AttachmentPresenter.WaitingAction
import app.smallthings.email.legacy.activity.misc.Attachment
import app.smallthings.email.legacy.mail.internet.MimeHeader
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeMessageHelper
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.LocalBodyPart
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import java.util.function.Supplier
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.doAnswer
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf

private val attachmentMvpView = mock<AttachmentMvpView>()
private val loaderManager = mock<LoaderManager>()
private val listener = mock<AttachmentsChangedListener>()
private val attachmentResolver = mock<AttachmentResolver>()

private val ACCOUNT_ID = AccountIdFactory.create()
private const val SUBJECT = "subject"
private const val TEXT = "text"
private const val EXTRA_TEXT = "extra text"
private const val ATTACHMENT_NAME = "1x1.png"
private const val MESSAGE_ID = 1L
private const val PATH_TO_FILE = "path/to/file.png"
private const val MIME_TYPE = "image/png"
private const val SECOND_ATTACHMENT_NAME = "2x2.png"
private const val THIRD_ATTACHMENT_NAME = "3x3.png"
private const val CONTENT_ID = "xyz"
private const val SIZE = 42L
private val URI = Uri.Builder().scheme("content://").build()
private val SECOND_URI = Uri.Builder().scheme("content://").appendPath("second").build()
private val THIRD_URI = Uri.Builder().scheme("content://").appendPath("third").build()

class AttachmentPresenterTest : LegacyUiRobolectricTest() {
    lateinit var attachmentPresenter: AttachmentPresenter

    @Before
    fun setUp() {
        org.mockito.Mockito.reset(loaderManager)
        attachmentPresenter = AttachmentPresenter(
            ApplicationProvider.getApplicationContext(),
            attachmentMvpView,
            loaderManager,
            listener,
        )
    }

    @Test
    fun repeatedAttachmentSelectionsContinuePastTheOldLimit() {
        val manager = mock<LoaderManager>()
        val presenter = AttachmentPresenter(ApplicationProvider.getApplicationContext(), FakeAttachmentMvpView(), manager, listener)
        repeat(130) { offset ->
            presenter.addExternalAttachment(URI, MIME_TYPE)
            assertThat(presenter.createAttachmentList().single().loaderId).isEqualTo(64 + offset)
            presenter.onClickRemoveAttachment(URI)
        }
        assertThat(presenter.attachments).isEmpty()
    }

    @Test
    fun wrappingRestoredOrdinalSkipsRegularInlineAndActiveLoaderIds() {
        val manager = mock<LoaderManager>()
        fun presenter() = AttachmentPresenter(ApplicationProvider.getApplicationContext(), FakeAttachmentMvpView(), manager, listener)
        val original = presenter()
        original.addExternalAttachment(SECOND_URI, MIME_TYPE)
        val part = LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, SIZE).apply {
            addHeader(MimeHeader.HEADER_CONTENT_ID, CONTENT_ID)
        }
        original.loadAllAvailableAttachments(messageViewInfoWith(
            AttachmentViewInfo(MIME_TYPE, ATTACHMENT_NAME, SIZE, URI, true, part, true),
        ))
        val saved = Bundle().apply {
            original.onSaveInstanceState(this)
            putInt("nextLoaderId", Int.MAX_VALUE - 64)
        }
        val restored = presenter()
        restored.onRestoreInstanceState(saved)
        val active = mock<Loader<Attachment>>()
        whenever(manager.getLoader<Attachment>(66)).thenReturn(active)
        restored.addExternalAttachment(Uri.parse("content://compose.test/last"), MIME_TYPE)
        restored.addExternalAttachment(Uri.parse("content://compose.test/wrapped"), MIME_TYPE)
        assertThat(restored.createAttachmentList().map { it.loaderId }).isEqualTo(listOf(64, Int.MAX_VALUE, 67))
        assertThat((restored.inlineAttachments.getValue(CONTENT_ID) as Attachment).loaderId).isEqualTo(65)
    }

    @Test
    fun legacyAndOccupiedSlotsAreNeverUsedOrDestroyedByRestoredParts() {
        val manager = mock<LoaderManager>()
        val owner = AttachmentPresenter(ApplicationProvider.getApplicationContext(), FakeAttachmentMvpView(), manager, listener)
        val ordinary = Attachment.createAttachment(URI, 8, MIME_TYPE, false, false)
        val busy = Attachment.createAttachment(SECOND_URI, 64, MIME_TYPE, false, false)
        val inline = Attachment.createAttachment(THIRD_URI, 1, MIME_TYPE, true, true)
            .deriveWithMetadataLoaded(MIME_TYPE, ATTACHMENT_NAME, SIZE)
        val state = Bundle().apply {
            owner.onSaveInstanceState(this)
            putParcelableArrayList("app.smallthings.email.legacy.activity.MessageCompose.attachments", arrayListOf(ordinary, busy))
            putParcelableArrayList("inlineAttachments", arrayListOf(Bundle().apply {
                putString("inlineContentId", CONTENT_ID)
                putParcelable("attachment", inline)
            }))
        }
        val unrelated = mock<Loader<Attachment>>()
        whenever(manager.getLoader<Attachment>(64)).thenReturn(unrelated)
        val started = mutableListOf<Int>()
        doAnswer {
            started.add(it.getArgument<Int>(0))
            null
        }.whenever(manager).initLoader(anyInt(), any(), any<LoaderCallbacks<Attachment>>())
        val restored = AttachmentPresenter(ApplicationProvider.getApplicationContext(), FakeAttachmentMvpView(), manager, listener)
        restored.onRestoreInstanceState(state)
        assertThat(started).isEqualTo(listOf(65, 66, 67))
        assertThat((restored.inlineAttachments.getValue(CONTENT_ID) as Attachment).name).isEqualTo(ATTACHMENT_NAME)
        whenever(manager.getLoader<Attachment>(65)).thenReturn(unrelated)
        restored.onClickRemoveAttachment(URI)
        org.mockito.Mockito.verify(manager, org.mockito.Mockito.never()).destroyLoader(anyInt())
    }

    @Test
    fun loadNonInlineAttachments_normalAttachment() {
        val size = 42L
        val message = MimeMessage()
        MimeMessageHelper.setBody(message, TextBody(TEXT))
        val attachmentViewInfo = AttachmentViewInfo(
            MIME_TYPE,
            ATTACHMENT_NAME,
            size,
            URI,
            false,
            LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, size),
            true,
        )
        val messageViewInfo = MessageViewInfo(
            message, false, message, SUBJECT, false, TEXT, TEXT, listOf(attachmentViewInfo), null, attachmentResolver,
            EXTRA_TEXT, ArrayList(), null,
        )

        mockLoaderManager({ attachmentPresenter.attachments.get(0) as Attachment })

        val result = attachmentPresenter.loadAllAvailableAttachments(messageViewInfo)

        assertThat(result).isTrue()
        assertThat(attachmentPresenter.attachments).hasSize(1)
        assertThat(attachmentPresenter.inlineAttachments).isEmpty()
        val attachment = attachmentPresenter.attachments.get(0)
        assertThat(attachment?.name).isEqualTo(ATTACHMENT_NAME)
        assertThat(attachment?.size).isEqualTo(size)
        assertThat(attachment?.state).isEqualTo(app.smallthings.email.legacy.message.Attachment.LoadingState.COMPLETE)
        assertThat(attachment?.fileName).isEqualTo(PATH_TO_FILE)
    }

    @Test
    fun loadNonInlineAttachments_normalAttachmentNotAvailable() {
        val size = 42L
        val message = MimeMessage()
        MimeMessageHelper.setBody(message, TextBody(TEXT))
        val attachmentViewInfo = AttachmentViewInfo(
            MIME_TYPE,
            ATTACHMENT_NAME,
            size,
            URI,
            false,
            LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, size),
            false,
        )
        val messageViewInfo = MessageViewInfo(
            message, false, message, SUBJECT, false, TEXT, TEXT, listOf(attachmentViewInfo), null, attachmentResolver,
            EXTRA_TEXT, ArrayList(), null,
        )

        val result = attachmentPresenter.loadAllAvailableAttachments(messageViewInfo)

        assertThat(result).isFalse()
        assertThat(attachmentPresenter.attachments).isEmpty()
        assertThat(attachmentPresenter.inlineAttachments).isEmpty()
    }

    @Test
    fun loadNonInlineAttachments_inlineAttachment() {
        val size = 42L
        val contentId = "xyz"
        val message = MimeMessage()
        MimeMessageHelper.setBody(message, TextBody(TEXT))
        val localBodyPart = LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, size)
        localBodyPart.addHeader(MimeHeader.HEADER_CONTENT_ID, contentId)
        val attachmentViewInfo = AttachmentViewInfo(MIME_TYPE, ATTACHMENT_NAME, size, URI, true, localBodyPart, true)
        val messageViewInfo = MessageViewInfo(
            message, false, message, SUBJECT, false, TEXT, TEXT, listOf(attachmentViewInfo), null, attachmentResolver,
            EXTRA_TEXT, ArrayList(), null,
        )

        mockLoaderManager({ attachmentPresenter.inlineAttachments.get(contentId) as Attachment })

        val result = attachmentPresenter.loadAllAvailableAttachments(messageViewInfo)

        assertThat(result).isTrue()
        assertThat(attachmentPresenter.attachments).isEmpty()
        assertThat(attachmentPresenter.inlineAttachments).hasSize(1)
        val attachment = attachmentPresenter.inlineAttachments.get(contentId)
        assertThat(attachment?.name).isEqualTo(ATTACHMENT_NAME)
        assertThat(attachment?.size).isEqualTo(size)
        assertThat(attachment?.state).isEqualTo(app.smallthings.email.legacy.message.Attachment.LoadingState.COMPLETE)
        assertThat(attachment?.fileName).isEqualTo(PATH_TO_FILE)
    }

    @Test
    fun loadNonInlineAttachments_inlineAttachmentNotAvailable() {
        val size = 42L
        val contentId = "xyz"
        val message = MimeMessage()
        MimeMessageHelper.setBody(message, TextBody(TEXT))
        val localBodyPart = LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, size)
        localBodyPart.addHeader(MimeHeader.HEADER_CONTENT_ID, contentId)
        val attachmentViewInfo = AttachmentViewInfo(MIME_TYPE, ATTACHMENT_NAME, size, URI, true, localBodyPart, false)
        val messageViewInfo = MessageViewInfo(
            message, false, message, SUBJECT, false, TEXT, TEXT, listOf(attachmentViewInfo), null, attachmentResolver,
            EXTRA_TEXT, ArrayList(), null,
        )

        val result = attachmentPresenter.loadAllAvailableAttachments(messageViewInfo)

        assertThat(result).isFalse()
        assertThat(attachmentPresenter.attachments).isEmpty()
        assertThat(attachmentPresenter.inlineAttachments).isEmpty()
    }

    @Test
    fun `processDraftMessage should not request download when all parts are available`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val messageViewInfo = messageViewInfoWith(availableAttachment(ATTACHMENT_NAME))
        mockLoaderManager({ testSubject.attachments.get(0) as Attachment })

        // Act
        testSubject.processDraftMessage(messageViewInfo)

        // Assert
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(0)
        assertThat(fakeView.missingAttachmentsWarningCount).isEqualTo(0)
        assertThat(testSubject.attachments).hasSize(1)
    }

    @Test
    fun `processDraftMessage should request download when a part is missing`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val messageViewInfo = messageViewInfoWith(missingAttachment(ATTACHMENT_NAME))

        // Act
        testSubject.processDraftMessage(messageViewInfo)

        // Assert
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
        assertThat(fakeView.missingAttachmentsWarningCount).isEqualTo(0)
    }

    @Test
    fun `processDraftMessage should request download when only some parts are available`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val messageViewInfo = messageViewInfoWith(
            availableAttachment(ATTACHMENT_NAME),
            missingAttachment(SECOND_ATTACHMENT_NAME),
        )
        mockLoaderManager({ testSubject.attachments.get(0) as Attachment })

        // Act
        testSubject.processDraftMessage(messageViewInfo)

        // Assert
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
        assertThat(testSubject.attachments).hasSize(1)
    }

    @Test
    fun `processDraftMessage should not add an attachment twice when called again after download`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val firstPass = messageViewInfoWith(
            availableAttachment(ATTACHMENT_NAME),
            missingAttachment(SECOND_ATTACHMENT_NAME),
        )
        val secondPass = messageViewInfoWith(
            availableAttachment(ATTACHMENT_NAME),
            availableAttachment(SECOND_ATTACHMENT_NAME, SECOND_URI),
        )
        mockLoaderManager({ firstAttachmentWithMetadata(testSubject) })
        testSubject.processDraftMessage(firstPass)

        // Act
        testSubject.processDraftMessage(secondPass)

        // Assert
        assertThat(testSubject.attachments).hasSize(2)
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
    }

    @Test
    fun `processDraftMessage should do nothing when the draft has no attachments`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val messageViewInfo = messageViewInfoWith()

        // Act
        testSubject.processDraftMessage(messageViewInfo)

        // Assert
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(0)
        assertThat(fakeView.missingAttachmentsWarningCount).isEqualTo(0)
        assertThat(testSubject.attachments).isEmpty()
    }

    @Test
    fun `processDraftMessage should request download when an inline part is missing`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val localBodyPart = LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, SIZE)
        localBodyPart.addHeader(MimeHeader.HEADER_CONTENT_ID, CONTENT_ID)
        val inlineAttachment =
            AttachmentViewInfo(MIME_TYPE, ATTACHMENT_NAME, SIZE, URI, true, localBodyPart, false)
        val messageViewInfo = messageViewInfoWith(inlineAttachment)

        // Act
        testSubject.processDraftMessage(messageViewInfo)

        // Assert
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
    }

    @Test
    fun `processDraftMessage should warn instead of downloading again when parts are still missing`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val messageViewInfo = messageViewInfoWith(missingAttachment(ATTACHMENT_NAME))
        testSubject.processDraftMessage(messageViewInfo)

        // Act
        testSubject.processDraftMessage(messageViewInfo)

        // Assert
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
        assertThat(fakeView.missingAttachmentsWarningCount).isEqualTo(1)
    }

    @Test
    fun `processMessageToForward should still warn and not request a download`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val messageViewInfo = messageViewInfoWith(missingAttachment(ATTACHMENT_NAME))

        // Act
        testSubject.processMessageToForward(messageViewInfo)

        // Assert
        assertThat(fakeView.missingAttachmentsWarningCount).isEqualTo(1)
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(0)
    }

    @Test
    fun `processDraftMessage should request download when one of three attachments is missing`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val messageViewInfo = messageViewInfoWith(
            availableAttachment(ATTACHMENT_NAME),
            availableAttachment(SECOND_ATTACHMENT_NAME, SECOND_URI),
            missingAttachment(THIRD_ATTACHMENT_NAME, THIRD_URI),
        )
        mockLoaderManager({ firstAttachmentWithMetadata(testSubject) })

        // Act
        testSubject.processDraftMessage(messageViewInfo)

        // Assert
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
        assertThat(testSubject.attachments).hasSize(2)
    }

    @Test
    fun `processDraftMessage should request download when both a normal and an inline part are missing`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val messageViewInfo = messageViewInfoWith(
            missingAttachment(ATTACHMENT_NAME),
            missingInlineAttachment(SECOND_ATTACHMENT_NAME, SECOND_URI),
        )

        // Act
        testSubject.processDraftMessage(messageViewInfo)

        // Assert
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
        assertThat(testSubject.attachments).isEmpty()
        assertThat(testSubject.inlineAttachments).isEmpty()
    }

    @Test
    fun `processDraftMessage should request download when only the inline part is missing`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val messageViewInfo = messageViewInfoWith(
            availableAttachment(ATTACHMENT_NAME),
            missingInlineAttachment(SECOND_ATTACHMENT_NAME, SECOND_URI),
        )
        mockLoaderManager({ firstAttachmentWithMetadata(testSubject) })

        // Act
        testSubject.processDraftMessage(messageViewInfo)

        // Assert
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
        assertThat(testSubject.attachments).hasSize(1)
        assertThat(testSubject.inlineAttachments).isEmpty()
    }

    @Test
    fun `processDraftMessage should stay stable when called a third time`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val incomplete = messageViewInfoWith(
            availableAttachment(ATTACHMENT_NAME),
            missingAttachment(SECOND_ATTACHMENT_NAME, SECOND_URI),
        )
        val complete = messageViewInfoWith(
            availableAttachment(ATTACHMENT_NAME),
            availableAttachment(SECOND_ATTACHMENT_NAME, SECOND_URI),
        )
        mockLoaderManager({ firstAttachmentWithMetadata(testSubject) })
        testSubject.processDraftMessage(incomplete)
        testSubject.processDraftMessage(complete)

        // Act
        testSubject.processDraftMessage(complete)

        // Assert
        assertThat(testSubject.attachments).hasSize(2)
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
        assertThat(fakeView.missingAttachmentsWarningCount).isEqualTo(0)
    }

    @Test
    fun `processMessageToForward should be unaffected by a previous draft download request`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val draft = messageViewInfoWith(missingAttachment(ATTACHMENT_NAME))
        val toForward = messageViewInfoWith(missingAttachment(SECOND_ATTACHMENT_NAME, SECOND_URI))
        testSubject.processDraftMessage(draft)

        // Act
        testSubject.processMessageToForward(toForward)

        // Assert
        assertThat(fakeView.missingAttachmentsWarningCount).isEqualTo(1)
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
    }

    @Test
    fun `checkOkForSendingOrDraftSaving should wait while the complete message is downloading`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        testSubject.processDraftMessage(messageViewInfoWith(missingAttachment(ATTACHMENT_NAME)))

        // Act
        val result = testSubject.checkOkForSendingOrDraftSaving(WaitingAction.SEND)

        // Assert
        assertThat(result).isTrue()
        assertThat(fakeView.waitingDialogAction).isEqualTo(WaitingAction.SEND)
        assertThat(fakeView.performSendCount).isEqualTo(0)
    }

    @Test
    fun `checkOkForSendingOrDraftSaving should keep the save action while waiting`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        testSubject.processDraftMessage(messageViewInfoWith(missingAttachment(ATTACHMENT_NAME)))

        // Act
        testSubject.checkOkForSendingOrDraftSaving(WaitingAction.SAVE)

        // Assert
        assertThat(fakeView.waitingDialogAction).isEqualTo(WaitingAction.SAVE)
    }

    @Test
    fun `checkOkForSendingOrDraftSaving should not wait for a draft without missing parts`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        testSubject.processDraftMessage(messageViewInfoWith())

        // Act
        val result = testSubject.checkOkForSendingOrDraftSaving(WaitingAction.SEND)

        // Assert
        assertThat(result).isFalse()
        assertThat(fakeView.waitingDialogAction).isNull()
    }

    @Test
    fun `waiting send should run once the downloaded attachments are loaded`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        testSubject.processDraftMessage(messageViewInfoWith(missingAttachment(ATTACHMENT_NAME)))
        testSubject.checkOkForSendingOrDraftSaving(WaitingAction.SEND)
        mockLoaderManager({ firstAttachmentWithMetadata(testSubject) })

        // Act
        testSubject.processDraftMessage(messageViewInfoWith(availableAttachment(ATTACHMENT_NAME)))
        shadowOf(Looper.getMainLooper()).idle()

        // Assert
        assertThat(testSubject.attachments).hasSize(1)
        assertThat(fakeView.performSendCount).isEqualTo(1)
    }

    @Test
    fun `onCompleteMessageDownloadFailed should warn and cancel a waiting send`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        testSubject.processDraftMessage(messageViewInfoWith(missingAttachment(ATTACHMENT_NAME)))
        testSubject.checkOkForSendingOrDraftSaving(WaitingAction.SEND)

        // Act
        testSubject.onCompleteMessageDownloadFailed()
        shadowOf(Looper.getMainLooper()).idle()

        // Assert
        assertThat(fakeView.missingAttachmentsWarningCount).isEqualTo(1)
        assertThat(fakeView.dismissWaitingDialogCount).isEqualTo(1)
        assertThat(fakeView.performSendCount).isEqualTo(0)
    }

    @Test
    fun `checkOkForSendingOrDraftSaving should try the download again after it failed`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        testSubject.processDraftMessage(messageViewInfoWith(missingAttachment(ATTACHMENT_NAME)))
        testSubject.onCompleteMessageDownloadFailed()

        // Act
        val result = testSubject.checkOkForSendingOrDraftSaving(WaitingAction.SAVE)

        // Assert
        assertThat(result).isTrue()
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(2)
        assertThat(fakeView.waitingDialogAction).isEqualTo(WaitingAction.SAVE)
    }

    @Test
    fun `onCompleteMessageDownloadFailed should do nothing when no download was requested`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        testSubject.processMessageToForward(messageViewInfoWith(missingAttachment(ATTACHMENT_NAME)))

        // Act
        testSubject.onCompleteMessageDownloadFailed()

        // Assert
        assertThat(fakeView.missingAttachmentsWarningCount).isEqualTo(1)
        assertThat(testSubject.hasMissingDraftParts()).isFalse()
    }

    @Test
    fun `processDraftMessage should keep waiting when the message is reloaded before the download finished`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        val partialMessage = messageViewInfoWith(missingAttachment(ATTACHMENT_NAME), isMessageIncomplete = true)
        testSubject.processDraftMessage(partialMessage)

        // Act
        testSubject.processDraftMessage(partialMessage)

        // Assert
        assertThat(fakeView.downloadCompleteMessageCount).isEqualTo(1)
        assertThat(fakeView.missingAttachmentsWarningCount).isEqualTo(0)
        assertThat(testSubject.hasMissingDraftParts()).isTrue()
    }

    @Test
    fun `hasMissingDraftParts should be false once the downloaded attachments are there`() {
        // Arrange
        val fakeView = FakeAttachmentMvpView()
        val testSubject = createPresenter(fakeView)
        testSubject.processDraftMessage(messageViewInfoWith(missingAttachment(ATTACHMENT_NAME)))
        mockLoaderManager({ firstAttachmentWithMetadata(testSubject) })

        // Act
        testSubject.processDraftMessage(messageViewInfoWith(availableAttachment(ATTACHMENT_NAME)))

        // Assert
        assertThat(testSubject.hasMissingDraftParts()).isFalse()
    }

    @Test
    fun `a running download should be requested again after the activity is recreated`() {
        // Arrange
        val firstView = FakeAttachmentMvpView()
        val firstPresenter = createPresenter(firstView)
        firstPresenter.processDraftMessage(messageViewInfoWith(missingAttachment(ATTACHMENT_NAME)))
        val savedState = Bundle()
        firstPresenter.onSaveInstanceState(savedState)
        val recreatedView = FakeAttachmentMvpView()
        val recreatedPresenter = createPresenter(recreatedView)

        // Act
        recreatedPresenter.onRestoreInstanceState(savedState)

        // Assert
        assertThat(recreatedView.downloadCompleteMessageCount).isEqualTo(1)
        assertThat(recreatedPresenter.hasMissingDraftParts()).isTrue()
    }

    @Test
    fun failedContentCopyCancelsWaitingSendInsteadOfSendingWithoutAttachment() {
        val view = FakeAttachmentMvpView()
        val presenter = createPresenter(view)
        lateinit var callback: Delivery
        trackLoads { _, delivery -> callback = delivery }
        presenter.loadAllAvailableAttachments(messageViewInfoWith(availableAttachment(ATTACHMENT_NAME)))
        assertThat(presenter.checkOkForSendingOrDraftSaving(WaitingAction.SEND)).isTrue()
        callback.deliver(firstAttachmentWithMetadata(presenter).deriveWithLoadCancelled())
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(view.loadFailures).isEqualTo(1)
        assertThat(view.dismissWaitingDialogCount).isEqualTo(1)
        assertThat(view.performSendCount).isEqualTo(0)
    }

    @Test
    fun pendingInlineCopyDelaysDraftSaveUntilFileIsReady() {
        val view = FakeAttachmentMvpView()
        val presenter = createPresenter(view)
        lateinit var callback: Delivery
        trackLoads { _, delivery -> callback = delivery }
        val part = LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, SIZE).apply {
            addHeader(MimeHeader.HEADER_CONTENT_ID, CONTENT_ID)
        }
        val inline = AttachmentViewInfo(MIME_TYPE, ATTACHMENT_NAME, SIZE, URI, true, part, true)
        presenter.loadAllAvailableAttachments(messageViewInfoWith(inline))
        assertThat(presenter.checkOkForSendingOrDraftSaving(WaitingAction.SAVE)).isTrue()
        assertThat(view.performSaveCount).isEqualTo(0)
        val metadata = presenter.inlineAttachments.getValue(CONTENT_ID) as Attachment
        callback.deliver(metadata.deriveWithLoadComplete(PATH_TO_FILE))
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(view.performSaveCount).isEqualTo(1)
        assertThat(view.dismissWaitingDialogCount).isEqualTo(1)
    }

    @Test
    fun postedCompletionBelongsToRecreatedComposerOnly() {
        lateinit var callback: Delivery
        trackLoads { _, delivery -> callback = delivery }
        val oldView = FakeAttachmentMvpView()
        val old = createPresenter(oldView)
        old.loadAllAvailableAttachments(messageViewInfoWith(availableAttachment(ATTACHMENT_NAME)))
        old.checkOkForSendingOrDraftSaving(WaitingAction.SAVE)
        callback.deliver(firstAttachmentWithMetadata(old).deriveWithLoadComplete(PATH_TO_FILE))
        val state = Bundle().also(old::onSaveInstanceState)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(oldView.performSaveCount).isEqualTo(0)
        old.attachmentProgressDialogCancelled()
        val currentView = FakeAttachmentMvpView()
        createPresenter(currentView).onRestoreInstanceState(state)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(oldView.performSaveCount).isEqualTo(0)
        assertThat(currentView.performSaveCount).isEqualTo(1)
        assertThat(currentView.lastSaveWasExplicit).isEqualTo(true)
    }

    @Test
    fun sameComposerResumesPendingSendOnceAfterSavedState() {
        lateinit var callback: Delivery
        trackLoads { _, delivery -> callback = delivery }
        val view = FakeAttachmentMvpView()
        val presenter = createPresenter(view)
        presenter.loadAllAvailableAttachments(messageViewInfoWith(availableAttachment(ATTACHMENT_NAME)))
        presenter.checkOkForSendingOrDraftSaving(WaitingAction.SEND)
        presenter.onSaveInstanceState(Bundle())
        callback.deliver(firstAttachmentWithMetadata(presenter).deriveWithLoadComplete(PATH_TO_FILE))
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(view.performSendCount).isEqualTo(0)
        presenter.onResume()
        presenter.onResume()
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(view.performSendCount).isEqualTo(1)
    }

    @Test
    fun restoredMixedCopiesResumeSaveOnlyAfterBothAreReady() {
        checkRestoredMixedCopies(WaitingAction.SAVE, failInline = false)
    }

    @Test
    fun restoredInlineFailureCancelsSendAndIgnoresLateSuccess() {
        checkRestoredMixedCopies(WaitingAction.SEND, failInline = true)
    }

    private fun checkRestoredMixedCopies(action: WaitingAction, failInline: Boolean) {
        val callbacks = mutableMapOf<Int, Delivery>()
        trackLoads { id, delivery -> callbacks[id] = delivery }
        val old = createPresenter(FakeAttachmentMvpView())
        val part = LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, SIZE).apply {
            addHeader(MimeHeader.HEADER_CONTENT_ID, CONTENT_ID)
        }
        val inline = AttachmentViewInfo(MIME_TYPE, ATTACHMENT_NAME, SIZE, URI, true, part, true)
        old.loadAllAvailableAttachments(messageViewInfoWith(
            availableAttachment("regular", Uri.parse("content://fixture/regular")), inline,
        ))
        assertThat(old.checkOkForSendingOrDraftSaving(action)).isTrue()
        val state = Bundle().also(old::onSaveInstanceState)
        callbacks.clear()
        val view = FakeAttachmentMvpView()
        val restored = createPresenter(view)
        restored.onRestoreInstanceState(state)
        val regularCopy = firstAttachmentWithMetadata(restored)
        val inlineCopy = restored.inlineAttachments.getValue(CONTENT_ID) as Attachment
        callbacks.getValue(regularCopy.loaderId).deliver(regularCopy.deriveWithLoadComplete(PATH_TO_FILE))
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(view.performSaveCount + view.performSendCount).isEqualTo(0)
        val callback = callbacks.getValue(inlineCopy.loaderId)
        if (failInline) {
            callback.deliver(inlineCopy.deriveWithLoadCancelled())
            callback.deliver(inlineCopy.deriveWithLoadComplete(PATH_TO_FILE))
        } else {
            callback.deliver(inlineCopy.deriveWithLoadComplete(PATH_TO_FILE))
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(view.loadFailures).isEqualTo(if (failInline) 1 else 0)
        assertThat(view.performSaveCount).isEqualTo(if (failInline) 0 else 1)
        assertThat(view.performSendCount).isEqualTo(0)
        assertThat(view.dismissWaitingDialogCount).isEqualTo(1)
        assertThat(restored.inlineAttachments.containsKey(CONTENT_ID)).isEqualTo(!failInline)
    }

    private fun firstAttachmentWithMetadata(presenter: AttachmentPresenter): Attachment {
        return presenter.attachments.first {
            it?.state == app.smallthings.email.legacy.message.Attachment.LoadingState.METADATA
        } as Attachment
    }

    private fun missingInlineAttachment(name: String, uri: Uri = URI): AttachmentViewInfo {
        val localBodyPart = LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, SIZE)
        localBodyPart.addHeader(MimeHeader.HEADER_CONTENT_ID, name)
        return AttachmentViewInfo(MIME_TYPE, name, SIZE, uri, true, localBodyPart, false)
    }

    private fun createPresenter(view: AttachmentMvpView): AttachmentPresenter {
        return AttachmentPresenter(
            ApplicationProvider.getApplicationContext(),
            view,
            loaderManager,
            listener,
        )
    }

    private fun availableAttachment(name: String, uri: Uri = URI): AttachmentViewInfo {
        return AttachmentViewInfo(
            MIME_TYPE,
            name,
            SIZE,
            uri,
            false,
            LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, SIZE),
            true,
        )
    }

    private fun missingAttachment(name: String, uri: Uri = URI): AttachmentViewInfo {
        return AttachmentViewInfo(
            MIME_TYPE,
            name,
            SIZE,
            uri,
            false,
            LocalBodyPart(ACCOUNT_ID, mock(), MESSAGE_ID, SIZE),
            false,
        )
    }

    private fun messageViewInfoWith(
        vararg attachments: AttachmentViewInfo,
        isMessageIncomplete: Boolean = false,
    ): MessageViewInfo {
        val message = MimeMessage()
        MimeMessageHelper.setBody(message, TextBody(TEXT))
        return MessageViewInfo(
            message, isMessageIncomplete, message, SUBJECT, false, TEXT, TEXT, attachments.toList(), null,
            attachmentResolver, EXTRA_TEXT, ArrayList(), null,
        )
    }

    @Test
    fun unregisteredCopyCannotPublishEvenWithSameUriSlotAndPhase() {
        lateinit var delivery: Delivery
        trackLoads { _, current -> delivery = current }
        val view = FakeAttachmentMvpView()
        val owner = createPresenter(view)
        owner.loadAllAvailableAttachments(messageViewInfoWith(availableAttachment(ATTACHMENT_NAME)))
        val part = firstAttachmentWithMetadata(owner)
        loaderManager.destroyLoader(part.loaderId)
        delivery.deliver(part.deriveWithLoadComplete(PATH_TO_FILE))
        assertThat(firstAttachmentWithMetadata(owner)).isEqualTo(part)
        assertThat(view.performSaveCount + view.performSendCount).isEqualTo(0)
    }

    private class Delivery(private val active: Loader<Attachment>, private val callbacks: LoaderCallbacks<Attachment>) {
        fun deliver(part: Attachment) = callbacks.onLoadFinished(active, part)
    }

    // Use the presenter's real onCreateLoader without starting any I/O. Recreating
    // the presenter replaces callbacks, not the loader registered for that ID.
    private fun trackLoads(registered: (Int, Delivery) -> Unit) {
        val active = mutableMapOf<Int, Loader<Attachment>>()
        doAnswer { active[it.getArgument<Int>(0)] }.whenever(loaderManager).getLoader<Attachment>(anyInt())
        doAnswer {
            active.remove(it.getArgument<Int>(0))
            null
        }.whenever(loaderManager).destroyLoader(anyInt())
        doAnswer {
            val id = it.getArgument<Int>(0)
            val callbacks = it.getArgument<LoaderCallbacks<Attachment>>(2)
            val args = it.getArgument<Bundle>(1)
            val loader = active.getOrPut(id) { callbacks.onCreateLoader(id, args) }
            registered(id, Delivery(loader, callbacks))
            loader
        }.whenever(loaderManager).initLoader(anyInt(), any(), any<LoaderCallbacks<Attachment>>())
    }

    private fun mockLoaderManager(attachmentSupplier: Supplier<Attachment>) {
        trackLoads { _, delivery -> delivery.deliver(attachmentSupplier.get().deriveWithLoadComplete(PATH_TO_FILE)) }
    }
}

private class FakeAttachmentMvpView : AttachmentMvpView {
    var downloadCompleteMessageCount = 0
    var missingAttachmentsWarningCount = 0
    var waitingDialogAction: WaitingAction? = null
    var dismissWaitingDialogCount = 0
    var performSendCount = 0
    var lastSaveWasExplicit: Boolean? = null
    var performSaveCount = 0
    var loadFailures = 0

    override fun showWaitingForAttachmentDialog(waitingAction: WaitingAction?) {
        waitingDialogAction = waitingAction
    }

    override fun dismissWaitingForAttachmentDialog() {
        dismissWaitingDialogCount++
    }

    override fun showPickAttachmentDialog(requestCode: Int) = Unit
    override fun addAttachmentView(attachment: Attachment?) = Unit
    override fun removeAttachmentView(attachment: Attachment?) = Unit
    override fun updateAttachmentView(attachment: Attachment?) = Unit

    override fun performSendAfterChecks() {
        performSendCount++
    }

    override fun performSaveAfterChecks(explicitSave: Boolean) {
        performSaveCount++
        lastSaveWasExplicit = explicitSave
    }

    override fun showAttachmentLoadFailure() { loadFailures++ }

    override fun showMissingAttachmentsPartialMessageWarning() {
        missingAttachmentsWarningCount++
    }

    override fun showMissingAttachmentsPartialMessageForwardWarning() = Unit

    override fun downloadCompleteMessage() {
        downloadCompleteMessageCount++
    }
}
