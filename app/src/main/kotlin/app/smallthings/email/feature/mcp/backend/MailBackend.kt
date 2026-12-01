package app.smallthings.email.feature.mcp.backend

import app.smallthings.email.feature.mail.folder.FolderRole

import app.smallthings.email.compat.legacy.mailstore.FolderSetting
import app.smallthings.email.compat.legacy.mailstore.FolderSettingSnapshot

/** Constructed from the live connection policy, never from tool arguments. */
class MailAccess(
    accountIds: Set<String>,
    val bindReadSnapshot: Boolean = false,
    val includeSharedCache: Boolean = false,
    val mayMoveToTrash: Boolean = false,
    val mayTransferDrafts: Boolean = false,
) {
    val accountIds: Set<String> = accountIds.toSet()
}

data class MailKey(val accountId: String, val folderId: Long, val messageId: Long)
data class MailAddress(val email: String, val name: String? = null)
data class MailIdentity(val index: Int, val address: MailAddress)

data class MailAccount(val id: String, val name: String, val email: String, val identities: List<MailIdentity>)
data class MailTarget(val accountName: String, val folderName: String, val subject: String)
data class MailFolder(
    val id: Long,
    val name: String,
    val type: String,
    val unread: Int,
    val configuredRoles: List<String> = emptyList(),
    val isLocalOnly: Boolean = false,
    val canDeleteImmediately: Boolean = false,
)
data class MailQuery(val folderId: Long? = null, val text: String? = null, val beforeId: Long? = null, val limit: Int = 25)
data class MailSummary(
    val key: MailKey,
    val databaseId: Long,
    val subject: String,
    val from: List<MailAddress>,
    val to: List<MailAddress>,
    val date: Long,
    val read: Boolean,
    val starred: Boolean,
    val hasAttachments: Boolean,
)
data class MailPage(val messages: List<MailSummary>, val nextBeforeId: Long?)
data class MailAttachment(val name: String?, val contentType: String, val size: Long?, val sha256: String? = null)
class MailAttachmentPage(
    val key: MailKey,
    val version: String,
    val index: Int,
    val attachment: MailAttachment,
    val offset: Int,
    val nextOffset: Int?,
    bytes: ByteArray,
    val subject: String,
    val readRevision: String?,
) {
    private val bytes = bytes.copyOf()
    fun bytesCopy(): ByteArray = bytes.copyOf()
}

object MailAttachmentLimits {
    const val MAX_INDEX = 1023
    const val MAX_CHUNK_BYTES = 4096
    const val MAX_BASE64_CHARS = 5464
    const val MAX_READ_BYTES = 8 * 1024 * 1024
    const val MAX_NAME_BYTES = 255
    const val MAX_CONTENT_TYPE_BYTES = 127

    private val mimeType = Regex("[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*")

    private val hiddenAttachmentTypes = setOf("application/pgp-signature", "text/rfc822-headers")

    fun validContentType(value: String): Boolean =
        value.length <= MAX_CONTENT_TYPE_BYTES && mimeType.matches(value) &&
            !value.startsWith("multipart/") && !value.startsWith("message/") && value !in hiddenAttachmentTypes

    fun validName(value: String): Boolean =
        value.isNotBlank() && value != "." && value != ".." &&
            value.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES &&
            value.none { it == '/' || it == '\\' || it.isISOControl() }
}

sealed interface MailAttachmentEdit {
    class Add(val name: String, val contentType: String, bytes: ByteArray) : MailAttachmentEdit {
        private val bytes = bytes.copyOf()
        fun bytesCopy(): ByteArray = bytes.copyOf()
    }

    class Remove(val index: Int) : MailAttachmentEdit
}

data class MailContent(
    val message: MailSummary,
    val cc: List<MailAddress>,
    val bcc: List<MailAddress>,
    val body: String,
    val format: MailBodyFormat,
    val bodyOffset: Int,
    val nextBodyOffset: Int?,
    val complete: Boolean,
    val version: String,
    val attachments: List<MailAttachment>,
    /** Private disclosure binding; absent revisions fail closed for Ask. Never included in tool JSON. */
    val readRevision: String? = null,
    val downloadVersion: String? = null,
)
data class MailDraftContent(
    val key: MailKey,
    val version: String,
    val identityIndex: Int,
    val subject: String,
    val to: List<MailAddress>,
    val cc: List<MailAddress>,
    val bcc: List<MailAddress>,
    val body: String,
    val format: MailBodyFormat,
    val bodyOffset: Int,
    val nextBodyOffset: Int?,
    val attachments: List<MailAttachment>,
    /** Private disclosure binding; absent revisions fail closed for Ask. Never included in tool JSON. */
    val readRevision: String? = null,
)
enum class MailBodyFormat { PLAIN, HTML }
enum class MailBodyMode { REPLACE, APPEND }
enum class MailComposeMode { REPLY, REPLY_ALL, FORWARD }
enum class MailFlag { READ, STARRED }

