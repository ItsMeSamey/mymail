package app.smallthings.email.legacy.ui.messagedetails

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.smallthings.email.compat.core.android.common.contact.CONTACT
import app.smallthings.email.compat.core.android.common.contact.CONTACT_EMAIL_ADDRESS
import app.smallthings.email.compat.core.android.common.contact.Contact
import app.smallthings.email.compat.core.android.common.contact.ContactDataSource
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.compat.core.android.common.contact.contactModule
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mailstore.MessageDate
import app.smallthings.email.legacy.mailstore.MessageDetails
import app.smallthings.email.legacy.mailstore.MessageRepository
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTime::class)
class MessageDetailsContactOwnershipTest {
    @Test fun delayedUnknownContactCannotReplaceTheNewViewContactAction() = completeOlderLoad()

    @Test fun delayedContactErrorCannotReplaceTheNewViewContactAction() = completeOlderLoad(olderFails = true)

    @Test fun closingAndReopeningDetailsDiscardsTheOldLoadAndItsCacheWrite() = completeOlderLoad(reopen = true)

    private fun completeOlderLoad(olderFails: Boolean = false, reopen: Boolean = false) {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val source = object : ContactDataSource {
            @Volatile var known = false
            @Volatile var delayOld = false

            override fun getContactFor(emailAddress: EmailAddress): Contact? {
                if (known) return CONTACT
                if (delayOld) {
                    started.countDown()
                    check(release.await(15, TimeUnit.SECONDS))
                    if (olderFails) error("Earlier fixture lookup failed")
                }
                return null
            }

            override fun hasContactFor(emailAddress: EmailAddress) = known
        }
        val graph = koinApplication {
            modules(contactModule, module {
                single<ContactDataSource> { source }
                single<Clock> { Clock.System }
            })
        }
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val firstOwner = Owner()
        val nextOwner = if (reopen) Owner() else firstOwner
        try {
            runBlocking {
                withTimeout(15_000) {
                    val id = AccountIdFactory.create()
                    val account = UiFakeLegacyAccount.create(id)
                    val reference = MessageReference(id, 9L, "1")
                    val accounts = mock<LegacyAccountManager>()
                    whenever(accounts.findById(id)).thenReturn(account)
                    val messages = mock<MessageRepository>()
                    whenever(messages.getMessageDetails(reference)).thenReturn(
                        MessageDetails(MessageDate.MissingDate, listOf(Address(CONTACT_EMAIL_ADDRESS.address)),
                            null, emptyList(), emptyList(), emptyList(), emptyList()),
                    )
                    val folders = mock<FolderQueryRepository>()
                    whenever(folders.findById(id, 9L)).thenReturn(Outcome.success(null))
                    val preferences = mock<MessageListPreferencesManager>()
                    whenever(preferences.getConfig()).thenReturn(DisplayMessageListSettings(isShowContactPicture = false))
                    val factory = viewModelFactory {
                        initializer {
                            MessageDetailsViewModel(mock(), messages, folders, preferences, graph.koin.get(),
                                mock(), accounts, mock(), mock())
                        }
                    }
                    fun resolve(owner: Owner) = ViewModelProvider(owner, factory)[MessageDetailsViewModel::class.java]
                    val first = withContext(main) { resolve(firstOwner).also { it.initialize(reference) } }
                    first.viewModelScope.coroutineContext.job.children.toList().joinAll()

                    source.delayOld = true
                    withContext(main) { first.reload() }
                    check(started.await(5, TimeUnit.SECONDS)) { "The earlier provider lookup never started" }
                    val earlier = first.viewModelScope.coroutineContext.job.children.toList()
                    val stateBeforeRetirement = first.uiState.first()
                    whenever(preferences.getConfig()).thenReturn(DisplayMessageListSettings(isShowContactPicture = true))
                    source.known = true
                    val current = withContext(main) {
                        if (reopen) firstOwner.viewModelStore.clear()
                        resolve(nextOwner).also {
                            if (reopen) it.initialize(reference)
                            it.reload()
                        }
                    }
                    val loaded = current.uiState.first { it.contactUri() == CONTACT.uri } as MessageDetailsState.DataLoaded
                    assertThat(loaded.showContactPicture).isEqualTo(true)
                    release.countDown()
                    earlier.joinAll()
                    assertThat(current.uiState.first().contactUri()).isEqualTo(CONTACT.uri)
                    if (reopen) assertThat(first.uiState.first()).isEqualTo(stateBeforeRetirement)

                    // Home and a newly opened Details obtain the repository separately from the application graph.
                    assertThat(graph.koin.get<ContactRepository>().getContactFor(CONTACT_EMAIL_ADDRESS)).isEqualTo(CONTACT)
                }
            }
        } finally {
            release.countDown()
            runBlocking(main) {
                firstOwner.viewModelStore.clear()
                if (nextOwner !== firstOwner) nextOwner.viewModelStore.clear()
            }
            Dispatchers.resetMain()
            main.close()
            graph.close()
        }
    }

    private fun MessageDetailsState.contactUri() = (this as? MessageDetailsState.DataLoaded)
        ?.details?.from?.single()?.contactLookupUri

    private class Owner : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }
}
