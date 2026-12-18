package app.smallthings.email.legacy.ui.messageview

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.legacy.message.controller.MessagingListener
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.LocalBodyPart
import app.smallthings.email.legacy.mailstore.LocalPart
import app.smallthings.email.legacy.provider.AttachmentTempFileProvider
import app.smallthings.email.android.R
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.sync.Mutex
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.legacy.logging.Log
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.After
import org.junit.Before
import org.koin.core.context.GlobalContext.stopKoin
import org.koin.core.context.startKoin
import org.koin.dsl.module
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
