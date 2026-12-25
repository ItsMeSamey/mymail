package app.smallthings.email.legacy.mailstore

import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import android.net.Uri
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.backend.FolderRoleBackend.Expand
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.core.android.account.BoundAccount
import app.smallthings.email.core.android.account.FixedAccountSettings
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import app.smallthings.email.feature.mail.message.reader.api.domain.mapper.AttachmentViewInfoMapper
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUri
import app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability
import app.smallthings.email.feature.search.sql.FolderSql
import app.smallthings.email.feature.search.sql.MessageRowsQuery
import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.BackendFolderUpdater
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.helper.MimeTypeUtil
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.LockableDatabase.SchemaDefinition
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.function.IntFunction
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.outcome.fold

internal class InboxFolderFacts(
    val accountId: AccountId,
    val databaseId: Long,
    val isLocalOnly: Boolean,
    val lastChecked: Long,
    val moreMessages: MoreMessages,
)

/** Read the same per-account snapshot as LocalFolder.open, without constructing a mutable folder. */
internal fun LocalStore.readInboxFolderFacts(folderId: Long): InboxFolderFacts = database.execute(false) { db ->
    db.rawQuery(FolderSql.INBOX_FACTS.sql, arrayOf(folderId.toString())).use { row ->
        if (!row.moveToFirst() || row.isNull(0)) {
            throw MessagingException("LocalFolder.open(): Folder not found: null ($folderId)", true)
        }

        // Do not decode the unused folder columns. For retained fields keep the legacy failure order.
        val id = row.getLong(0)
        val lastChecked = row.getLong(2)
        val moreMessages = MoreMessages.fromDatabaseName(row.getString(3))
        val localOnly = row.getInt(1) == 1
        FolderType.fromDatabaseValue(row.getString(4))
        InboxFolderFacts(accountId, id, localOnly, lastChecked, moreMessages)
    }
}

internal class AndroidStorageFilesProvider(
    private val context: Context,
    private val accountId: AccountId,
) : InspectableStorageFiles {
    override fun getDatabaseFile(): File {
        return context.getDatabasePath("$accountId.db")
    }

    // Context.getDatabasePath() can create the databases directory.
    override fun getDatabaseFileForReading(): File = File(context.dataDir, "databases/$accountId.db")

    override fun getAttachmentDirectoryForReading(): File = File(context.dataDir, "databases/$accountId.db_att")

    override fun getAttachmentDirectory(): File {
        return context.getDatabasePath("$accountId.db_att")
    }
}

class AndroidStorageFilesProviderFactory(
    private val context: Context,
) : StorageFilesProviderFactory {
    override fun createStorageFilesProvider(accountId: AccountId): StorageFilesProvider {
        return AndroidStorageFilesProvider(context, accountId)
    }
}

/**
 * Represents metadata and state information for an email attachment in the view layer.
 *
 * @param mimeType The MIME type of the attachment, may be null if unknown.
 * @param displayName The display name of the attachment file.
 * @param size The size of the attachment in bytes, or UNKNOWN_SIZE if not available.
 * @property internalUri A content provider URI that can be used to retrieve the decoded attachment.
 * Note: All content providers must support an alternative MIME type appended as last URI segment.
 * @param inlineAttachment Whether this attachment is meant to be displayed inline.
 * @param part The underlying Part object containing the attachment data, may be null.
 * @param isContentAvailable Whether the attachment content is currently available for access.
 * @param isUnavailable Whether decrypted content failed to export and cannot be downloaded as a stored part.
 */
class AttachmentViewInfo(
    @JvmField val mimeType: String?,
    @JvmField val displayName: String?,
    @JvmField val size: Long,
    @JvmField val internalUri: Uri,
    @JvmField val inlineAttachment: Boolean,
    @JvmField val part: Part?,
    override var isContentAvailable: Boolean,
    override val isUnavailable: Boolean,
) : AttachmentViewInfoMapper.AttachmentMetadata<Part> {
    constructor(
        mimeType: String?,
        displayName: String?,
        size: Long,
        internalUri: Uri,
        inlineAttachment: Boolean,
        part: Part?,
        isContentAvailable: Boolean,
    ) : this(mimeType, displayName, size, internalUri, inlineAttachment, part, isContentAvailable, false)

    fun setContentAvailable() {
        this.isContentAvailable = true
    }

    override val uri: String = internalUri.toString()
    override val filename: String? = displayName

    override val isSupportedImage: Boolean
        get() = MimeTypeUtil.isSupportedImageType(MimeTypeUtil.getAttachmentType(displayName, mimeType))

    override fun getSize(): Long = size
    override fun isInlineAttachment(): Boolean = inlineAttachment

    override fun getMimeType(): String? = mimeType
    override fun getPart(): Part? = part

    companion object {
        const val UNKNOWN_SIZE: Long = -1
    }
}

