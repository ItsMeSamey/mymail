package app.smallthings.email.feature.mcp.backend

import app.smallthings.email.backend.api.folder.RegularFolderCreation
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.runtime.MailResultJson
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.api.MailboxSearchResult
import app.smallthings.email.compat.legacy.mailstore.FolderDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.FolderMapper
import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mcp.policy.Capability
import app.smallthings.email.feature.mcp.policy.ConnectionPolicy
import app.smallthings.email.feature.mcp.policy.PermissionMode
import app.smallthings.email.feature.mcp.runtime.mailAccess
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.TextBody
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.LockableDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.*

/**
 * Adapter admission and dispatch tests. Database callbacks deliberately run inline;
 * these tests do NOT establish SQLite atomicity (see core's real transaction test).
 * All addresses, bodies, accounts and stores below are synthetic.
 */
class LegacyMailBackendTest {
    private val accountManager = mock<LegacyAccountManager>()
    private val stores = mock<MessageStoreManager>()
    private val localStores = mock<LocalStoreProvider>()
    private val controller = mock<MessagingController>()
    private val codec = mock<MailMimeCodec>()
    private val store = mock<ListenableMessageStore>()
    private val localStore = mock<LocalStore>()
    private val database = mock<LockableDatabase>()
    private val sqlite = mock<SQLiteDatabase>()
    private val message = mock<LocalMessage>()
    private val sourceMime = mock<MimeMessage>()
    private val outgoing = mock<MimeMessage>()
    private val accountId = AccountIdFactory.create()
    private lateinit var account: LegacyAccount
    private lateinit var subject: LegacyMailBackend
    private val folderTypes = mutableMapOf<Long, FolderType>()
    private val serverIds = mutableMapOf<Long, String>()
    private var currentMessageId = MESSAGE
    private var currentFolder = INBOX
    private var currentUid = "local-source"
    private var messagePart = 31L
    private var fullyDownloaded = true
    private var beforeTransaction: () -> Unit = {}
    private val id get() = accountId.toString()
    private val key get() = MailKey(id, currentFolder, MESSAGE)
    private val access get() = MailAccess(setOf(id))
    private val allow = MailCommitGate { _, write -> write() }
    private val sourceBytes = byteArrayOf(1, 2, 3)
    private val finalBytes = byteArrayOf(4, 5, 6)

    @Before
    fun setUp() = runBlocking {
        account = syntheticAccount()
        folderTypes.putAll(mapOf(
            INBOX to FolderType.INBOX, DRAFTS to FolderType.DRAFTS,
            TRASH to FolderType.TRASH, ARCHIVE to FolderType.ARCHIVE, OUTBOX to FolderType.OUTBOX,
        ))
        whenever(accountManager.findAll()).thenAnswer { listOf(account) }
        whenever(stores.getMessageStore(accountId)).thenReturn(store)
        whenever(localStores.getInstance(accountId)).thenReturn(localStore)
        whenever(localStore.database).thenReturn(database)
        whenever(database.execute(any(), any<LockableDatabase.DbCallback<Any>>())).thenAnswer {
            it.getArgument<LockableDatabase.DbCallback<Any>>(1).doDbWork(sqlite)
        }
        whenever(controller.runLocalMessageTransaction(eq(accountId), any<() -> MailMutationReceipt>())).thenAnswer {
            beforeTransaction()
            it.getArgument<() -> MailMutationReceipt>(1).invoke()
        }
        // This adapter fixture models an enqueue for its remote actions. Local-only outcomes use real SQLite.
        whenever(controller.trackPendingCommandEnqueue(eq(accountId), any<() -> Any?>())).thenAnswer {
            MessagingController.LocalActionResult(it.getArgument<() -> Any?>(1).invoke(), queued = true)
        }
        whenever(store.getFolder(any<Long>(), any<FolderMapper<Any>>())).thenAnswer {
            val folderId = it.getArgument<Long>(0)
            val type = folderTypes[folderId] ?: return@thenAnswer null
            val folder = mock<FolderDetailsAccessor>()
            whenever(folder.id).thenReturn(folderId)
            whenever(folder.type).thenReturn(type)
            whenever(folder.name).thenReturn("Synthetic folder")
            whenever(folder.serverId).thenReturn(serverIds[folderId] ?: "synthetic-$folderId")
            whenever(folder.isLocalOnly).thenReturn(type == FolderType.OUTBOX)
            it.getArgument<FolderMapper<Any>>(1).map(folder)
        }
        whenever(store.getMessages(any(), any(), any(), any<MessageMapper<Any>>())).thenAnswer {
            val args = it.getArgument<Array<String>>(1)
            assertArrayEquals(arrayOf(currentMessageId.toString(), currentFolder.toString()), args)
            val row = mock<MessageDetailsAccessor>()
            whenever(row.id).thenReturn(currentMessageId)
            whenever(row.folderId).thenReturn(currentFolder)
            whenever(row.messageServerId).thenReturn(currentUid)
            whenever(row.fromAddresses).thenReturn(emptyList())
            whenever(row.toAddresses).thenReturn(emptyList())
            whenever(row.subject).thenReturn("Synthetic")
            listOf(it.getArgument<MessageMapper<Any>>(3).map(row))
        }
        whenever(controller.loadMessage(any(), any(), any())).thenReturn(message)
        whenever(controller.loadMessageMetadata(any(), any(), any())).thenReturn(message)
        whenever(controller.isMoveCapable(accountId)).thenReturn(true)
        whenever(controller.isMoveCapable(any<MessageReference>())).thenReturn(true)
        whenever(message.databaseId).thenAnswer { currentMessageId }
        whenever(message.messagePartId).thenAnswer { messagePart }
        whenever(message.uid).thenAnswer { currentUid }
        whenever(message.headers).thenReturn(emptyList())
        whenever(message.flags).thenReturn(setOf(Flag.X_DOWNLOADED_FULL))
        whenever(message.isSet(Flag.X_DOWNLOADED_FULL)).thenAnswer { fullyDownloaded }
        whenever(message.body).thenReturn(TextBody("Synthetic body"))
        whenever(message.mimeType).thenReturn("text/plain")
        whenever(message.subject).thenReturn("Synthetic")
        whenever(codec.configurationVersion(any())).thenAnswer {
            configurationVersionFor(it.getArgument<LegacyAccount>(0))
        }
        whenever(codec.readBody(eq(message), any())).thenReturn(MailBodyFormat.PLAIN to "A😀B")
        whenever(codec.attachments(message)).thenReturn(emptyList())
        whenever(codec.snapshot(message)).thenReturn(sourceBytes)
        whenever(codec.parse(sourceBytes)).thenReturn(sourceMime)
        whenever(codec.parse(finalBytes)).thenReturn(outgoing)
        whenever(codec.buildSendDraft(any(), any(), any())).thenReturn(finalBytes)
        whenever(codec.buildDraft(any(), any(), anyOrNull(), any())).thenReturn(finalBytes)
        whenever(codec.inspect(finalBytes)).thenReturn(MimeInspection(
            MimePreview(MailAddress("sender@example.test"), listOf(MailAddress("to@example.test")),
                emptyList(), emptyList(), "Synthetic", "Final outgoing body", emptyList()),
            "semantic-message",
        ))
        whenever(codec.readDraft(any(), any())).thenReturn(DecodedDraft(
            0, "Synthetic", emptyList(), emptyList(), emptyList(),
            "A😀B", MailBodyFormat.PLAIN, emptyList(),
        ))
        subject = LegacyMailBackend(accountManager, stores, localStores, controller, codec, Dispatchers.Unconfined)
    }

