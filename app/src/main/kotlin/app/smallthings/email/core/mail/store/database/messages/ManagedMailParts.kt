package app.smallthings.email.legacy.storage.messages

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.legacy.mailstore.LockableDatabase
import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import app.smallthings.email.legacy.mailstore.attachmentsForInspection
import app.smallthings.email.legacy.ui.settings.general.StorageCategory
import app.smallthings.email.legacy.ui.settings.general.StorageItem
import app.smallthings.email.legacy.ui.settings.general.storageLinkCount
import android.os.CancellationSignal
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

internal data class ManagedPart(
    val id: Long, val message: Long, val root: Long, val folder: Long, val uid: String?,
    val name: String?, val subject: String?, val folderName: String?, val date: Long, val mime: String?,
    val location: Int, val bytes: Long?, val epoch: Long, val section: String?, val safe: Boolean,
    val revision: String?, val identity: String?, val attachmentDisposition: Boolean, val folderServerId: String?, val exclusiveFile: Boolean,
) {
    val category = managedPartCategory(mime, name, attachmentDisposition)
}

private val generatedPartNames = setOf("noname", "noname.txt", "noname.html", "noname.htm")

private fun managedPartCategory(mime: String?, name: String?, attachment: Boolean): StorageCategory =
    if (!attachment && (mime.equals("text/plain", true) || mime.equals("text/html", true)) &&
        (name.isNullOrBlank() || name in generatedPartNames)
    ) StorageCategory.OFFLINE_MESSAGES else StorageCategory.ATTACHMENTS