class DefaultAttachmentViewInfoMapper(
    private val sizeFormatter: (Long) -> String,
) : AttachmentViewInfoMapper<Part> {
    override fun AttachmentViewInfoMapper.AttachmentMetadata<Part>.toUiItem(
        encrypted: Boolean,
    ): AttachmentUiItem<Part> {
        val size = getSize()
        val unavailable = isUnavailable
        val downloaded = !unavailable && isContentAvailable
        val source = NativeMessageCapability.card(unavailable, !unavailable && isSupportedImage, downloaded, isInlineAttachment())
        return AttachmentUiItem(
            id = AttachmentUri(uri), filename = filename,
            formattedSize = if (size == AttachmentViewInfo.UNKNOWN_SIZE) "" else sizeFormatter(size),
            size = size, mimeType = getMimeType(), part = getPart(), downloaded = downloaded,
            encrypted = encrypted, kind = AttachmentUiItem.Kind.entries[source],
        )
    }
}

/**
 * Update an Account's auto-expand folder after the folder list has been refreshed.
 */
class AutoExpandFolderBackendFoldersRefreshListener(
    private val accountManager: LegacyAccountManager,
    private val accountId: AccountId,
    private val folderQueryRepository: FolderQueryRepository,
) : BackendFoldersRefreshListener {
    override fun onBeforeFolderListRefresh(): suspend () -> Unit {
        val binding = accountManager.bindAccount(accountId) ?: error("Account not found with ID: $accountId")
        return { finish(binding) }
    }

    private suspend fun finish(binding: BoundAccount) {
        val start = binding.account
        val account = accountManager.findById(accountId) ?: return
        if (!binding.isCurrent() || !start.matchesSelection(account)) return
        val imported = start.importedAutoExpandFolder
        val id = start.autoExpandFolderId
        val selected = when (val action = FolderRoleBackend.expand(imported, id, start.inboxFolderId == null)) {
            Expand.CLEAR -> null
            Expand.INBOX -> account.inboxFolderId
            Expand.IMPORT -> folderQueryRepository.findIdByServerId(accountId, FolderServerId(checkNotNull(imported)))
                .fold(onSuccess = { it }, onFailure = { error -> error.throwable?.let { throw it }; null })
            Expand.KEEP_OR_CLEAR, Expand.KEEP_OR_INBOX -> {
                if (folderQueryRepository.isPresent(accountId, checkNotNull(id))) id
                else if (action == Expand.KEEP_OR_INBOX) account.inboxFolderId else null
            }
        }
        binding.updateSync { latest ->
            // Lookups suspend. Never overwrite a newer selection or an unrelated edit.
            if (start.matchesSelection(latest)) latest.copy(autoExpandFolderId = selected, importedAutoExpandFolder = null)
            else latest
        }
    }

    private fun LegacyAccount.matchesSelection(other: LegacyAccount) =
        autoExpandFolderId == other.autoExpandFolderId && importedAutoExpandFolder == other.importedAutoExpandFolder
}

fun interface BackendFoldersRefreshListener {
    /** A completion belongs to one updater, not to this shared listener. */
    fun onBeforeFolderListRefresh(): suspend () -> Unit
}

internal class CacheAwareMessageMapper<T>(
    private val cache: MessageListCache,
    private val messageMapper: MessageMapper<T>,
) : MessageMapper<T?> {
    override fun map(message: MessageDetailsAccessor): T? {
        val bits = cache.project(message.id, message.threadRoot, message.folderId, message.messageServerId, message.uidValidity)
        if (bits < 0) return null
        return messageMapper.map(if (bits == 0) message else CacheAwareMessageDetailsAccessor(bits, message))
    }
}

