package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.backend.StorageBackend
import app.smallthings.email.feature.search.sql.LocalQuery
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

private enum class PartSql {
    MEASURE, DISK, VISIT, BATCH, BY_ID, REVIEW, START, RETIRE, DETACH, FLAGS, UNINDEX, UPDATE_FLAGS,
    HAS_PENDING, PENDING, FILE, FINISH;

    val sql by lazy { LocalQuery.statement(46, name) }
}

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
    suspend fun visitReadOnly(consume: (ManagedPart) -> Unit) = readRows(PartSql.MEASURE.sql) { consume(part(it)) }

    suspend fun visitDiskCategories(consume: (File, StorageCategory) -> Unit) {
        val directory = files.attachmentsForInspection()
        readRows(PartSql.DISK.sql) { row ->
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
        require(count in 1..256)
        val args = arrayOf(currentAccount()?.id.toString(), after.toString(), count.toString())
        db.rawQuery(PartSql.BATCH.sql, args).use { cursor ->
            buildList { while (cursor.moveToNext()) add(part(cursor)) }
        }
    }

    fun visit(consume: (ManagedPart) -> Unit) {
        database.execute(false) { db ->
            db.rawQuery(PartSql.VISIT.sql, arrayOf(currentAccount()?.id.toString())).use { c ->
                while (c.moveToNext()) consume(part(c))
            }
        }
    }

    fun item(part: ManagedPart): StorageItem = database.execute(true) { db ->
        val account = currentAccount()
        val row = byId(db, part.id, account)
        val selected = row ?: part
        val current = row != null && row.message == part.message && row.uid == part.uid && row.root == part.root &&
            row.location == part.location && row.identity == part.identity && row.bytes == part.bytes
        val revision = if (current && account != null && eligible(selected, account)) {
            selected.revision ?: UUID.randomUUID().toString().also {
                db.execSQL(PartSql.REVIEW.sql, arrayOf<Any>(selected.id, it))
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
        val action = database.execute(true) { db ->
            lateinit var row: ManagedPart
            lateinit var flags: String
            StorageBackend.runRetirement(physical = false) host@ { effect ->
                when (effect) {
                    0 -> return@host bit(stillAllowed())
                    1 -> {
                        val account = currentAccount() ?: return@host 0
                        if (fields[0] != account.id.toString()) return@host 0
                        row = byId(db, id, account) ?: return@host 0
                        if (!eligible(row, account) || row.category != category || scope(row, account) != fields[2] ||
                            row.revision != fields[3] || (row.identity?.let(::digest) ?: "-") != fields[4]
                        ) return@host 0
                        val latest = currentAccount() ?: return@host 0
                        return@host bit(latest.id == account.id && eligible(row, latest) && scope(row, latest) == fields[2])
                    }
                    2 -> return@host bit(row.location == DataLocation.ON_DISK)
                    3 -> db.execSQL(PartSql.START.sql)
                    4 -> db.execSQL(PartSql.RETIRE.sql, arrayOf<Any>(id, checkNotNull(row.identity)))
                    5 -> db.compileStatement(PartSql.DETACH.sql).use { stmt ->
                        stmt.bindLong(1, id)
                        stmt.bindLong(2, row.root)
                        stmt.bindLong(3, row.location.toLong())
                        stmt.bindString(4, fields[3])
                        stmt.bindLong(5, row.message)
                        stmt.bindLong(6, row.folder)
                        stmt.bindString(7, checkNotNull(row.uid))
                        check(stmt.executeUpdateDelete() == 1)
                    }
                    6 -> return@host bit(category == StorageCategory.OFFLINE_MESSAGES)
                    7 -> flags = db.rawQuery(PartSql.FLAGS.sql, arrayOf(row.message.toString())).use {
                        check(it.moveToFirst())
                        LocalQuery.clearDownload(it.getString(0))
                    }
                    8 -> db.execSQL(PartSql.UNINDEX.sql, arrayOf(row.message))
                    9 -> db.compileStatement(PartSql.UPDATE_FLAGS.sql).use { stmt ->
                        stmt.bindString(1, flags)
                        stmt.bindLong(2, row.message)
                        stmt.bindLong(3, row.root)
                        check(stmt.executeUpdateDelete() == 1)
                    }
                    else -> error("Invalid logical part retirement effect")
                }
                1
            }
        }
        // Any disk receipt is settled only after the original writer has committed.
        if (action == StorageBackend.RETIRE_DISK) {
            try { finishRetirement(id) } catch (_: java.io.IOException) { }
        }
        return action != 0
    }

    /** A crash or filesystem failure after the SQL commit leaves a bounded, resumable cleanup.
     * The numeric filename may be reused by a subsequent fetch, so both its owner and identity are checked
     * under a fresh database writer transaction before unlinking. */
    fun resumeRetirements() {
        if (database.isInTransactionOnCurrentThread) return
        val ids = database.execute(false) { db ->
            val exists = db.rawQuery(PartSql.HAS_PENDING.sql, null)
                .use { it.moveToFirst() }
            if (!exists) return@execute emptyList<Long>()
            db.rawQuery(PartSql.PENDING.sql, null)
                .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
        }
        ids.forEach(::finishRetirement)
    }

    private fun finishRetirement(id: Long): Boolean = database.execute(true) { db ->
        lateinit var pending: Pair<String?, Int?>
        var fileFacts = 0
        StorageBackend.runRetirement(physical = true) host@ { effect ->
            when (effect) {
                10 -> {
                    pending = db.rawQuery(PartSql.FILE.sql, arrayOf(id.toString())).use { c ->
                        if (c.moveToFirst()) c.getString(0) to (if (c.isNull(1)) null else c.getInt(1)) else null
                    } ?: return@host 0
                }
                11 -> {
                    val attr = attribute(id)
                    val stillOwnsFile = pending.second == DataLocation.ON_DISK
                    val same = attr != null && identity(attr, links(id)) == pending.first
                    fileFacts = bit(attr != null) or (bit(stillOwnsFile) shl 1) or (bit(same) shl 2)
                    return@host fileFacts
                }
                12 -> {
                    check(fileFacts == 5) // matching and unowned; consume the observation before unlink
                    fileFacts = 0
                    return@host bit(file(id).delete())
                }
                13 -> db.execSQL(PartSql.FINISH.sql, arrayOf<Any?>(id, pending.first))
                else -> error("Invalid physical part retirement effect")
            }
            1
        } == StorageBackend.RETIRED
    }

    private fun bit(value: Boolean): Int = if (value) 1 else 0

    private fun byId(db: SQLiteDatabase, id: Long, account: LegacyAccount?): ManagedPart? =
        db.rawQuery(PartSql.BY_ID.sql, arrayOf(account?.id.toString(), id.toString())).use {
            if (it.moveToFirst()) part(it) else null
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
    }
}