/** Content-bearing commands deliberately do not generate a data-class toString(). */
sealed class MailMutation {
    abstract val accountId: String
    class SetFlag(val key: MailKey, val flag: MailFlag, val value: Boolean) : MailMutation() {
        override val accountId = key.accountId
    }
    class Move private constructor(
        val key: MailKey, val destinationFolderId: Long?, val destinationRole: FolderRole?,
    ) : MailMutation() {
        constructor(key: MailKey, folderId: Long) : this(key, folderId, null)
        constructor(key: MailKey, role: FolderRole) : this(key, null, role)

        override val accountId = key.accountId
    }
    class Copy(val key: MailKey, val destinationFolderId: Long) : MailMutation() {
        override val accountId = key.accountId
    }
    class Spam(val key: MailKey) : MailMutation() { override val accountId = key.accountId }
    sealed class ControllerRequest : MailMutation()
    class SetFolderSetting(
        override val accountId: String, val folderId: Long, val expectedVersion: String, val setting: FolderSetting, val value: Boolean,
    ) : MailMutation()
    class CreateFolder(override val accountId: String, val name: String) : MailMutation()
    class SyncAccount(override val accountId: String) : ControllerRequest()
    class RefreshFolders(override val accountId: String) : ControllerRequest()
    class DownloadComplete(val key: MailKey, val downloadVersion: String) : ControllerRequest() {
        override val accountId = key.accountId
    }
    class SyncFolder(override val accountId: String, val folderId: Long) : ControllerRequest()
    class SearchRemote(
        override val accountId: String,
        val folderId: Long,
        val query: String,
        val includeMatches: Boolean = false,
    ) : ControllerRequest()
    class Archive(val key: MailKey) : MailMutation() { override val accountId = key.accountId }
    class Trash(val key: MailKey) : MailMutation() { override val accountId = key.accountId }
    class PermanentDelete(val key: MailKey) : MailMutation() { override val accountId = key.accountId }
    class CreateFromMessage(
        val key: MailKey,
        val expectedVersion: String,
        val mode: MailComposeMode,
        val body: String,
    ) : MailMutation() { override val accountId = key.accountId }
    class SaveDraft(
        override val accountId: String,
        val existing: MailKey?,
        val expectedVersion: String?,
        val identityIndex: Int,
        val subject: String,
        to: List<MailAddress>,
        cc: List<MailAddress>,
        bcc: List<MailAddress>,
        val body: String,
        val format: MailBodyFormat,
        val bodyMode: MailBodyMode = MailBodyMode.REPLACE,
    ) : MailMutation() {
        val to = to.toList()
        val cc = cc.toList()
        val bcc = bcc.toList()
    }
    class EditDraftAttachment(
        val key: MailKey,
        val expectedVersion: String,
        val edit: MailAttachmentEdit,
    ) : MailMutation() {
        override val accountId = key.accountId
    }
    class SendDraft(val key: MailKey, val expectedVersion: String) : MailMutation() {
        override val accountId = key.accountId
    }
}

data class MailOperationSummary(
    val action: String,
    val accountId: String,
    val subject: String?,
    val recipients: List<MailAddress> = emptyList(),
    val source: MailKey? = null,
    val destinationFolderId: Long? = null,
    val from: MailAddress? = null,
    val to: List<MailAddress> = emptyList(),
    val cc: List<MailAddress> = emptyList(),
    val bcc: List<MailAddress> = emptyList(),
    val body: String? = null,
    val attachments: List<MailAttachment> = emptyList(),
    val changedAttachment: MailAttachment? = null,
)

/** Opaque, process-local preparation. Approval is not represented by this object. */
class PreparedMailOperation internal constructor(
    internal val mutation: MailMutation,
    val fingerprint: String,
    val summary: MailOperationSummary,
    internal val sourceVersion: String?,
    internal val sourceDigest: String?,
    internal val accountVersion: String,
    payload: ByteArray?,
    internal val targetVersion: String? = null,
) {
    private val payload = payload?.copyOf()
    internal fun payloadCopy(): ByteArray? = payload?.copyOf()
}

data class MailMutationReceipt(
    val status: String,
    val message: MailKey? = null,
    val version: String? = null,
    val outboxMessageId: Long? = null,
    val matches: MailSearchMatches? = null,
)

data class MailSearchMatches(
    val accountId: String,
    val folderId: Long,
    val cachedMessageIds: List<Long>,
    val matchedCount: Int,
    val unresolvedInSlice: Int,
    val truncated: Boolean,
)

/** Error codes are safe to return; underlying exception messages must not be exposed/logged. */
class MailBackendException(val code: String) : Exception(code)

interface MailBackend {
    suspend fun listAccounts(access: MailAccess): List<MailAccount>
    suspend fun describeTarget(access: MailAccess, key: MailKey): MailTarget
    suspend fun folderSettings(access: MailAccess, accountId: String, folderId: Long): FolderSettingSnapshot =
        throw MailBackendException("folder_settings_unavailable")
    suspend fun listFolders(access: MailAccess, accountId: String): List<MailFolder>
    suspend fun search(access: MailAccess, accountId: String, query: MailQuery): MailPage
    suspend fun read(access: MailAccess, key: MailKey, offset: Int = 0, limit: Int = 2048): MailContent
    suspend fun readDraft(access: MailAccess, key: MailKey, offset: Int = 0, limit: Int = 2048): MailDraftContent
    suspend fun readAttachment(
        access: MailAccess, key: MailKey, version: String, index: Int, offset: Int, limit: Int,
    ): MailAttachmentPage = throw MailBackendException("attachment_unavailable")
    suspend fun prepare(access: MailAccess, mutation: MailMutation): PreparedMailOperation
    /** Caller must revalidate its live connection policy and one-time approval at this commit boundary. */
    suspend fun execute(access: MailAccess, prepared: PreparedMailOperation, commitGate: MailCommitGate): MailMutationReceipt
}

/** Synchronous admission around the local write or submission of a controller request. */
fun interface MailCommitGate {
    fun commit(fingerprint: String, write: () -> MailMutationReceipt): MailMutationReceipt
}