private class CacheAwareMessageDetailsAccessor(
    private val bits: Int,
    private val message: MessageDetailsAccessor,
) : MessageDetailsAccessor by message {
    override val isRead: Boolean get() = bits.overrideAt(0) ?: message.isRead
    override val isStarred: Boolean get() = bits.overrideAt(1) ?: message.isStarred
    override val isAnswered: Boolean get() = bits.overrideAt(2) ?: message.isAnswered
    override val isForwarded: Boolean get() = bits.overrideAt(3) ?: message.isForwarded
}

/** An account-local action tracks one explicitly approved send revision. No message content is stored here. */
class ComposeSourceBusy : IllegalStateException("Another send attempt owns this draft or composer")

data class ComposeAction(val id: String, val session: String, val draftId: Long?, val state: String) {
    @Volatile private var bits = -1
    private fun phase(): Int {
        val cached = bits
        return if (cached >= 0) cached else ComposerJournalBackend.phaseV1(state).also { bits = it }
    }
    val queued: Boolean get() = phase() and 2 != 0
    internal val prepared: Boolean get() = phase() and 1 != 0
    internal val finished: Boolean get() = phase() and 4 != 0

    internal fun reentry(action: String?, editor: String, draft: Long?, live: () -> Boolean): Boolean {
        val index = (if (id == action) 1 else 0) or (if (session == editor) 2 else 0) or
            (if (draft != null && draftId == draft) 4 else 0) or (if (draftId == null) 8 else 0)
        return when (ComposerJournalBackend.reentryTable ushr (index * 2) and 3) {
            1 -> true
            2 -> !live()
            else -> false
        }
    }
}

/** Statements and protocol decisions are native; Android owns SQLite and the transaction. */
private object ComposerJournalBackend {
    init { MailNativeLibrary.load() }
    external fun statementV1(op: Int): String
    external fun phaseV1(state: String): Int
    val reentryTable by lazy { reentryTableV1() }
    private external fun reentryTableV1(): Int
    external fun prepareV1(hasDraft: Boolean, callback: IntFunction<Any?>): ComposeAction
}

private enum class JournalSql {
    FIND, DONE_BY_DRAFT, DONE_BY_SESSION, DONE_BY_EITHER, UNRESOLVED, DRAFT_PROOF,
    INSERT_BLANK, INSERT_DRAFT, RETIRE, RELEASE, ACKNOWLEDGE, UNCHANGED, FINISH, RECORD_DRAFT;

    val text by lazy { ComposerJournalBackend.statementV1(ordinal) }

    fun <T> bind(db: SQLiteDatabase, vararg args: Any?, use: (SQLiteStatement) -> T): T =
        db.compileStatement(text).use { stmt ->
            args.forEachIndexed { i, arg -> DatabaseUtils.bindObjectToProgram(stmt, i + 1, arg) }
            use(stmt)
        }

    fun change(db: SQLiteDatabase, vararg args: Any?): Boolean =
        bind(db, *args) { it.executeUpdateDelete() == 1 }
}

internal class ComposeActionStore(private val db: SQLiteDatabase) {
    fun find(id: String): ComposeAction? = query(JournalSql.FIND, id).firstOrNull()

    fun acknowledged(draftId: Long?, session: String?): ComposeAction? = when {
        draftId != null && session != null -> query(JournalSql.DONE_BY_EITHER, draftId.toString(), session).lastOrNull()
        draftId != null -> query(JournalSql.DONE_BY_DRAFT, draftId.toString()).lastOrNull()
        session != null -> query(JournalSql.DONE_BY_SESSION, session).lastOrNull()
        else -> null
    }

    fun unresolved(): List<ComposeAction> = query(JournalSql.UNRESOLVED)

