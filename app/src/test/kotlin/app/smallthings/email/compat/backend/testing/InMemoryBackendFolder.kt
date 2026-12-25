package app.smallthings.email.compat.backend.testing

import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.BackendFolder.MoreMessages
import app.smallthings.email.legacy.backend.api.BackendFolderUpdater
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.FolderInfo
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.util.Date
import okio.Buffer
import okio.buffer
import okio.source

class InMemoryBackendFolder(override var name: String, var type: FolderType) : BackendFolder {
    val extraStrings: MutableMap<String, String> = mutableMapOf()
    val extraNumbers: MutableMap<String, Long> = mutableMapOf()
    private val messages = mutableMapOf<String, Message>()
    private val messageFlags = mutableMapOf<String, MutableSet<Flag>>()
    private var moreMessages: MoreMessages = MoreMessages.UNKNOWN
    private var status: String? = null
    private var lastChecked = 0L

    override var visibleLimit: Int = 25

    fun assertMessages(vararg messagePairs: Pair<String, String>) {
        for ((messageServerId, resourceName) in messagePairs) {
            assertMessageContents(messageServerId, resourceName)
        }
        val messageServerIds = messagePairs.map { it.first }.toSet()
        assertThat(messages.keys).isEqualTo(messageServerIds)
    }

    private fun assertMessageContents(messageServerId: String, resourceName: String) {
        val message = messages[messageServerId] ?: error("Message $messageServerId not found")
        assertThat(getMessageContents(message)).isEqualTo(loadResource(resourceName))
    }

    fun createMessages(vararg messagePairs: Pair<String, String>) {
        for ((messageServerId, resourceName) in messagePairs) {
            val inputStream = javaClass.getResourceAsStream(resourceName)
                ?: error("Couldn't load resource: $resourceName")

            val message = inputStream.use {
                MimeMessage.parseMimeMessage(inputStream, false)
            }

            messages[messageServerId] = message
            messageFlags[messageServerId] = mutableSetOf()
        }
    }

    private fun getMessageContents(message: Message): String {
        val buffer = Buffer()
        buffer.outputStream().use {
            message.writeTo(it)
        }
        return buffer.readUtf8()
    }

    override fun getMessageServerIds(): Set<String> {
        return messages.keys.toSet()
    }

    override fun getAllMessagesAndEffectiveDates(): Map<String, Long?> {
        return messages
            .map { (serverId, message) ->
                serverId to message.sentDate.time
            }
            .toMap()
    }

    override fun destroyMessages(messageServerIds: List<String>) {
        for (messageServerId in messageServerIds) {
            messages.remove(messageServerId)
            messageFlags.remove(messageServerId)
        }
    }

    override fun clearAllMessages() {
        destroyMessages(messages.keys.toList())
    }

    override fun getMoreMessages(): MoreMessages = moreMessages

    override fun setMoreMessages(moreMessages: MoreMessages) {
        this.moreMessages = moreMessages
    }

    override fun recordSync(timestamp: Long, status: String?) {
        lastChecked = timestamp
        this.status = status
    }

    override fun isMessagePresent(messageServerId: String): Boolean {
        return messages[messageServerId] != null
    }

    override fun getMessageFlags(messageServerId: String): Set<Flag> {
        return messageFlags[messageServerId] ?: error("Message $messageServerId not found")
    }

    override fun applyPollFlags(page: app.smallthings.email.legacy.backend.api.PollFlags) {
        val flags = app.smallthings.email.legacy.backend.api.PollFlags.columns
        page.publish { rows ->
            for (i in rows.indices) {
                val local = messageFlags[page.ids[i]]?.let {
                    app.smallthings.email.legacy.backend.api.PollFlags.bits(it::contains)
                } ?: 32
                page.observe(rows, i, (page.generation shl 11) or (local.toLong() shl 5))
            }
            if (!page.plan(rows)) return@publish false
            for (i in rows.indices) {
                if (rows[i] < 0) continue
                val row = checkNotNull(messageFlags[page.ids[i]])
                for (j in flags.indices) {
                    if (rows[i] and (1L shl j) != 0L) row.add(flags[j]) else row.remove(flags[j])
                }
            }
            true
        }
    }

