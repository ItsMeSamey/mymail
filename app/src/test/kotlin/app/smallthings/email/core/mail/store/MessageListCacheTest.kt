package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNotSameInstanceAs
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.controller.UiDeleteRow
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

private const val MESSAGE_ID = 1L
private const val FOLDER_ID = 2L

class MessageListCacheTest {

    private val accountId = AccountIdFactory.create()
    private val accountIdOther = AccountIdFactory.create()

    private val localFolder = mock<LocalFolder> {
        on { databaseId } doReturn FOLDER_ID
    }

    private val localMessage = mock<LocalMessage> {
        on { databaseId } doReturn MESSAGE_ID
        on { folder } doReturn localFolder
    }

    private val cache = MessageListCache.getCache(accountId)

    @Before
    fun setUp() {
        startKoin {
            modules(
                module {
                    single { mock<MessageListRepository>() }
                },
            )
        }
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun `getCache() returns different cache for each UUID`() {
        val cache = MessageListCache.getCache(accountId)

        val cache2 = MessageListCache.getCache(accountIdOther)

        assertThat(cache2).isNotSameInstanceAs(cache)
    }

    @Test
    fun `getCache() returns same cache for the same UUID`() {
        val cache = MessageListCache.getCache(accountId)

        val cache2 = MessageListCache.getCache(accountId)

        assertThat(cache2).isSameInstanceAs(cache)
    }

    @Test
    fun `getFlagForMessage() returns value set for message`() {
        cache.setFlagForMessages(listOf(1L), Flag.SEEN, true)

        val result = cache.getFlagForMessage(1L, Flag.SEEN)

        assertThat(result).isNotNull().isTrue()
    }

    @Test
    fun `getFlagForMessage() with unknown message ID returns null`() {
        val result = cache.getFlagForMessage(1L, Flag.SEEN)

        assertThat(result).isNull()
    }

    @Test
    fun `getFlagForMessage() returns null when removed`() {
        val complete = cache.setFlagForMessages(listOf(1L), Flag.FLAGGED, false)
        complete()

        val result = cache.getFlagForMessage(1L, Flag.FLAGGED)

        assertThat(result).isNull()
    }

    @Test
    fun `finishing older group write keeps a newer write to the same flag and value`() {
        val earlier = cache.setFlagForMessages(listOf(1L, 2L), Flag.SEEN, true)
        val later = cache.setFlagForMessages(listOf(1L), Flag.SEEN, true)

        earlier()
        assertThat(cache.getFlagForMessage(1L, Flag.SEEN)).isNotNull().isTrue()
        assertThat(cache.getFlagForMessage(2L, Flag.SEEN)).isNull()
        later()
        assertThat(cache.getFlagForMessage(1L, Flag.SEEN)).isNull()
    }

    @Test
    fun `older thread completion preserves newer identical flags across overlapping groups`() {
        val first = cache.setFlagForThreads(listOf(1L, 2L), Flag.FLAGGED, true)
        val second = cache.setFlagForThreads(listOf(2L, 3L), Flag.FLAGGED, true)
        first()
        first()
        assertThat(cache.getFlagForThread(1L, Flag.FLAGGED)).isNull()
        assertThat(cache.getFlagForThread(2L, Flag.FLAGGED)).isNotNull().isTrue()
        assertThat(cache.getFlagForThread(3L, Flag.FLAGGED)).isNotNull().isTrue()
        second()
        assertThat(cache.isEmpty()).isTrue()
    }

    @Test
    fun `getFlagForThread() returns value set for thread`() {
        cache.setFlagForThreads(listOf(1L), Flag.SEEN, false)

        val result = cache.getFlagForThread(1L, Flag.SEEN)

        assertThat(result).isNotNull().isFalse()
    }

    @Test
    fun `getFlagForThread() with unknown message ID returns null`() {
        val result = cache.getFlagForThread(1L, Flag.ANSWERED)

        assertThat(result).isNull()
    }

    @Test
    fun `getFlagForThread() returns null when removed`() {
        val complete = cache.setFlagForThreads(listOf(1L), Flag.SEEN, true)
        complete()

        val result = cache.getFlagForThread(1L, Flag.SEEN)

        assertThat(result).isNull()
    }

    @Test
    fun `releasing a lease needs no mutable caller collection and preserves thread fallback`() {
        val ids = mutableListOf(MESSAGE_ID)
        val thread = cache.setFlagForThreads(listOf(8L), Flag.SEEN, true)
        val message = cache.setFlagForMessages(ids, Flag.SEEN, false)
        ids.clear()
        fun seen() = cache.project(MESSAGE_ID, 8, FOLDER_ID, "uid", 19).overrideAt(0)
        assertThat(seen()).isNotNull().isFalse()
        message()
        assertThat(seen()).isNotNull().isTrue()
        thread()
        assertThat(cache.isEmpty()).isTrue()
    }

    @Test
    fun `staged suppression only covers the matching list identity`() {
        val row = UiDeleteRow(MessageReference(accountId, FOLDER_ID, "u"), MESSAGE_ID, 23)
        val keys = mutableSetOf(row)
        val first = cache.stageDeletion(keys)
        val second = cache.stageDeletion(keys)
        keys.clear()
        first()
        first()
        assertThat(cache.isHiddenInList(MESSAGE_ID, FOLDER_ID, "u", 23)).isTrue()
        assertThat(cache.isHiddenInList(MESSAGE_ID, FOLDER_ID, "u", 24)).isFalse()
        assertThat(cache.isHiddenInList(MESSAGE_ID, FOLDER_ID, "v", 23)).isFalse()
        assertThat(cache.isMessageHidden(MESSAGE_ID, FOLDER_ID)).isFalse()
        assertThat(MessageListCache.getCache(accountIdOther).isHiddenInList(MESSAGE_ID, FOLDER_ID, "u", 23)).isFalse()
        second()
        assertThat(cache.isEmpty()).isTrue()
    }

    @Test
    fun `finishing a move preserves concurrent move and delete suppression`() {
        val first = cache.hideForMove(listOf(localMessage, localMessage))
        val second = cache.hideForMove(listOf(localMessage))
        first()
        first()
        assertThat(cache.isMessageHidden(MESSAGE_ID, FOLDER_ID)).isTrue()
        cache.hideMessages(listOf(localMessage))
        second()
        second()
        assertThat(cache.isMessageHidden(MESSAGE_ID, FOLDER_ID)).isTrue()
        cache.unhideMessages(listOf(localMessage))
        assertThat(cache.isEmpty()).isTrue()
    }

    @Test
    fun `isMessageHidden() returns true for hidden message`() {
        cache.hideMessages(listOf(localMessage))

        val result = cache.isMessageHidden(MESSAGE_ID, FOLDER_ID)

        assertThat(result).isTrue()
    }

    @Test
    fun `isMessageHidden() returns false for unknown message`() {
        val result = cache.isMessageHidden(MESSAGE_ID, FOLDER_ID)

        assertThat(result).isFalse()
    }

    @Test
    fun `isMessageHidden() returns false for unhidden message`() {
        cache.hideMessages(listOf(localMessage))
        cache.unhideMessages(listOf(localMessage))

        val result = cache.isMessageHidden(MESSAGE_ID, FOLDER_ID)

        assertThat(result).isFalse()
    }
}
