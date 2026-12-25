package app.smallthings.email.legacy.ui.messageview

import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ResolveInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.LocalBodyPart
import app.smallthings.email.legacy.mailstore.LocalPart
import app.smallthings.email.legacy.provider.AttachmentTempFileProvider
import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Before
import org.koin.core.context.GlobalContext.stopKoin
import org.koin.core.context.startKoin
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast

class AttachmentControllerTest : RobolectricTest() {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val logger = TestLogger()

    private val displayName = "document.pdf"
    private val mimeType = "application/pdf"
    private val part = LocalBodyPart(
        AccountIdFactory.of("00000000-0000-4000-0000-000000000000"),
        null,
        1L,
        42L,
    )

    @Before
    fun setUp() {
        Log.logger = logger
        startKoin {
            modules(
                module {
                    single<GeneralSettingsManager> { FakeGeneralSettingsManager() }
                },
            )
        }
        initializeAttachmentTempFileProvider()
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `attachment content is set available if download is success`() = runTest {
        // Arrange
        val fakeAttachment = AttachmentViewInfo(
            mimeType = mimeType,
            displayName = displayName,
            size = 42L,
            internalUri = "content://internal/path".toUri(),
            inlineAttachment = false,
            part = part,
            isContentAvailable = false,
        )

        val fakeAttachmentController = AttachmentController(
            context = context,
            controller = FakeAttachmentLoadingController(),
            attachmentDisplayController = FakeAttachmentDisplayController(),
            attachment = fakeAttachment,
            ioDispatcher = UnconfinedTestDispatcher(),
            logger = logger,
        )
        val fileContent = "This is test data".toByteArray()
        val inputStream = ByteArrayInputStream(fileContent)
        val contentResolverShadow = shadowOf(context.contentResolver)

        contentResolverShadow.registerInputStream("content://internal/path".toUri(), inputStream)

        // Act
        fakeAttachmentController.viewAttachment(this)
        advanceUntilIdle()

        // Assert
        assertThat(fakeAttachment.isContentAvailable).isTrue()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `saveAttachmentTo should write internal URI data into document URI`() = runTest {
        // Arrange
        val internalUri = "content://internal/path".toUri()
        val documentUri = "content://document/path".toUri()

        val thisAttachment = AttachmentViewInfo(
            mimeType = mimeType,
            displayName = displayName,
            size = 42L,
            internalUri = internalUri,
            inlineAttachment = false,
            part = part,
            isContentAvailable = true,
        )

        val controller = AttachmentController(
            context = context,
            controller = FakeAttachmentLoadingController(),
            attachmentDisplayController = FakeAttachmentDisplayController(),
            attachment = thisAttachment,
            ioDispatcher = UnconfinedTestDispatcher(),
            logger = logger,
        )

        val fileContent = "This is test data".toByteArray()
        val inputStream = ByteArrayInputStream(fileContent)
        val outputStream = ByteArrayOutputStream()

        val contentResolverShadow = shadowOf(context.contentResolver)
        contentResolverShadow.registerInputStream(internalUri, inputStream)
        contentResolverShadow.registerOutputStream(documentUri, outputStream)

        // Act
        controller.saveAttachmentTo(this, documentUri)
        advanceUntilIdle()

        // Assert
        val writtenBytes = outputStream.toByteArray()
        assertThat(writtenBytes).isEqualTo(fileContent)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `viewing attachment should an appropriate activity with ACTION intent`() = runTest {
        // Arrange
        val application = ApplicationProvider.getApplicationContext<Application>()
        val shadowApplication = shadowOf(application)
        val contentResolverShadow = shadowOf(context.contentResolver)
        val internalUri = "content://internal/path".toUri()

        val thisAttachment = AttachmentViewInfo(
            mimeType = mimeType,
            displayName = displayName,
            size = 42L,
            internalUri = internalUri,
            inlineAttachment = false,
            part = part,
            isContentAvailable = true,
        )

        val controller = AttachmentController(
            context = context,
            controller = FakeAttachmentLoadingController(),
            attachmentDisplayController = FakeAttachmentDisplayController(),
            attachment = thisAttachment,
            ioDispatcher = UnconfinedTestDispatcher(),
            logger = logger,
        )

        val fileContent = "This is test data".toByteArray()
        val inputStream = ByteArrayInputStream(fileContent)
        contentResolverShadow.registerInputStream(internalUri, inputStream)

        // Act
        controller.viewAttachment(this)
        advanceUntilIdle()

        // Assert
        val intent = shadowApplication.nextStartedActivity
        assertThat(intent).isNotNull()
        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.type).isEqualTo("application/octet-stream")
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `cancelled download can cache content without opening the attachment`() = runTest {
        val attachment = unloadedAttachment("preview")
        val loader = DelayedAttachmentLoader()
        val display = FakeAttachmentDisplayController()
        val controller = AttachmentController(
            context, loader, display, attachment, UnconfinedTestDispatcher(testScheduler), logger,
        )
        val application = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context.contentResolver)
            .registerInputStream(attachment.internalUri, ByteArrayInputStream(byteArrayOf(1)))

        controller.viewAttachment(this)
        runCurrent()
        val request = display.requests.single()
        request.cancel()
        runCurrent()
        loader.complete(0)
        advanceUntilIdle()

        assertThat(request.closed).isTrue()
        assertThat(attachment.isContentAvailable).isTrue()
        assertThat(display.refreshed).isEqualTo(emptyList())
        assertThat(shadowOf(application).nextStartedActivity).isNull()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `null destinations do not start a download and failed downloads retire without saving`() = runTest {
        val attachment = unloadedAttachment("failed")
        val loader = DelayedAttachmentLoader()
        val display = FakeAttachmentDisplayController()
        val controller = AttachmentController(
            context, loader, display, attachment, UnconfinedTestDispatcher(testScheduler), logger,
        )
        controller.saveAttachmentTo(this, null)
        controller.saveAttachmentToDirectory(this, null)
        runCurrent()
        assertThat(loader.listeners.size).isEqualTo(0)

        val destination = "content://document/failed".toUri()
        val output = ByteArrayOutputStream()
        val resolver = shadowOf(context.contentResolver)
        resolver.registerInputStream(attachment.internalUri, ByteArrayInputStream(byteArrayOf(42)))
        resolver.registerOutputStream(destination, output)
        controller.saveAttachmentTo(this, destination)
        runCurrent()
        loader.listeners.single().loadAttachmentFailed(null, null, null, "unavailable")
        advanceUntilIdle()
        assertThat(display.requests.single().closed).isTrue()
        assertThat(attachment.isContentAvailable).isEqualTo(false)
        assertThat(display.refreshed).isEqualTo(emptyList())
        assertThat(output.size()).isEqualTo(0)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `parallel saves retain separate progress owners when one is cancelled`() = runTest {
        val first = unloadedAttachment("first")
        val second = unloadedAttachment("second")
        val loader = DelayedAttachmentLoader()
        val display = FakeAttachmentDisplayController()
        val mutex = Mutex()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val firstDestination = "content://document/first".toUri()
        val secondDestination = "content://document/second".toUri()
        val contents = "saved second attachment".toByteArray()
        val firstOutput = ByteArrayOutputStream()
        val secondOutput = ByteArrayOutputStream()
        val resolver = shadowOf(context.contentResolver)
        resolver.registerInputStream(first.internalUri, ByteArrayInputStream(byteArrayOf(1)))
        resolver.registerInputStream(second.internalUri, ByteArrayInputStream(contents))
        resolver.registerOutputStream(firstDestination, firstOutput)
        resolver.registerOutputStream(secondDestination, secondOutput)

        AttachmentController(context, loader, display, first, dispatcher, logger, mutex)
            .saveAttachmentTo(this, firstDestination)
        AttachmentController(context, loader, display, second, dispatcher, logger, mutex)
            .saveAttachmentTo(this, secondDestination)
        runCurrent()
        val firstRequest = display.requests.single()
        assertThat(firstRequest.attachment).isEqualTo(first)
        assertThat(loader.listeners.size).isEqualTo(1)

        firstRequest.cancel()
        runCurrent()
        val secondRequest = display.requests.last()
        assertThat(secondRequest.attachment).isEqualTo(second)
        loader.listeners[0].updateProgress(4)
        loader.complete(0)
        loader.listeners[1].updateProgress(12)
        runCurrent()
        assertThat(secondRequest.progress).isEqualTo(listOf(12))
        assertThat(secondRequest.closed).isEqualTo(false)
        assertThat(firstOutput.size()).isEqualTo(0)

        loader.complete(1)
        advanceUntilIdle()
        assertThat(firstRequest.closed).isTrue()
        assertThat(secondRequest.closed).isTrue()
        assertThat(display.refreshed).isEqualTo(listOf(second))
        assertThat(firstOutput.size()).isEqualTo(0)
        assertThat(secondOutput.toByteArray().toList()).isEqualTo(contents.toList())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `missing source stream does not open or truncate the destination`() = runTest {
        val attachment = unloadedAttachment("source", authority = "unavailable-stream").apply {
            setContentAvailable()
        }
        val destination = "content://document/untouched".toUri()
        val output = ByteArrayOutputStream().apply { write(42) }
        var destinationOpens = 0
        registerUnavailableStreamProvider()
        shadowOf(context.contentResolver).registerOutputStreamSupplier(destination) {
            destinationOpens++
            output.reset()
            output
        }

        AttachmentController(context, FakeAttachmentLoadingController(), FakeAttachmentDisplayController(), attachment,
            UnconfinedTestDispatcher(testScheduler), logger).saveAttachmentTo(this, destination)
        advanceUntilIdle()

        assertThat(destinationOpens).isEqualTo(0)
        assertThat(output.toByteArray().toList()).isEqualTo(listOf<Byte>(42))
        assertThat(ShadowToast.getTextOfLatestToast())
            .isEqualTo(context.getString(R.string.message_view_status_attachment_not_saved))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `missing destination stream reports save failure`() = runTest {
        val attachment = unloadedAttachment("valid-source").apply { setContentAvailable() }
        val destination = "content://unavailable-stream/destination".toUri()
        registerUnavailableStreamProvider()
        shadowOf(context.contentResolver)
            .registerInputStream(attachment.internalUri, ByteArrayInputStream(byteArrayOf(1)))

        AttachmentController(context, FakeAttachmentLoadingController(), FakeAttachmentDisplayController(), attachment,
            UnconfinedTestDispatcher(testScheduler), logger).saveAttachmentTo(this, destination)
        advanceUntilIdle()

        assertThat(ShadowToast.getTextOfLatestToast())
            .isEqualTo(context.getString(R.string.message_view_status_attachment_not_saved))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `denied document creation in the selected tree reports save failure`() = runTest {
        val treeAuthority = "denied-tree"
        val info = ProviderInfo().apply {
            authority = treeAuthority
            exported = true
        }
        val provider = Robolectric.buildContentProvider(DeniedTreeProvider::class.java).create(info).get()
        val directory = android.provider.DocumentsContract.buildTreeDocumentUri(treeAuthority, "selected")
        val attachment = unloadedAttachment("selected").apply { setContentAvailable() }

        AttachmentController(context, FakeAttachmentLoadingController(), FakeAttachmentDisplayController(), attachment,
            UnconfinedTestDispatcher(testScheduler), logger).saveAttachmentToDirectory(this, directory)
        advanceUntilIdle()

        assertThat(provider.attempts).isEqualTo(1)
        assertThat(ShadowToast.getTextOfLatestToast())
            .isEqualTo(context.getString(R.string.message_view_status_attachment_not_saved))
    }

    class DeniedTreeProvider : UnavailableStreamProvider() {
        var attempts = 0

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            attempts++
            throw SecurityException("Tree write denied")
        }
    }

    private fun unloadedAttachment(name: String, authority: String = "internal") = AttachmentViewInfo(
        mimeType = mimeType,
        displayName = "$name.pdf",
        size = 42L,
        internalUri = Uri.parse("content://$authority/$name"),
        inlineAttachment = false,
        part = part,
        isContentAvailable = false,
    )

    private fun initializeAttachmentTempFileProvider() {
        val attachmentTempFileProviderAuthority = "${context.packageName}.tempfileprovider"

        val info = ProviderInfo().apply {
            authority = attachmentTempFileProviderAuthority
            grantUriPermissions = true
        }
        Robolectric.buildContentProvider(AttachmentTempFileProvider::class.java).create(info)
    }

    private fun registerUnavailableStreamProvider() {
        val info = ProviderInfo().apply {
            authority = "unavailable-stream"
            exported = true
        }
        Robolectric.buildContentProvider(UnavailableStreamProvider::class.java).create(info)
    }

    open class UnavailableStreamProvider : ContentProvider() {
        override fun onCreate(): Boolean = true
        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor? = null
        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null
    }

    class FakeAttachmentDisplayController : AttachmentDisplayController {
        val requests = mutableListOf<Request>()
        val refreshed = mutableListOf<AttachmentViewInfo>()

        override fun showAttachmentLoadingDialog(attachment: AttachmentViewInfo, onCancel: () -> Unit) =
            Request(attachment, onCancel).also { requests += it }

        override fun refreshAttachmentThumbnail(attachment: AttachmentViewInfo) {
            refreshed += attachment
        }

        class Request(val attachment: AttachmentViewInfo, val cancel: () -> Unit) :
            AttachmentDisplayController.DownloadProgress {
            val progress = mutableListOf<Int>()
            var closed = false
                private set

            override fun update(bytes: Int) {
                if (!closed) progress += bytes
            }

            override fun close() {
                closed = true
            }
        }
    }

    private class DelayedAttachmentLoader : AttachmentLoadingController {
        val listeners = mutableListOf<MessagingListener>()

        override fun loadAttachment(part: Part?, listener: MessagingListener) {
            listeners += listener
        }

        fun complete(index: Int) {
            listeners[index].loadAttachmentFinished(null, null, null)
        }
    }

    class FakeAttachmentLoadingController : AttachmentLoadingController {
        override fun loadAttachment(
            part: Part?,
            listener: MessagingListener,
        ) {
            val localPart = part as? LocalPart
            listener.loadAttachmentFinished(AccountIdFactory.create(), localPart?.message, part)
        }
    }

    private class FakeGeneralSettingsManager : GeneralSettingsManager {
        override fun getSettings(): GeneralSettings = getConfig()
        override fun getSettingsFlow(): Flow<GeneralSettings> = getConfigFlow()
        override fun getConfig(): GeneralSettings = GeneralSettings(
            platformConfigProvider = object : PlatformConfigProvider {
                override val isDebug: Boolean = true
            },
        )

        override fun getConfigFlow(): Flow<GeneralSettings> = flowOf(getConfig())
        override fun save(config: GeneralSettings) = Unit
    }
}

class ReaderContactImageGateTest {
    @Test
    fun replacementDuringAuthorizationCannotPublishTheEarlierImageGrant() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        var previous = 0
        var next = 0
        gate.defer(
            lookup = { true },
            isCurrent = { true },
            canAllow = {
                gate.defer({ true }, { true }) { next++ }
                true
            },
            allow = { previous++ },
        )
        gate.resolve(this)
        runCurrent()
        assertEquals(0, previous)
        gate.resolve(this)
        runCurrent()
        assertEquals(1, next)
    }

    @Test
    fun nameLookupLostBeforeStartIsNotDispatchedAndCanRetry() = runTest {
        val gate = ReaderContactGate<String>(StandardTestDispatcher(testScheduler))
        var owner = true
        var attempts = 0
        var shown: String? = null
        gate.bind({ attempts++; "name" }, { owner }, { true }) { shown = it }
        gate.resolve({ this })
        owner = false
        runCurrent()
        assertEquals(0, attempts)
        owner = true
        gate.resolve({ this })
        runCurrent()
        assertEquals(1, attempts)
        assertEquals("name", shown)
    }

    @Test
    fun `images stay blocked until a known contact has been resolved`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        val isKnownContact = CompletableDeferred<Boolean>()
        var allowCount = 0
        gate.defer(lookup = { isKnownContact.await() }, isCurrent = { true }, allow = { allowCount++ })

        gate.resolve(this)
        runCurrent()
        assertEquals(0, allowCount)

        isKnownContact.complete(true)
        runCurrent()
        gate.resolve(this)
        runCurrent()
        assertEquals(1, allowCount)
    }

    @Test
    fun `inactive readers do no contact work and reject results received after losing selection`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        val isKnownContact = CompletableDeferred<Boolean>()
        var selected = false
        var queryCount = 0
        var allowCount = 0
        gate.defer(
            lookup = { queryCount++; isKnownContact.await() },
            isCurrent = { selected },
            allow = { allowCount++ },
        )

        gate.resolve(this)
        runCurrent()
        assertEquals(0, queryCount)

        selected = true
        gate.resolve(this)
        runCurrent()
        selected = false
        isKnownContact.complete(true)
        runCurrent()
        assertEquals(1, queryCount)
        assertEquals(0, allowCount)

        selected = true
        gate.resolve(this)
        runCurrent()
        assertEquals(2, queryCount)
        assertEquals(1, allowCount)
    }

    @Test
    fun `replacing a document leaves the new document blocked even when the old sender was known`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        val oldSender = CompletableDeferred<Boolean>()
        var allowCount = 0
        gate.defer(lookup = { oldSender.await() }, isCurrent = { true }, allow = { allowCount++ })
        gate.resolve(this)
        runCurrent()

        gate.defer(lookup = { false }, isCurrent = { true }, allow = { allowCount++ })
        oldSender.complete(true)
        gate.resolve(this)
        runCurrent()
        assertEquals(0, allowCount)
    }

    @Test
    fun `clearing a lookup on manual choice or teardown discards a delayed result`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        val result = CompletableDeferred<Boolean>()
        var allowCount = 0
        gate.defer(lookup = { result.await() }, isCurrent = { true }, allow = { allowCount++ })
        gate.resolve(this)
        runCurrent()

        gate.clear()
        result.complete(true)
        gate.resolve(this)
        runCurrent()
        assertEquals(0, allowCount)
    }

    @Test
    fun `contacts provider failures leave remote images blocked`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        var allowCount = 0
        gate.defer(
            lookup = { throw IllegalStateException("Provider unavailable") },
            isCurrent = { true },
            allow = { allowCount++ },
        )

        gate.resolve(this)
        runCurrent()
        assertEquals(0, allowCount)
    }