    @Test
    fun folderDiscoveryKeepsProviderTypeAndReportsConfiguredRolesAndLocalOnly(): Unit = runBlocking {
        account = account.copy(archiveFolderId = ALTERNATE, spamFolderId = ALTERNATE)
        fun folder(folderId: Long, label: String, local: Boolean, folderType: FolderType = FolderType.REGULAR) = mock<FolderDetailsAccessor> {
            on { id } doReturn folderId
            on { name } doReturn label
            on { type } doReturn folderType
            on { isLocalOnly } doReturn local
        }
        val remote = folder(ALTERNATE, "Filed items", false)
        val local = folder(99L, "Offline", true)
        val decoy = folder(100L, "Spam", false, FolderType.SPAM)
        val outbox = folder(OUTBOX, "Outbox", true, FolderType.OUTBOX)
        whenever(store.getFolders(eq(false), any<FolderMapper<MailFolder>>())).thenAnswer {
            val mapper = it.getArgument<FolderMapper<MailFolder>>(1)
            listOf(remote, local, decoy, outbox).map { mapper.map(it) }
        }
        val rows = subject.listFolders(access, id).map(MailResultJson::folder)
        assertEquals(mapOf("folder_id" to ALTERNATE.toString(), "name" to "Filed items", "type" to "regular",
            "unread" to 0, "configured_roles" to listOf("archive", "spam"), "is_local_only" to false,
            "can_delete_immediately" to true), rows.first())
        assertEquals(emptyList<String>(), rows[1]["configured_roles"])
        assertEquals(true, rows[1]["is_local_only"])
        assertEquals(listOf(true, false, false, false), rows.map { it["can_delete_immediately"] })
        account = account.copy(trashFolderId = null)
        val withoutTrash = subject.listFolders(access, id).map(MailResultJson::folder)
        assertEquals(listOf(true, true, true, false), withoutTrash.map { it["can_delete_immediately"] })
    }

