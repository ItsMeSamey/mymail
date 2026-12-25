package app.smallthings.email.legacy.mailstore

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import app.smallthings.email.backend.SmtpStatusBackend
import app.smallthings.email.backend.StorageBackend
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.compat.legacy.mailstore.DefaultFolderQueryRepository
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.compat.legacy.mailstore.SaveMessageData
import app.smallthings.email.compat.legacy.mailstore.folder.DefaultFolderDetailsRepository
import app.smallthings.email.compat.legacy.mailstore.folder.DefaultRemoteFolderDetailsRepository
import app.smallthings.email.compat.legacy.mailstore.folder.DefaultRemoteFolderQueryRepository
import app.smallthings.email.compat.legacy.mailstore.folder.push.DefaultPushFolderTrackingRepository
import app.smallthings.email.compat.legacy.mailstore.folder.push.DefaultPushFoldersQueryRepository
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.cache.TimeLimitedCache
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFolderTrackingRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFoldersQueryRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mailstore.folder.DefaultOutboxFolderManager
import app.smallthings.email.legacy.message.extractors.AttachmentCounter
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import app.smallthings.email.legacy.message.extractors.MessageFulltextCreator
import app.smallthings.email.legacy.message.extractors.MessagePreviewCreator
import app.smallthings.email.legacy.message.html.HtmlProcessorFactory
import app.smallthings.email.legacy.ui.settings.general.StorageQuotaMaintenance
import java.io.Closeable
import java.util.Date
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import org.koin.dsl.module

val legacyMailStoreModule = module {
    single<PushFolderTrackingRepository> {
        DefaultPushFolderTrackingRepository(logger = get(), messageStoreManager = get())
    }
    single<PushFoldersQueryRepository> {
        DefaultPushFoldersQueryRepository(
            logger = get(),
            messageStoreManager = get(),
            remoteFolderDetailsRepository = get(),
        )
    }
    single<FolderDetailsRepository> {
        DefaultFolderDetailsRepository(
            logger = get(),
            accountManager = get(),
            outboxFolderManager = get(),
            messageStoreManager = get(),
        )
    }
    single<RemoteFolderDetailsRepository> {
        DefaultRemoteFolderDetailsRepository(
            logger = get(),
            messageStoreManager = get(),
        )
    }
    single<RemoteFolderQueryRepository> {
        DefaultRemoteFolderQueryRepository(logger = get(), messageStoreManager = get())
    }
    single<FolderQueryRepository> {
        DefaultFolderQueryRepository(
            logger = get(),
            accountManager = get(),
            messageStoreManager = get(),
            outboxFolderManager = get(),
        )
    }
    single { MessageViewInfoExtractorFactory(get(), get(), get()) }
    single<StorageFilesProviderFactory> { AndroidStorageFilesProviderFactory(context = get()) }
    single<BackendStorageFactory> {
        LegacyMailBackendStorageFactory(
            storageProvider = get(),
            accountManager = get(),
            folderQueryRepository = get(),
            messageStoreManager = get(),
            specialFolderUpdaterFactory = get(),
            saveMessageDataCreator = get(),
        )
    }
    factory { SpecialLocalFoldersCreator(get()) }
    single { MessageStoreManager(messageStoreFactory = get()) }
    single { MessageRepository(messageStoreManager = get()) }
    factory { MessagePreviewCreator.newInstance() }
    factory { MessageFulltextCreator.newInstance() }
    factory { AttachmentCounter.newInstance() }
    factory {
        SaveMessageDataCreator(
            encryptionExtractor = get(),
            messagePreviewCreator = get(),
            messageFulltextCreator = get(),
            attachmentCounter = get(),
        )
    }
    single<MessageListRepository> { DefaultMessageListRepository(messageStoreManager = get()) }
    single<OutboxFolderManager> {
        DefaultOutboxFolderManager(
            logger = get(),
            localStoreProvider = get(),
            outboxFolderIdCache = TimeLimitedCache(),
        )
    }
}

