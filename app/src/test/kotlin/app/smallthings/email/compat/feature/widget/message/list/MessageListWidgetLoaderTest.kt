package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.compat.legacy.mailstore.FakeMessageStoreFactory
import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.internal.fakes.FakeLegacyAccount
import app.smallthings.email.feature.search.legacy.SearchAccount
import app.smallthings.email.feature.search.sql.MessageRowsQuery
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.controller.UiDeleteRow
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mailstore.DefaultMessageListRepository
import app.smallthings.email.legacy.mailstore.MessageListCache
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

class MessageListWidgetLoaderTest {
    @Test
    fun cappedRefreshKeepsAccountOrderForTiesAndRefillsHiddenRows() {
        val first = FakeLegacyAccount().copy(accountNumber = 8, inboxFolderId = 7)
        val second = FakeLegacyAccount().copy(accountNumber = 2, inboxFolderId = 7)
        val stores = mapOf(
            first.id to store(first.id, row(11, 101), row(10, 100), row(9, 42), row(7, 0), row(6, -1), row(5, -2)),
            second.id to store(second.id, row(9, 42), row(3, 0), row(2, -1), row(1, -2)),
        )
        val repository = DefaultMessageListRepository(MessageStoreManager(FakeMessageStoreFactory(stores)))
        val prefs = unused<MessageListPreferencesManager>()
        var displayed = 0
        val strings = object : CoreResourceProvider by unused() {
            override fun contactUnknownSender(): String {
                displayed++
                return "Sender"
            }
        }
        val loader = MessageListLoader(
            FakeLegacyAccountManager(listOf(first, second)), repository,
            MessageHelper(strings, unused(), prefs), FakeOutboxFolderManager(),
        )
        val search = SearchAccount.createUnifiedInboxSearch("Inbox", "").relatedSearch
        val newest = MessageReference(first.id, 7, "11")
        val next = MessageReference(first.id, 7, "10")
        val firstTie = MessageReference(first.id, 7, "9")
        val secondTie = MessageReference(second.id, 7, "9")
        startKoin { modules(module { single<MessageListRepository> { repository } }) }
        try {
            val release = MessageListCache.getCache(first.id).stageDeletion(
                setOf(UiDeleteRow(newest, 11, 1), UiDeleteRow(next, 10, 1)),
            )
            try {
                val rows = loader.getMessageList(search, showingThreadedList = false, maxRows = 3)
                assertEquals(
                    listOf(firstTie, secondTie, MessageReference(first.id, 7, "7")),
                    rows.map { it.messageReference },
                )
                assertTrue("Formatted $displayed rows for two three-row quotas", displayed <= 6)
            } finally {
                release()
            }
            val refreshed = loader.getMessageList(search, showingThreadedList = false, maxRows = 3)
            assertEquals(listOf(newest, next, firstTie), refreshed.map { it.messageReference })
        } finally {
            stopKoin()
        }
    }

    @Test
    fun oneAccountPublishesTheAlreadyCappedDaoRunInOrder() {
        val account = FakeLegacyAccount().copy(accountNumber = 8, inboxFolderId = 7)
        val store = store(account.id, row(5, 42), row(7, 0), row(6, -1), expectedLimit = 2)
        val repository = DefaultMessageListRepository(MessageStoreManager(FakeMessageStoreFactory(mapOf(account.id to store))))
        val strings = object : CoreResourceProvider by unused() {
            override fun contactUnknownSender() = "Sender"
        }
        val loader = MessageListLoader(
            FakeLegacyAccountManager(listOf(account)), repository,
            MessageHelper(strings, unused(), unused()), FakeOutboxFolderManager(),
        )
        val search = SearchAccount.createUnifiedInboxSearch("Inbox", "").relatedSearch
        assertEquals(
            listOf(MessageReference(account.id, 7, "5"), MessageReference(account.id, 7, "7")),
            loader.getMessageList(search, showingThreadedList = false, maxRows = 2).map { it.messageReference },
        )
    }

    @Test
    fun uncappedSeveralAccountRunsRetainExactTieOrderAfterDeferredPublication() {
        val first = FakeLegacyAccount().copy(accountNumber = 8, inboxFolderId = 7)
        val second = FakeLegacyAccount().copy(accountNumber = 2, inboxFolderId = 7)
        val third = FakeLegacyAccount().copy(accountNumber = 6, inboxFolderId = 7)
        val uncapped = Int.MAX_VALUE
        val stores = mapOf(
            first.id to store(first.id, row(9, 42), row(7, 0), expectedLimit = uncapped),
            second.id to store(second.id, row(8, 101), row(9, 42), expectedLimit = uncapped),
            third.id to store(third.id, row(10, 1_000_000), row(9, 42), expectedLimit = uncapped),
        )
        val repository = DefaultMessageListRepository(MessageStoreManager(FakeMessageStoreFactory(stores)))
        val strings = object : CoreResourceProvider by unused() {
            override fun contactUnknownSender() = "Sender"
        }
        val loader = MessageListLoader(
            FakeLegacyAccountManager(listOf(first, second, third)), repository,
            MessageHelper(strings, unused(), unused()), FakeOutboxFolderManager(),
        )
        val search = SearchAccount.createUnifiedInboxSearch("Inbox", "").relatedSearch
        assertEquals(
            listOf(
                MessageReference(third.id, 7, "10"),
                MessageReference(second.id, 7, "8"),
                MessageReference(first.id, 7, "9"),
                MessageReference(second.id, 7, "9"),
                MessageReference(third.id, 7, "9"),
                MessageReference(first.id, 7, "7"),
            ),
            loader.getMessageList(search, showingThreadedList = false, maxRows = uncapped).map { it.messageReference },
        )
    }

    // Supply rows in the order returned by the flat storage query.
    private fun store(
        accountId: AccountId, vararg rows: MessageDetailsAccessor, expectedLimit: Int = 3,
    ): ListenableMessageStore {
        val store = object : MessageStore by unused() {
            override fun <T> getMessageRows(query: MessageRowsQuery, messageMapper: MessageMapper<out T?>): List<T> {
                assertEquals(accountId, query.accountId)
                assertEquals(false, query.grouped)
                // SQLite NULL dates read as zero from the cursor. Both must precede pre-epoch rows.
                assertTrue(query.sql.endsWith("ORDER BY COALESCE(date, 0) DESC, id DESC"))
                assertEquals(expectedLimit, query.visibleLimit)
                return rows.asSequence().mapNotNull(messageMapper::map).take(checkNotNull(query.visibleLimit)).toList()
            }
        }
        return ListenableMessageStore(store, Dispatchers.Unconfined)
    }

    private fun row(id: Long, date: Long) = object : MessageDetailsAccessor by unused() {
        override val id = id
        override val messageDate = date
        override val messageServerId = id.toString()
        override val uidValidity = 1L
        override val folderId = 7L
        override val fromAddresses = emptyList<Address>()
        override val toAddresses = emptyList<Address>()
        override val isInOutbox = false
        override val subject = "Subject"
        override val preview = PreviewResult.none()
        override val isRead = true
        override val hasAttachments = false
        override val threadRoot = id
        override val threadCount = 0
    }

    private inline fun <reified T> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
    ) { _, method, _ -> error("Unexpected call to ${method.name}") } as T
}
