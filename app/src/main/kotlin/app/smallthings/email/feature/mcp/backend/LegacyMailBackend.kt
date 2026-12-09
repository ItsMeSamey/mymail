package app.smallthings.email.feature.mcp.backend

import app.smallthings.email.backend.api.folder.RegularFolderCreation
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_MESSAGE_READ_RECEIPT
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTED_TEXT_SHOWN
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTE_PREFIX
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_REPLY_AFTER_QUOTE
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_STRIP_SIGNATURE
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.search.configuredFolderId
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mail.message.list.deletesImmediatelyFrom
import app.smallthings.email.legacy.search.configuredFolderId
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Uses the same store, composer and command queue as the app. No remote contents are fetched implicitly. */
class LegacyMailBackend(
    private val accountManager: LegacyAccountManager,
    private val stores: MessageStoreManager,
    private val localStores: LocalStoreProvider,
    private val controller: MessagingController,
    private val codec: MailMimeCodec,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val folderCreators: RemoteFolderCreator.Factory? = null,
) : MailBackend {
    override suspend fun listAccounts(access: MailAccess): List<MailAccount> = io {
        accountManager.findAll().filter { it.id.toString() in access.accountIds && it.isFinishedSetup }.map { account ->
            MailAccount(
                account.id.toString(), account.name ?: account.email, account.email,
                account.identities.mapIndexedNotNull { index, identity ->
                    identity.email?.let { MailIdentity(index, MailAddress(it, identity.name)) }
                },
            )
        }
    }

    override suspend fun describeTarget(access: MailAccess, key: MailKey): MailTarget = io {
        val account = account(access, key.accountId)
        localStores.getInstance(account.id).database.execute(true) {
            val resolved = resolve(account, key)
            val folderName = stores.getMessageStore(account.id).getFolder(key.folderId) { it.name }
                ?: fail("folder_unavailable")
            MailTarget(account.name ?: account.email, folderName, resolved.summary.subject)
        }
    }

    override suspend fun folderSettings(access: MailAccess, accountId: String, folderId: Long) = io {
        val account = account(access, accountId)
        val row = stores.getMessageStore(account.id).folderSettingSnapshot(folderId) ?: fail("folder_unavailable")
        row.copy(revision = folderSettingVersion(accountId, folderId, row.revision))
    }

    override suspend fun listFolders(access: MailAccess, accountId: String): List<MailFolder> = io {
        val account = account(access, accountId)
        val store = stores.getMessageStore(account.id)
        val configuredRoles = FolderRole.entries.mapNotNull { role ->
            account.configuredFolderId(role)?.let { folderId -> folderId to role.name.lowercase(Locale.ROOT) }
        }.groupBy({ it.first }, { it.second })
        store.getFolders(excludeLocalOnly = false) { folder ->
            MailFolder(
                folder.id, folder.name, folder.type.name, store.getUnreadMessageCount(folder.id),
                configuredRoles[folder.id].orEmpty(), folder.isLocalOnly,
                canDeleteImmediately = folder.type != FolderType.OUTBOX && account.deletesImmediatelyFrom(folder.id),
            )
        }
    }

    override suspend fun search(access: MailAccess, accountId: String, query: MailQuery): MailPage = io {
        val account = account(access, accountId)
        query.text?.let(MailTextPages::requireUnicode)
        if (query.limit !in 1..50 || query.beforeId?.let { it <= 0 } == true ||
            query.text?.toByteArray(Charsets.UTF_8)?.size?.let { it > 512 } == true
        ) fail("invalid_query")
        val store = stores.getMessageStore(account.id)
        val conditions = mutableListOf("1 = 1")
        val arguments = mutableListOf<String>()
        query.folderId?.let {
            requireFolder(store, it)
            conditions += "messages.folder_id = ?"
            arguments += it.toString()
        }
        query.beforeId?.let {
            conditions += "messages.id < ?"
            arguments += it.toString()
        }
        query.text?.takeIf { it.isNotEmpty() }?.let { text ->
            val escaped = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            conditions += "(subject LIKE ? ESCAPE '\\' OR sender_list LIKE ? ESCAPE '\\' OR " +
                "to_list LIKE ? ESCAPE '\\' OR preview LIKE ? ESCAPE '\\')"
            repeat(4) { arguments += escaped }
        }
        val result = store.getMessages(
            conditions.joinToString(" AND "), arguments.toTypedArray(),
            "messages.id DESC LIMIT ${query.limit + 1}",
        ) { row -> summary(accountId, row) }
        val visible = result.take(query.limit)
        MailPage(visible, if (result.size > query.limit) visible.last().databaseId else null)
    }

    override suspend fun read(access: MailAccess, key: MailKey, offset: Int, limit: Int): MailContent = io {
        validatePage(offset, limit)
        val account = account(access, key.accountId)
        localStores.getInstance(account.id).database.execute(true) {
            val resolved = resolve(account, key)
            val metadata = resolved.summary
            val message = controller.loadMessage(account.id, key.folderId, resolved.uid)
            if (message.databaseId != key.messageId) fail("message_changed")
            val complete = fullyDownloaded(message)
            val version = revision(key, message)
            val (format, body) = codec.readBody(message, cachedPartsOnly = !complete)
            val page = MailTextPages.page(body, offset, limit)
            val attachments = codec.attachments(message).toList()
            MailContent(
                metadata, addresses(message.getRecipients(Message.RecipientType.CC)),
                addresses(message.getRecipients(Message.RecipientType.BCC)), page.text, format,
                offset, page.nextOffset, complete, version,
                attachments,
                if (access.bindReadSnapshot) readRevision(access, account, key, message, metadata, attachments) else null,
                remoteDownloadTarget(account, key, message, complete, version)?.readVersion,
            )
        }
    }

    override suspend fun readDraft(access: MailAccess, key: MailKey, offset: Int, limit: Int): MailDraftContent = io {
        validatePage(offset, limit)
        val account = account(access, key.accountId)
        requireDraftKey(account, key)
        val (draft, version, readRevision) = localStores.getInstance(account.id).database.execute(true) {
            val resolved = resolve(account, key)
            val message = controller.loadMessage(account.id, key.folderId, resolved.uid)
            if (message.databaseId != key.messageId) fail("draft_changed")
            requireCompleteDraft(message)
            val decoded = codec.readDraft(account, message)
            Triple(decoded, revision(key, message),
                if (access.bindReadSnapshot) readRevision(access, account, key, message, resolved.summary, decoded.attachments) else null)
        }
        val page = MailTextPages.page(draft.body, offset, limit)
        MailDraftContent(
            key, version, draft.identityIndex, draft.subject, draft.to, draft.cc, draft.bcc,
            page.text, draft.format, offset, page.nextOffset,
            draft.attachments, readRevision,
        )
    }

    override suspend fun readAttachment(
        access: MailAccess, key: MailKey, version: String, index: Int, offset: Int, limit: Int,
    ): MailAttachmentPage = io {
        if (!version.matches(VERSION) || index !in 0..MailAttachmentLimits.MAX_INDEX ||
            offset !in 0..MailAttachmentLimits.MAX_READ_BYTES || limit !in 1..MailAttachmentLimits.MAX_CHUNK_BYTES
        ) fail("invalid_attachment_reference")
        val context = currentCoroutineContext()
        val account = account(access, key.accountId)
        localStores.getInstance(account.id).database.execute(true) {
            val resolved = resolve(account, key)
            val message = controller.loadMessage(account.id, key.folderId, resolved.uid)
            if (message.databaseId != key.messageId || revision(key, message) != version) fail("message_changed")
            val page = codec.attachmentBytes(message, index, offset, limit, AttachmentSnapshotLocator(key, version, index)) {
                context.ensureActive()
            }
            MailAttachmentPage(
                key, version, index, page.attachment, offset, page.nextOffset, page.bytes, resolved.summary.subject,
                if (access.bindReadSnapshot) readRevision(access, account, key, message, resolved.summary,
                    listOf(page.attachment)) else null,
            )
        }
    }

    override suspend fun prepare(access: MailAccess, mutation: MailMutation): PreparedMailOperation = io {
        val account = account(access, mutation.accountId)
        val configurationVersion = codec.configurationVersion(account)
        val accountVersion = accountVersion(account, configurationVersion)
        validateMutation(access, account, mutation)
        val key = sourceKey(mutation)
        val buildPayload = mutation is MailMutation.CreateFromMessage || mutation is MailMutation.SaveDraft ||
            mutation is MailMutation.SendDraft || mutation is MailMutation.EditDraftAttachment
        val source = key?.let {
            capture(account, it, requireComplete = buildPayload, includePayload = buildPayload,
                bindUid = mutation is MailMutation.CreateFromMessage)
        }
        val expected = when (mutation) {
            is MailMutation.CreateFromMessage -> mutation.expectedVersion
            is MailMutation.SaveDraft -> mutation.expectedVersion
            is MailMutation.SendDraft -> mutation.expectedVersion
            is MailMutation.EditDraftAttachment -> mutation.expectedVersion
            else -> null
        }
        if (key != null && buildPayload && expected != source?.version) {
            fail(if (mutation is MailMutation.CreateFromMessage) "message_changed" else "draft_changed")
        }
        val attachmentEdit = (mutation as? MailMutation.EditDraftAttachment)?.let {
            val draft = requireNotNull(source).message as? MimeMessage ?: fail("invalid_preparation")
            codec.editDraftAttachment(account, draft, it.edit)
        }
        val payload = when (mutation) {
            is MailMutation.CreateFromMessage -> codec.buildFromMessage(
                account, mutation, requireNotNull(source).message, configurationVersion,
            )
            is MailMutation.SaveDraft -> codec.buildDraft(account, mutation, source?.message, configurationVersion)
            is MailMutation.SendDraft -> codec.buildSendDraft(account, requireNotNull(source).message, configurationVersion)
            is MailMutation.EditDraftAttachment -> requireNotNull(attachmentEdit).payload
            else -> null
        }
        // The native MIME builder can suspend while account settings are saved.
        requireAccountVersion(account(access, mutation.accountId), accountVersion)
        val inspection = payload?.let(codec::inspect)
        val preview = inspection?.preview
        val destination = destination(account, mutation)
        val targetVersion = targetVersion(account, mutation)
        val summary = MailOperationSummary(
            actionName(mutation), mutation.accountId, preview?.subject ?: source?.message?.subject,
            (preview?.to.orEmpty() + preview?.cc.orEmpty() + preview?.bcc.orEmpty()).toList(),
            key, destination, preview?.from, preview?.to.orEmpty().toList(), preview?.cc.orEmpty().toList(),
            preview?.bcc.orEmpty().toList(), preview?.body, preview?.attachments.orEmpty().toList(),
            attachmentEdit?.changedAttachment,
        )
        val operationFingerprint = digest(
            actionName(mutation), mutation.accountId, canonical(mutation), accountVersion,
            source?.version, source?.digest, inspection?.semanticDigest,
        )
        val fingerprint = if (targetVersion == null) operationFingerprint else digest(operationFingerprint, targetVersion)
        PreparedMailOperation(
            mutation, fingerprint, summary, source?.version, source?.digest, accountVersion, payload, targetVersion,
        )
    }

    override suspend fun execute(
        access: MailAccess,
        prepared: PreparedMailOperation,
        commitGate: MailCommitGate,
    ): MailMutationReceipt = io {
        val mutation = prepared.mutation
        val initialAccount = account(access, mutation.accountId)
        if (mutation is MailMutation.SetFolderSetting) {
            requireAccountVersion(initialAccount, prepared.accountVersion)
            val write = stores.getMessageStore(initialAccount.id).setFolderSettingIfCurrent(
                mutation.folderId, requireNotNull(prepared.targetVersion), mutation.setting, mutation.value,
            ) {
                requireAccountVersion(account(access, mutation.accountId), prepared.accountVersion)
                commitGate.commit(prepared.fingerprint) { MailMutationReceipt("admitted") }
            } ?: fail("folder_settings_changed")
            return@io MailMutationReceipt(if (write.changed) "saved" else "unchanged",
                version = folderSettingVersion(mutation.accountId, mutation.folderId, write.snapshot.revision))
        }
        if (mutation is MailMutation.CreateFolder) {
            return@io createFolder(access, prepared, mutation, commitGate)
        }
        if (mutation is MailMutation.DownloadComplete) {
            return@io controller.runLocalMessageTransaction(initialAccount.id) {
                val current = account(access, mutation.accountId)
                val target = currentDownloadTarget(current, mutation, prepared)
                commitGate.commit(prepared.fingerprint) {
                    requireAccountVersion(account(access, mutation.accountId), prepared.accountVersion)
                    if (target.complete) {
                        MailMutationReceipt("already_complete", mutation.key, prepared.sourceVersion)
                    } else {
                        controller.enqueueBoundMessageDownload(
                            current.id, mutation.key.folderId, mutation.key.messageId, target.root, requireNotNull(target.generation), target.folder, target.uid, target.epoch,
                        ) {
                            localStores.getInstance(current.id).database.execute(false) {
                                val live = account(access, mutation.accountId)
                                currentDownloadTarget(live, mutation, prepared) == target
                            }
                        }
                        MailMutationReceipt("accepted", mutation.key)
                    }
                }
            }
        }
        if (mutation is MailMutation.SearchRemote && mutation.includeMatches) {
            return@io searchRemoteMatches(access, prepared, mutation, commitGate)
        }
        if (mutation is MailMutation.ControllerRequest) {
            return@io controller.runLocalMessageTransaction(initialAccount.id) {
                val validated = accountForCommit(access, prepared)
                commitGate.commit(prepared.fingerprint) {
                    val current = account(access, mutation.accountId)
                    requireAccountVersion(current, prepared.accountVersion)
                    if (mutation is MailMutation.SearchRemote &&
                        (current.isRemoteSearchFullText != validated.isRemoteSearchFullText ||
                            current.remoteSearchNumResults != validated.remoteSearchNumResults)
                    ) fail("configuration_changed")
                    when (mutation) {
                        is MailMutation.DownloadComplete -> fail("invalid_action")
                        is MailMutation.SyncAccount -> controller.synchronizeAccountInbound(current)
                        is MailMutation.RefreshFolders -> controller.refreshFolderList(current.id)
                        is MailMutation.SyncFolder -> controller.synchronizeMailbox(current.id, mutation.folderId, true, null)
                        is MailMutation.SearchRemote -> {
                            controller.searchRemoteMessages(current.id, mutation.folderId, mutation.query, null, null, null)
                        }
                    }
                    MailMutationReceipt("accepted")
                }
            }
        }
        val parsed = prepared.payloadCopy()?.let(codec::parse)
        val receipt = controller.runLocalMessageTransaction(initialAccount.id) {
            val current = accountForCommit(access, prepared)
            val key = sourceKey(mutation)
            val source = key?.let { loadCurrent(current, it, prepared.sourceDigest != null) }
            if (key != null && source != null) {
                if (revision(key, source) != prepared.sourceVersion) fail("message_changed")
                prepared.sourceDigest?.let { expected ->
                    requireCompleteDraft(source)
                    val contentDigest = sha256(codec.snapshot(source))
                    if (mutation is MailMutation.CreateFromMessage) {
                        if (digest(source.uid, contentDigest) != expected) fail("message_changed")
                    } else if (contentDigest != expected) fail("draft_changed")
                }
            }
            commitGate.commit(prepared.fingerprint) {
                // Admission may wait; re-read settings inside the gate immediately before local writes.
                val commitAccount = accountForCommit(access, prepared)
                when (mutation) {
                    is MailMutation.CreateFromMessage, is MailMutation.SaveDraft, is MailMutation.EditDraftAttachment -> {
                        val message = parsed ?: fail("invalid_preparation")
                        // Draft flags are store metadata and are not serialized in MIME bytes.
                        message.setFlag(Flag.DRAFT, true)
                        val existingId = if (mutation is MailMutation.CreateFromMessage) null else source?.databaseId
                        val id = controller.saveDraft(commitAccount.id, message, existingId, message.subject)
                            ?: fail("draft_save_failed") // Throw so all partial local writes roll back.
                        val resultKey = MailKey(commitAccount.id.toString(), requireNotNull(commitAccount.draftsFolderId), id)
                        val resultMessage = loadCurrent(commitAccount, resultKey, body = false)
                        MailMutationReceipt("saved", resultKey, revision(resultKey, resultMessage))
                    }
                    is MailMutation.SendDraft -> {
                        val message = parsed ?: fail("invalid_preparation")
                        val id = controller.queueMessageForSending(commitAccount.id, message, message.subject)
                        // Keep the original draft. A later editor revision must never be deleted by this operation.
                        MailMutationReceipt("queued", outboxMessageId = id)
                    }
                    is MailMutation.SetFlag -> {
                        val message = source ?: fail("message_not_found")
                        val result = controller.trackPendingCommandEnqueue(commitAccount.id) {
                            controller.setFlag(
                                commitAccount.id, mutation.key.folderId, listOf(message),
                                if (mutation.flag == MailFlag.READ) Flag.SEEN else Flag.FLAGGED, mutation.value,
                            )
                        }
                        MailMutationReceipt(if (result.queued) "queued" else "saved", mutation.key, revision(mutation.key, message))
                    }
                    else -> {
                        val message = source ?: fail("message_not_found")
                        val sourceFolder = requireNotNull(key).folderId
                        val target = destination(commitAccount, mutation)
                        if (target == sourceFolder && mutation !is MailMutation.PermanentDelete) {
                            MailMutationReceipt("unchanged", key, revision(key, message))
                        } else {
                            val action = when (mutation) {
                                is MailMutation.Move -> MessagingController.LocalMessageAction.MOVE
                                is MailMutation.Copy -> MessagingController.LocalMessageAction.COPY
                                is MailMutation.Spam -> MessagingController.LocalMessageAction.SPAM
                                is MailMutation.Archive -> MessagingController.LocalMessageAction.ARCHIVE
                                is MailMutation.Trash -> MessagingController.LocalMessageAction.TRASH
                                is MailMutation.PermanentDelete -> MessagingController.LocalMessageAction.PERMANENT_DELETE
                                else -> fail("invalid_action")
                            }
                            val result = controller.trackPendingCommandEnqueue(commitAccount.id) {
                                controller.applyLocalMessageAction(commitAccount.id, sourceFolder, message.uid, action, target)
                            }
                            if (mutation is MailMutation.PermanentDelete) {
                                MailMutationReceipt(if (result.queued) "queued" else "deleted")
                            } else {
                                val resultKey = MailKey(key.accountId, requireNotNull(target), requireNotNull(result.value))
                                val resultMessage = loadCurrent(commitAccount, resultKey, body = false)
                                MailMutationReceipt(if (result.queued) "queued" else "saved", resultKey, revision(resultKey, resultMessage))
                            }
                        }
                    }
                }
            }
        }
        // The SQLite commit has completed before remote delivery is admitted to the normal queue.
        if (mutation is MailMutation.SendDraft) {
            runCatching { controller.sendPendingMessages(initialAccount.id, null) }
        } else if (mutation is MailMutation.SetFlag && mutation.flag == MailFlag.READ && mutation.value) {
            runCatching {
                val resolved = resolve(initialAccount, mutation.key)
                controller.cancelNotificationForMessage(
                    initialAccount.id,
                    app.smallthings.email.compat.legacy.message.controller.MessageReference(
                        initialAccount.id, mutation.key.folderId, resolved.uid,
                    ),
                )
            }
        }
        receipt
    }

    private fun searchRemoteMatches(
        access: MailAccess, prepared: PreparedMailOperation, mutation: MailMutation.SearchRemote, gate: MailCommitGate,
    ): MailMutationReceipt {
        val account = account(access, mutation.accountId)
        val store = stores.getMessageStore(account.id)
        val database = localStores.getInstance(account.id).database
        val provider = controller.getBackend(account.id)
        val (folderServerId, fullText) = database.execute(true) {
            val current = accountForCommit(access, prepared)
            val serverId = store.getFolder(mutation.folderId) { it.serverId } ?: fail("folder_unavailable")
            if (controller.getBackend(account.id) !== provider) fail("configuration_changed")
            gate.commit(prepared.fingerprint) { MailMutationReceipt("admitted") }
            serverId to current.isRemoteSearchFullText
        }

        // No policy or SQLite lock is held during the provider call.
        val result = try {
            provider.searchWithGeneration(folderServerId, mutation.query, fullText)
        } catch (_: MessagingException) {
            return MailMutationReceipt("search_failed")
        }
        val distinct = result.serverIds.distinct()
        val slice = distinct.take(50)
        val (failureCode, resolved) = database.execute(true) {
            // A completed read-only search can report a known target change without disclosing stale IDs.
            try {
                accountForCommit(access, prepared)
            } catch (failure: MailBackendException) {
                if (failure.code in setOf("account_unavailable", "folder_changed", "folder_unavailable",
                        "configuration_changed", "not_a_remote_folder", "remote_search_not_supported")) {
                    return@execute failure.code to emptyList<Long>()
                }
                throw failure
            }
            if (controller.getBackend(account.id) !== provider) {
                return@execute "configuration_changed" to emptyList<Long>()
            }
            val generation = store.getFolderExtraNumber(mutation.folderId, app.smallthings.email.legacy.backend.api.IMAP_UID_VALIDITY)
            if (slice.isEmpty() || generation == null || generation <= 0 || generation != result.uidValidity) {
                return@execute null to emptyList<Long>()
            }
            val placeholders = slice.joinToString(",") { "?" }
            val matches = store.getMessages(
                "messages.folder_id = ? AND messages.uid IN ($placeholders)",
                (listOf(mutation.folderId.toString()) + slice).toTypedArray(), "messages.id",
            ) { row -> row.messageServerId to row.id }.groupBy({ it.first }, { it.second })
            null to slice.mapNotNull { matches[it]?.singleOrNull() }
        }
        if (failureCode != null) return MailMutationReceipt(failureCode)
        val matches = MailSearchMatches(
            mutation.accountId, mutation.folderId, resolved, distinct.size, slice.size - resolved.size,
            truncated = distinct.size > slice.size,
        )
        return MailMutationReceipt(if (matches.unresolvedInSlice == 0) "searched" else "partial", matches = matches)
    }

    private suspend fun createFolder(
        access: MailAccess, prepared: PreparedMailOperation, mutation: MailMutation.CreateFolder, commitGate: MailCommitGate,
    ): MailMutationReceipt {
        val initialAccount = accountForCommit(access, prepared)
        val creator = folderCreators?.create(initialAccount.id) ?: fail("folder_create_not_supported")
        fun validateTarget() {
            val current = account(access, mutation.accountId)
            requireAccountVersion(current, prepared.accountVersion)
            if (targetVersion(current, mutation) != prepared.targetVersion) fail("folder_changed")
        }

        var admitted = false
        val outcome = creator.createRegular(FolderServerId(mutation.name)) {
            // All connection and mailbox lookups precede this callback. The provider
            // cannot send CREATE until the durable gate returns, and no network work
            // runs while the policy lock is held.
            validateTarget()
            commitGate.commit(prepared.fingerprint) {
                validateTarget()
                admitted = true
                MailMutationReceipt("admitted")
            }
        }
        return when (outcome) {
            RegularFolderCreation.UNSUPPORTED -> fail("folder_create_not_supported")
            RegularFolderCreation.ALREADY_EXISTS -> {
                validateTarget()
                commitGate.commit(prepared.fingerprint) {
                    validateTarget()
                    MailMutationReceipt("already_exists")
                }
            }
            RegularFolderCreation.CREATED, RegularFolderCreation.REJECTED -> {
                if (!admitted) fail("invalid_preparation")
                MailMutationReceipt(if (outcome == RegularFolderCreation.CREATED) "created" else "rejected")
            }
        }
    }

    private data class Resolved(val summary: MailSummary, val uid: String)
    private data class Captured(val message: Message, val version: String, val digest: String?)
    private data class Folder(val id: Long, val type: FolderType, val localOnly: Boolean)

    private fun account(access: MailAccess, id: String): LegacyAccount {
        if (id !in access.accountIds) fail("account_not_allowed")
        return accountManager.findAll().firstOrNull { it.id.toString() == id && it.isFinishedSetup }
            ?: fail("account_unavailable")
    }

    private fun accountForCommit(access: MailAccess, prepared: PreparedMailOperation): LegacyAccount {
        val current = account(access, prepared.mutation.accountId)
        validateMutation(access, current, prepared.mutation)
        requireAccountVersion(current, prepared.accountVersion)
        if (targetVersion(current, prepared.mutation) != prepared.targetVersion) fail("folder_changed")
        return current
    }

    private fun requireAccountVersion(account: LegacyAccount, expectedVersion: String) {
        if (accountVersion(account, codec.configurationVersion(account)) != expectedVersion) {
            fail("configuration_changed")
        }
    }

    private fun resolve(account: LegacyAccount, key: MailKey): Resolved {
        if (key.accountId != account.id.toString() || key.folderId <= 0 || key.messageId <= 0) {
            fail("invalid_message_reference")
        }
        val store = stores.getMessageStore(account.id)
        requireFolder(store, key.folderId)
        return store.getMessages(
            "messages.id = ? AND messages.folder_id = ?",
            arrayOf(key.messageId.toString(), key.folderId.toString()), "messages.id LIMIT 2",
        ) { row -> Resolved(summary(key.accountId, row), row.messageServerId) }.singleOrNull()
            ?: fail("message_not_found")
    }

    private fun loadCurrent(account: LegacyAccount, key: MailKey, body: Boolean): LocalMessage {
        val resolved = resolve(account, key)
        val message = if (body) controller.loadMessage(account.id, key.folderId, resolved.uid)
            else controller.loadMessageMetadata(account.id, key.folderId, resolved.uid)
        if (message.databaseId != key.messageId) fail("message_changed")
        return message
    }

    private fun capture(
        account: LegacyAccount,
        key: MailKey,
        requireComplete: Boolean,
        includePayload: Boolean = true,
        bindUid: Boolean = false,
    ): Captured = localStores.getInstance(account.id).database.execute(true) {
        val message = loadCurrent(account, key, includePayload)
        if (requireComplete) requireCompleteDraft(message)
        val version = revision(key, message)
        if (!includePayload) {
            Captured(message, version, null)
        } else {
            val bytes = codec.snapshot(message)
            val snapshot = codec.parse(bytes)
            snapshot.uid = message.uid
            message.flags.forEach { snapshot.setFlag(it, true) }
            Captured(snapshot, version, if (bindUid) digest(message.uid, sha256(bytes)) else sha256(bytes))
        }
    }

    private fun summary(accountId: String, row: MessageDetailsAccessor) = MailSummary(
        MailKey(accountId, row.folderId, row.id), row.id, row.subject.orEmpty(),
        row.fromAddresses.map(::address), row.toAddresses.map(::address), row.messageDate,
        row.isRead, row.isStarred, row.hasAttachments,
    )

    private fun requireFolder(store: MessageStore, id: Long): Folder {
        if (id <= 0) fail("invalid_folder")
        return store.getFolder(id) { Folder(it.id, it.type, it.isLocalOnly) } ?: fail("folder_unavailable")
    }

    private fun requireDraftKey(account: LegacyAccount, key: MailKey) {
        if (key.accountId != account.id.toString() || key.folderId != account.draftsFolderId) {
            fail("not_a_draft")
        }
        val type = requireFolder(stores.getMessageStore(account.id), key.folderId).type
        if (type == FolderType.OUTBOX || type == FolderType.TRASH) fail("not_a_draft")
    }

    private fun fullyDownloaded(message: Message) =
        message.isSet(Flag.X_DOWNLOADED_FULL) && !MessageExtractor.hasMissingParts(message)

    private fun requireCompleteDraft(message: Message) {
        if (!fullyDownloaded(message)) fail("draft_not_fully_downloaded")
    }

    private fun validatePage(offset: Int, limit: Int) {
        if (offset < 0 || limit !in 1..8192) fail("invalid_page")
    }

    private fun validateMutation(access: MailAccess, account: LegacyAccount, mutation: MailMutation) {
        val store = stores.getMessageStore(account.id)
        val key = sourceKey(mutation)
        key?.let {
            if (it.accountId != account.id.toString()) fail("invalid_message_reference")
            val folder = requireFolder(store, it.folderId)
            if (folder.type == FolderType.OUTBOX) fail("outbox_action_requires_app")
            if ((mutation is MailMutation.Move || mutation is MailMutation.Archive ||
                    mutation is MailMutation.Copy || mutation is MailMutation.Spam) &&
                (folder.type == FolderType.DRAFTS || it.folderId == account.draftsFolderId) && !access.mayTransferDrafts
            ) fail("use_draft_action")
        }
        when (mutation) {
            is MailMutation.Move, is MailMutation.Copy -> {
                val target = requireFolder(store, requireNotNull(destination(account, mutation)))
                if (target.type == FolderType.OUTBOX) fail("outbox_action_requires_app")
                val drafts = target.type == FolderType.DRAFTS || target.id == account.draftsFolderId
                val trash = target.type == FolderType.TRASH || target.id == account.trashFolderId
                if (mutation is MailMutation.Move) {
                    mutation.destinationRole?.let { role ->
                        if (drafts && role != FolderRole.DRAFTS || trash && role != FolderRole.TRASH) fail("folder_role_conflict")
                    }
                    if (trash && !access.mayMoveToTrash) fail("use_specific_folder_action")
                    if (!controller.isMoveCapable(account.id)) fail("move_not_supported")
                } else if (!controller.isCopyCapable(account.id)) fail("copy_not_supported")
                if (drafts && !access.mayTransferDrafts) fail("use_draft_action")
            }
            is MailMutation.Spam -> {
                val id = account.spamFolderId ?: fail("spam_unavailable")
                val target = requireFolder(store, id)
                if (target.type in setOf(FolderType.OUTBOX, FolderType.DRAFTS, FolderType.TRASH) ||
                    id in listOfNotNull(account.draftsFolderId, account.trashFolderId)
                ) fail("spam_folder_invalid")
                if (!controller.isMoveCapable(account.id)) fail("move_not_supported")
            }
            is MailMutation.SetFolderSetting -> {
                if (!mutation.expectedVersion.matches(VERSION) || mutation.folderId <= 0) fail("invalid_folder_setting")
            }
            is MailMutation.CreateFolder -> {
                if (folderCreators == null || account.incomingServerSettings.type != Protocols.IMAP) fail("folder_create_not_supported")
                singleLine(mutation.name, 255)
                if (mutation.name.isBlank() || mutation.name.toByteArray(Charsets.UTF_8).size > 255 ||
                    (account.folderPathDelimiter.isNotEmpty() && account.folderPathDelimiter in mutation.name)
                ) fail("invalid_folder_name")
            }
            is MailMutation.DownloadComplete -> {
                if (!mutation.downloadVersion.matches(VERSION)) fail("invalid_message_version")
            }
            is MailMutation.SyncAccount, is MailMutation.RefreshFolders, is MailMutation.SyncFolder -> Unit
            is MailMutation.SearchRemote -> {
                singleLine(mutation.query, 512)
                if (mutation.query.isBlank()) fail("invalid_query")
                if (!controller.isPushCapable(account.id)) fail("remote_search_not_supported")
            }
            is MailMutation.Archive -> {
                val id = account.archiveFolderId ?: fail("archive_unavailable")
                val folder = requireFolder(store, id)
                if (folder.type in setOf(FolderType.OUTBOX, FolderType.TRASH, FolderType.DRAFTS) ||
                    id == account.trashFolderId || id == account.draftsFolderId
                ) fail("archive_folder_invalid")
                if (!controller.isMoveCapable(account.id)) fail("move_not_supported")
            }
            is MailMutation.Trash -> {
                val id = account.trashFolderId ?: fail("trash_unavailable")
                if (requiresRemoteTrashMove(account, mutation) && !controller.isMoveCapable(account.id)) fail("move_not_supported")
                val folder = requireFolder(store, id)
                if (folder.type == FolderType.OUTBOX || folder.type == FolderType.DRAFTS || id == account.draftsFolderId) {
                    fail("trash_folder_invalid")
                }
            }
            is MailMutation.PermanentDelete -> {
                if (!account.deletesImmediatelyFrom(mutation.key.folderId)) fail("permanent_delete_not_available")
            }
            is MailMutation.CreateFromMessage -> {
                requirePlainComposer(account)
                val id = account.draftsFolderId ?: fail("drafts_unavailable")
                if (requireFolder(store, id).type in setOf(FolderType.OUTBOX, FolderType.TRASH)) fail("draft_folder_invalid")
                if (!mutation.expectedVersion.matches(VERSION)) fail("invalid_message_version")
                MailTextPages.requireUnicode(mutation.body)
                if (mutation.body.toByteArray(Charsets.UTF_8).size > 8192) fail("draft_chunk_too_large")
            }
            is MailMutation.SaveDraft -> {
                requirePlainComposer(account)
                val id = account.draftsFolderId ?: fail("drafts_unavailable")
                val type = requireFolder(store, id).type
                if (type == FolderType.OUTBOX || type == FolderType.TRASH) fail("draft_folder_invalid")
                mutation.existing?.let { requireDraftKey(account, it) }
                if (mutation.existing == null && mutation.expectedVersion != null) fail("invalid_draft_version")
                if (mutation.existing != null && mutation.expectedVersion?.matches(VERSION) != true) fail("invalid_draft_version")
                if (mutation.identityIndex !in account.identities.indices) fail("identity_unavailable")
                MailTextPages.requireUnicode(mutation.body)
                if (mutation.body.toByteArray(Charsets.UTF_8).size > 8192) fail("draft_chunk_too_large")
                singleLine(mutation.subject, 2048)
                val addresses = mutation.to + mutation.cc + mutation.bcc
                if (addresses.size > 100) fail("too_many_recipients")
                addresses.forEach { value ->
                    singleLine(value.email, 512)
                    value.name?.let { singleLine(it, 256) }
                }
            }
            is MailMutation.EditDraftAttachment -> {
                requirePlainComposer(account)
                requireDraftKey(account, mutation.key)
                if (!mutation.expectedVersion.matches(VERSION)) fail("invalid_draft_version")
                val edit = mutation.edit
                if (edit is MailAttachmentEdit.Remove && edit.index !in 0..MailAttachmentLimits.MAX_INDEX) {
                    fail("invalid_attachment_reference")
                }
            }
            is MailMutation.SendDraft -> {
                requirePlainComposer(account)
                requireDraftKey(account, mutation.key)
                if (!mutation.expectedVersion.matches(VERSION)) fail("invalid_draft_version")
            }
            is MailMutation.SetFlag -> Unit
        }
    }

    private data class DownloadTarget(val folder: String, val uid: String, val epoch: Long?, val root: Long, val generation: String?, val complete: Boolean, val readVersion: String)

    private fun DownloadTarget.fingerprint() = digest(folder, uid, epoch?.toString(), root.toString(), generation, complete.toString(), readVersion)

    private fun currentDownloadTarget(
        account: LegacyAccount, mutation: MailMutation.DownloadComplete, prepared: PreparedMailOperation,
    ): DownloadTarget {
        requireAccountVersion(account, prepared.accountVersion)
        val target = downloadTarget(account, mutation)
        if (target.fingerprint() != prepared.targetVersion) fail("download_target_changed")
        return target
    }

    private fun downloadTarget(account: LegacyAccount, mutation: MailMutation.DownloadComplete, createGeneration: Boolean = false): DownloadTarget {
        val key = mutation.key
        val message = loadCurrent(account, key, body = true)
        val remote = remoteDownloadTarget(account, key, message, fullyDownloaded(message), revision(key, message))
            ?: fail("download_unavailable")
        if (remote.readVersion != mutation.downloadVersion) fail("download_target_changed")
        if (remote.complete) return remote
        val generation = controller.messageSourceGeneration(account.id, key.folderId, message, createGeneration)
            ?: fail("download_target_changed")
        return remote.copy(generation = generation)
    }

    /** The transport token can be disclosed by a local read without creating a row generation or fetching mail. */
    private fun remoteDownloadTarget(
        account: LegacyAccount, key: MailKey, message: LocalMessage, complete: Boolean, version: String,
    ): DownloadTarget? {
        if (message.isSet(Flag.DELETED) || !controller.isRemoteDownloadUid(message.uid)) return null
        val store = stores.getMessageStore(account.id)
        val folder = store.getFolder(key.folderId) {
            if (it.isLocalOnly) null else it.serverId?.takeIf(String::isNotBlank)
        } ?: return null
        val incoming = account.incomingServerSettings
        val epoch = when (incoming.type) {
            Protocols.IMAP -> store.getFolderExtraNumber(key.folderId, app.smallthings.email.legacy.backend.api.IMAP_UID_VALIDITY)
                ?: if (complete) null else return null
            Protocols.POP3 -> null
            else -> return null
        }
        val downloadVersion = digest(
            "download", version, incoming.type, incoming.host, incoming.port.toString(), incoming.username,
            incoming.extra["pathPrefix"], incoming.extra["autoDetectNamespace"], folder, message.uid,
            epoch?.toString(), complete.toString(),
        )
        return DownloadTarget(folder, message.uid, epoch, message.messagePartId, null, complete, downloadVersion)
    }

    private fun folderSettingVersion(accountId: String, folderId: Long, revision: String) =
        digest("folder-settings-v1", accountId, folderId.toString(), revision)

    private fun requiresRemoteTrashMove(account: LegacyAccount, mutation: MailMutation.Trash): Boolean {
        val source = mutation.key.folderId
        if (source == account.trashFolderId) return false
        val folder = requireFolder(stores.getMessageStore(account.id), source)
        return controller.requiresRemoteTrashMove(account, source, folder.type, folder.localOnly, resolve(account, mutation.key).uid)
    }

    private fun targetVersion(account: LegacyAccount, mutation: MailMutation): String? {
        if (mutation is MailMutation.PermanentDelete) {
            val key = mutation.key
            val uid = resolve(account, key).uid
            return stores.getMessageStore(account.id).getFolder(key.folderId) { folder ->
                digest("immediate-delete", folder.id.toString(), folder.serverId, folder.type.name, folder.isLocalOnly.toString(), uid)
            } ?: fail("folder_unavailable")
        }
        val ids = when (mutation) {
            is MailMutation.SetFolderSetting -> {
                val row = stores.getMessageStore(account.id).folderSettingSnapshot(mutation.folderId) ?: fail("folder_unavailable")
                if (folderSettingVersion(mutation.accountId, mutation.folderId, row.revision) != mutation.expectedVersion) {
                    fail("folder_settings_changed")
                }
                if (mutation.setting !in row.values) fail("unsupported_folder_setting")
                return row.revision
            }
            is MailMutation.DownloadComplete -> {
                return localStores.getInstance(account.id).database.execute(true) {
                    downloadTarget(account, mutation, createGeneration = true).fingerprint()
                }
            }
            is MailMutation.CreateFolder -> return digest(
                account.folderPathDelimiter, account.incomingServerSettings.extra["autoDetectNamespace"],
                account.incomingServerSettings.extra["pathPrefix"],
            )
            is MailMutation.Move -> listOf(mutation.key.folderId, requireNotNull(destination(account, mutation)))
            is MailMutation.Archive -> listOf(mutation.key.folderId, account.archiveFolderId ?: fail("archive_unavailable"))
            is MailMutation.Trash -> if (requiresRemoteTrashMove(account, mutation)) {
                listOf(mutation.key.folderId, account.trashFolderId ?: fail("trash_unavailable"))
            } else return null
            is MailMutation.Copy -> listOf(mutation.key.folderId, mutation.destinationFolderId)
            is MailMutation.Spam -> listOf(mutation.key.folderId, account.spamFolderId ?: fail("spam_unavailable"))
            is MailMutation.SyncFolder -> listOf(mutation.folderId)
            is MailMutation.SearchRemote -> listOf(mutation.folderId)
            else -> return null
        }
        val store = stores.getMessageStore(account.id)
        val folderVersions = ids.map { id ->
            store.getFolder(id) { folder ->
                if (folder.isLocalOnly || folder.serverId.isNullOrEmpty()) fail("not_a_remote_folder")
                digest(id.toString(), folder.serverId, folder.type.name)
            } ?: fail("folder_unavailable")
        }
        val key = sourceKey(mutation)
        if (key != null && key.folderId != ids.last()) {
            val source = resolve(account, key)
            val ref = MessageReference(account.id, key.folderId, source.uid)
            if (source.uid.isBlank() || !controller.isMoveCapable(ref)) fail("message_uid_pending")
            return digest(*folderVersions.toTypedArray(), source.uid)
        }
        return if (mutation is MailMutation.SearchRemote) {
            val version = digest(
                *folderVersions.toTypedArray(),
                account.isRemoteSearchFullText.toString(), account.remoteSearchNumResults.toString(),
            )
            if (mutation.includeMatches) {
                digest(version, account.folderPathDelimiter, account.incomingServerSettings.extra["autoDetectNamespace"],
                    account.incomingServerSettings.extra["pathPrefix"])
            } else version
        } else {
            digest(*folderVersions.toTypedArray())
        }
    }

    private fun requirePlainComposer(account: LegacyAccount) {
        if (!account.openPgpProvider.isNullOrBlank() || account.openPgpKey != 0L ||
            account.autocryptPreferEncryptMutual || account.isOpenPgpEncryptAllDrafts || account.isOpenPgpEncryptSubject
        ) fail("protected_message_requires_app")
    }

    private fun sourceKey(mutation: MailMutation): MailKey? = when (mutation) {
        is MailMutation.SetFlag -> mutation.key
        is MailMutation.Move -> mutation.key
        is MailMutation.Copy -> mutation.key
        is MailMutation.Spam -> mutation.key
        is MailMutation.DownloadComplete -> mutation.key
        is MailMutation.CreateFolder, is MailMutation.ControllerRequest, is MailMutation.SetFolderSetting -> null
        is MailMutation.Archive -> mutation.key
        is MailMutation.Trash -> mutation.key
        is MailMutation.PermanentDelete -> mutation.key
        is MailMutation.CreateFromMessage -> mutation.key
        is MailMutation.SaveDraft -> mutation.existing
        is MailMutation.SendDraft -> mutation.key
        is MailMutation.EditDraftAttachment -> mutation.key
    }

    private fun destination(account: LegacyAccount, mutation: MailMutation): Long? = when (mutation) {
        is MailMutation.Move -> mutation.destinationFolderId ?: mutation.destinationRole?.let { role ->
            account.configuredFolderId(role) ?: fail("folder_role_unavailable")
        }
        is MailMutation.Copy -> mutation.destinationFolderId
        is MailMutation.Spam -> account.spamFolderId
        is MailMutation.SetFolderSetting -> mutation.folderId
        is MailMutation.SyncFolder -> mutation.folderId
        is MailMutation.SearchRemote -> mutation.folderId
        is MailMutation.Archive -> account.archiveFolderId
        is MailMutation.Trash -> account.trashFolderId
        is MailMutation.SaveDraft, is MailMutation.CreateFromMessage, is MailMutation.EditDraftAttachment -> account.draftsFolderId
        else -> null
    }

    private fun actionName(mutation: MailMutation): String = when (mutation) {
        is MailMutation.SetFlag -> "set_flag"
        is MailMutation.Move -> "move"
        is MailMutation.Copy -> "copy"
        is MailMutation.Spam -> "spam"
        is MailMutation.SetFolderSetting -> "set_folder_setting"
        is MailMutation.CreateFolder -> "create_folder"
        is MailMutation.DownloadComplete -> "download_complete"
        is MailMutation.SyncAccount -> "sync_account"
        is MailMutation.RefreshFolders -> "refresh_folders"
        is MailMutation.SyncFolder -> "sync_folder"
        is MailMutation.SearchRemote -> "search_remote"
        is MailMutation.Archive -> "archive"
        is MailMutation.Trash -> "trash"
        is MailMutation.PermanentDelete -> "permanent_delete"
        is MailMutation.CreateFromMessage -> "create_from_message"
        is MailMutation.SaveDraft -> if (mutation.existing == null) "create_draft" else "update_draft"
        is MailMutation.SendDraft -> "send_draft"
        is MailMutation.EditDraftAttachment -> when (mutation.edit) {
            is MailAttachmentEdit.Add -> "add_draft_attachment"
            is MailAttachmentEdit.Remove -> "remove_draft_attachment"
        }
    }

    private fun canonical(mutation: MailMutation): String {
        val key = sourceKey(mutation)
        val common = arrayOf(key?.accountId, key?.folderId?.toString(), key?.messageId?.toString())
        return when (mutation) {
            is MailMutation.SetFlag -> digest(*common, mutation.flag.name, mutation.value.toString())
            is MailMutation.Move -> mutation.destinationRole?.let { digest(*common, "role", it.name) }
                ?: digest(*common, mutation.destinationFolderId.toString())
            is MailMutation.CreateFromMessage -> digest(*common, mutation.expectedVersion, mutation.mode.name, mutation.body)
            is MailMutation.Copy -> digest(*common, mutation.destinationFolderId.toString())
            is MailMutation.SetFolderSetting -> digest(mutation.folderId.toString(), mutation.expectedVersion, mutation.setting.key, mutation.value.toString())
            is MailMutation.CreateFolder -> digest(mutation.accountId, mutation.name)
            is MailMutation.DownloadComplete -> digest(*common, mutation.downloadVersion)
            is MailMutation.SyncFolder -> digest(mutation.folderId.toString())
            is MailMutation.SearchRemote -> if (mutation.includeMatches) {
            digest(mutation.folderId.toString(), mutation.query, "include_matches")
        } else {
            digest(mutation.folderId.toString(), mutation.query)
        }
            is MailMutation.SaveDraft -> digest(
                *common, mutation.expectedVersion, mutation.identityIndex.toString(), mutation.subject,
                addressDigest(mutation.to), addressDigest(mutation.cc), addressDigest(mutation.bcc),
                mutation.body, mutation.format.name, mutation.bodyMode.name,
            )
            is MailMutation.SendDraft -> digest(*common, mutation.expectedVersion)
            is MailMutation.EditDraftAttachment -> when (val edit = mutation.edit) {
                is MailAttachmentEdit.Add -> digest(*common, mutation.expectedVersion, edit.name, edit.contentType,
                    sha256(edit.bytesCopy()))
                is MailAttachmentEdit.Remove -> digest(*common, mutation.expectedVersion, edit.index.toString())
            }
            else -> digest(*common)
        }
    }

    /** Transport UID is excluded: IMAP assigning a server UID does not change the draft's authoring revision. */
    private fun revision(key: MailKey, message: LocalMessage): String {
        val parts = mutableListOf<String?>(
            key.accountId, key.folderId.toString(), key.messageId.toString(), message.messagePartId.toString(),
            message.isSet(Flag.X_DOWNLOADED_FULL).toString(), message.isSet(Flag.X_DRAFT_OPENPGP_INLINE).toString(),
        )
        for (header in message.headers.sortedBy { it.name.lowercase(Locale.ROOT) }) {
            parts += header.name.lowercase(Locale.ROOT)
            parts += header.value
        }
        return digest(*parts.toTypedArray())
    }

    /**
     * Computed inside the same database read as returned content. The executor also
     * fingerprints the exact bounded result, so in-place body edits cannot reuse consent.
     * Do not serialize attachment bytes here: read approval must not inherit mutation MIME limits.
     */
    private fun readRevision(
        access: MailAccess,
        account: LegacyAccount,
        key: MailKey,
        message: LocalMessage,
        summary: MailSummary,
        attachments: List<MailAttachment>,
    ): String {
        val configuration = accountVersion(account, codec.configurationVersion(account))
        requireAccountVersion(account(access, key.accountId), configuration)
        return digest(
            "email-mcp-target-snapshot-v2", configuration, account.name, revision(key, message),
            summary.databaseId.toString(), summary.subject, addressDigest(summary.from), addressDigest(summary.to),
            summary.date.toString(), summary.read.toString(), summary.starred.toString(), summary.hasAttachments.toString(),
            digest(*attachments.flatMap { listOf(it.name, it.contentType, it.size?.toString(), it.sha256) }.toTypedArray()),
            *message.flags.map { it.name }.sorted().toTypedArray(),
        )
    }

    private fun accountVersion(account: LegacyAccount, configurationVersion: String): String {
        val identities = account.identities.map { identity ->
            digest(identity.email, identity.name, identity.replyTo, identity.signature,
                identity.signatureUse.toString(), identity.signatureIsHtml.toString())
        }
        val incoming = account.incomingServerSettings
        val outgoing = account.outgoingServerSettings
        return digest(
            account.id.toString(), account.email, configurationVersion, *identities.toTypedArray(),
            account.alwaysBcc, account.draftsFolderId?.toString(), account.trashFolderId?.toString(),
            account.archiveFolderId?.toString(), account.sentFolderId?.toString(), account.spamFolderId?.toString(),
            account.deletePolicy.name, account.expungePolicy.name, account.messageFormat.name,
            account.isMessageFormatAuto.toString(), DEFAULT_MESSAGE_READ_RECEIPT.toString(),
            account.quoteStyle.name, DEFAULT_QUOTE_PREFIX, DEFAULT_QUOTED_TEXT_SHOWN.toString(),
            DEFAULT_REPLY_AFTER_QUOTE.toString(), account.isSignatureBeforeQuotedText.toString(),
            DEFAULT_STRIP_SIGNATURE.toString(), account.isMarkMessageAsReadOnDelete.toString(),
            account.openPgpProvider, account.openPgpKey.toString(), account.autocryptPreferEncryptMutual.toString(),
            account.isOpenPgpEncryptAllDrafts.toString(), account.isOpenPgpEncryptSubject.toString(),
            incoming.type, incoming.host, incoming.port.toString(), incoming.username,
            incoming.connectionSecurity.name, incoming.authenticationType.name,
            outgoing.type, outgoing.host, outgoing.port.toString(), outgoing.username,
            outgoing.connectionSecurity.name, outgoing.authenticationType.name,
        )
    }

    private fun addressDigest(addresses: List<MailAddress>): String =
        digest(*addresses.flatMap { listOf(it.email, it.name) }.toTypedArray())

    private fun address(value: Address) = MailAddress(value.address, value.personal)
    private fun addresses(values: Array<Address>?): List<MailAddress> = values.orEmpty().map(::address)

    private fun singleLine(value: String, maxLength: Int) {
        MailTextPages.requireUnicode(value)
        if (value.length > maxLength || value.any { it < ' ' || it == '\u007f' }) fail("invalid_header")
    }

    private fun digest(vararg values: String?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        values.forEach { value ->
            val bytes = value?.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(4).putInt(bytes?.size ?: -1).array())
            if (bytes != null) digest.update(bytes)
        }
        return digest.digest().toHexString()
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun fail(code: String): Nothing = throw MailBackendException(code)

    private suspend fun <T> io(action: suspend () -> T): T = withContext(ioDispatcher) {
        try {
            action()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: MailBackendException) {
            throw exception
        } catch (_: Exception) {
            // Do not return SQL, MIME, mailbox, credentials or transport exception details to the caller.
            fail("mail_operation_failed")
        }
    }

    companion object {
        private val VERSION = Regex("[0-9a-f]{64}")
    }
}
