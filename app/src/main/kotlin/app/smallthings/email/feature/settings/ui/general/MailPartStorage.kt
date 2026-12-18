package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.backend.StorageBackend
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.StorageFilesProviderFactory
import app.smallthings.email.legacy.storage.messages.ManagedMailParts
import app.smallthings.email.legacy.storage.messages.ManagedPart
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class PartUsage(val attachments: Long?, val bodies: Long?, val inline: Long,
    val eligible: Map<StorageCategory, Long>)

internal class MailPartStorage(
    private val accounts: LegacyAccountManager, private val stores: LocalStoreProvider,
    private val files: StorageFilesProviderFactory,
) : MailPartQuotaStore {
    private val categories = setOf(StorageCategory.ATTACHMENTS, StorageCategory.OFFLINE_MESSAGES)

    private fun owner(account: LegacyAccount): ManagedMailParts? {
        val roots = files.createStorageFilesProvider(account.id)
        val db = try {
            Files.readAttributes(roots.getDatabaseFileForReading().toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) { return null }
        if (!db.isRegularFile || db.size() == 0L) throw IOException("Mail store unavailable")
        return ManagedMailParts({ stores.getInstance(account.id).database }, roots) { accounts.findById(account.id) }
    }

    private suspend fun walk(
        readOnlyAccounts: Set<String>? = null,
        snapshot: List<LegacyAccount> = accounts.findAll(),
        visit: (LegacyAccount, ManagedMailParts, ManagedPart) -> Unit,
    ) {
        val context = coroutineContext
        for (account in snapshot) {
            context.ensureActive()
            if (readOnlyAccounts != null && account.id.toString() !in readOnlyAccounts) continue
            val store = owner(account) ?: continue
            val consume: (ManagedPart) -> Unit = { row -> context.ensureActive(); visit(account, store, row) }
            if (readOnlyAccounts == null) {
                store.resumeRetirements()
                store.visit(consume)
            } else store.visitReadOnly(consume)
        }
    }

    suspend fun diskCategories(): Map<File, StorageCategory> = buildMap {
        val active = coroutineContext
        for (account in accounts.findAll()) {
            active.ensureActive()
            owner(account)?.visitDiskCategories { path, category ->
                active.ensureActive()
                put(path, category)
            }
        }
    }

    suspend fun usage(readOnlyAccounts: Set<String>? = null): PartUsage = withContext(Dispatchers.IO) {
        val counter = StorageBackend.PartCounter()
        walk(readOnlyAccounts) { account, store, row ->
            val bytes = row.bytes ?: throw IOException("Mail payload size unavailable")
            counter.add(bytes, row.category, row.exclusiveFile, row.location == 1, store.eligible(row, account))
        }
        counter.finish()
    }

    private data class Candidate(val store: ManagedMailParts, val row: ManagedPart)

    override suspend fun plan(category: StorageCategory, limit: Int, targetBytes: Long): MailQuotaPlan = withContext(Dispatchers.IO) {
        require(category in categories && limit in 1..100 && targetBytes >= 0)
        val snapshot = accounts.findAll()
        val ranks = snapshot.map { it.id }.distinct().sortedBy { it.toString() }
            .withIndex().associate { it.value to it.index.toLong() }
        val oldest = QuotaCandidateWindow<Candidate>(limit)
        var total = 0L
        walk(snapshot = snapshot) { account, store, row ->
            if (row.category == category && store.eligible(row, account)) {
                total = Math.addExact(total, checkNotNull(row.bytes))
                oldest.add(row.date, ranks.getValue(account.id), row.id, Candidate(store, row))
            }
        }
        val candidates = if (total <= targetBytes) emptyList() else oldest.finish()
                .map { it.store.item(it.row) }.filter { it.removable }
        MailQuotaPlan(total, candidates)
    }

    suspend fun page(category: StorageCategory, after: String?): StoragePage = withContext(Dispatchers.IO) {
        require(category in categories)
        val cursor = after?.split(':', limit = 2)
        val id = cursor?.firstOrNull()
        val start = cursor?.let { require(it.size == 2); it[1].toLong().also { n -> require(n >= 0) } } ?: 0L
        val items = mutableListOf<StorageItem>()
        var last: String? = null
        for (account in accounts.findAll().sortedBy { it.id.toString() }) {
            val accountId = account.id.toString()
            if (id != null && accountId < id) continue
            val store = owner(account) ?: continue
            var position = if (accountId == id) start else 0L
            do {
                coroutineContext.ensureActive()
                val rows = store.batch(position, 64)
                for (row in rows) {
                    position = row.id
                    if (row.category != category) continue
                    if (items.size == 40) return@withContext StoragePage(items, last)
                    items += store.item(row)
                    last = "$accountId:$position"
                }
            } while (rows.size == 64)
        }
        StoragePage(items, null)
    }

    override suspend fun remove(category: StorageCategory, id: String, stillAllowed: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (category !in categories || id.length > 240) return@withContext false
            val account = accounts.findAll().singleOrNull { it.id.toString() == id.substringBefore(':') } ?: return@withContext false
            val store = owner(account) ?: return@withContext false
            val removed = store.remove(category, id, stillAllowed)
            if (removed) stores.getInstance(account.id).notifyChange()
            removed
        }
}

/** Keep all row objects in the store adapter. Native receives only bounded ranking keys. */
internal class QuotaCandidateWindow<T>(private val limit: Int) {
    init { require(limit in 1..100) }
    private var rows = ArrayList<T>(limit + BATCH)
    private var spare = ArrayList<T>(limit + BATCH)
    private val keys = LongArray((limit + BATCH) * 3)
    private val retainedKeys = LongArray(limit * 3)
    private val winners = IntArray(limit)
    private var added = 0

    fun add(date: Long, accountRank: Long, id: Long, row: T) {
        val slot = rows.size * 3
        keys[slot] = date
        keys[slot + 1] = accountRank
        keys[slot + 2] = id
        rows.add(row)
        if (++added == BATCH) compact()
    }

    fun finish(): List<T> {
        if (added != 0) compact()
        return rows
    }

    private fun compact() {
        val count = StorageBackend.quotaOldest(keys, rows.size, winners)
        for (i in 0 until count) {
            val ordinal = winners[i]
            spare.add(rows[ordinal])
            keys.copyInto(retainedKeys, i * 3, ordinal * 3, ordinal * 3 + 3)
        }
        retainedKeys.copyInto(keys, endIndex = count * 3)
        rows.clear()
        val empty = rows
        rows = spare
        spare = empty
        added = 0
    }

    private companion object { const val BATCH = 128 }
}