    @Test
    fun `a current reader cannot allow a known sender after the account policy is revoked`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        val mainTasks = ArrayDeque<Runnable>()
        val pausedMain = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                mainTasks.addLast(block)
            }
        }
        var accountAllowsContactImages = true
        var allowCount = 0
        gate.defer(
            lookup = { true },
            isCurrent = { true },
            canAllow = { accountAllowsContactImages },
            allow = { allowCount++ },
        )
        gate.resolve(CoroutineScope(pausedMain))
        mainTasks.removeFirst().run()
        runCurrent()
        assertEquals(1, mainTasks.size)

        accountAllowsContactImages = false
        mainTasks.removeFirst().run()

        assertEquals(0, allowCount)
    }

    @Test
    fun `reusing an account ID for a different incoming account does not allow images`() {
        val bound = UiFakeLegacyAccount.create(id = ACCOUNT_ID).copy(showPictures = ShowPictures.ONLY_FROM_CONTACTS)
        val incoming = bound.incomingServerSettings
        val withDifferentIncoming = bound.copy(incomingServerSettings = incoming.copy(username = "other@example.test"))
        val withChangedPassword = bound.copy(incomingServerSettings = incoming.copy(password = "replacement"))

        assertFalse(allowsAutomaticContactImages(bound, null))
        assertFalse(allowsAutomaticContactImages(bound, withDifferentIncoming))
        assertFalse(allowsAutomaticContactImages(bound, bound.copy(showPictures = ShowPictures.NEVER)))
        assertTrue(allowsAutomaticContactImages(bound, bound))
        assertTrue(allowsAutomaticContactImages(bound, withChangedPassword))
    }

    @Test
    fun `reader names require the selected page, current preference, and same account`() {
        val bound = UiFakeLegacyAccount.create(id = ACCOUNT_ID)
        val replacement = bound.copy(
            incomingServerSettings = bound.incomingServerSettings.copy(username = "other@example.test"),
        )

        assertTrue(allowsReaderContactNames(bound, bound, isSelectedReader = true, contactNamesEnabled = true))
        assertFalse(allowsReaderContactNames(bound, bound, isSelectedReader = false, contactNamesEnabled = true))
        assertFalse(allowsReaderContactNames(bound, bound, isSelectedReader = true, contactNamesEnabled = false))
        assertFalse(allowsReaderContactNames(bound, null, isSelectedReader = true, contactNamesEnabled = true))
        assertFalse(allowsReaderContactNames(bound, replacement, isSelectedReader = true, contactNamesEnabled = true))
    }
}

