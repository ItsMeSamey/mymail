package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import app.smallthings.email.android.R
import app.smallthings.email.compat.html.cleaner.RenderedMessageCache
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.mailstore.StorageFilesProviderFactory
import app.smallthings.email.legacy.provider.AttachmentTempFileProvider
import app.smallthings.email.legacy.view.ReaderImageStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class DefaultLocalStorageManager(
    private val context: Context,
    private val accounts: LegacyAccountManager,
    private val files: StorageFilesProviderFactory,
    private val parts: MailPartStorage,
    private val images: () -> ReaderImageStore,
) : LocalStorageManager {
    private val platform = PackageStorageUsage(context)
    private val mailCategories = setOf(StorageCategory.ATTACHMENTS, StorageCategory.OFFLINE_MESSAGES)
    private data class Group(val path: File, val label: String, val detail: String? = null, val childId: String? = null)

    private fun databases(allowed: Set<String>? = null) = accounts.findAll().filter { allowed == null || it.id.toString() in allowed }.flatMap { account ->
        val db = files.createStorageFilesProvider(account.id).getDatabaseFile()
        listOf("", "-wal", "-shm", "-journal").map { suffix ->
            Group(File(db.path + suffix), db.name + suffix, account.name)
        }
    }

    override suspend fun overview(): StorageOverview = measure(null)

    override suspend fun readApprovedOverview(accounts: Set<String>): StorageOverview = measure(accounts)

    private suspend fun measure(readOnlyAccounts: Set<String>?): StorageOverview = withContext(Dispatchers.IO) {
        val usage = available { parts.usage(readOnlyAccounts) }
        val raw = available { measureLocalFiles(databases(readOnlyAccounts).map { it.path }) }
        val databases = if (raw != null && usage != null && raw >= usage.inline) raw - usage.inline else null
        reconcileStorage(platform.read(), available { measureLocalFiles(platform.installedApks()) },
            databases, usage?.attachments, usage?.bodies, available { measureLocalFiles(listOf(ReaderImageStore.cacheDirectory(context))) },
            usage?.eligible.orEmpty(), available { RenderedMessageCache.snapshotBytes() })
    }

    override suspend fun list(category: StorageCategory, after: String?): StoragePage = withContext(Dispatchers.IO) {
        if (category == StorageCategory.RENDERED_MESSAGES) {
            val bytes = RenderedMessageCache.snapshotBytes()
            val items = if (bytes == 0L || after != null) emptyList() else listOf(
                StorageItem("rendered-layouts", context.getString(R.string.storage_rendered_files), null, bytes, true, browsable = true),
            )
            return@withContext StoragePage(items, null)
        }
        if (category in mailCategories) return@withContext parts.page(category, after)
        if (category == StorageCategory.REMOTE_IMAGES) {
            val entries = images().pageEntries(after, 41)
            val items = entries.take(40).map { StorageItem(it.id, "${it.mimeType} · ${it.key.take(12)}",
                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.modifiedAtMillis)), it.bytes, true) }
            return@withContext StoragePage(items, if (entries.size > 40) entries[39].key else null)
        }
        val roots = when (category) {
            StorageCategory.APP_CODE -> platform.installedApks().map { Group(it, it.name) }
            StorageCategory.MAIL_DATABASES -> databases()
            StorageCategory.OTHER_CACHE -> listOf(Group(context.cacheDir, "Application cache", childId = ProtectedStorageFiles.CACHE),
                Group(context.codeCacheDir, "Code cache")) +
                context.externalCacheDirs.filterNotNull().map { Group(it, "External cache") }
            StorageCategory.OTHER_DATA -> listOf(Group(context.filesDir, "Application files", childId = ProtectedStorageFiles.DATA),
                Group(File(context.applicationInfo.dataDir, "shared_prefs"), "Preferences"),
                Group(context.noBackupFilesDir, "Private application data")) +
                context.getExternalFilesDirs(null).filterNotNull().map { Group(it, "External application files") }
            else -> error("Unknown storage category")
        }.distinctBy { it.path.absolutePath }
        val skip = after?.toInt()?.also { require(it >= 0) } ?: 0
        val groups = roots.filter { !java.nio.file.Files.notExists(it.path.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) }
            .drop(skip).take(41)
        val rows = groups.take(40).mapIndexed { index, group ->
            val excluded = if (category == StorageCategory.OTHER_CACHE) {
                arrayOf(ReaderImageStore.cacheDirectory(context), RenderedMessageCache.cacheDirectory(context))
            } else emptyArray()
            StorageItem(group.childId ?: "${category.name}:${skip + index}", group.label, group.detail,
                available { measureLocalFiles(listOf(group.path), *excluded) }, false, group.childId != null)
        }
        StoragePage(rows, if (groups.size > 40) (skip + rows.size).toString() else null)
    }

    override suspend fun listGroup(category: StorageCategory, id: String, after: String?): StoragePage =
        withContext(Dispatchers.IO) {
            if (category == StorageCategory.RENDERED_MESSAGES) {
                require(id == "rendered-layouts")
                val files = RenderedMessageCache.page(after, 41)
                val rows = files.take(40).map { file ->
                    StorageItem(file.id, context.getString(R.string.storage_rendered_file, file.id.takeLast(12)), null, file.bytes, false)
                }
                StoragePage(rows, if (files.size > 40) rows.last().id else null)
            } else {
                ProtectedStorageFiles(context.cacheDir, context.filesDir).page(category, id, after)
            }
        }

    override suspend fun remove(category: StorageCategory, id: String): Boolean = when (category) {
        in mailCategories -> StorageQuotaMaintenance.removeWhileIdle { parts.remove(category, id) }
        StorageCategory.RENDERED_MESSAGES -> withContext(Dispatchers.IO) {
            if (id != "rendered-layouts") false else {
                RenderedMessageCache.clear()
                true
            }
        }
        StorageCategory.REMOTE_IMAGES -> images().removeEntry(id)
        StorageCategory.OTHER_CACHE -> withContext(Dispatchers.IO) {
            AttachmentTempFileProvider.removeExpiredCopy(context.cacheDir, id)
        }
        else -> false
    }

    private inline fun <T> available(read: () -> T): T? = try { read() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }
}