    override suspend fun saveMessage(message: Message, downloadState: MessageDownloadState) {
        val messageServerId = checkNotNull(message.uid)
        messages[messageServerId] = message
        val flags = message.flags.toMutableSet()

        when (downloadState) {
            MessageDownloadState.ENVELOPE -> Unit
            MessageDownloadState.PARTIAL -> flags.add(Flag.X_DOWNLOADED_PARTIAL)
            MessageDownloadState.FULL -> flags.add(Flag.X_DOWNLOADED_FULL)
        }

        messageFlags[messageServerId] = flags
    }

    override suspend fun insertSearchResults(page: app.smallthings.email.legacy.backend.api.SearchPage, messages: List<Message>) {
        page.checkCurrent()
        for (message in messages) if (!isMessagePresent(checkNotNull(message.uid))) saveMessage(message, MessageDownloadState.ENVELOPE)
    }

    override fun getOldestMessageDate(): Date? {
        throw UnsupportedOperationException("not implemented")
    }

    override fun getFolderExtraString(name: String): String? = extraStrings[name]

    override fun setFolderExtraString(name: String, value: String?) {
        if (value != null) {
            extraStrings[name] = value
        } else {
            extraStrings.remove(name)
        }
    }

    override fun getFolderExtraNumber(name: String): Long? = extraNumbers[name]

    override fun setFolderExtraNumber(name: String, value: Long) {
        extraNumbers[name] = value
    }

    private fun loadResource(name: String): String {
        val resourceAsStream = javaClass.getResourceAsStream(name) ?: error("Couldn't load resource: $name")
        return resourceAsStream.use { it.source().buffer().readUtf8() }
    }
}

class InMemoryBackendStorage : BackendStorage {
    val folders: MutableMap<String, InMemoryBackendFolder> = mutableMapOf()
    val extraStrings: MutableMap<String, String> = mutableMapOf()
    val extraNumbers: MutableMap<String, Long> = mutableMapOf()

    override fun getFolder(folderServerId: String): InMemoryBackendFolder {
        return folders[folderServerId] ?: error("Folder $folderServerId not found")
    }

    override fun getFolderServerIds(): List<String> {
        return folders.keys.toList()
    }

    override fun getRemoteFolderSnapshot(): List<FolderInfo> =
        folders.map { (id, row) -> FolderInfo(id, row.name, row.type) }

    override fun createFolderUpdater(): BackendFolderUpdater {
        return InMemoryBackendFolderUpdater()
    }

    override fun getExtraString(name: String): String? = extraStrings[name]

    override fun setExtraString(name: String, value: String) {
        extraStrings[name] = value
    }

    override fun getExtraNumber(name: String): Long? = extraNumbers[name]

    override fun setExtraNumber(name: String, value: Long) {
        extraNumbers[name] = value
    }

    private inner class InMemoryBackendFolderUpdater : BackendFolderUpdater {
        override fun createFolders(folders: List<FolderInfo>): Set<Long> {
            var count = this@InMemoryBackendStorage.folders.size.toLong()
            return buildSet {
                folders.forEach { folder ->
                    if (this@InMemoryBackendStorage.folders.containsKey(folder.serverId)) {
                        error("Folder ${folder.serverId} already present")
                    }

                    this@InMemoryBackendStorage.folders[folder.serverId] = InMemoryBackendFolder(
                        name = folder.name,
                        type = folder.type,
                    )
                    add(count++)
                }
            }
        }

        override fun deleteFolders(folderServerIds: List<String>) {
            for (folderServerId in folderServerIds) {
                folders.remove(folderServerId) ?: error("Folder $folderServerId not found")
            }
        }

        override fun changeFolder(folderServerId: String, name: String, type: FolderType) {
            val folder = folders[folderServerId] ?: error("Folder $folderServerId not found")
            folder.name = name
            folder.type = type
        }

        override fun close() = Unit
    }
}
