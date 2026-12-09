package app.smallthings.email.legacy.ui.messagelist

import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.activity.WireReopenApplication
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = WireReopenApplication::class, sdk = [35], qualifiers = "w411dp-h820dp-mdpi",
    instrumentedPackages = ["org.smallthingz.blitz"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class MessageListSelectionRecreationTest {
    @Test
    fun restoredMailboxKeepsTheSameSelectedMessage() = restoreMailbox(afterEpoch = 41L)

    @Test
    fun restoredMailboxRequiresReselectionAfterUidValidityChanges() = restoreMailbox(afterEpoch = 42L)

    private fun restoreMailbox(afterEpoch: Long) {
        val app = ApplicationProvider.getApplicationContext<WireReopenApplication>()
        val koin = GlobalContext.get()
        val manager = koin.get<LegacyAccountManager>()
        val initial = koin.get<AccountDefaultsProvider>().applyDefaults(UiFakeLegacyAccount.create(
            email = "fixture@example.invalid", identities = listOf(Identity(email = "fixture@example.invalid")),
        )).copy(automaticCheckIntervalMinutes = -1, folderSyncMode = FolderMode.NONE, folderPushMode = FolderMode.NONE,
            isNotifyNewMail = false, isNotifySync = false, isFinishedSetup = false)
        val folder = runBlocking {
            manager.create(initial)
            val store = koin.get<MessageStoreManager>().getMessageStore(initial.id)
            val id = store.createFolders(listOf(CreateFolderInfo("INBOX", "Inbox", FolderType.INBOX,
                FolderSettings(25, true, false, false, false, false)))).single()
            store.setFolderExtraNumber(id, "imapUidValidity", 41L)
            val local = koin.get<BackendStorageFactory>().createBackendStorage(initial.id).getFolder("INBOX")
            val message = "From: sender@example.invalid\r\nSubject: Selected\r\nMessage-ID: <selected@example.invalid>\r\n\r\nBody"
            local.saveMessage(MimeMessage.parseMimeMessage(message.byteInputStream(), false).apply { uid = "7" }, MessageDownloadState.FULL)
            checkNotNull(manager.update(initial.id) { it.copy(isFinishedSetup = true, inboxFolderId = id, autoExpandFolderId = id) })
            id
        }
        val search = LocalMessageSearch().apply { addAccountId(initial.id); addAllowedFolder(folder) }
        val intent = MessageHomeActivity.intentDisplaySearch(app, search, true, false, false)
        val state = Bundle()
        val original = Robolectric.buildActivity(MessageHomeActivity::class.java, intent).setup().visible().use { owner ->
            val home = owner.get()
            val (adapter, row) = awaitRow(home, 41L)
            val fragment = home.supportFragmentManager.findFragmentById(R.id.message_list_container) as LegacyMessageListFragment
            fragment.onToggleMessageSelection(row)
            assertThat(adapter.selectedMessages).isEqualTo(listOf(row))
            owner.pause().stop().saveInstanceState(state)
            row
        }

        koin.get<MessageStoreManager>().getMessageStore(initial.id).setFolderExtraNumber(folder, "imapUidValidity", afterEpoch)
        val parcel = Parcel.obtain()
        val saved = try {
            parcel.writeBundle(state)
            parcel.setDataPosition(0)
            checkNotNull(parcel.readBundle(app.classLoader))
        } finally {
            parcel.recycle()
        }
        Robolectric.buildActivity(MessageHomeActivity::class.java, intent)
            .create(saved).start().restoreInstanceState(saved).postCreate(saved).resume().postResume().visible().use { owner ->
                val (adapter, row) = awaitRow(owner.get(), afterEpoch)
                assertThat(row.uniqueId).isEqualTo(original.uniqueId)
                assertThat(row.databaseId).isEqualTo(original.databaseId)
                assertThat(row.messageReference).isEqualTo(original.messageReference)
                assertThat(adapter.selectedMessages).isEqualTo(if (afterEpoch == original.uidValidity) listOf(row) else emptyList())
            }
    }

    private fun awaitRow(home: MessageHomeActivity, epoch: Long): Pair<MessageListAdapter, MessageListItem> {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            val adapter = home.findViewById<RecyclerView>(R.id.message_list)?.adapter as? MessageListAdapter
            val row = adapter?.viewItems?.filterIsInstance<MessageListViewItem.Message>()?.singleOrNull()?.item
            if (adapter != null && row?.messageUid == "7" && row.uidValidity == epoch) return adapter to row
            Thread.sleep(4)
        }
        error("Home did not publish the synthetic row at UIDVALIDITY $epoch")
    }
}
