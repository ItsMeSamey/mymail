package app.smallthings.email.legacy.storage.messages

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.legacy.mailstore.SaveMessageData
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Body
import app.smallthings.email.legacy.mail.BoundaryGenerator
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Message.RecipientType
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.Multipart
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import app.smallthings.email.legacy.mail.internet.MimeHeader
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.mail.internet.SizeAware
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.message.extractors.BasicPartInfoExtractor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.function.LongFunction
import app.smallthings.email.backend.ThreadHeaderBackend
import app.smallthings.email.backend.ThreadHeaderBackend.Source
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mailstore.util.DeferredFileOutputStream
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import java.util.UUID
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import org.apache.james.mime4j.util.MimeUtil

internal class SaveMessageOperations(
    private val lockableDatabase: LockableDatabase,
    private val attachmentFileManager: AttachmentFileManager,
    private val partInfoExtractor: BasicPartInfoExtractor,
    private val accountId: AccountId,
    private val localMessageUidPrefixProvider: LocalMessageUidPrefixProvider,
) {
    fun replaceDownloadedMessage(
        folderId: Long, uid: String, messageId: Long, rootId: Long, generation: String, data: SaveMessageData, stillCurrent: () -> Boolean,
    ): Boolean = lockableDatabase.execute(true) { db ->
        require(data.downloadState == MessageDownloadState.FULL && data.message.uid == uid)
        val args = arrayOf(messageId.toString(), rootId.toString(), folderId.toString(), uid, generation)
        val flags = db.rawQuery(
            "SELECT COALESCE(flags, '') FROM messages WHERE id = ? AND message_part_id = ? " +
                "AND folder_id = ? AND uid = ? AND deleted = 0 AND empty = 0 " +
                "AND EXISTS (SELECT 1 FROM compose_draft_revision r WHERE r.draft_id = messages.id " +
                "AND r.root = messages.message_part_id AND r.revision = ?)",
            args,
        ).use { if (it.moveToFirst()) it.getString(0) else null } ?: return@execute false
        if (!stillCurrent()) return@execute false
        val fullFlags = (flags.split(',').filter { it.isNotEmpty() && it != Flag.X_DOWNLOADED_PARTIAL.name } +
            Flag.X_DOWNLOADED_FULL.name).distinct().joinToString(",")
        persist(db, folderId, Source.DOWNLOAD, uid, data, messageId, rootId, fullFlags)
        true
    }

    fun saveRemoteMessage(folderId: Long, messageServerId: String, messageData: SaveMessageData) {
        lockableDatabase.execute(true) { db -> persist(db, folderId, Source.SERVER, messageServerId, messageData) }
    }

    fun insertSearchResults(page: app.smallthings.email.legacy.backend.api.SearchPage, rows: List<SaveMessageData>): Boolean =
        lockableDatabase.execute(true) { db ->
            require(page.isNotEmpty() && rows.size == page.size && page.account == accountId.toString())
            val existing = HashSet<String>()
            val slots = List(page.size) { "?" }.joinToString(",")
            val args = (page + listOf(page.folderId.toString(), page.serverId, page.account)).toTypedArray()
            db.rawQuery(
                "SELECT e.value_integer,m.uid FROM folders f " +
                    "LEFT JOIN folder_extra_values e ON e.folder_id=f.id AND e.name='imapUidValidity' " +
                    "LEFT JOIN messages m ON m.folder_id=f.id AND m.uid IN ($slots) " +
                    "WHERE f.id=? AND f.server_id=? AND (f.account_id IS NULL OR f.account_id=?)",
                args,
            ).use { cursor ->
                if (!cursor.moveToFirst()) {
                    throw app.smallthings.email.core.common.exception.MessagingException("Mailbox identity changed")
                }
                val epoch = if (cursor.isNull(0)) null else cursor.getLong(0)
                require(app.smallthings.email.backend.MailBackend.searchWindow(page.size, page.epoch, page.epoch, epoch) == page.size)
                do {
                    if (!cursor.isNull(1)) existing.add(cursor.getString(1))
                } while (cursor.moveToNext())
            }

            page.checkCurrent()
            var inserted = false
            for ((index, row) in rows.withIndex()) {
                val uid = page[index]
                require(row.message.uid == uid && row.downloadState == MessageDownloadState.ENVELOPE)
                if (!existing.add(uid)) continue
                persist(db, page.folderId, Source.SEARCH, uid, row)
                inserted = true
            }
            page.checkCurrent()
            inserted
        }

    fun saveLocalMessage(folderId: Long, messageData: SaveMessageData, existingMessageId: Long?): Long =
        lockableDatabase.execute(true) { db ->
            if (existingMessageId == null) {
                val uid = localMessageUidPrefixProvider.get() + UUID.randomUUID().toString()
                persist(db, folderId, Source.SERVER, uid, messageData)
            } else {
                persist(db, folderId, Source.LOCAL, null, messageData, existingMessageId)
            }
        }

    private fun persist(
        db: SQLiteDatabase, folder: Long, source: Source, uid: String?, data: SaveMessageData,
        id: Long = 0L, part: Long = 0L, retainedFlags: String? = null,
    ): Long {
        val message = data.message
        val headers = if (id == 0L) message.toThreadHeaders() else null
        return ThreadHeaderBackend.save(
            db, folder, source, uid, id, part,
            headers?.messageIdHeader, headers?.referencesHeader, headers?.inReplyToHeader,
            data.textForSearchIndex != null,
            files = { old ->
                lockableDatabase.retireMessagePartFile(old) { attachmentFileManager.deleteFile(old) }
            },
        ) { operation, row ->
            val sql = ThreadHeaderBackend.saveSql(operation)
            if (operation == ThreadHeaderBackend.WRITE_INDEX) {
                db.execSQL(sql, arrayOf<Any>(row, checkNotNull(data.textForSearchIndex)))
                row
            } else {
                val root = StoredMime.write(db, lockableDatabase, message, 0L, partInfoExtractor, null) {
                    attachmentFileManager.getAttachmentFile(it)
                }
                when (data.downloadState) {
                    MessageDownloadState.ENVELOPE -> Unit
                    MessageDownloadState.PARTIAL -> message.setFlag(Flag.X_DOWNLOADED_PARTIAL, true)
                    MessageDownloadState.FULL -> message.setFlag(Flag.X_DOWNLOADED_FULL, true)
                }

                db.compileStatement(sql).use { stmt ->
                    fun text(index: Int, value: String?) {
                        if (value == null) stmt.bindNull(index) else stmt.bindString(index, value)
                    }
                    fun flag(index: Int, value: Flag) = stmt.bindLong(index, if (message.isSet(value)) 1L else 0L)
                    stmt.bindLong(1, folder)
                    text(2, uid)
                    stmt.bindLong(3, root)
                    stmt.bindLong(4, data.date)
                    stmt.bindLong(5, data.internalDate)
                    text(6, data.subject)
                    text(7, retainedFlags ?: message.flags.toDatabaseValue())
                    text(8, Address.pack(message.from))
                    text(9, Address.pack(message.getRecipients(RecipientType.TO)))
                    text(10, Address.pack(message.getRecipients(RecipientType.CC)))
                    text(11, Address.pack(message.getRecipients(RecipientType.BCC)))
                    text(12, Address.pack(message.replyTo))
                    stmt.bindLong(13, data.attachmentCount.toLong())
                    text(14, message.messageId)
                    text(15, message.mimeType)
                    text(16, data.encryptionType)
                    val preview = data.previewResult
                    text(17, preview.previewType.databaseValue)
                    text(18, if (preview.isPreviewTextAvailable) preview.previewText else null)
                    text(19, accountId.toString())
                    if (retainedFlags != null) {
                        stmt.bindLong(20, row)
                        stmt.bindLong(21, part)
                    } else {
                        flag(20, Flag.SEEN)
                        flag(21, Flag.FLAGGED)
                        flag(22, Flag.ANSWERED)
                        flag(23, Flag.FORWARDED)
                        if (row != 0L) stmt.bindLong(24, row)
                    }
                    if (row == 0L) stmt.executeInsert() else {
                        check(stmt.executeUpdateDelete() == 1) { "Message changed during storage" }
                        row
                    }
                }
            }
        }
    }
}

