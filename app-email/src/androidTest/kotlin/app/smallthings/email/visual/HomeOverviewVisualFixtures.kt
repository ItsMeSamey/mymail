package app.smallthings.email.visual

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.os.Process
import app.smallthings.email.app.common.feature.account.AccountRemover
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.SpecialLocalFoldersCreator
import kotlinx.coroutines.runBlocking
import org.koin.core.context.GlobalContext
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Populates the real default home Activity using the existing offline demo backend.
 * Only the separately installed visual app is eligible. Never invoke from the personal app.
 * Seed/close run on the instrumentation thread; close the ActivityScenario before this session.
 */
internal object HomeOverviewVisualFixtures {
    const val expectedPackage = "app.smallthings.email.visual"
    val expectedTextFragments = setOf(
        "Localpart of email address exceeds 64 characters",
        "Inline image attachment",
    )
    val expectedInboxMessageIds = setOf(
        "01-intro", "02-many-recipients", "03-thread-1", "04-thread-2",
        "05-inline-image-data-uri", "06-inline-image-attachment", "07-localpart-exceeds-length-limit",
    )

    @OptIn(ExperimentalUuidApi::class)
    fun seed(context: Context): Session {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Seed on the instrumentation thread." }
        assertIsolatedProcess(context)
        val manager = GlobalContext.get().get<LegacyAccountManager>()
        check(manager.findAll().isEmpty()) { "Visual seed requires an initially empty account store." }
        val session = Session(context.applicationContext, manager, AccountId(Uuid.random()))
        try {
            session.seed()
            return session
        } catch (failure: Throwable) {
            // close() first rechecks ownership. Unexpected accounts abort cleanup as well.
            runCatching { session.close() }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    @Suppress("DEPRECATION")
    private fun assertIsolatedProcess(context: Context) {
        VisualFixtureAdapter.assertIsolatedPackage(context)
        check(context.packageName == expectedPackage) { "Wrong target package; no accounts may be changed." }
        check(Process.myUid() == context.applicationInfo.uid) { "Not executing in the visual app UID." }
        val packageManager = context.packageManager
        for (personalPackage in listOf(
            "app.smallthings.email", "app.smallthings.email.debug",
            "net.thunderbird.android", "net.thunderbird.android.debug",
        )) {
            val personalUid = try {
                packageManager.getApplicationInfo(personalPackage, 0).uid
            } catch (_: PackageManager.NameNotFoundException) {
                continue
            }
            check(personalUid != Process.myUid()) { "Visual and personal apps must have distinct UIDs." }
        }
    }

    class Session internal constructor(
        private val context: Context,
        private val manager: LegacyAccountManager,
        val accountId: AccountId,
    ) : AutoCloseable {
        // Register before createSync: a partial creation can be cleaned up only under this exact ID.
        private val ownedIds = setOf(accountId)
        private var complete = false
        private var closed = false
        var inboxFolderId: Long = -1L
            private set

        internal fun seed() {
            val koin = GlobalContext.get()
            checkOwned(allowMissing = true)
            val server = ServerSettings(
                type = "demo",
                host = "visual.example.invalid",
                port = 23,
                connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                authenticationType = AuthType.NONE,
                username = "",
                password = null,
                clientCertificateAlias = null,
            )
            val initial = LegacyAccount(
                id = accountId,
                name = "Visual Mail",
                email = "preview@example.invalid",
                profile = ProfileDto(
                    id = accountId,
                    name = "Visual Mail",
                    color = 0xff4b6cb7.toInt(),
                    avatar = AvatarDto(accountId, AvatarTypeDto.MONOGRAM, "VM", null, null),
                ),
                incomingServerSettings = server,
                outgoingServerSettings = server,
                identities = emptyList(),
            )
            val account = koin.get<AccountDefaultsProvider>().applyDefaults(initial).copy(
                automaticCheckIntervalMinutes = -1,
                folderSyncMode = FolderMode.NONE,
                folderPushMode = FolderMode.NONE,
                maxPushFolders = 0,
                isNotifyNewMail = false,
                isNotifySelfNewMail = false,
                isNotifySync = false,
                isNotifyContactsMailOnly = false,
                isUploadSentMessages = false,
                isMarkMessageAsReadOnView = false,
                showPictures = ShowPictures.NEVER,
                displayCount = 25,
                isFinishedSetup = false,
                identities = listOf(Identity(name = "Visual Preview", email = "preview@example.invalid")),
                senderName = "Visual Preview",
                oAuthState = null,
                openPgpProvider = null,
            )
            manager.createSync(account)
            checkOwned()
            runBlocking { koin.get<SpecialLocalFoldersCreator>().createSpecialLocalFolders(accountId) }
            checkOwned()
            val backend = koin.get<BackendManager>().getBackend(accountId)
            check(backend is DemoBackend) { "Only the offline DemoBackend may seed the home fixture." }
            check(!backend.isPushCapable)
            backend.refreshFolderList()
            checkOwned()
            val listener = RecordingSyncListener()
            backend.sync(
                "inbox",
                SyncConfig(
                    expungePolicy = SyncConfig.ExpungePolicy.MANUALLY,
                    earliestPollDate = null,
                    syncRemoteDeletions = false,
                    maximumAutoDownloadMessageSize = 131072,
                    defaultVisibleLimit = 25,
                    syncFlags = emptySet(),
                ),
                listener,
            )
            check(listener.finished) { "Offline demo sync did not finish." }
            checkOwned()
            val storedIds = koin.get<BackendStorageFactory>().createBackendStorage(accountId)
                .getFolder("inbox").getMessageServerIds()
            check(storedIds == expectedInboxMessageIds) { "Unexpected demo inbox contents." }
            val folder = koin.get<LocalStoreProvider>().getInstance(accountId).getFolder("inbox")
            folder.open()
            inboxFolderId = folder.databaseId
            check(inboxFolderId > 0)
            checkNotNull(manager.updateSync(accountId) {
                it.copy(
                    inboxFolderId = inboxFolderId,
                    autoExpandFolderId = inboxFolderId,
                    lastFolderListRefreshTime = System.currentTimeMillis(),
                    isFinishedSetup = true,
                )
            })
            complete = true
            assertOwnedAccountsOnly()
        }

        fun homeIntent(): Intent {
            assertOwnedAccountsOnly()
            val search = LocalMessageSearch().apply {
                addAccountId(accountId)
                addAllowedFolder(inboxFolderId)
            }
            return MessageHomeActivity.intentDisplaySearch(
                context = context,
                search = search,
                noThreading = false,
                newTask = true,
                clearTop = false,
            )
        }

        /** Call immediately before and after every capture, including drawer/settings screens. */
        fun assertOwnedAccountsOnly() {
            check(complete && !closed) { "Home fixture is not active." }
            checkOwned()
            check(checkNotNull(manager.findById(accountId)).isFinishedSetup)
            val flags = GlobalContext.get().get<FeatureFlagProvider>()
            check(!flags.provide(GeneratedFeatureFlagKey.ENABLE_MESSAGE_LIST_NEW_STATE).isEnabled())
            check(!flags.provide(GeneratedFeatureFlagKey.USE_COMPOSE_FOR_MESSAGE_LIST_ITEMS).isEnabled())
        }

        fun captureAccounts(): Map<String, Any> {
            assertOwnedAccountsOnly()
            return mapOf(
                "initialExistingAccountCount" to 0,
                "currentSyntheticAccountCount" to 1,
                "ownedSyntheticIds" to ownedIds.map { it.toString() },
                "syntheticBackend" to "demo",
                "fixtureScope" to "real-home-activity-offline-demo-account",
            )
        }

        private fun checkOwned(allowMissing: Boolean = false) {
            assertIsolatedProcess(context)
            val accounts = manager.findAll()
            check(accounts.all { it.id in ownedIds }) {
                "Unexpected account found: aborting capture and all account deletion."
            }
            if (!allowMissing) check(accounts.map { it.id }.toSet() == ownedIds)
            for (account in accounts) {
                check(account.incomingServerSettings.type == "demo" && account.outgoingServerSettings.type == "demo")
                check(account.automaticCheckIntervalMinutes == -1)
                check(account.folderPushMode == FolderMode.NONE && account.folderSyncMode == FolderMode.NONE)
                check(account.oAuthState == null && !account.isNotifyNewMail && !account.isNotifySync)
                check(account.profile.avatar.avatarImageUri == null)
            }
        }

        override fun close() {
            if (closed) return
            check(Looper.myLooper() != Looper.getMainLooper()) { "Clean up on the instrumentation thread." }
            checkOwned(allowMissing = true)
            val remover = GlobalContext.get().get<AccountRemover>()
            for (id in ownedIds) {
                checkOwned(allowMissing = true)
                if (manager.findById(id) != null) remover.removeAccount(id)
            }
            check(manager.findAll().isEmpty()) { "Synthetic account cleanup failed." }
            closed = true
        }
    }

    private class RecordingSyncListener : SyncListener {
        var finished = false
        override fun syncStarted(folderServerId: String) = Unit
        override fun syncAuthenticationSuccess() = Unit
        override fun syncHeadersStarted(folderServerId: String) = Unit
        override fun syncHeadersProgress(folderServerId: String, completed: Int, total: Int) = Unit
        override fun syncHeadersFinished(folderServerId: String, totalMessagesInMailbox: Int, numNewMessages: Int) = Unit
        override fun syncProgress(folderServerId: String, completed: Int, total: Int) = Unit
        override fun syncNewMessage(folderServerId: String, messageServerId: String, isOldMessage: Boolean) = Unit
        override fun syncRemovedMessage(folderServerId: String, messageServerId: String) = Unit
        override fun syncFlagChanged(folderServerId: String, messageServerId: String) = Unit
        override fun syncFinished(folderServerId: String) { check(folderServerId == "inbox"); finished = true }
        override fun syncFailed(folderServerId: String, message: String, exception: Exception?) {
            throw IllegalStateException("Offline demo sync failed: $message", exception)
        }
        override fun folderStatusChanged(folderServerId: String) = Unit
    }
}