/** All input IDs resolve inside the account's own live SQL store. No caller supplies a filename. */
internal class ManagedMailParts(
    private val openDatabase: () -> LockableDatabase,
    private val files: StorageFilesProvider,
    private val currentAccount: () -> LegacyAccount?,
) {
    constructor(database: LockableDatabase, files: StorageFilesProvider, currentAccount: () -> LegacyAccount?) :
        this({ database }, files, currentAccount)

    private val database get() = openDatabase()

    /** A whole-app RPC may measure an existing store but must never migrate it or resume pending removals. */
    suspend fun visitReadOnly(consume: (ManagedPart) -> Unit) = readRows(MEASURE_QUERY) { consume(part(it)) }

    suspend fun visitDiskCategories(consume: (File, StorageCategory) -> Unit) {
        val directory = files.attachmentsForInspection()
        readRows(DISK_QUERY) { row ->
            val category = managedPartCategory(row.getString(1), row.getString(2), row.getInt(3) != 0)
            consume(File(directory, row.getLong(0).toString()), category)
        }
    }

    private suspend fun readRows(query: String, consume: (Cursor) -> Unit): Unit =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                SQLiteDatabase.openDatabase(files.getDatabaseFileForReading().path, null, flags, {
                    throw android.database.sqlite.SQLiteDatabaseCorruptException("Storage measurement unavailable")
                }).use { db ->
                    db.rawQuery(query, null, signal).use { c -> while (c.moveToNext()) consume(c) }
                }
                continuation.resume(Unit)
            } catch (error: Exception) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }
        }

    fun batch(after: Long, count: Int): List<ManagedPart> = database.execute(false) { db ->
        query(db, "p.id > ?", arrayOf(after.toString()), count)
    }

    fun visit(consume: (ManagedPart) -> Unit) {
        database.execute(false) { db ->
            db.rawQuery(QUERY, null).use { c -> while (c.moveToNext()) consume(part(c)) }
        }
    }

    fun item(part: ManagedPart): StorageItem = database.execute(true) { db ->
        val row = query(db, "p.id = ?", arrayOf(part.id.toString()), 1).singleOrNull()
        val account = currentAccount()
        val selected = row ?: part
        val current = row != null && row.message == part.message && row.uid == part.uid && row.root == part.root &&
            row.location == part.location && row.identity == part.identity && row.bytes == part.bytes
        val revision = if (current && account != null && eligible(selected, account)) {
            selected.revision ?: UUID.randomUUID().toString().also {
                db.execSQL("INSERT INTO storage_part_reviews(part_id,revision) VALUES(?,?)", arrayOf<Any>(selected.id, it))
            }
        } else null
        val id = listOf(account?.id, selected.id, account?.let { scope(selected,it) } ?: "-", revision ?: "-", selected.identity?.let(::digest) ?: "-").joinToString(":")
        StorageItem(id, (if (selected.category == StorageCategory.OFFLINE_MESSAGES) selected.subject else selected.name).orEmpty(),
            selected.folderName, selected.bytes, revision != null)
    }

    fun eligible(row: ManagedPart, account: LegacyAccount? = currentAccount()): Boolean =
        account != null && account.isFinishedSetup && account.incomingServerSettings.type == Protocols.IMAP &&
            row.folder != account.draftsFolderId && row.safe && row.epoch in 1..4294967295L &&
            (row.uid?.toLongOrNull() ?: 0L) in 1..4294967295L && row.bytes != null && row.bytes > 0 &&
            (row.location != DataLocation.ON_DISK || (row.identity != null && row.exclusiveFile)) &&
            (row.category == StorageCategory.OFFLINE_MESSAGES || row.section?.matches(IMAP_PART) == true)

    fun remove(category: StorageCategory, handle: String, stillAllowed: () -> Boolean): Boolean {
        if (database.isInTransactionOnCurrentThread) return false
        val fields = handle.split(':', limit = 5)
        if (fields.size != 5 || fields[0] != currentAccount()?.id.toString()) return false
        val id = fields[1].toLongOrNull()?.takeIf { it > 0 } ?: return false
        val disk = database.execute(true) { db ->
            if (!stillAllowed()) return@execute null
            val row = query(db, "p.id = ?", arrayOf(id.toString()), 1).singleOrNull() ?: return@execute null
            val account = currentAccount() ?: return@execute null
            if (!eligible(row, account) || row.category != category || scope(row, account) != fields[2] || row.revision != fields[3] ||
                (row.identity?.let(::digest) ?: "-") != fields[4]) return@execute null
            if (!stillAllowed()) return@execute null
            if (row.location == DataLocation.ON_DISK) {
                db.execSQL("CREATE TABLE IF NOT EXISTS storage_cache_retirements(part_id INTEGER PRIMARY KEY, identity TEXT NOT NULL)")
                db.execSQL("INSERT OR REPLACE INTO storage_cache_retirements VALUES (?,?)", arrayOf<Any>(id, checkNotNull(row.identity)))
            }
            val values = ContentValues().apply {
                put("data_location", DataLocation.MISSING)
                putNull("data")
            }
            check(db.update("message_parts", values, "id=?", arrayOf(id.toString())) == 1)
            if (category == StorageCategory.OFFLINE_MESSAGES) {
                val flags = db.rawQuery("SELECT flags FROM messages WHERE id=?", arrayOf(row.message.toString())).use {
                    check(it.moveToFirst())
                    it.getString(0).orEmpty().split(',').filter { flag ->
                        flag.isNotEmpty() && flag != "X_DOWNLOADED_FULL" && flag != "X_DOWNLOADED_PARTIAL"
                    }
                }
                db.delete("messages_fulltext", "docid=?", arrayOf(row.message.toString()))
                check(db.update("messages", ContentValues().apply { put("flags", flags.joinToString(",")) },
                    "id=?", arrayOf(row.message.toString())) == 1)
            }
            row.location == DataLocation.ON_DISK
        } ?: return false
        if (disk) {
            // The logical selection committed. Notify readers even if a later pass must retry physical retirement.
            try { finishRetirement(id) } catch (_: java.io.IOException) { }
        }
        return true
    }

    /** A crash or filesystem failure after the SQL commit leaves a bounded, resumable cleanup.
     * The numeric filename may be reused by a subsequent fetch, so both its owner and identity are checked
     * under a fresh database writer transaction before unlinking. */
    fun resumeRetirements() {
        if (database.isInTransactionOnCurrentThread) return
        val ids = database.execute(false) { db ->
            val exists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='storage_cache_retirements'", null)
                .use { it.moveToFirst() }
            if (!exists) return@execute emptyList<Long>()
            db.rawQuery("SELECT part_id FROM storage_cache_retirements ORDER BY part_id LIMIT 40", null)
                .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
        }
        ids.forEach(::finishRetirement)
    }

    private fun finishRetirement(id: Long): Boolean = database.execute(true) { db ->
        val args = arrayOf(id.toString())
        val pending = db.rawQuery(
            "SELECT r.identity,p.data_location FROM storage_cache_retirements r LEFT JOIN message_parts p ON p.id=r.part_id WHERE r.part_id=?",
            args,
        ).use { c -> if (c.moveToFirst()) c.getString(0) to (if (c.isNull(1)) null else c.getInt(1)) else null }
            ?: return@execute false
        val attr = attribute(id)
        val stillOwnsFile = pending.second == DataLocation.ON_DISK
        val same = attr != null && identity(attr, links(id)) == pending.first
        if (!stillOwnsFile && same && !file(id).delete()) return@execute false
        db.delete("storage_cache_retirements", "part_id=?", args)
        !stillOwnsFile && (attr == null || same)
    }

    private fun query(db: SQLiteDatabase, where: String, args: Array<String>, count: Int): List<ManagedPart> {
        require(count in 1..256)
        return db.rawQuery("$QUERY AND $where ORDER BY p.id LIMIT $count", args).use { cursor ->
            buildList { while (cursor.moveToNext()) add(part(cursor)) }
        }
    }

    private fun part(c: Cursor): ManagedPart {
        val id = c.getLong(0)
        val location = c.getInt(10)
        val attr = if (location == DataLocation.ON_DISK) attribute(id) else null
        val links = if (attr == null) null else links(id)
        return ManagedPart(id,c.getLong(1),c.getLong(2),c.getLong(3),c.getString(4),c.getString(5),c.getString(6),
            c.getString(7),c.getLong(8),c.getString(9),location,
            if (location == DataLocation.ON_DISK) attr?.size() ?: 0L else c.getLong(11),
            c.getLong(12),c.getString(13),c.getInt(14)==1,c.getString(15),
            attr?.let { identity(it, links) }, c.getInt(16) == 1, c.getString(17), attr == null || links == 1L)
    }

    private fun identity(attr: BasicFileAttributes, links: Long?): String? = attr.fileKey()?.let { key ->
        "$key/${attr.size()}/${attr.lastModifiedTime()}/$links"
    }

    private fun scope(row: ManagedPart, account: LegacyAccount): String {
        val server = account.incomingServerSettings
        val fields = listOf(server.type, server.host.orEmpty(), server.port.toString(), server.username.orEmpty(),
            row.message.toString(), row.root.toString(), row.folder.toString(), row.folderServerId.orEmpty(),
            row.uid.orEmpty(), row.epoch.toString())
        val value = fields.joinToString("") { "${it.length}:$it" }
        return digest(value)
    }

    private fun digest(value: String): String =
        android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)

    private fun file(id: Long) = File(files.getAttachmentDirectory(), id.toString())

    private fun links(id: Long): Long = storageLinkCount(file(id).toPath())

    private fun attribute(id: Long): BasicFileAttributes? {
        val root = files.getAttachmentDirectory().toPath()
        if (Files.notExists(root, NOFOLLOW_LINKS)) return null
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) throw java.io.IOException("Mail storage unavailable")
        val path = file(id).toPath()
        return try {
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
                if (!it.isRegularFile) throw java.io.IOException("Mail payload unavailable")
            }
        } catch (_: java.nio.file.NoSuchFileException) {
            null
        }
    }

    private companion object {
        val IMAP_PART = Regex("[1-9][0-9]{0,8}(\\.[1-9][0-9]{0,8}){0,30}")
        val ATTACHMENT_DISPOSITION = """(instr(lower(CAST(p.header AS TEXT)), 'content-disposition: attachment') > 0
                 OR instr(lower(CAST(p.header AS TEXT)), 'filename=') > 0)"""
        val DISK_QUERY = """
            SELECT p.id, p.mime_type, substr(p.display_name,1,160),
                CASE WHEN substr(p.mime_type,1,5) = 'text/' COLLATE NOCASE THEN $ATTACHMENT_DISPOSITION ELSE 0 END
            FROM message_parts p WHERE p.data_location = ${DataLocation.ON_DISK}
        """.trimIndent()
        val QUERY = """
            SELECT p.id,m.id,p.root,m.folder_id,m.uid,substr(p.display_name,1,160),substr(m.subject,1,160),
                substr(f.name,1,160),m.internal_date,p.mime_type,p.data_location,length(p.data),
                e.value_integer,p.server_extra,
                (m.empty=0 AND m.deleted=0 AND f.local_only=0 AND f.type IN ('regular','inbox','sent','archive','spam','trash')
                 AND instr(',' || upper(COALESCE(m.flags,'')) || ',', ',DRAFT,')=0
                 AND instr(',' || upper(COALESCE(m.flags,'')) || ',', ',X_DRAFT_OPENPGP_INLINE,')=0
                 AND instr(upper(COALESCE(m.flags,'')), 'X_SEND_')=0
                 AND instr(upper(COALESCE(m.flags,'')), 'X_REMOTE_COPY_STARTED')=0
                 AND instr(upper(COALESCE(m.flags,'')), 'X_MIGRATED_FROM_V50')=0
                 AND instr(upper(COALESCE(m.flags,'')), 'X_SUBJECT_DECRYPTED')=0
                 AND (p.server_extra IS NULL OR NOT EXISTS (SELECT 1 FROM message_parts sibling
                      WHERE sibling.root=p.root AND sibling.id!=p.id AND sibling.server_extra=p.server_extra))
                 AND length(f.server_id)>0 AND m.encryption_type IS NULL AND COALESCE(m.preview_type,'') != 'encrypted'
                 AND NOT EXISTS (SELECT 1 FROM messages alias WHERE alias.folder_id=m.folder_id AND alias.uid=m.uid AND alias.id!=m.id)
                 AND NOT EXISTS (SELECT 1 FROM messages alias WHERE alias.message_part_id=p.root AND alias.id!=m.id)
                 AND NOT EXISTS (SELECT 1 FROM pending_commands)
                 AND NOT EXISTS (SELECT 1 FROM outbox_state o WHERE o.message_id=m.id)
                 AND NOT EXISTS (SELECT 1 FROM compose_actions a WHERE a.state IN ('prepared','queued')
                     AND (a.draft_id=m.id OR a.queued_message_id=m.id))
                 AND NOT EXISTS (SELECT 1 FROM message_parts s WHERE s.root=p.root AND
                     (instr(lower(CAST(s.header AS TEXT)), 'x-k9mail-identity:') > 0 OR lower(s.mime_type) IN ('multipart/encrypted','multipart/signed') OR lower(s.mime_type) LIKE '%pgp%'
                      OR lower(s.mime_type) LIKE '%pkcs7%'))), r.revision,
                $ATTACHMENT_DISPOSITION, f.server_id
            FROM message_parts p JOIN messages m ON m.message_part_id=p.root JOIN folders f ON f.id=m.folder_id
            LEFT JOIN folder_extra_values e ON e.folder_id=f.id AND e.name='imapUidValidity'
            LEFT JOIN storage_part_reviews r ON r.part_id=p.id
            WHERE p.data_location IN (1,2) AND NOT EXISTS (SELECT 1 FROM messages earlier WHERE earlier.message_part_id=p.root AND earlier.id<m.id)
        """.trimIndent()
        // Only measure and classify payloads. Skip consent tokens, names, subjects, and recovery eligibility scans.
        val MEASURE_QUERY = """
            SELECT p.id, 0, p.root, 0, NULL, substr(p.display_name,1,160), NULL, NULL, 0,
                p.mime_type,p.data_location,length(p.data), 0, NULL, 0, NULL, $ATTACHMENT_DISPOSITION, NULL
            FROM (SELECT DISTINCT m.message_part_id AS root FROM messages m JOIN folders f ON f.id=m.folder_id) owners
            JOIN message_parts p ON p.root=owners.root WHERE p.data_location IN (1,2)
        """.trimIndent()
    }
}