private fun Set<Flag>.toDatabaseValue(): String {
    return this
        .filter { it !in SPECIAL_FLAGS }
        .joinToString(separator = ",")
}

// Note: The contents of the 'message_parts' table depend on these values.
// TODO: currently unused, might be used for caching at a later point
internal object MessagePartType {
    const val UNKNOWN = 0
}

// Note: The contents of the 'message_parts' table depend on these values.
internal object DataLocation {
    const val MISSING = 0
    const val IN_DATABASE = 1
    const val ON_DISK = 2
    const val CHILD_PART_CONTAINS_DATA = 3
}

/** Thin adapters for the platform MIME objects, Android row bindings and file streams. */
internal object StoredMime {
    @Throws(IOException::class, MessagingException::class)
    fun write(
        db: SQLiteDatabase, lock: LockableDatabase, source: Part, replace: Long,
        basic: BasicPartInfoExtractor?, attachment: AttachmentInfoExtractor?, destination: LongFunction<File>,
    ): Long {
        val ancestors = ArrayDeque<Body>()
        return ThreadHeaderBackend.storeParts(replace) { frame ->
            val depth = frame[0].toInt()
            while (ancestors.size > depth) ancestors.removeLast()
            check(ancestors.size == depth)
            val part: Part = when (val parent = ancestors.lastOrNull()) {
                null -> source
                is Multipart -> parent.getBodyPart(frame[1].toInt())
                is Message -> parent
                else -> error("Invalid MIME parent")
            }
            val row = ContentValues(16).apply {
                if (replace == 0L) {
                    put("root", frame[2].takeIf { it != 0L })
                    put("parent", frame[3])
                    put("seq", frame[4])
                    put("server_extra", part.serverExtra)
                }
                put("header", ByteArrayOutputStream().apply { part.writeHeaderTo(this) }.toByteArray())
                put("mime_type", part.mimeType)
                put("type", MessagePartType.UNKNOWN)
            }
            val body = part.body
            var children = 0
            var scratch: File? = null
            var disk: File? = null
            fun temporary() = File.createTempFile("body", null, BinaryTempFileBody.getTempDirectory()).also { scratch = it }
            try {
                when (body) {
                    is Multipart -> {
                        children = body.count
                        row.put("data_location", DataLocation.CHILD_PART_CONTAINS_DATA)
                        row.put("preamble", body.preamble)
                        row.put("epilogue", body.epilogue)
                        row.put("boundary", body.boundary)
                    }
                    is Message -> {
                        children = 1
                        row.put("data_location", DataLocation.CHILD_PART_CONTAINS_DATA)
                    }
                    null -> {
                        val info = checkNotNull(basic).extractPartInfo(part)
                        row.put("data_location", DataLocation.MISSING)
                        row.put("display_name", info.displayName)
                        row.put("decoded_body_size", info.size)
                        if (MimeUtility.isMultipart(part.mimeType)) {
                            row.put("boundary", BoundaryGenerator.getInstance().generateBoundary())
                        }
                    }
                    else -> {
                        check(body is SizeAware) { "Body needs to implement SizeAware" }
                        val name = basic?.extractDisplayName(part)
                            ?: checkNotNull(attachment).extractAttachmentInfoForDatabase(part).displayName
                        val encoding = part.getHeader(MimeHeader.HEADER_CONTENT_TRANSFER_ENCODING).firstOrNull()
                            ?.lowercase() ?: MimeUtil.ENC_7BIT
                        row.put("display_name", name)
                        row.put("encoding", encoding)
                        row.put("content_id", part.contentId)
                        val limit = frame[5].toInt()
                        val size = body.size
                        if (size > limit) {
                            disk = if (body is BinaryTempFileBody) body.file else temporary().also { file ->
                                file.outputStream().use { body.writeTo(it) }
                            }
                        } else {
                            // An estimate must not let a large encoded body fill the JVM heap.
                            val output = DeferredFileOutputStream(limit) { temporary() }
                            output.use { body.writeTo(it) }
                            disk = scratch
                            if (disk == null) {
                                val bytes = output.data
                                row.put("data_location", DataLocation.IN_DATABASE)
                                row.put("data", bytes)
                                row.put("decoded_body_size", MimeMessage.storedBodySize(bytes, encoding))
                            }
                        }
                        disk?.let { file ->
                            row.put("data_location", DataLocation.ON_DISK)
                            row.put("decoded_body_size", MimeMessage.storedBodySize(file, encoding, size))
                        }
                    }
                }
                val id = if (replace == 0L) {
                    lock.insertMessagePart(db, row)
                } else if (disk != null) {
                    lock.replaceDownloadedPart(db, replace, row, disk)
                    replace
                } else {
                    if (db.update("message_parts", row, "id = ?", arrayOf(replace.toString())) != 1) {
                        throw MessagingException("Attachment changed before storage completed")
                    }
                    replace
                }
                if (replace == 0L && disk != null) {
                    val target = destination.apply(id)
                    lock.onCopiedPartRollback(id) { target.delete() }
                    install(disk, target)
                }
                if (children > 0 && replace == 0L) ancestors.addLast(checkNotNull(body))
                frame[0] = id
                frame[1] = children.toLong()
            } finally {
                scratch?.delete()
            }
        }
    }

    private fun install(source: File, target: File) {
        if (source.renameTo(target)) return
        val staged = File.createTempFile("attachment-", null, target.parentFile)
        try {
            source.inputStream().use { input -> staged.outputStream().use { input.copyTo(it) } }
            if (!staged.renameTo(target)) throw IOException("Unable to install attachment")
            source.delete()
        } finally {
            staged.delete()
        }
    }
}
