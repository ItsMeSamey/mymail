package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.compat.legacy.mailstore.AccountCountScope
import app.smallthings.email.compat.legacy.mailstore.FolderSetting
import app.smallthings.email.compat.legacy.mailstore.FolderSettingWrite
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderMapper
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.compat.legacy.mailstore.SaveMessageData
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.Header
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import app.smallthings.email.legacy.message.extractors.BasicPartInfoExtractor
import java.util.Date
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.feature.search.legacy.SearchConditionTreeNode
import app.smallthings.email.feature.search.sql.MessageRowsQuery

class LegacyMailMessageStore(
    database: LockableDatabase,
    storageFilesProvider: StorageFilesProvider,
    basicPartInfoExtractor: BasicPartInfoExtractor,
    generalSettingsManager: GeneralSettingsManager,
    private val accountId: AccountId,
    localMessageUidPrefixProvider: LocalMessageUidPrefixProvider,
) : MessageStore {
    private val attachmentFileManager = AttachmentFileManager(storageFilesProvider, generalSettingsManager)
    private val saveMessageOperations = SaveMessageOperations(
        lockableDatabase = database,
        attachmentFileManager = attachmentFileManager,
        partInfoExtractor = basicPartInfoExtractor,
        accountId = accountId,
        localMessageUidPrefixProvider = localMessageUidPrefixProvider,
    )
    private val transfers = LocalMessageTransfers(database, attachmentFileManager, accountId, localMessageUidPrefixProvider)
    private val flagMessageOperations = FlagMessageOperations(database)
    private val updateMessageOperations = UpdateMessageOperations(database, accountId.toString())
    private val retrieveMessageOperations = RetrieveMessageOperations(database, localMessageUidPrefixProvider)
    private val retrieveMessageListOperations = RetrieveMessageListOperations(database)
    private val deleteMessageOperations = DeleteMessageOperations(database, attachmentFileManager)
    private val createFolderOperations = CreateFolderOperations(database, accountId)
    private val retrieveFolderOperations = RetrieveFolderOperations(database)
    private val checkFolderOperations = CheckFolderOperations(database)
    private val updateFolderOperations = UpdateFolderOperations(database, accountId.toString())
    private val deleteFolderOperations = DeleteFolderOperations(database, attachmentFileManager)
    private val keyValueStoreOperations = KeyValueStoreOperations(database)
    private val databaseOperations = DatabaseOperations(database, storageFilesProvider)

    override fun replaceDownloadedMessage(
        folderId: Long, uid: String, messageId: Long, rootId: Long, generation: String, data: SaveMessageData, stillCurrent: () -> Boolean,
    ): Boolean = saveMessageOperations.replaceDownloadedMessage(folderId, uid, messageId, rootId, generation, data, stillCurrent)

    override fun saveRemoteMessage(folderId: Long, messageServerId: String, messageData: SaveMessageData) {
        saveMessageOperations.saveRemoteMessage(folderId, messageServerId, messageData)
    }

    override fun insertSearchResults(page: app.smallthings.email.legacy.backend.api.SearchPage, rows: List<SaveMessageData>): Boolean =
        saveMessageOperations.insertSearchResults(page, rows)

    override fun saveLocalMessage(folderId: Long, messageData: SaveMessageData, existingMessageId: Long?): Long {
        return saveMessageOperations.saveLocalMessage(folderId, messageData, existingMessageId)
    }

    override fun copyMessage(messageId: Long, destinationFolderId: Long): Long {
        return transfers.copyMessage(messageId, destinationFolderId)
    }

    override fun moveMessage(messageId: Long, destinationFolderId: Long): Long {
        return transfers.moveMessage(messageId, destinationFolderId)
    }

    override fun setFlag(messageIds: Collection<Long>, flag: Flag, set: Boolean) {
        flagMessageOperations.setFlag(messageIds, flag, set)
    }

    override fun setMessageFlag(folderId: Long, messageServerId: String, flag: Flag, set: Boolean) {
        flagMessageOperations.setMessageFlag(folderId, messageServerId, flag, set)
    }

    override fun applyPollFlags(folderId: Long, page: app.smallthings.email.legacy.backend.api.PollFlags): Boolean =
        flagMessageOperations.applyPollFlags(folderId, page)

    override fun clearNewMessageState() {
        updateMessageOperations.clearNewMessageState()
    }

    override fun getMessageServerId(messageId: Long): String? {
        return retrieveMessageOperations.getMessageServerId(messageId)
    }

    override fun getMessageServerIds(messageIds: Collection<Long>): Map<Long, String> {
        return retrieveMessageOperations.getMessageServerIds(messageIds)
    }

    override fun getMessageServerIds(folderId: Long): Set<String> {
        return retrieveMessageOperations.getMessageServerIds(folderId)
    }

    override fun isMessagePresent(folderId: Long, messageServerId: String): Boolean {
        return retrieveMessageOperations.isMessagePresent(folderId, messageServerId)
    }

    override fun getMessageFlags(folderId: Long, messageServerId: String): Set<Flag> {
        return retrieveMessageOperations.getMessageFlags(folderId, messageServerId)
    }

    override fun getDownloadFlags(folderId: Long, messageServerIds: List<String>): Array<LocalDownloadFlags?> =
        retrieveMessageOperations.getDownloadFlags(folderId, messageServerIds)

    override fun getMessageFlagsOrNull(folderId: Long, messageServerId: String): Set<Flag>? =
        retrieveMessageOperations.getMessageFlagsOrNull(folderId, messageServerId)

    override fun getAllMessagesAndEffectiveDates(folderId: Long): Map<String, Long?> {
        return retrieveMessageOperations.getAllMessagesAndEffectiveDates(folderId)
    }

    override fun <T> getMessageRows(query: MessageRowsQuery, messageMapper: MessageMapper<out T?>): List<T> {
        require(query.accountId == accountId) { "Query belongs to a different account" }
        return retrieveMessageListOperations.getMessageRows(query, messageMapper)
    }

    override fun <T> getMessages(
        selection: String,
        selectionArgs: Array<String>,
        sortOrder: String,
        messageMapper: MessageMapper<out T?>,
    ): List<T> = getMessageRows(
        MessageRowsQuery.fromPredicate(accountId, false, sortOrder, selection, selectionArgs), messageMapper,
    )

    override fun getOldestMessageDate(folderId: Long): Date? {
        return retrieveMessageOperations.getOldestMessageDate(folderId)
    }

    override fun getHeaders(folderId: Long, messageServerId: String): List<Header> {
        return retrieveMessageOperations.getHeaders(folderId, messageServerId)
    }

    override fun getMessageDetailFields(folderId: Long, messageServerId: String): Array<String?> =
        retrieveMessageOperations.getMessageDetailFields(folderId, messageServerId)

    override fun destroyMessages(folderId: Long, messageServerIds: Collection<String>) {
        deleteMessageOperations.destroyMessages(folderId, messageServerIds)
    }

    @Throws(MessagingException::class)
    override fun createFolders(folders: List<CreateFolderInfo>): Set<Long> =
        createFolderOperations.createFolders(folders)

    override fun <T> getFolder(folderId: Long, mapper: FolderMapper<T>): T? {
        return retrieveFolderOperations.getFolder(folderId, mapper)
    }

    override fun <T> getFolder(folderServerId: String, mapper: FolderMapper<T>): T? {
        return retrieveFolderOperations.getFolder(folderServerId, mapper)
    }

    override fun <T> getFolders(excludeLocalOnly: Boolean, mapper: FolderMapper<T>): List<T> {
        return retrieveFolderOperations.getFolders(excludeLocalOnly, mapper)
    }

    override fun getPushFolders(): List<RemoteFolder> = retrieveFolderOperations.getPushFolders()

    override fun <T> getDisplayFolders(
        includeHiddenFolders: Boolean,
        outboxFolderId: Long?,
        mapper: FolderMapper<T>,
    ): List<T> {
        return retrieveFolderOperations.getDisplayFolders(includeHiddenFolders, outboxFolderId, mapper)
    }

    override fun getFolderId(folderServerId: String): Long? {
        return retrieveFolderOperations.getFolderId(folderServerId)
    }

    override fun getFolderServerId(folderId: Long): String? {
        return retrieveFolderOperations.getFolderServerId(folderId)
    }

    override fun getMessageCount(folderId: Long): Int {
        return retrieveFolderOperations.getMessageCount(folderId)
    }

    override fun getUnreadMessageCount(folderId: Long): Int {
        return retrieveFolderOperations.getUnreadMessageCount(folderId)
    }

    override fun getMessageCounts(conditions: SearchConditionTreeNode?, account: AccountCountScope?, unifiedFolderId: Long?) =
        retrieveFolderOperations.getMessageCounts(conditions, account, unifiedFolderId)

    override fun getSize(): Long {
        return databaseOperations.getSize()
    }

    override fun changeFolder(folderServerId: String, name: String, type: FolderType) {
        updateFolderOperations.changeFolder(folderServerId, name, type)
    }

    override fun updateFolderSettings(folderDetails: FolderDetails) {
        updateFolderOperations.updateFolderSettings(folderDetails)
    }

    override fun folderSettingSnapshot(folderId: Long) = updateFolderOperations.folderSettingSnapshot(folderId)

    override fun setFolderSettingIfCurrent(
        folderId: Long, revision: String, setting: FolderSetting, value: Boolean, admit: () -> Unit,
    ): FolderSettingWrite? = updateFolderOperations.setFolderSettingIfCurrent(folderId, revision, setting, value, admit)

    override fun patchFolderSettings(patch: PartialUpdatableFolderDetails) =
        updateFolderOperations.patchFolderSettings(patch)

    override fun setPushEnabled(folderId: Long, enable: Boolean) {
        updateFolderOperations.setPushEnabled(folderId, enable)
    }

    override fun hasMoreMessages(folderId: Long): MoreMessages {
        return retrieveFolderOperations.hasMoreMessages(folderId)
    }

    override fun setMoreMessages(folderId: Long, moreMessages: MoreMessages) {
        updateFolderOperations.setMoreMessages(folderId, moreMessages)
    }

    override fun recordSync(folderId: Long, timestamp: Long, status: String?) {
        updateFolderOperations.recordSync(folderId, timestamp, status)
    }

    override fun setStatus(folderId: Long, status: String?) {
        updateFolderOperations.setStatus(folderId, status)
    }

    override fun setVisibleLimit(folderId: Long, visibleLimit: Int) {
        updateFolderOperations.setVisibleLimit(folderId, visibleLimit)
    }

    override fun setPushDisabled() {
        updateFolderOperations.setPushDisabled()
    }

    override fun hasPushEnabledFolder(): Boolean {
        return checkFolderOperations.hasPushEnabledFolder()
    }

    override fun deleteFolders(folderServerIds: List<String>) {
        deleteFolderOperations.deleteFolders(folderServerIds)
    }

    override fun getExtraString(name: String): String? {
        return keyValueStoreOperations.getExtraString(name)
    }

    override fun setExtraString(name: String, value: String) {
        keyValueStoreOperations.setExtraString(name, value)
    }

    override fun getExtraNumber(name: String): Long? {
        return keyValueStoreOperations.getExtraNumber(name)
    }

    override fun setExtraNumber(name: String, value: Long) {
        keyValueStoreOperations.setExtraNumber(name, value)
    }

    override fun getFolderExtraString(folderId: Long, name: String): String? {
        return keyValueStoreOperations.getFolderExtraString(folderId, name)
    }

    override fun setFolderExtraString(folderId: Long, name: String, value: String?) {
        return keyValueStoreOperations.setFolderExtraString(folderId, name, value)
    }

    override fun getFolderExtraNumber(folderId: Long, name: String): Long? {
        return keyValueStoreOperations.getFolderExtraNumber(folderId, name)
    }

    override fun setFolderExtraNumber(folderId: Long, name: String, value: Long) {
        return keyValueStoreOperations.setFolderExtraNumber(folderId, name, value)
    }

    override fun compact() {
        return databaseOperations.compact()
    }
}