class ReaderPolicyTest {
    @Test
    fun selectedPageSettlesBeforeDiffCommitsAndTeardownUsesTheRightOrder() {
        val idle = ViewPager2.SCROLL_STATE_IDLE
        val drag = ViewPager2.SCROLL_STATE_DRAGGING
        val settling = ViewPager2.SCROLL_STATE_SETTLING
        assertEquals(0x65432, ReaderPagerWire.pane(1, idle, false))
        assertEquals(0x6432, ReaderPagerWire.pane(2, idle, false))
        assertEquals(0x827, ReaderPagerWire.pane(3, idle, true))
        assertEquals(0xc9, ReaderPagerWire.pane(4, idle, true))
        assertEquals(0xba, ReaderPagerWire.pane(4, drag, true))
        assertEquals(0, ReaderPagerWire.pane(5, drag, true))
        assertEquals(13, ReaderPagerWire.pane(5, settling, true))
        assertEquals(0, ReaderPagerWire.pane(5, settling, false))
        assertEquals(9, ReaderPagerWire.pane(5, idle, true))
    }

    @Test
    fun retentionNeverSubstitutesForSelectedOwnerAndPart() {
        assertEquals(2, ReaderPagerWire.renewal(0, 1, -1, 0))
        assertEquals(0, ReaderPagerWire.renewal(1, 1, -1, 0))
        assertEquals(-1, ReaderPagerWire.direction(4, 4, -1))
        assertEquals(-1, ReaderPagerWire.adjacent(2, 3, 1))
        assertEquals(2, ReaderPagerWire.projection(48 * 1024, 2, false))
        assertEquals(1, ReaderPagerWire.projection(48 * 1024, 2, true))
        assertEquals(0, ReaderPagerWire.projection(48 * 1024 + 1, 1, false))
        val id = (1L shl 32) + 1
        assertTrue(ReaderPagerWire.reuse(id, id, false, false))
        assertFalse(ReaderPagerWire.reuse(id, 1L, false, false))
        assertFalse(ReaderPagerWire.reuse(id, id, true, false))
        assertFalse(ReaderPagerWire.reuse(id, id, false, true))
    }