    @Test
    fun threadedCreationRechecksSourceUidBeforeSavingOrEnteringTheGate(): Unit = runBlocking {
        val version = subject.read(access, key).version
        val mutation = MailMutation.CreateFromMessage(key, version, MailComposeMode.REPLY, "answer")
        whenever(codec.buildFromMessage(any(), any(), any(), any())).thenReturn(finalBytes)
        val prepared = subject.prepare(access, mutation)
        currentUid = "changed-by-sync"
        failure("message_changed") {
            subject.execute(access, prepared, MailCommitGate { _, _ -> error("gate entered") })
        }
        verify(controller, never()).saveDraft(any(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun regularFolderCreationRevalidatesAccountAndAuthorityAtTransportHandoff(): Unit = runBlocking {
        val mutation = MailMutation.CreateFolder(id, "Research")
        var writes = 0
        var preflight: () -> Unit = {}
        val creator = object : RemoteFolderCreator by mock<RemoteFolderCreator>() {
            override suspend fun createRegular(folderServerId: FolderServerId, beforeCreate: () -> Unit): RegularFolderCreation {
                assertEquals("Research", folderServerId.serverId)
                preflight()
                beforeCreate()
                writes++
                return RegularFolderCreation.CREATED
            }
        }
        val factory = object : RemoteFolderCreator.Factory {
            override suspend fun create(accountId: app.smallthings.email.feature.account.AccountId): RemoteFolderCreator = creator
        }
        subject = LegacyMailBackend(accountManager, stores, localStores, controller, codec, Dispatchers.Unconfined, factory)
        val prepared = subject.prepare(access, mutation)
        assertEquals("created", subject.execute(access, prepared, allow).status)
        assertEquals(1, writes)
        failure("revoked") {
            subject.execute(access, prepared, MailCommitGate { _, _ -> throw MailBackendException("revoked") })
        }
        preflight = { account = account.updateFolderDelimiter(".") }
        failure("folder_changed") {
            subject.execute(access, prepared, MailCommitGate { _, _ -> error("stale target reached gate") })
        }
        assertEquals(1, writes)
        failure("invalid_folder_name") { subject.prepare(access, MailMutation.CreateFolder(id, "parent.child")) }
        account = account.copy(incomingServerSettings = account.incomingServerSettings.copy(type = "pop3"))
        failure("folder_create_not_supported") { subject.prepare(access, mutation) }
    }

    @Test
    fun completeDownloadUsesBoundUidFolderAndEpochAndRejectsChangedQueueTargets(): Unit = runBlocking {
        currentUid = "17"
        fullyDownloaded = false
        whenever(controller.messageSourceGeneration(eq(accountId), eq(INBOX), eq(message), any())).thenReturn("generation-1")
        whenever(controller.isRemoteDownloadUid("17")).thenReturn(true)
        whenever(store.getFolderExtraNumber(INBOX, "imapUidValidity")).thenReturn(5L)
        val mutation = MailMutation.DownloadComplete(key, requireNotNull(subject.read(access, key).downloadVersion))
        val prepared = subject.prepare(access, mutation)
        failure("revoked") {
            subject.execute(access, prepared, MailCommitGate { _, _ -> throw MailBackendException("revoked") })
        }
        verify(controller, never()).enqueueBoundMessageDownload(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        assertEquals("accepted", subject.execute(access, prepared, allow).status)
        val checkTarget = argumentCaptor<() -> Boolean>()
        verify(controller).enqueueBoundMessageDownload(eq(accountId), eq(INBOX), eq(MESSAGE), eq(messagePart), eq("generation-1"), eq("synthetic-$INBOX"), eq("17"), eq(5L), checkTarget.capture())
        assertTrue(checkTarget.firstValue())
        serverIds[INBOX] = "replacement"
        failure("download_target_changed") { checkTarget.firstValue(); Unit }
        serverIds.clear()
        whenever(store.getFolderExtraNumber(INBOX, "imapUidValidity")).thenReturn(9L)
        failure("download_target_changed") { checkTarget.firstValue(); Unit }
        whenever(store.getFolderExtraNumber(INBOX, "imapUidValidity")).thenReturn(5L)
        currentUid = "18"
        whenever(controller.isRemoteDownloadUid("18")).thenReturn(true)
        failure("download_target_changed") {
            subject.execute(access, prepared, MailCommitGate { _, _ -> error("stale UID reached admission") })
        }
        currentUid = "local-only"
        failure("download_unavailable") { subject.prepare(access, mutation) }
    }

    @Test
    fun downloadVersionBindsTransportAlreadyAtReadWithoutCreatingALease(): Unit = runBlocking {
        currentUid = "17"
        fullyDownloaded = false
        whenever(controller.isRemoteDownloadUid(any())).thenReturn(true)
        whenever(store.getFolderExtraNumber(INBOX, "imapUidValidity")).thenReturn(5L)
        val original = subject.read(access, key)
        val oldDownload = MailMutation.DownloadComplete(key, requireNotNull(original.downloadVersion))
        failure("download_target_changed") { subject.prepare(access, MailMutation.DownloadComplete(key, original.version)) }
        suspend fun assertStale() {
            val replacement = subject.read(access, key)
            assertEquals(original.version, replacement.version)
            assertNotEquals(original.downloadVersion, replacement.downloadVersion)
            failure("download_target_changed") { subject.prepare(access, oldDownload) }
        }
        currentUid = "18"
        assertStale()
        currentUid = "17"
        serverIds[INBOX] = "new-mailbox"
        assertStale()
        serverIds.clear()
        whenever(store.getFolderExtraNumber(INBOX, "imapUidValidity")).thenReturn(6L)
        assertStale()
        verify(controller, never()).messageSourceGeneration(any(), any(), any(), any())
    }

    @Test
    fun alreadyCompleteDownloadNeedsNoQueueEntry(): Unit = runBlocking {
        currentUid = "17"
        whenever(controller.isRemoteDownloadUid("17")).thenReturn(true)
        val version = requireNotNull(subject.read(access, key).downloadVersion)
        val prepared = subject.prepare(access, MailMutation.DownloadComplete(key, version))
        assertEquals("already_complete", subject.execute(access, prepared, allow).status)
        verify(controller, never()).enqueueBoundMessageDownload(any(), any(), any(), any(), any(), any(), any(), anyOrNull(), any())
        failure("download_target_changed") { subject.prepare(access, MailMutation.DownloadComplete(key, "0".repeat(64))) }
    }

    @Test
    fun folderSettingWriteBindsLiveVersionAndRequiresAdmissionBeforeChangingState(): Unit = runBlocking {
        val setting = app.smallthings.email.compat.legacy.mailstore.FolderSetting.VISIBLE
        val snapshot = app.smallthings.email.compat.legacy.mailstore.FolderSettingSnapshot("a".repeat(64), mapOf(setting to true))
        val updated = snapshot.copy(revision = "b".repeat(64), values = mapOf(setting to false))
        whenever(store.folderSettingSnapshot(INBOX)).thenReturn(snapshot)
        var writes = 0
        whenever(store.setFolderSettingIfCurrent(eq(INBOX), eq(snapshot.revision), eq(setting), eq(false), any())).thenAnswer {
            it.getArgument<() -> Unit>(4)()
            writes++
            app.smallthings.email.compat.legacy.mailstore.FolderSettingWrite(updated, true)
        }
        val publicVersion = subject.folderSettings(access, id, INBOX).revision
        assertNotEquals(snapshot.revision, publicVersion)
        val mutation = MailMutation.SetFolderSetting(id, INBOX, publicVersion, setting, false)
        val prepared = subject.prepare(access, mutation)
        failure("account_not_allowed") { subject.execute(MailAccess(emptySet()), prepared, allow) }
        failure("revoked") { subject.execute(access, prepared, MailCommitGate { _, _ -> throw MailBackendException("revoked") }) }
        assertEquals(0, writes)
        val receipt = subject.execute(access, prepared, allow)
        assertEquals(1, writes)
        whenever(store.folderSettingSnapshot(INBOX)).thenReturn(updated)
        assertEquals(MailMutationReceipt("saved", version = subject.folderSettings(access, id, INBOX).revision), receipt)
        failure("folder_settings_changed") { subject.prepare(access, mutation) }
    }

    @Test
    fun accountSyncRequiresTheAdmittedAccountAndAnUnrevokedOperation() = runBlocking {
        val mutation = MailMutation.SyncAccount(id)
        failure("account_not_allowed") { subject.prepare(MailAccess(emptySet()), mutation) }
        failure("account_unavailable") {
            subject.prepare(MailAccess(setOf("missing")), MailMutation.SyncAccount("missing"))
        }
        val prepared = subject.prepare(access, mutation)
        assertEquals("sync_account", prepared.summary.action)
        assertNotEquals(subject.prepare(access, MailMutation.RefreshFolders(id)).fingerprint, prepared.fingerprint)
        failure("revoked") {
            subject.execute(access, prepared, MailCommitGate { _, _ -> throw MailBackendException("revoked") })
        }
        failure("configuration_changed") {
            subject.execute(access, prepared, MailCommitGate { _, write ->
                account = account.copy(expungePolicy = app.smallthings.email.core.android.account.Expunge.EXPUNGE_ON_POLL)
                write()
            })
        }
        verify(controller, never()).synchronizeAccountInbound(any())
        val accepted = subject.execute(access, subject.prepare(access, mutation), allow)
        assertEquals("accepted", accepted.status)
        verify(controller).synchronizeAccountInbound(account)
        verify(controller, never()).sendPendingMessages(any(), anyOrNull())
    }

    @Test
    fun syncAdmissionBindsTheRemoteFolderAndReportsControllerAcceptance() = runBlocking {
        val operation = subject.prepare(access, MailMutation.SyncFolder(id, INBOX))
        val order = inOrder(controller)
        assertEquals("accepted", subject.execute(access, operation, MailCommitGate { _, write ->
            order.verify(controller).runLocalMessageTransaction(eq(accountId), any<() -> MailMutationReceipt>())
            write()
        }).status)
        order.verify(controller).synchronizeMailbox(accountId, INBOX, true, null)

        serverIds[INBOX] = "replacement"
        var gateCalled = false
        failure("folder_changed") {
            subject.execute(access, operation, MailCommitGate { _, write ->
                gateCalled = true
                write()
            })
        }
        assertFalse(gateCalled)
        verify(controller, times(1)).synchronizeMailbox(accountId, INBOX, true, null)
    }

    @Test
    fun remoteControllerRequestsDoNotRunWithoutAdmission() = runBlocking {
        val operation = subject.prepare(access, MailMutation.RefreshFolders(id))
        failure("revoked") {
            subject.execute(access, operation, MailCommitGate { _, _ -> throw MailBackendException("revoked") })
        }
        verify(controller, never()).refreshFolderList(accountId)
        assertEquals("accepted", subject.execute(access, operation, allow).status)
        verify(controller).refreshFolderList(accountId)
    }

    @Test
    fun matchModeResolvesOnlyProviderMatchesAndPreservesOrder() = runBlocking {
        val backend = mock<Backend>()
        whenever(controller.getBackend(accountId)).thenReturn(backend)
        whenever(controller.isPushCapable(accountId)).thenReturn(true)
        account = account.copy(isRemoteSearchFullText = true)
        val target = "synthetic-$INBOX"
        val query = "only in cached body"
        val serverIds = (1..51).map(Int::toString) + "1"
        whenever(backend.searchWithGeneration(target, query, true)).thenReturn(MailboxSearchResult(serverIds, 42L))
        whenever(store.getFolderExtraNumber(INBOX, "imapUidValidity")).thenReturn(42L)
        val cached = mapOf("1" to 101L, "3" to 103L, "nonmatch" to 109L)
        doAnswer {
            val args = it.getArgument<Array<String>>(1)
            assertEquals(INBOX.toString(), args.first())
            assertEquals((1..50).map(Int::toString), args.drop(1))
            val mapper = it.getArgument<MessageMapper<Any>>(3)
            cached.filterKeys { uid -> uid in args.drop(1) }.entries.reversed().map { (uid, id) ->
                val row = mock<MessageDetailsAccessor>()
                whenever(row.messageServerId).thenReturn(uid)
                whenever(row.id).thenReturn(id)
                mapper.map(row)
            }
        }.whenever(store).getMessages(any(), any(), any(), any<MessageMapper<Any>>())
        val mutation = MailMutation.SearchRemote(id, INBOX, query, includeMatches = true)
        val operation = subject.prepare(access, mutation)
        val markerOnly = MailCommitGate { _, action ->
            clearInvocations(controller, store, database, accountManager, codec)
            action().also { verifyNoInteractions(controller, store, database, accountManager, codec) }
        }
        val receipt = subject.execute(access, operation, markerOnly)
        assertEquals("partial", receipt.status)
        assertEquals(MailSearchMatches(id, INBOX, listOf(101L, 103L), 51, 48, true), receipt.matches)
        verify(controller, never()).searchRemoteMessages(any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        whenever(store.getFolderExtraNumber(INBOX, "imapUidValidity")).thenReturn(43L)
        val changed = subject.execute(access, operation, allow)
        assertEquals(MailSearchMatches(id, INBOX, emptyList(), 51, 50, true), changed.matches)
    }

    @Test
    fun remoteSearchDistinguishesNoMatchesFromProviderFailureAndOldAdmission() = runBlocking {
        val backend = mock<Backend>()
        whenever(controller.getBackend(accountId)).thenReturn(backend)
        whenever(controller.isPushCapable(accountId)).thenReturn(true)
        val query = "synthetic"
        val legacy = subject.prepare(access, MailMutation.SearchRemote(id, INBOX, query))
        assertEquals(MailMutationReceipt("accepted"), subject.execute(access, legacy, allow))
        verify(controller).searchRemoteMessages(accountId, INBOX, query, null, null, null)
        val expanded = subject.prepare(access, MailMutation.SearchRemote(id, INBOX, query, true))
        assertNotEquals(legacy.fingerprint, expanded.fingerprint)
        whenever(backend.searchWithGeneration(any(), eq(query), any())).thenReturn(MailboxSearchResult(emptyList(), 42L))
            .thenThrow(MessagingException("private query or transport text"))
        val empty = subject.execute(access, expanded, allow)
        assertEquals("searched", empty.status)
        assertEquals(MailSearchMatches(id, INBOX, emptyList(), 0, 0, false), empty.matches)
        assertEquals(MailMutationReceipt("search_failed"), subject.execute(access, expanded, allow))
    }

    @Test
    fun remoteSearchReturnsKnownTargetChangeWithoutPublishingMatches() = runBlocking<Unit> {
        val provider = mock<Backend>()
        whenever(controller.getBackend(accountId)).thenReturn(provider)
        whenever(controller.isPushCapable(accountId)).thenReturn(true)
        val query = "synthetic"
        val prepared = subject.prepare(access, MailMutation.SearchRemote(id, INBOX, query, true))
        whenever(provider.searchWithGeneration(any(), eq(query), any())).thenAnswer {
            serverIds[INBOX] = "replacement"
            MailboxSearchResult(listOf("17"), 42L)
        }
        assertEquals(MailMutationReceipt("folder_changed"), subject.execute(access, prepared, allow))
        verify(store, never()).getMessages(any(), any(), any(), any<MessageMapper<Any>>())
        verify(provider).searchWithGeneration(any(), eq(query), any())
    }

    @Test
    fun fiftyFullWidthIdsFitTheMutationJournal() {
        val matches = MailSearchMatches(id, Long.MAX_VALUE, List(50) { Long.MAX_VALUE - it }, Int.MAX_VALUE, 0, true)
        val receipt = MailMutationReceipt("searched", matches = matches)
        val payload = MailResultJson.receipt(receipt)
        assertEquals(matches.cachedMessageIds.map(Long::toString), payload["cached_message_ids"])
        assertTrue(McpJson.encode(payload).toByteArray(Charsets.UTF_8).size <= 2048)
    }

    @Test
    fun copyQueuesOnlyTheAdmittedDestination() = runBlocking<Unit> {
        whenever(controller.isCopyCapable(accountId)).thenReturn(true)
        val operation = subject.prepare(access, MailMutation.Copy(key, ARCHIVE))
        whenever(controller.applyLocalMessageAction(
            accountId, INBOX, currentUid, MessagingController.LocalMessageAction.COPY, ARCHIVE,
        )).thenAnswer {
            currentFolder = ARCHIVE
            currentMessageId = MESSAGE + 1
            currentMessageId
        }
        val receipt = subject.execute(access, operation, allow)
        assertEquals("queued", receipt.status)
        assertEquals(MailKey(id, ARCHIVE, MESSAGE + 1), receipt.message)
        assertNotNull(receipt.version)
        currentFolder = INBOX
        currentMessageId = MESSAGE
        verify(controller).applyLocalMessageAction(
            accountId, INBOX, currentUid, MessagingController.LocalMessageAction.COPY, ARCHIVE,
        )

        serverIds[ARCHIVE] = "replacement"
        failure("folder_changed") { subject.execute(access, operation, allow) }
        verify(controller, times(1)).applyLocalMessageAction(
            accountId, INBOX, currentUid, MessagingController.LocalMessageAction.COPY, ARCHIVE,
        )
    }

    @Test
    fun spamRejectsMissingOrMisconfiguredTarget() = runBlocking {
        failure("spam_unavailable") { subject.prepare(access, MailMutation.Spam(key)) }
        account = account.copy(spamFolderId = TRASH)
        failure("spam_folder_invalid") { subject.prepare(access, MailMutation.Spam(key)) }
    }

    @Test
    fun controllerRequestsRejectInvalidTargetsBeforeScheduling() = runBlocking {
        failure("not_a_remote_folder") { subject.prepare(access, MailMutation.SyncFolder(id, OUTBOX)) }
        failure("folder_unavailable") { subject.prepare(access, MailMutation.SyncFolder(id, 99)) }
        failure("remote_search_not_supported") { subject.prepare(access, MailMutation.SearchRemote(id, INBOX, "query")) }
        failure("account_not_allowed") { subject.prepare(MailAccess(emptySet()), MailMutation.RefreshFolders(id)) }
        verify(controller, never()).synchronizeMailbox(any(), any(), any(), anyOrNull())
    }

    @Test
    fun listedIdentityIndexKeepsOriginalPositionWhenEarlierEmailIsMissing() = runBlocking {
        account = account.copy(identities = listOf(
            Identity(email = null, name = "Unusable"),
            Identity(email = "alternate@example.test", name = "Alternate"),
        ))
        val identities = subject.listAccounts(access).single().identities
        assertEquals(listOf(MailIdentity(1, MailAddress("alternate@example.test", "Alternate"))), identities)
        verifyNoInteractions(stores, localStores, controller)
    }

    @Test
    fun searchAcceptsExactly512Utf8BytesAndKeepsQueryBoundAsData() = runBlocking {
        doReturn(emptyList<Any>()).whenever(store).getMessages(any(), any(), any(), any<MessageMapper<Any>>())
        val text = "😀".repeat(128)
        assertEquals(512, text.toByteArray(Charsets.UTF_8).size)
        assertTrue(subject.search(access, id, MailQuery(text = text)).messages.isEmpty())
        val parameters = argumentCaptor<Array<String>>()
        verify(store).getMessages(any(), parameters.capture(), any(), any<MessageMapper<Any>>())
        assertArrayEquals(Array(4) { "%$text%" }, parameters.firstValue)
    }

    @Test
    fun searchRejectsOversizedUtf8AndUnpairedSurrogatesBeforeStoreAccess() = runBlocking {
        failure("invalid_query") { subject.search(access, id, MailQuery(text = "😀".repeat(129))) }
        failure("invalid_unicode") { subject.search(access, id, MailQuery(text = "\uD83D")) }
        verifyNoInteractions(stores, localStores, controller)
    }

    @Test
    fun accountOutsideGrantCannotTouchAnyStore() = runBlocking {
        failure("account_not_allowed") { subject.read(MailAccess(emptySet()), key) }
        verifyNoInteractions(accountManager, stores, localStores, controller, codec)
    }

    @Test
    fun targetedReadRevisionBindsAccountAndFlagsInBothReadRoutes() = runBlocking {
        val boundAccess = MailAccess(access.accountIds, bindReadSnapshot = true)
        for (draft in listOf(false, true)) {
            currentFolder = if (draft) DRAFTS else INBOX
            val originalAccount = account
            whenever(message.flags).thenReturn(setOf(Flag.X_DOWNLOADED_FULL))
            val original = if (draft) subject.readDraft(boundAccess, key).readRevision else subject.read(boundAccess, key).readRevision
            val contentRevision = if (draft) subject.readDraft(boundAccess, key).readRevision else subject.read(boundAccess, key).readRevision
            assertEquals(original, contentRevision)
            account = account.copy(email = "changed@example.invalid")
            val changedAccount = if (draft) subject.readDraft(boundAccess, key).readRevision else subject.read(boundAccess, key).readRevision
            assertNotEquals(original, changedAccount)
            account = originalAccount
            whenever(message.flags).thenReturn(setOf(Flag.X_DOWNLOADED_FULL, Flag.FLAGGED))
            val changedFlags = if (draft) subject.readDraft(boundAccess, key).readRevision else subject.read(boundAccess, key).readRevision
            assertNotEquals(original, changedFlags)
        }
    }

    @Test
    fun targetedReadRevisionBindsAttachmentMetadataOutsideMime() = runBlocking {
        val boundAccess = MailAccess(access.accountIds, bindReadSnapshot = true)
        for (draft in listOf(false, true)) {
            currentFolder = if (draft) DRAFTS else INBOX
            fun attachmentSize(size: Long) {
                val attachments = listOf(MailAttachment("synthetic.txt", "text/plain", size))
                whenever(codec.attachments(message)).thenReturn(attachments)
                whenever(codec.readDraft(any(), any())).thenReturn(DecodedDraft(
                    0, "Synthetic", emptyList(), emptyList(), emptyList(), "A😀B", MailBodyFormat.PLAIN, attachments,
                ))
            }
            attachmentSize(1)
            val approved = if (draft) subject.readDraft(boundAccess, key).readRevision else subject.read(boundAccess, key).readRevision
            val original = if (draft) subject.readDraft(boundAccess, key).readRevision else subject.read(boundAccess, key).readRevision
            assertEquals(approved, original)
            // Same MIME, message revision and flags; LocalPart.size is separate database metadata.
            attachmentSize(2)
            val changed = if (draft) subject.readDraft(boundAccess, key).readRevision else subject.read(boundAccess, key).readRevision
            assertNotEquals(approved, changed)
            val repeated = if (draft) subject.readDraft(boundAccess, key).readRevision else subject.read(boundAccess, key).readRevision
            assertEquals(repeated, changed)
        }
    }

    @Test
    fun targetedApprovalAllowsLargeAttachmentMetadataWithoutSerializingMime() = runBlocking<Unit> {
        val size = 40L * 1024 * 1024
        val attachments = listOf(MailAttachment("large.bin", "application/octet-stream", size))
        whenever(codec.attachments(message)).thenReturn(attachments)
        whenever(codec.readDraft(any(), any())).thenReturn(DecodedDraft(
            0, "Synthetic", emptyList(), emptyList(), emptyList(), "A😀B", MailBodyFormat.PLAIN, attachments,
        ))
        whenever(codec.snapshot(message)).thenAnswer { throw MailBackendException("message_too_large") }
        val executor = app.smallthings.email.feature.mcp.runtime.MailToolExecutor(subject)
        for (draft in listOf(false, true)) {
            currentFolder = if (draft) DRAFTS else INBOX
            val command = app.smallthings.email.feature.mcp.tools.McpToolCodec.parse(
                if (draft) "drafts.read" else "messages.read",
                mapOf("connection_token" to "a".repeat(64), "account_id" to id,
                    "folder_id" to currentFolder.toString(), "message_id" to MESSAGE.toString()),
            ) as app.smallthings.email.feature.mcp.tools.MailCommand
            val approved = executor.readFingerprint(command, access.accountIds)
            val (result, actual) = executor.readForDisclosure(command, access)
            assertEquals(approved, actual)
            assertEquals("A😀B", result["body"])
            val metadata = (result["attachments"] as List<*>).single() as Map<*, *>
            assertEquals(size.toString(), metadata["size_bytes"].toString())
        }
        verify(codec, never()).snapshot(any())
    }

    @Test
    fun allowReadDoesNotRequireApprovalSnapshotOrSerializeMime() = runBlocking<Unit> {
        assertNull(subject.read(access, key).readRevision)
        currentFolder = DRAFTS
        assertNull(subject.readDraft(access, key).readRevision)
        verify(codec, never()).snapshot(any())
    }

    @Test
    fun readLoadsBodyWithoutChangingSeenOrSchedulingWork() = runBlocking {
        val content = subject.read(access, key)
        assertEquals("A😀B", content.body)
        verify(controller).loadMessage(accountId, INBOX, currentUid)
        verify(controller).isRemoteDownloadUid(currentUid)
        verifyNoMoreInteractions(controller)
        verify(message, never()).setFlag(any(), any())
    }

    @Test
    fun bothReadRoutesCountCodePointsAndProgressThroughEmoji() = runBlocking {
        assertEquals("😀", subject.read(access, key, offset = 1, limit = 1).body)
        assertEquals(2, subject.read(access, key, offset = 1, limit = 1).nextBodyOffset)
        currentFolder = DRAFTS
        val content = subject.readDraft(access, key, offset = 1, limit = 1)
        assertEquals("😀", content.body)
        assertEquals(2, content.nextBodyOffset)
    }

    @Test
    fun transportUidAssignmentDoesNotChangeAuthoringVersion() = runBlocking {
        val before = subject.read(access, key).version
        currentUid = "assigned-server-uid"
        assertEquals(before, subject.read(access, key).version)
        messagePart++
        assertNotEquals(before, subject.read(access, key).version)
    }

    @Test
    fun partialDraftCannotReachMimeBuilderOrSaveOrOutbox() = runBlocking {
        currentFolder = DRAFTS
        fullyDownloaded = false // The body exists; FULL download state is still required.
        failure("draft_not_fully_downloaded") { subject.prepare(access, MailMutation.SendDraft(key, "0".repeat(64))) }
        failure("draft_not_fully_downloaded") { subject.prepare(access, update("0".repeat(64))) }
        verify(codec, never()).snapshot(any())
        verify(codec, never()).buildSendDraft(any(), any(), any())
        verify(codec, never()).buildDraft(any(), any(), anyOrNull(), any())
        assertNoWrites()
    }

    @Test
    fun staleExpectedDraftVersionCannotReachBuilderOrWrite() = runBlocking {
        currentFolder = DRAFTS
        failure("draft_changed") { subject.prepare(access, update("0".repeat(64))) }
        verify(codec, never()).buildDraft(any(), any(), anyOrNull(), any())
        assertNoWrites()
    }

    @Test
    fun contentRevisionChangedBeforeTransactionRejectsBeforeGate() = runBlocking {
        val prepared = subject.prepare(access, MailMutation.SetFlag(key, MailFlag.STARRED, true))
        beforeTransaction = { messagePart++ }
        var admitted = false
        failure("message_changed") {
            subject.execute(access, prepared, MailCommitGate { _, write -> admitted = true; write() })
        }
        assertFalse(admitted)
        assertNoWrites()
    }

    @Test
    fun permissionRevocationAtFinalGatePreventsActualWrite() = runBlocking {
        val prepared = subject.prepare(access, MailMutation.SetFlag(key, MailFlag.STARRED, true))
        var admittedFingerprint: String? = null
        failure("permission_revoked") {
            subject.execute(access, prepared, MailCommitGate { fingerprint, _ ->
                admittedFingerprint = fingerprint
                throw MailBackendException("permission_revoked")
            })
        }
        assertEquals(prepared.fingerprint, admittedFingerprint)
        assertNoWrites()
    }

    @Test
    fun moveObservesActualFolderTypeAndPreviouslyGrantedModes() = runBlocking<Unit> {
        for (mode in listOf(PermissionMode.ASK, PermissionMode.DENY)) {
            val restricted = ConnectionPolicy(setOf(id), mapOf(
                Capability.MESSAGE_MODIFY to PermissionMode.ALLOW, Capability.TRASH to mode, Capability.DRAFT_WRITE to mode,
            )).mailAccess()
            folderTypes[ALTERNATE] = FolderType.TRASH
            failure("use_specific_folder_action") { subject.prepare(restricted, MailMutation.Move(key, ALTERNATE)) }
            folderTypes[ALTERNATE] = FolderType.DRAFTS
            failure("use_draft_action") { subject.prepare(restricted, MailMutation.Move(key, ALTERNATE)) }
        }
        folderTypes[ALTERNATE] = FolderType.OUTBOX
        failure("outbox_action_requires_app") { subject.prepare(access, MailMutation.Move(key, ALTERNATE)) }
        folderTypes[ALTERNATE] = FolderType.ARCHIVE
        val move = subject.prepare(access, MailMutation.Move(key, ALTERNATE))
        returnMovedRowAt(ALTERNATE)
        assertEquals("queued", subject.execute(access, move, allow).status)
        verify(controller).applyLocalMessageAction(accountId, INBOX, currentUid, MessagingController.LocalMessageAction.MOVE, ALTERNATE)
    }

    @Test
    fun configuredRoleBindsItsRemoteEndpointAndRechecksAtCommit() = runBlocking {
        val full = ConnectionPolicy(setOf(id), Capability.entries.associateWith { PermissionMode.ALLOW }).mailAccess()
        folderTypes[ALTERNATE] = FolderType.REGULAR
        account = account.copy(trashFolderId = ALTERNATE)
        val move = MailMutation.Move(key, FolderRole.TRASH)
        val prepared = subject.prepare(full, move)
        assertEquals(ALTERNATE, prepared.summary.destinationFolderId)
        beforeTransaction = { serverIds[ALTERNATE] = "renamed-server-folder" }
        failure("folder_changed") { subject.execute(full, prepared, allow) }
        failure("folder_role_unavailable") { subject.prepare(full, MailMutation.Move(key, FolderRole.SPAM)) }
        account = account.copy(archiveFolderId = TRASH)
        failure("folder_role_conflict") { subject.prepare(full, MailMutation.Move(key, FolderRole.ARCHIVE)) }
        assertNoWrites()
    }

    @Test
    fun movingToInboxCannotFollowAReassignedAccountRole() = runBlocking {
        account = account.copy(inboxFolderId = INBOX)
        currentFolder = TRASH
        folderTypes[ALTERNATE] = FolderType.REGULAR
        val prepared = subject.prepare(access, MailMutation.Move(key, FolderRole.INBOX))
        beforeTransaction = { account = account.copy(inboxFolderId = ALTERNATE) }
        failure("folder_changed") { subject.execute(access, prepared, allow) }
        assertNoWrites()
    }

    @Test
    fun syncedDraftCanTransferOnlyWithExistingDraftWriteAndProviderSupport() = runBlocking<Unit> {
        currentFolder = DRAFTS
        val move = MailMutation.Move(key, ARCHIVE)
        failure("use_draft_action") { subject.prepare(access, move) }
        val full = ConnectionPolicy(setOf(id), Capability.entries.associateWith { PermissionMode.ALLOW }).mailAccess()
        whenever(controller.isMoveCapable(accountId)).thenReturn(false)
        failure("move_not_supported") { subject.prepare(full, move) }
        whenever(controller.isMoveCapable(accountId)).thenReturn(true)
        returnMovedRowAt(ARCHIVE)
        assertEquals("queued", subject.execute(full, subject.prepare(full, move), allow).status)
        verify(controller).applyLocalMessageAction(accountId, DRAFTS, currentUid, MessagingController.LocalMessageAction.MOVE, ARCHIVE)
    }

    @Test
    fun pendingSourceUidAndRevokedMovePermitStopBeforeMutation() = runBlocking {
        val target = MailMutation.Move(key, ARCHIVE)
        whenever(controller.isMoveCapable(any<MessageReference>())).thenReturn(false)
        failure("message_uid_pending") { subject.prepare(access, target) }
        whenever(controller.isMoveCapable(any<MessageReference>())).thenReturn(true)
        val prepared = subject.prepare(access, target)
        failure("permission_revoked") {
            subject.execute(access, prepared, MailCommitGate { _, _ -> throw MailBackendException("permission_revoked") })
        }
        assertNoWrites()
    }

    @Test
    fun moveRechecksDestinationTypeAtCommit() = runBlocking {
        folderTypes[ALTERNATE] = FolderType.INBOX
        val prepared = subject.prepare(access, MailMutation.Move(key, ALTERNATE))
        beforeTransaction = { folderTypes[ALTERNATE] = FolderType.TRASH }
        failure("use_specific_folder_action") { subject.execute(access, prepared, allow) }
        assertNoWrites()
    }

    @Test
    fun outboxSourceCannotBeFlaggedMovedTrashedOrDeleted() = runBlocking {
        currentFolder = OUTBOX
        val mutations = listOf(
            MailMutation.SetFlag(key, MailFlag.READ, true), MailMutation.Move(key, INBOX),
            MailMutation.Archive(key), MailMutation.Trash(key), MailMutation.PermanentDelete(key),
        )
        for (mutation in mutations) {
            failure("outbox_action_requires_app") { subject.prepare(access, mutation) }
        }
        assertNoWrites()
    }

    @Test
    fun permanentDeletionUsesConfiguredRolesAndKeepsReversibleActionsSeparate() = runBlocking {
        currentFolder = ALTERNATE
        folderTypes[ALTERNATE] = FolderType.SPAM
        failure("permanent_delete_not_available") { subject.prepare(access, MailMutation.PermanentDelete(key)) }
        folderTypes[ALTERNATE] = FolderType.TRASH
        failure("permanent_delete_not_available") { subject.prepare(access, MailMutation.PermanentDelete(key)) }
        currentFolder = INBOX
        failure("permanent_delete_not_available") { subject.prepare(access, MailMutation.PermanentDelete(key)) }
        assertNoWrites()

        currentFolder = ALTERNATE
        folderTypes[ALTERNATE] = FolderType.REGULAR
        account = account.copy(spamFolderId = ALTERNATE)
        val spam = subject.prepare(access, MailMutation.PermanentDelete(key))
        beforeTransaction = { account = account.copy(spamFolderId = null) }
        failure("permanent_delete_not_available") { subject.execute(access, spam, allow) }
        assertNoWrites()

        currentFolder = INBOX
        beforeTransaction = {}
        account = account.copy(trashFolderId = null)
        failure("trash_unavailable") { subject.prepare(access, MailMutation.Trash(key)) }
        val immediate = subject.prepare(access, MailMutation.PermanentDelete(key))
        beforeTransaction = { currentUid = "changed-on-server" }
        failure("folder_changed") { subject.execute(access, immediate, allow) }
        assertNoWrites()

        beforeTransaction = {}
        val current = subject.prepare(access, MailMutation.PermanentDelete(key))
        assertEquals("queued", subject.execute(access, current, allow).status)
        verify(controller).applyLocalMessageAction(accountId, INBOX, currentUid, MessagingController.LocalMessageAction.PERMANENT_DELETE, null)
        Unit
    }

    @Test
    fun trashWithoutTrashFolderRejectsInsteadOfPermanentlyDeleting() = runBlocking {
        account = account.copy(trashFolderId = null)
        failure("trash_unavailable") { subject.prepare(access, MailMutation.Trash(key)) }
        assertNoWrites()
    }

    @Test
    fun trashAlreadyInTrashIsNoOpNotPermanentDelete() = runBlocking {
        currentFolder = TRASH
        val prepared = subject.prepare(access, MailMutation.Trash(key))
        assertEquals("unchanged", subject.execute(access, prepared, allow).status)
        assertNoWrites()
    }

    @Test
    fun sourceBodyChangedWithUnchangedMetadataRejectsSend() = runBlocking {
        currentFolder = DRAFTS
        val version = subject.read(access, key).version
        val prepared = subject.prepare(access, MailMutation.SendDraft(key, version))
        whenever(codec.snapshot(message)).thenReturn(byteArrayOf(9))
        failure("draft_changed") { subject.execute(access, prepared, allow) }
        assertNoWrites()
    }

    @Test
    fun successfulSendQueuesExactPreparedPayloadAndKeepsOriginalDraft(): Unit = runBlocking {
        currentFolder = DRAFTS
        val prepared = subject.prepare(access, MailMutation.SendDraft(key, subject.read(access, key).version))
        whenever(controller.queueMessageForSending(eq(accountId), same(outgoing), anyOrNull())).thenReturn(90L)
        val receipt = subject.execute(access, prepared, allow)
        assertEquals("queued", receipt.status)
        assertEquals(90L, receipt.outboxMessageId)
        verify(controller).queueMessageForSending(eq(accountId), same(outgoing), anyOrNull())
        verify(controller).sendPendingMessages(accountId, null)
        verify(controller, never()).deleteDraft(any(), any())
        verify(controller, never()).deleteDraftSkippingTrashFolder(any(), any())
        verify(controller, never()).applyLocalMessageAction(any(), any(), any(), any(), anyOrNull())
        verify(controller, never()).saveDraft(any(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun queueFailurePreservesOriginalDraftAndDoesNotSchedule() = runBlocking<Unit> {
        currentFolder = DRAFTS
        val prepared = subject.prepare(access, MailMutation.SendDraft(key, subject.read(access, key).version))
        whenever(controller.queueMessageForSending(any(), any(), anyOrNull())).thenThrow(IllegalStateException("synthetic"))
        failure("mail_operation_failed") { subject.execute(access, prepared, allow) }
        verify(controller, never()).sendPendingMessages(any(), anyOrNull())
        verify(controller, never()).deleteDraft(any(), any())
        verify(controller, never()).deleteDraftSkippingTrashFolder(any(), any())
        verify(controller, never()).applyLocalMessageAction(any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun attachmentEditUpdatesTheOriginalDraftDatabaseId(): Unit = runBlocking {
        currentFolder = DRAFTS
        val edit = MailAttachmentEdit.Remove(0)
        val mutation = MailMutation.EditDraftAttachment(key, subject.read(access, key).version, edit)
        val attachment = MailAttachment("fixture.bin", "application/octet-stream", 1L)
        whenever(codec.editDraftAttachment(any(), same(sourceMime), same(edit)))
            .thenReturn(EditedDraftAttachment(finalBytes, attachment))
        whenever(controller.saveDraft(eq(accountId), same(outgoing), eq(MESSAGE), anyOrNull())).thenReturn(MESSAGE)
        val prepared = subject.prepare(access, mutation)
        assertEquals("saved", subject.execute(access, prepared, allow).status)
        verify(controller).saveDraft(eq(accountId), same(outgoing), eq(MESSAGE), anyOrNull())
        verify(controller, never()).saveDraft(eq(accountId), same(outgoing), isNull(), anyOrNull())
    }

    @Test
    fun nullableNativeDraftSaveFailureThrowsFromTransaction(): Unit = runBlocking {
        currentFolder = DRAFTS
        val prepared = subject.prepare(access, update(subject.read(access, key).version))
        whenever(controller.saveDraft(any(), any(), anyOrNull(), anyOrNull())).thenReturn(null)
        failure("draft_save_failed") { subject.execute(access, prepared, allow) }
        verify(controller, never()).queueMessageForSending(any(), any(), anyOrNull())
    }

    @Test
    fun privacyChangedWhileSendMimeBuildIsSuspendedRejectsPreparation(): Unit = runBlocking {
        withTimeout(10_000) {
            currentFolder = DRAFTS
            val version = subject.read(access, key).version
            val enteredBuild = CompletableDeferred<LegacyAccount>()
            val resumeBuild = CompletableDeferred<Unit>()
            whenever(codec.buildSendDraft(any(), any(), any())) doSuspendableAnswer { invocation ->
                enteredBuild.complete(invocation.getArgument<LegacyAccount>(0))
                resumeBuild.await()
                finalBytes
            }
            val preparing = async {
                failure("configuration_changed") {
                    subject.prepare(access, MailMutation.SendDraft(key, version))
                }
            }
            try {
                val capturedAccount = enteredBuild.await()
                assertEquals(account, capturedAccount)
                val originalConfiguration = codec.configurationVersion(capturedAccount)
                account = account.copy(isHideUserAgent = !capturedAccount.isHideUserAgent)
                // The builder's immutable input must not silently follow the live account fixture.
                assertEquals(originalConfiguration, codec.configurationVersion(capturedAccount))
                assertNotEquals(originalConfiguration, codec.configurationVersion(account))
            } finally {
                resumeBuild.complete(Unit)
            }
            preparing.await()
            assertNoWrites()
        }
    }

    @Test
    fun sendGatePrivacyChangeRejectsBeforeOutboxWriteOrDispatch(): Unit = runBlocking {
        currentFolder = DRAFTS
        val prepared = subject.prepare(access, MailMutation.SendDraft(key, subject.read(access, key).version))
        var gateReached = false
        failure("configuration_changed") {
            subject.execute(access, prepared, MailCommitGate { fingerprint, write ->
                gateReached = true
                assertEquals(prepared.fingerprint, fingerprint)
                account = account.copy(isHideUserAgent = !account.isHideUserAgent)
                write()
            })
        }
        assertTrue("Final send gate was not reached", gateReached)
        assertNoWrites()
    }

    @Test
    fun saveGatePrivacyChangeRejectsBeforeDraftWriteOrDispatch(): Unit = runBlocking {
        currentFolder = DRAFTS
        val prepared = subject.prepare(access, update(subject.read(access, key).version))
        var gateReached = false
        failure("configuration_changed") {
            subject.execute(access, prepared, MailCommitGate { fingerprint, write ->
                gateReached = true
                assertEquals(prepared.fingerprint, fingerprint)
                account = account.copy(isHideTimeZone = !account.isHideTimeZone)
                write()
            })
        }
        assertTrue("Final draft-save gate was not reached", gateReached)
        assertNoWrites()
    }

    /** Derived only from the supplied immutable account, never the live fixture account. */
    private fun configurationVersionFor(snapshot: LegacyAccount): String {
        val profileKeys = listOf(
            "clientIdPresetKey", "clientIdCustomName", "clientIdCustomVersion",
            "clientIdOauthClientId", "clientIdOauthRedirectUri",
        )
        val fields = listOf(
            snapshot.id.toString(), snapshot.isHideUserAgent.toString(), snapshot.isHideTimeZone.toString(),
        ) + profileKeys.flatMap { listOf(it, snapshot.incomingServerSettings.extra[it]) }
        return fields.joinToString("") { value -> value?.let { "${it.length}:$it" } ?: "-1:" }
    }

    private fun update(version: String) = MailMutation.SaveDraft(
        id, key, version, 0, "Synthetic", listOf(MailAddress("to@example.test")),
        emptyList(), emptyList(), "Updated", MailBodyFormat.PLAIN,
    )

    private fun returnMovedRowAt(destination: Long) {
        whenever(controller.applyLocalMessageAction(
            accountId, currentFolder, currentUid, MessagingController.LocalMessageAction.MOVE, destination,
        )).thenAnswer {
            currentFolder = destination
            MESSAGE
        }
    }

    private fun assertNoWrites() {
        verify(controller, never()).saveDraft(any(), any(), anyOrNull(), anyOrNull())
        verify(controller, never()).queueMessageForSending(any(), any(), anyOrNull())
        verify(controller, never()).applyLocalMessageAction(any(), any(), any(), any(), anyOrNull())
        verify(controller, never()).setFlag(any(), any(), any<List<LocalMessage>>(), any(), any())
        verify(controller, never()).sendPendingMessages(any(), anyOrNull())
        verify(controller, never()).deleteDraft(any(), any())
        verify(controller, never()).deleteDraftSkippingTrashFolder(any(), any())
    }

    private suspend fun failure(code: String, action: suspend () -> Unit) {
        try {
            action()
            fail("Expected safe backend error: $code")
        } catch (exception: MailBackendException) {
            assertEquals(code, exception.code)
        }
    }

    private fun syntheticAccount(): LegacyAccount {
        val profile = ProfileDto(
            id = accountId, name = "Synthetic", color = 0,
            avatar = AvatarDto(accountId, AvatarTypeDto.MONOGRAM, "SY", null, null),
        )
        fun server(type: String) = ServerSettings(
            type = type, host = "example.test", port = 993, connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN, username = "synthetic", password = null, clientCertificateAlias = null,
        )
        return LegacyAccount(
            id = accountId, name = "Synthetic", email = "sender@example.test", profile = profile,
            incomingServerSettings = server("imap"), outgoingServerSettings = server("smtp"),
            identities = listOf(Identity(email = "sender@example.test")), isFinishedSetup = true,
            draftsFolderId = DRAFTS, trashFolderId = TRASH, archiveFolderId = ARCHIVE,
        )
    }

    private companion object {
        const val INBOX = 1L
        const val DRAFTS = 2L
        const val TRASH = 3L
        const val ARCHIVE = 4L
        const val OUTBOX = 5L
        const val ALTERNATE = 6L
        const val MESSAGE = 10L
    }
}