    /** Called under the account writer lock. The native call is synchronous on this thread. */
    fun prepare(id: String, session: String, draftId: Long?, revision: String?, folder: Long?): ComposeAction {
        var prior: ComposeAction? = null
        var part = 0L
        var checkedFolder = 0L
        return ComposerJournalBackend.prepareV1(draftId != null, IntFunction<Any?> { step ->
            when (step) {
                0 -> find(id).also { prior = it }
                1 -> prior?.let { it.session == session && it.draftId == draftId } == true
                2 -> unresolved().any { it.session == session || (draftId != null && it.draftId == draftId) }
                3 -> acknowledged(draftId, session) != null
                4 -> db.rawQuery(JournalSql.DRAFT_PROOF.text, arrayOf(checkNotNull(draftId).toString())).use {
                    // Fail inside the cursor scope so a close failure is suppressed as before.
                    check(it.moveToFirst() && !it.isNull(0) && it.getLong(1) == folder) {
                        "Draft revision is unavailable"
                    }
                    part = it.getLong(0)
                    checkedFolder = it.getLong(1)
                    true
                }
                5 -> {
                    if (draftId == null) {
                        JournalSql.INSERT_BLANK.bind(db, id, session) { it.executeInsert() }
                    } else {
                        JournalSql.INSERT_DRAFT.bind(db, id, session, draftId, part, checkedFolder, revision) { it.executeInsert() }
                    }
                    ComposeAction(id, session, draftId, "prepared")
                }
                6 -> throw ComposeSourceBusy()
                else -> error("Invalid composer journal operation")
            }
        })
    }

    fun retire(id: String, session: String): Boolean =
        find(id)?.session == session && JournalSql.RETIRE.change(db, id)

    fun release(id: String): Boolean = JournalSql.RELEASE.change(db, id)

    fun acknowledge(id: String, messageId: Long) {
        check(JournalSql.ACKNOWLEDGE.change(db, messageId, id))
    }

    /** Recheck in the same transaction as any source mutation. */
    fun unchangedDraft(id: String): Pair<Long, String>? =
        db.rawQuery(JournalSql.UNCHANGED.text, arrayOf(id)).use {
            if (it.moveToFirst() && !it.isNull(1)) it.getLong(0) to it.getString(1) else null
        }

    fun finish(id: String): Boolean = JournalSql.FINISH.change(db, id)

    fun recordDraft(id: Long, revision: String) {
        db.execSQL(JournalSql.RECORD_DRAFT.text, arrayOf<Any>(revision, id))
    }

    private fun query(sql: JournalSql, vararg args: String): List<ComposeAction> = db.rawQuery(sql.text, args).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(ComposeAction(cursor.getString(0), cursor.getString(1),
                if (cursor.isNull(2)) null else cursor.getLong(2), cursor.getString(3)))
        }
    }
}

class DefaultMessageListRepository(
    private val messageStoreManager: MessageStoreManager,
) : MessageListRepository {
    private val globalListeners = CopyOnWriteArraySet<MessageListChangedListener>()
    private val accountListeners = CopyOnWriteArraySet<Pair<AccountId, MessageListChangedListener>>()

    override fun addListener(listener: MessageListChangedListener) {
        globalListeners.add(listener)
    }

    override fun addListener(accountId: AccountId, listener: MessageListChangedListener) {
        accountListeners.add(accountId to listener)
    }

    override fun removeListener(listener: MessageListChangedListener) {
        globalListeners.remove(listener)

        val accountEntries = accountListeners.filter { it.second == listener }.toSet()
        if (accountEntries.isNotEmpty()) {
            accountListeners.removeAll(accountEntries)
        }
    }

    override fun notifyMessageListChanged(accountId: AccountId) {
        for (listener in globalListeners) {
            listener.onMessageListChanged()
        }

        for (listener in accountListeners) {
            if (listener.first == accountId) {
                listener.second.onMessageListChanged()
            }
        }
    }

    /** Apply this account's transient flags and deletions before mapping database rows. */
    override fun <T> getMessageRows(query: MessageRowsQuery, messageMapper: MessageMapper<T>): List<T> {
        val accountId = query.accountId
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val cache = MessageListCache.getCache(accountId)
        val mapper = if (cache.isEmpty()) messageMapper else CacheAwareMessageMapper(cache, messageMapper)
        return messageStore.getMessageRows(query, mapper)
    }
}

class FolderNotFoundException(val folderId: Long) : RuntimeException("Folder not found: $folderId")

/**
 * Provides imported folder settings if available, otherwise default values.
 */