    @Test
    fun forecastAndStaleContactAuthorizationCannotGrantImages() {
        val forecast = ReaderPresentation.headerImages(0, 0, true, false, false)
        assertEquals(0x11, forecast)
        assertEquals(1, ReaderPresentation.headerImages(forecast and 7, 4, false, false, false))
        assertEquals(0x20, ReaderPresentation.headerImages(forecast and 7, 1, false, false, false))
        assertEquals(0, ReaderPresentation.headerImages(0, 4, false, true, false))
        assertEquals(0x52, ReaderPresentation.headerImages(0, 4, false, false, false))
        assertEquals(7, ReaderPresentation.document(7, 6, true, false))
        assertEquals(7, ReaderPresentation.document(7, 6, false, true))
        assertEquals(0x3f, ReaderPresentation.document(7, 6, false, false))
        val checked = ReaderPresentation.contact(2, 4, true, true)
        assertEquals(3, checked)
        assertEquals(0, ReaderPresentation.contact(checked, 5, true, false))
        assertEquals(0, ReaderPresentation.contact(checked, 5, false, true))
    }
}

class ViewIntentFinderTest : RobolectricTest() {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val attachmentTempFileProviderAuthority = "${context.packageName}.tempfileprovider"
    private val viewIntentFinder = ViewIntentFinder(context)

