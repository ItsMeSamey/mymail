package app.smallthings.email.legacy.controller

import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

class HomeMailSynchronizerTest {
    private val first = FakeLegacyAccount.create(id = AccountIdFactory.create()).copy(sentFolderId = 10)
    private val second = FakeLegacyAccount.create(id = AccountIdFactory.create()).copy(sentFolderId = 20)
    private val controller = mock<MessagingController>()
    private val mail = HomeMailSynchronizer(
        FakeLegacyAccountManager(listOf(first, second)), FakeOutboxFolderManager(), controller,
    )

    @Test
    fun selectedAccountRefreshRequestsItsPolicyAndCurrentFolderOncePerPull() {
        val results = mutableListOf<Boolean>()
        val finished = argumentCaptor<(Boolean) -> Unit>()
        fun pull() = mail.synchronize(setOf(first.id), null, mapOf(first.id to 12L), null) { results += it }

        pull()
        verify(controller).synchronizeAccountForManualRefresh(eq(first.id), eq(12L), isNull(), finished.capture())
        finished.lastValue(false)
        pull()
        verify(controller, times(2)).synchronizeAccountForManualRefresh(eq(first.id), eq(12L), isNull(), finished.capture())
        finished.lastValue(true)
        verify(controller, times(2)).sendPendingMessages(first.id, null)
        verifyNoMoreInteractions(controller)
        assertThat(results).containsExactly(false, true)
    }

    @Test
    fun unifiedPullFinishesAfterEveryParticipatingAccountAndReportsPartialFailure() {
        val results = mutableListOf<Boolean>()
        val finished = argumentCaptor<(Boolean) -> Unit>()
        mail.synchronize(setOf(first.id, second.id), FolderRole.SENT, mapOf(first.id to 10L, second.id to 20L), null) {
            results += it
        }

        verify(controller).synchronizeAccountForManualRefresh(eq(first.id), eq(10L), isNull(), finished.capture())
        verify(controller).synchronizeAccountForManualRefresh(eq(second.id), eq(20L), isNull(), finished.capture())
        verify(controller).sendPendingMessages(first.id, null)
        verify(controller).sendPendingMessages(second.id, null)
        verifyNoMoreInteractions(controller)
        finished.lastValue(false)
        finished.lastValue(true)
        assertThat(results).isEmpty()
        finished.firstValue(true)
        finished.firstValue(false)
        assertThat(results).containsExactly(false)
    }

    @Test
    fun aggregateCanCompleteBeforeSynchronizeReturns() {
        val order = mutableListOf<String>()
        doAnswer { invocation ->
            val id = invocation.getArgument<AccountId>(0)
            val finished = invocation.getArgument<(Boolean) -> Unit>(3)
            order += if (id == first.id) "first" else "second"
            finished(id == first.id)
            finished(id != first.id) // A duplicate slot must not revise or repeat the terminal.
            null
        }.whenever(controller).synchronizeAccountForManualRefresh(any(), any(), isNull(), any())

        mail.synchronize(setOf(first.id, second.id), FolderRole.SENT, mapOf(first.id to 10L, second.id to 20L), null) {
            order += "completed:$it"
        }
        order += "returned"

        assertThat(order).containsExactly("first", "second", "completed:false", "returned")
    }

    @Test
    fun unifiedPullExcludesChangedRoleMappingsAndAccountsOutsideTheDisplayedScope() {
        val results = mutableListOf<Boolean>()
        mail.synchronize(setOf(first.id), FolderRole.SENT, mapOf(first.id to 99L, second.id to 20L), null) {
            results += it
        }
        verifyNoInteractions(controller)
        assertThat(results).containsExactly(true)
    }

    @Test
    fun accountMailboxWithoutAnExplicitFolderUsesOnlyConfiguredPolicy() {
        mail.synchronize(setOf(second.id), null, emptyMap(), null) {}
        verify(controller).synchronizeAccountForManualRefresh(eq(second.id), isNull(), isNull(), any())
        verify(controller).sendPendingMessages(second.id, null)
        verifyNoMoreInteractions(controller)
    }
}