class LegacyMailBackendStorageFactory(
    private val storageProvider: StorageProvider,
    private val accountManager: LegacyAccountManager,
    private val folderQueryRepository: FolderQueryRepository,
    private val messageStoreManager: MessageStoreManager,
    private val specialFolderUpdaterFactory: SpecialFolderUpdater.Factory,
    private val saveMessageDataCreator: SaveMessageDataCreator,
) : BackendStorageFactory {
    override fun createBackendStorage(accountId: AccountId): LegacyMailBackendStorage {
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val folderSettingsProvider = FolderSettingsProvider(storageProvider, accountManager, accountId)
        val specialFolderUpdater = specialFolderUpdaterFactory.create(accountId)
        val specialFolderListener = BackendFoldersRefreshListener { specialFolderUpdater.beginFolderRefresh() }
        val autoExpandFolderListener = AutoExpandFolderBackendFoldersRefreshListener(
            accountManager = accountManager,
            accountId = accountId,
            folderQueryRepository = folderQueryRepository,
        )
        val listeners = listOf(specialFolderListener, autoExpandFolderListener)
        return LegacyMailBackendStorage(
            messageStore = messageStore,
            folderSettingsProvider = folderSettingsProvider,
            saveMessageDataCreator = saveMessageDataCreator,
            listeners = listeners,
        )
    }
}

/**
 * Notifications emitted by a controller-owned local transaction run only after its outer commit.
 * Scope ownership is thread-confined; callbacks are never retained after the owner exits.
 */
object LocalMessageTransactionCallbacks {
    internal class Scope(
        val accountId: AccountId,
        val callbacks: MutableList<Runnable> = mutableListOf(),
    )

    private val current = ThreadLocal<Scope>()

    internal fun begin(accountId: AccountId): Scope {
        check(current.get() == null) { "A local notification scope is already active" }
        return Scope(accountId).also(current::set)
    }

    internal fun end(scope: Scope) {
        check(current.get() === scope) { "Local notification scope ownership changed" }
        current.remove()
    }

    /** Called by Java LocalStore as well as controller notification and listener boundaries. */
    @JvmStatic
    fun runOrDefer(accountId: AccountId, callback: Runnable) {
        val scope = current.get()
        if (scope == null) {
            callback.run()
        } else {
            check(scope.accountId == accountId) { "Cross-account notification is not supported" }
            scope.callbacks += callback
        }
    }
}

class LocalStoreProvider {
    private val localStores = ConcurrentHashMap<AccountId, LocalStore>()
    private val accountLocks = ConcurrentHashMap<AccountId, Any>()

    /** Speculative reads may only use an already opened account store. */
    fun existingInstance(accountId: AccountId): LocalStore? = localStores[accountId]

    /**
     * Retrieves an instance of [LocalStore] associated with the specified [AccountId].
     *
     * @param accountId The unique identifier of the account for which the [LocalStore] instance is to be retrieved.
     * @return An instance of [LocalStore] corresponding to the given [accountId].
     */
    @Throws(MessagingException::class)
    fun getInstance(accountId: AccountId): LocalStore = synchronized(accountLocks.getOrPut(accountId) { Any() }) {
        localStores.getOrPut(accountId) { openStore(accountId) }
    }

    /**
     * Prepare storage for an unpublished account under the ordinary per-account store lock.
     * Existing files are checked read-only before a new read/write handle is opened; only that independent
     * handle is closed here, without removing the database or attachments.
     */
    internal fun <T> withUnpublishedStore(accountId: AccountId, block: (LocalStore) -> T): T {
        synchronized(accountLocks.getOrPut(accountId) { Any() }) {
            val cached = localStores[accountId]
            if (cached != null) return block(cached)

            validateUnpublishedStore(accountId)
            val store = openStore(accountId)
            return Closeable { store.database.close() }.use { block(store) }
        }
    }