class FolderSettingsProvider(
    val storageProvider: StorageProvider,
    val accountManager: LegacyAccountManager,
    val accountId: AccountId,
) {
    fun getFolderSettings(folderServerId: String): FolderSettings {
        val storage = storageProvider.storage
        val prefix = "$accountId.$folderServerId"
        checkNotNull(accountManager.findById(accountId)) { "Account not found: $accountId" }

        return FolderSettings(
            visibleLimit = FixedAccountSettings.ALL_MESSAGES,
            isVisible = storage.getBoolean("$prefix.visible", true),
            isSyncEnabled = storage.getBoolean("$prefix.syncEnabled", false),
            isNotificationsEnabled = storage.getBoolean("$prefix.notificationsEnabled", false),
            isPushEnabled = storage.getBoolean("$prefix.pushEnabled", false),
            inTopGroup = storage.getBoolean("$prefix.inTopGroup", false),
        ).also {
            removeImportedFolderSettings(prefix)
        }
    }

    private fun removeImportedFolderSettings(prefix: String) {
        val editor = storageProvider.createStorageEditor()

        editor.remove("$prefix.visible")
        editor.remove("$prefix.syncEnabled")
        editor.remove("$prefix.notificationsEnabled")
        editor.remove("$prefix.pushEnabled")
        editor.remove("$prefix.inTopGroup")
        editor.remove("$prefix.integrate")

        editor.commit()
    }
}

class LegacyMailBackendStorage(
    private val messageStore: MessageStore,
    private val folderSettingsProvider: FolderSettingsProvider,
    private val saveMessageDataCreator: SaveMessageDataCreator,
    private val listeners: List<BackendFoldersRefreshListener>,
) : BackendStorage {
    override fun getFolder(folderServerId: String): BackendFolder {
        return LegacyMailBackendFolder(messageStore, saveMessageDataCreator, folderServerId)
    }

    override fun getFolderServerIds(): List<String> {
        return messageStore.getFolders(excludeLocalOnly = true) { folder -> folder.serverIdOrThrow() }
    }

    override fun getRemoteFolderSnapshot(): List<FolderInfo> =
        messageStore.getFolders(excludeLocalOnly = true) { FolderInfo(it.serverIdOrThrow(), it.name, it.type) }

    override fun createFolderUpdater(): BackendFolderUpdater {
        return LegacyMailBackendFolderUpdater()
    }

    override fun getExtraString(name: String): String? {
        return messageStore.getExtraString(name)
    }

    override fun setExtraString(name: String, value: String) {
        messageStore.setExtraString(name, value)
    }

    override fun getExtraNumber(name: String): Long? {
        return messageStore.getExtraNumber(name)
    }

    override fun setExtraNumber(name: String, value: Long) {
        messageStore.setExtraNumber(name, value)
    }

    private inner class LegacyMailBackendFolderUpdater : BackendFolderUpdater {
        private val completions = listeners.map { it.onBeforeFolderListRefresh() }

        override fun existingArchiveId(serverId: String): Long? =
            messageStore.getFolder(serverId) { row ->
                row.id.takeIf { !row.isLocalOnly && row.serverId == serverId && row.type == FolderType.ARCHIVE }
            }

        override fun createFolders(folders: List<FolderInfo>): Set<Long> {
            if (folders.isEmpty()) return emptySet()

            val createFolderInfo = folders.map { folderInfo ->
                CreateFolderInfo(
                    serverId = folderInfo.serverId,
                    name = folderInfo.name,
                    type = folderInfo.type,
                    settings = folderSettingsProvider.getFolderSettings(folderInfo.serverId),
                )
            }
            return messageStore.createFolders(createFolderInfo)
        }

        override fun deleteFolders(folderServerIds: List<String>) {
            if (folderServerIds.isNotEmpty()) {
                messageStore.deleteFolders(folderServerIds)
            }
        }

        override fun changeFolder(folderServerId: String, name: String, type: FolderType) {
            messageStore.changeFolder(folderServerId, name, type)
        }

        override fun close() {
            runBlocking { completions.forEach { it() } }
        }
    }
}

class MessageNotFoundException(val folderId: Long, val messageServerId: String) :
    RuntimeException("Message not found: $folderId:$messageServerId")

interface SchemaDefinitionFactory {
    fun createSchemaDefinition(): SchemaDefinition
}