    @Before
    fun setUp() {
        startKoin {
            modules(
                module {
                    single { mock<GeneralSettingsManager>() }
                },
            )
        }
        // The AttachmentTempFileProvider methods called by ViewIntentFinder require the AUTHORITY property to be
        // set. The most robust way to accomplish this is to properly initialize the content provider.
        initializeAttachmentTempFileProvider()
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun `provided non-default content type should be preferred`() {
        addViewerAppFor(mimeType = "application/pdf")
        addViewerAppFor(mimeType = "application/octet-stream")
        val contentUri = "content://$attachmentTempFileProviderAuthority/id".toUri()
        val displayName = "document.pdf"
        val mimeType = "application/pdf"

        val result = viewIntentFinder.getBestViewIntent(contentUri, displayName, mimeType)

        assertThat(result).all {
            prop(Intent::getAction).isEqualTo(Intent.ACTION_VIEW)
            prop(Intent::getData).isEqualTo(
                "content://$attachmentTempFileProviderAuthority/id?mime_type=application%2Fpdf".toUri(),
            )
            prop(Intent::getType).isEqualTo("application/pdf")
        }
    }

    @Test
    fun `inferred content type should be preferred over provided default content type`() {
        addViewerAppFor(mimeType = "application/pdf")
        addViewerAppFor(mimeType = "application/octet-stream")
        val contentUri = "content://$attachmentTempFileProviderAuthority/id".toUri()
        val displayName = "document.pdf"
        val mimeType = "application/octet-stream"

        val result = viewIntentFinder.getBestViewIntent(contentUri, displayName, mimeType)

        assertThat(result).all {
            prop(Intent::getAction).isEqualTo(Intent.ACTION_VIEW)
            prop(Intent::getData).isEqualTo(
                "content://$attachmentTempFileProviderAuthority/id?mime_type=application%2Fpdf".toUri(),
            )
            prop(Intent::getType).isEqualTo("application/pdf")
        }
    }

    @Test
    fun `inferred content type should be used when no app is installed for provided content type`() {
        addViewerAppFor(mimeType = "text/plain")
        addViewerAppFor(mimeType = "application/octet-stream")
        val contentUri = "content://$attachmentTempFileProviderAuthority/id".toUri()
        val displayName = "document.txt"
        val mimeType = "text/fancy-format"

        val result = viewIntentFinder.getBestViewIntent(contentUri, displayName, mimeType)

        assertThat(result).all {
            prop(Intent::getAction).isEqualTo(Intent.ACTION_VIEW)
            prop(Intent::getData).isEqualTo(
                "content://$attachmentTempFileProviderAuthority/id?mime_type=text%2Fplain".toUri(),
            )
            prop(Intent::getType).isEqualTo("text/plain")
        }
    }

    @Test
    fun `fall back to default content type when no app is installed for provided content type`() {
        addViewerAppFor(mimeType = "application/octet-stream")
        val contentUri = "content://$attachmentTempFileProviderAuthority/id".toUri()
        val displayName = "document.pdf"
        val mimeType = "application/pdf"

        val result = viewIntentFinder.getBestViewIntent(contentUri, displayName, mimeType)

        assertThat(result).all {
            prop(Intent::getAction).isEqualTo(Intent.ACTION_VIEW)
            prop(Intent::getData).isEqualTo(
                "content://$attachmentTempFileProviderAuthority/id?mime_type=application%2Foctet-stream".toUri(),
            )
            prop(Intent::getType).isEqualTo("application/octet-stream")
        }
    }

    @Test
    fun `unresolved probes retain order duplicates and only the requested read grant`() {
        val probes = mutableListOf<Intent>()
        val manager = mock<PackageManager>()
        whenever(manager.queryIntentActivities(any<Intent>(), eq(PackageManager.MATCH_DEFAULT_ONLY))).thenAnswer {
            probes.add(it.getArgument<Intent>(0))
            emptyList<ResolveInfo>()
        }
        val finder = ViewIntentFinder(object : ContextWrapper(context) {
            override fun getPackageManager() = manager
        })
        val uri = "content://$attachmentTempFileProviderAuthority/id".toUri()
        val generic = "application/octet-stream"
        fun checkOrder(declared: String, filename: String?, expected: List<String>) {
            probes.clear()
            val result = finder.getBestViewIntent(uri, filename, declared)
            assertThat(probes.map { it.type }).isEqualTo(expected)
            assertThat(result === probes.last()).isEqualTo(true)
            for (intent in probes) {
                assertThat(intent.flags).isEqualTo(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            }
        }
        checkOrder("APPLICATION/OCTET-STREAM", null, listOf(generic, generic))
        checkOrder("application/pdf", null, listOf("application/pdf", generic, generic))
        checkOrder("application/pdf", "doc.pdf", listOf("application/pdf", generic))
        checkOrder("application/PDF", "doc.pdf", listOf("application/PDF", "application/pdf", generic))
    }

    private fun initializeAttachmentTempFileProvider() {
        val info = ProviderInfo().apply {
            authority = attachmentTempFileProviderAuthority
            grantUriPermissions = true
        }
        Robolectric.buildContentProvider(AttachmentTempFileProvider::class.java).create(info)
    }

    private var packageCounter = 1

    private fun addViewerAppFor(mimeType: String) {
        val viewerPackageName = "test.viewerapp.$packageCounter"
        val viewerActivityName = "$viewerPackageName.activity"
        packageCounter++

        val packageManager = shadowOf(context.packageManager)

        packageManager.installPackage(
            PackageInfo().apply {
                packageName = viewerPackageName
            },
        )

        val viewerActivityComponentName = ComponentName(viewerPackageName, viewerActivityName)
        packageManager.addActivityIfNotPresent(viewerActivityComponentName)

        val intentFilter = IntentFilter(Intent.ACTION_VIEW).apply {
            addDataType(mimeType)
            addDataScheme("content")
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        packageManager.addIntentFilterForActivity(viewerActivityComponentName, intentFilter)
    }
}