    private fun validateUnpublishedStore(accountId: AccountId) {
        val file = DI.get(StorageFilesProviderFactory::class.java).createStorageFilesProvider(accountId).getDatabaseFile()
        if (!file.exists() || file.length() == 0L) return

        val schemaVersion = DI.get(SchemaDefinitionFactory::class.java).createSchemaDefinition().version
        val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        SQLiteDatabase.openDatabase(file.path, null, flags) {
            // Read-only preflight must never remove a corrupt existing database.
        }.use { database ->
            if (database.version == schemaVersion) return
            if (database.version != 0) throw SQLiteException("Unsupported mail database schema version")
            database.rawQuery(StorageBackend.schemaStatement(0), null).use { cursor ->
                if (cursor.moveToFirst()) throw SQLiteException("Cannot initialize a non-empty unversioned mail database")
            }
        }
    }

    private fun openStore(accountId: AccountId): LocalStore {
        val context = DI.get(Context::class.java)
        val generalSettingsManager = DI.get(GeneralSettingsManager::class.java)
        val localMessageUidPrefixProvider = DI.get(LocalMessageUidPrefixProvider::class.java)
        return LocalStore.createInstance(accountId, context, generalSettingsManager, localMessageUidPrefixProvider)
    }

    fun removeInstance(accountId: AccountId) {
        localStores.remove(accountId)
    }
}

object MessageColumns {
    const val ID = "id"
    const val UID = "uid"
    const val INTERNAL_DATE = "internal_date"
    const val SUBJECT = "subject"
    const val DATE = "date"
    const val MESSAGE_ID = "message_id"
    const val SENDER_LIST = "sender_list"
    const val TO_LIST = "to_list"
    const val CC_LIST = "cc_list"
    const val BCC_LIST = "bcc_list"
    const val REPLY_TO_LIST = "reply_to_list"
    const val FLAGS = "flags"
    const val ATTACHMENT_COUNT = "attachment_count"
    const val FOLDER_ID = "folder_id"
    const val PREVIEW_TYPE = "preview_type"
    const val PREVIEW = "preview"
    const val READ = "read"
    const val FLAGGED = "flagged"
    const val ANSWERED = "answered"
    const val FORWARDED = "forwarded"
}

data class MessageDetails(
    val date: MessageDate,
    val from: List<Address>,
    val sender: Address?,
    val replyTo: List<Address>,
    val to: List<Address>,
    val cc: List<Address>,
    val bcc: List<Address>,
)

sealed interface MessageDate {
    data class ValidDate(val date: Date) : MessageDate

    data class InvalidDate(val dateHeader: String) : MessageDate

    object MissingDate : MessageDate
}

class MessageViewInfoExtractorFactory(
    private val attachmentInfoExtractor: AttachmentInfoExtractor,
    private val htmlProcessorFactory: HtmlProcessorFactory,
    private val resourceProvider: CoreResourceProvider,
) {
    fun create(settings: HtmlSettings): MessageViewInfoExtractor {
        val htmlProcessor = htmlProcessorFactory.create(settings)
        return MessageViewInfoExtractor(attachmentInfoExtractor, htmlProcessor, resourceProvider)
    }
}

data class NotificationMessage(
    val message: LocalMessage,
    val notificationId: Int?,
    val timestamp: Long,
)

/**
 * [MessageStore] wrapper that triggers notifications on certain changes to the message store.
 */
