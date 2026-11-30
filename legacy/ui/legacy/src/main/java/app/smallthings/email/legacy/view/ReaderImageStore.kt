package app.smallthings.email.legacy.view

import android.app.Application
import android.content.Context
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.android.ext.android.getKoin

internal class ReaderImageStore(context: Context, private val settings: () -> NetworkSettingsPreferenceManager) {
    private val app = context.applicationContext
    private val directory by lazy { cacheDirectory(app) }
    private val io = CoroutineScope(Dispatchers.IO)
    private val cacheRevision = MutableStateFlow(0L)
    val cacheRevisions = cacheRevision.asStateFlow()
    private val backend by lazy { ReaderImageCache(directory, settings().getConfig().remoteImageCacheSizeMiB * MIB) }
    private val observer by lazy {
        io.launch {
            settings().getConfigFlow().collect { config ->
                try {
                    backend.resize(config.remoteImageCacheSizeMiB * MIB)
                    cacheRevision.update { it + 1 }
                } catch (_: IOException) {
                    // The next cache operation can retry after a storage failure.
                }
            }
        }
    }
    val cache: ReaderImageCache
        get() {
            observer
            return backend
        }

    init {
        io.launch { if (directory.isDirectory) observer }
    }

    fun mayHaveEntries() = directory.isDirectory && cache.mayHaveEntries()

    fun contains(messageKey: String, url: String) = cache.contains(messageKey, url)

    companion object {
        private const val MIB = 1024L * 1024
        fun cacheDirectory(context: Context): File = File(context.cacheDir, "reader-images-v1")
        fun from(context: Context): ReaderImageStore = (context.applicationContext as Application).getKoin().get()
    }
}
