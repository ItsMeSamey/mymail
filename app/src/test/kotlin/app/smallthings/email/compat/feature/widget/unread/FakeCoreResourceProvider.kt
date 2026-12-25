package app.smallthings.email.compat.feature.widget.unread

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import app.smallthings.email.android.R
import app.smallthings.email.android.widget.provider.UnreadWidgetProvider
import app.smallthings.email.compat.legacy.message.controller.MessageCounts
import app.smallthings.email.compat.legacy.message.controller.MessageCountsProvider
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.SearchAccount
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.notification.PushNotificationState
import app.smallthings.email.legacy.ui.messagelist.DefaultFolderProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.dsl.module
import org.koin.test.AutoCloseKoinTest
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class FakeCoreResourceProvider : CoreResourceProvider {
    override fun unifiedInboxTitle(): String = "Unified Inbox"

    override fun unifiedInboxDetail(): String = "Messages in the inbox of every account"

    override fun defaultIdentityDescription(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun contactDisplayNamePrefix(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun contactUnknownSender(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun contactUnknownRecipient(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun messageHeaderFrom(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun messageHeaderTo(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun messageHeaderCc(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun messageHeaderDate(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun messageHeaderSubject(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun messageHeaderSeparator(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun noSubject(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun userAgent(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun replyHeader(sender: String): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun replyHeader(sender: String, sentDate: String): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun pushNotificationText(notificationState: PushNotificationState): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun pushNotificationInfoText(): String {
        throw UnsupportedOperationException("not implemented")
    }

    override fun pushNotificationGrantAlarmPermissionText(): String {
        throw UnsupportedOperationException("not implemented")
    }
}

@RunWith(RobolectricTestRunner::class)
class UnreadWidgetConfigurationFragmentTest : AutoCloseKoinTest() {
    private val accountManager = mock<LegacyAccountManager>()

    @Before
    fun setUp() {
        startKoin {
            modules(module { single<LegacyAccountManager> { accountManager } })
        }
    }

    @Test
    fun missingRestoredAccountClearsAccountAndFolderSelection() {
        val removedAccount = AccountIdFactory.create()
        val saved = Bundle().apply {
            putString(ACCOUNT_KEY, removedAccount.toString())
            putBoolean(FOLDER_COUNT_KEY, true)
            putLong(FOLDER_ID_KEY, 42L)
            putString(FOLDER_NAME_KEY, "Removed folder")
        }
        val fragment = UnreadWidgetConfigurationFragment.create(appWidgetId = 7)

        fragment.restoreInstanceState(saved)
        val restored = Bundle().also(fragment::onSaveInstanceState)

        verify(accountManager).findById(removedAccount)
        assertNull(restored.getString(ACCOUNT_KEY))
        assertFalse(restored.getBoolean(FOLDER_COUNT_KEY))
        assertFalse(restored.containsKey(FOLDER_ID_KEY))
        assertNull(restored.getString(FOLDER_NAME_KEY))
    }

    private companion object {
        const val ACCOUNT_KEY = "app.smallthings.email.legacy.widget.unread.selectedAccountUuid"
        const val FOLDER_COUNT_KEY = "app.smallthings.email.widget.unread.folderCountEnabled"
        const val FOLDER_ID_KEY = "app.smallthings.email.legacy.widget.unread.selectedFolderId"
        const val FOLDER_NAME_KEY = "app.smallthings.email.legacy.widget.unread.selectedFolderDisplayName"
    }
}

@RunWith(RobolectricTestRunner::class)
class UnreadWidgetDataProviderTest : AutoCloseKoinTest() {
    private val context: Context = RuntimeEnvironment.getApplication()

    private val accountId = AccountIdFactory.create()
    private val account = createAccount(accountId)
    private val accountManager = createAccountManager()
    private val messageCountsProvider = createMessageCountsProvider()
    private val defaultFolderStrategy = createDefaultFolderStrategy()
    private val folderQueryRepository = createFolderQueryRepository()
    private val folderNameFormatter = createFolderNameFormatter()
    private val coreResourceProvider = createCoreResourceProvider()
    private val provider = UnreadWidgetDataProvider(
        context,
        accountManager,
        messageCountsProvider,
        defaultFolderStrategy,
        folderQueryRepository,
        folderNameFormatter,
        coreResourceProvider,
        logger = TestLogger(),
    )

    @Before
    fun setUp() {
        startKoin {
            modules(
                module {
                    factory<CoreResourceProvider> { FakeCoreResourceProvider() }
                },
            )
        }
    }

    @Test
    fun unifiedFoldersSearch() = runTest {
        val configuration = UnreadWidgetConfiguration(
            appWidgetId = 1,
            accountId = UnifiedAccountId,
            folderId = null,
        )

        val widgetData = provider.loadUnreadWidgetData(configuration)

        with(widgetData!!) {
            assertThat(title).isEqualTo("Unified Inbox")
            assertThat(unreadCount).isEqualTo(SEARCH_ACCOUNT_UNREAD_COUNT)
        }
    }

    @Test
    fun regularSearch() = runTest {
        val configuration = UnreadWidgetConfiguration(
            appWidgetId = 3,
            accountId = ACCOUNT_ID,
            folderId = null,
        )

        val widgetData = provider.loadUnreadWidgetData(configuration)

        with(widgetData!!) {
            assertThat(title).isEqualTo(ACCOUNT_NAME)
            assertThat(unreadCount).isEqualTo(ACCOUNT_UNREAD_COUNT)
        }
    }

    @Test
    fun folder() = runTest {
        val configuration = UnreadWidgetConfiguration(
            appWidgetId = 4,
            accountId = ACCOUNT_ID,
            folderId = FOLDER_ID,
        )

        val widgetData = provider.loadUnreadWidgetData(configuration)

        with(widgetData!!) {
            assertThat(title).isEqualTo("$ACCOUNT_NAME - $LOCALIZED_FOLDER_NAME")
            assertThat(unreadCount).isEqualTo(FOLDER_UNREAD_COUNT)
        }
    }

    @Test
    fun nonExistentAccount_shouldReturnNull() = runTest {
        val nonExistentAccountId = AccountIdFactory.create()
        val configuration = UnreadWidgetConfiguration(
            appWidgetId = 3,
            accountId = nonExistentAccountId,
            folderId = null,
        )

        val widgetData = provider.loadUnreadWidgetData(configuration)

        assertThat(widgetData).isNull()
    }

    private fun createAccount(accountId: AccountId): LegacyAccount = mock {
        on { id } doReturn accountId
        on { name } doReturn ACCOUNT_NAME
        on { profile } doReturn ProfileDto(
            id = accountId,
            name = ACCOUNT_NAME,
            color = 0,
            avatar = AvatarDto(
                accountId = accountId,
                avatarType = AvatarTypeDto.MONOGRAM,
                avatarMonogram = "A",
                avatarImageUri = null,
                avatarIconName = null,
            ),
        )
    }

    private fun createAccountManager(): LegacyAccountManager = mock {
        on { findById(ACCOUNT_ID) } doReturn account
    }

    private fun createMessageCountsProvider() = object : MessageCountsProvider {
        override fun getMessageCounts(accountId: AccountId): MessageCounts {
            return MessageCounts(unread = ACCOUNT_UNREAD_COUNT, starred = 0)
        }

        override fun getMessageCounts(searchAccount: SearchAccount): MessageCounts {
            return MessageCounts(unread = SEARCH_ACCOUNT_UNREAD_COUNT, starred = 0)
        }

        override fun getMessageCounts(search: LocalMessageSearch): MessageCounts {
            throw UnsupportedOperationException()
        }

        override fun getMessageCountsFlow(search: LocalMessageSearch): Flow<MessageCounts> {
            throw UnsupportedOperationException()
        }

        override fun getUnreadMessageCount(accountId: AccountId, folderId: Long): Int {
            return FOLDER_UNREAD_COUNT
        }
    }

    private fun createDefaultFolderStrategy(): DefaultFolderProvider = mock {
        on { getDefaultFolder(accountId) } doReturn FOLDER_ID
    }

    private fun createFolderQueryRepository(): FolderQueryRepository = object : FolderQueryRepository {
        override suspend fun findById(accountId: AccountId, folderId: Long): Outcome<Folder?, FolderError> {
            val folder = FOLDER.takeIf { accountId == account.id && folderId == FOLDER_ID }
            return Outcome.success(folder)
        }

        override suspend fun findFolderServerIdById(
            accountId: AccountId,
            folderId: Long,
        ): Outcome<FolderServerId?, FolderError> = Outcome.success(null)

        override suspend fun findIdByServerId(
            accountId: AccountId,
            folderServerId: FolderServerId,
        ): Outcome<Long?, FolderError> = Outcome.success(null)

        override suspend fun isPresent(accountId: AccountId, folderId: Long): Boolean = false
    }

    private fun createFolderNameFormatter(): FolderNameFormatter = mock {
        on { displayName(FOLDER) } doReturn LOCALIZED_FOLDER_NAME
    }

    private fun createCoreResourceProvider(): CoreResourceProvider = mock {
        on { unifiedInboxTitle() } doReturn UNIFIED_INBOX_TITLE
        on { unifiedInboxDetail() } doReturn UNIFIED_INBOX_DETAIL
    }

    companion object {
        val ACCOUNT_ID = AccountIdFactory.create()
        const val ACCOUNT_NAME = "Test account"
        const val FOLDER_ID = 23L
        const val SEARCH_ACCOUNT_UNREAD_COUNT = 1
        const val ACCOUNT_UNREAD_COUNT = 2
        const val FOLDER_UNREAD_COUNT = 3
        const val LOCALIZED_FOLDER_NAME = "Posteingang"
        const val UNIFIED_INBOX_TITLE = "Unified Inbox"
        const val UNIFIED_INBOX_DETAIL = "Messages in the inbox of every account"
        val FOLDER = Folder(
            id = FOLDER_ID,
            name = "INBOX",
            type = FolderType.INBOX,
            isLocalOnly = false,
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 30])
class UnreadWidgetPaletteTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `real RemoteViews retains count visibility and uses canonical dark caption and badge roles`() {
        val colors = context.nativeSemanticPalette(dark = true)
        val views = RemoteViews(context.packageName, R.layout.unread_widget_layout).apply {
            setViewVisibility(R.id.unread_count, View.GONE)
            bindUnreadWidgetPalette(context)
        }
        val root = views.apply(context, FrameLayout(context))
        val count = root.findViewById<TextView>(R.id.unread_count)
        assertEquals(View.GONE, count.visibility)
        assertEquals(colors.onError, count.currentTextColor)
        assertEquals(colors.error, count.backgroundTintList!!.defaultColor)
        assertEquals(colors.onSurface, root.findViewById<TextView>(R.id.title).currentTextColor)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class UnreadWidgetUpdaterTest {
    @Test
    fun `updates stop at an empty host and resume for newly bound widgets`() {
        val context = RuntimeEnvironment.getApplication()
        val application = shadowOf(context)
        val manager = shadowOf(AppWidgetManager.getInstance(context))
        val providerComponent = ComponentName(context, UnreadWidgetProvider::class.java)
        val updater = UnreadWidgetUpdater(context, UnreadWidgetProvider::class.java)
        val previouslySent = application.broadcastIntents.size

        repeat(3) { updater.updateAll() }
        assertThat(application.broadcastIntents.size).isEqualTo(previouslySent)

        for (id in listOf(11, 29)) {
            manager.addBoundWidget(id, AppWidgetProviderInfo().apply { provider = providerComponent })
        }
        val beforeUpdates = application.broadcastIntents.size
        updater.updateAll()
        updater.update(29)

        val updates = application.broadcastIntents.drop(beforeUpdates)
        assertThat(updates.size).isEqualTo(2)
        for (intent in updates) {
            assertThat(intent.component).isEqualTo(providerComponent)
            assertThat(intent.action).isEqualTo(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
        }
        assertThat(updates[0].getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)?.sorted())
            .isEqualTo(listOf(11, 29))
        assertThat(updates[1].getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)?.toList())
            .isEqualTo(listOf(29))
    }
}