class NotifierMessageStore(
    private val messageStore: MessageStore,
    private val localStore: LocalStore,
) : MessageStore by messageStore {

    override fun replaceDownloadedMessage(
        folderId: Long, uid: String, messageId: Long, rootId: Long, generation: String, data: SaveMessageData, stillCurrent: () -> Boolean,
    ): Boolean = messageStore.replaceDownloadedMessage(folderId, uid, messageId, rootId, generation, data, stillCurrent).also {
        if (it) {
            StorageQuotaMaintenance.interactiveDownloadCompleted()
            notifyChange()
        }
    }

    override fun saveRemoteMessage(folderId: Long, messageServerId: String, messageData: SaveMessageData) {
        messageStore.saveRemoteMessage(folderId, messageServerId, messageData)
        StorageQuotaMaintenance.downloaded()
        notifyChange()
    }

    override fun insertSearchResults(page: app.smallthings.email.legacy.backend.api.SearchPage, rows: List<SaveMessageData>): Boolean =
        messageStore.insertSearchResults(page, rows).also { inserted ->
            if (inserted) {
                StorageQuotaMaintenance.downloaded()
                notifyChange()
            }
        }

    override fun saveLocalMessage(folderId: Long, messageData: SaveMessageData, existingMessageId: Long?): Long {
        return messageStore.saveLocalMessage(folderId, messageData, existingMessageId).also {
            StorageQuotaMaintenance.contentChanged()
            notifyChange()
        }
    }

    override fun copyMessage(messageId: Long, destinationFolderId: Long): Long {
        return messageStore.copyMessage(messageId, destinationFolderId).also {
            StorageQuotaMaintenance.contentChanged()
            notifyChange()
        }
    }

    override fun moveMessage(messageId: Long, destinationFolderId: Long): Long {
        return messageStore.moveMessage(messageId, destinationFolderId).also {
            StorageQuotaMaintenance.contentChanged()
            notifyChange()
        }
    }

    override fun setFlag(messageIds: Collection<Long>, flag: Flag, set: Boolean) {
        messageStore.setFlag(messageIds, flag, set)
        notifyChange()
    }

    override fun setMessageFlag(folderId: Long, messageServerId: String, flag: Flag, set: Boolean) {
        messageStore.setMessageFlag(folderId, messageServerId, flag, set)
        notifyChange()
    }

    override fun applyPollFlags(folderId: Long, page: app.smallthings.email.legacy.backend.api.PollFlags): Boolean =
        messageStore.applyPollFlags(folderId, page).also { if (it) notifyChange() }

    override fun clearNewMessageState() {
        messageStore.clearNewMessageState()
        notifyChange()
    }

    override fun destroyMessages(folderId: Long, messageServerIds: Collection<String>) {
        messageStore.destroyMessages(folderId, messageServerIds)
        StorageQuotaMaintenance.contentChanged()
        notifyChange()
    }

    override fun setMoreMessages(folderId: Long, moreMessages: MoreMessages) {
        messageStore.setMoreMessages(folderId, moreMessages)
        notifyChange()
    }

    private fun notifyChange() {
        localStore.notifyChange()
    }
}

data class OutboxState(
    val sendState: SendState,
    val numberOfSendAttempts: Int,
    val sendError: String?,
    val sendErrorTimestamp: Long,
)

@OptIn(ExperimentalTime::class)
class OutboxStateRepository(
    private val database: LockableDatabase,
    private val clock: Clock,
) {
    private enum class Read {
        STATE, RECEIPT, ROWS, PAUSED, LIVE;

        val sql by lazy { checkNotNull(SmtpStatusBackend.journalReadV1(ordinal)) }
    }

    fun getOutboxState(messageId: Long): OutboxState = database.execute(false) { db ->
        db.rawQuery(Read.STATE.sql, arrayOf(messageId.toString())).use { row ->
            check(row.moveToFirst()) { "No outbox_state entry for message with id $messageId" }
            check(!row.isNull(0) && !row.isNull(1) && !row.isNull(2))
            OutboxState(SendState.fromDatabaseName(row.getString(0)), row.getInt(1), row.getString(3), row.getLong(2))
        }
    }

    fun getSubmission(messageId: Long): OutboxSubmission? = database.execute(false) { db ->
        db.rawQuery(Read.RECEIPT.sql, arrayOf(messageId.toString())).use { row ->
            if (!row.moveToFirst()) null else OutboxSubmission(
                row.getString(0), OutboxSubmission.Disposition.fromDatabaseName(row.getString(1)), row.getInt(2) != 0,
            )
        }
    }

    fun getOutboxRows(folderId: Long): List<Pair<Long, String>> = database.execute(false) { db ->
        db.rawQuery(Read.ROWS.sql, arrayOf(folderId.toString())).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getLong(0) to rows.getString(1)) }
        }
    }

    fun isPausedForDelete(messageId: Long): Boolean = database.execute(false) { db ->
        db.rawQuery(Read.PAUSED.sql, arrayOf(messageId.toString())).use { it.moveToFirst() }
    }

    fun isCurrentMessage(messageId: Long, folderId: Long, uid: String): Boolean = database.execute(false) { db ->
        db.rawQuery(Read.LIVE.sql, arrayOf(messageId.toString(), folderId.toString(), uid)).use { it.moveToFirst() }
    }

    // 0..7 are reserved for Receipt. These are local journal operations only.
    private enum class Mutation(val code: Int) {
        CLAIM(8), PAUSE(9), RESUME(10), DISCARD(11), CLEANUP(12), INITIALIZE(13),
    }

    fun claimSubmission(messageId: Long, folderId: Long, uid: String): OutboxSubmission? {
        val attempt = UUID.randomUUID().toString()
        if (!write(Mutation.CLAIM.code, messageId, folderId, uid, attempt)) return null
        return OutboxSubmission(attempt, OutboxSubmission.Disposition.SUBMITTING, discardRequested = false)
    }

    fun pauseForDelete(messageId: Long, folderId: Long, uid: String) = write(Mutation.PAUSE.code, messageId, folderId, uid)
    fun undoDeletePause(messageId: Long, folderId: Long, uid: String) = write(Mutation.RESUME.code, messageId, folderId, uid)

    fun markDiscardRequested(messageId: Long, attemptId: String) {
        write(Mutation.DISCARD.code, messageId, attempt = attemptId)
    }

    fun removeAcceptedSubmission(messageId: Long, attemptId: String) {
        write(Mutation.CLEANUP.code, messageId, attempt = attemptId)
    }

    fun initializeOutboxState(messageId: Long) {
        write(Mutation.INITIALIZE.code, messageId)
    }

    fun markAccepted(messageId: Long, attemptId: String) {
        write(Receipt.MarkAccepted.ordinal, messageId, attempt = attemptId)
    }

    internal fun finishRejectedSubmission(messageId: Long, attemptId: String, receipt: Receipt, reason: String?) {
        check(receipt in Receipt.RefundAuthentication..Receipt.ReadAttempts)
        write(receipt.ordinal, messageId, attempt = attemptId, reason = reason)
    }

    // Keep account-bound IDs, attempt tokens and nullable errors on the platform.
    // A failed statement escapes the owner and rolls back the complete journal transition.
    private fun write(
        op: Int, messageId: Long, folderId: Long? = null, uid: String? = null,
        attempt: String? = null, reason: String? = null,
    ): Boolean = database.execute(true) { db ->
        check(messageId > 0 && db.inTransaction())
        SmtpStatusBackend.journalWriteV1(op, LegacyMail.MAX_SEND_ATTEMPTS) { sql, bindings ->
            db.compileStatement(sql).use { statement ->
                bindings.forEachIndexed { i, key ->
                    val n = i + 1
                    when (key) {
                        'm' -> statement.bindLong(n, messageId)
                        'f' -> statement.bindLong(n, checkNotNull(folderId))
                        'u' -> statement.bindString(n, checkNotNull(uid))
                        'a' -> statement.bindString(n, checkNotNull(attempt))
                        't' -> statement.bindLong(n, clock.now().toEpochMilliseconds())
                        'e' -> if (reason == null) statement.bindNull(n) else statement.bindString(n, reason)
                        else -> error("Unknown journal binding")
                    }
                }
                when (sql.first()) {
                    'S' -> statement.simpleQueryForLong()
                    'I' -> if (statement.executeInsert() == messageId) 1L else 0L
                    'U', 'D' -> statement.executeUpdateDelete().toLong()
                    else -> error("Invalid journal operation")
                }
            }
        }
    }
}

enum class SendState(val databaseName: String) {
    READY("ready"),
    PAUSED_FOR_DELETE("paused_for_delete"),
    RETRIES_EXCEEDED("retries_exceeded"),
    ERROR("error"),
    ;

    companion object {
        @JvmStatic
        fun fromDatabaseName(databaseName: String): SendState {
            return entries.firstOrNull { it.databaseName == databaseName }
                ?: throw IllegalArgumentException("Unknown value: $databaseName")
        }
    }
}

interface StorageFilesProviderFactory {
    fun createStorageFilesProvider(accountId: AccountId): StorageFilesProvider
}
