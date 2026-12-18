package app.smallthings.email.legacy.view

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import app.smallthings.email.core.preference.network.NetworkSettings
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class ReaderImageStoreStartupTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun attachesBeforeCreatingReaderCacheAndObservesExistingCache() {
        check(File(temporary.root, "reader-images-v1").mkdir())
        val app = LateApplication()
        val observerStarted = CountDownLatch(1)
        val subscriptions = AtomicInteger()
        val settings = object : NetworkSettingsPreferenceManager {
            override fun save(config: NetworkSettings) = Unit
            override fun getConfig() = NetworkSettings(remoteImageCacheSizeMiB = 16)
            override fun getConfigFlow() = flow {
                subscriptions.incrementAndGet()
                emit(getConfig())
                observerStarted.countDown()
            }
        }
        try {
            val failure = runCatching {
                startKoin {
                    androidContext(app)
                    modules(viewModule, module { single<NetworkSettingsPreferenceManager> { settings } })
                }
            }.exceptionOrNull()
            if (System.getProperty("reader.image.baseline") == "true") {
                assertTrue(generateSequence(failure) { it.cause }.any {
                    it is NullPointerException && it.stackTrace.any { f -> f.className.endsWith(".ReaderImageStore") }
                })
                return
            }
            if (failure != null) throw AssertionError("Reader store initialized during attach", failure)
            assertEquals(0, subscriptions.get())
            app.attach(temporary.root)
            app.onCreate()
            val store = GlobalContext.get().get<ReaderImageStore>()
            app.onCreate()
            assertSame(store, GlobalContext.get().get<ReaderImageStore>())
            assertTrue(observerStarted.await(5, TimeUnit.SECONDS))
            assertEquals(1, subscriptions.get())
        } finally {
            stopKoin()
        }
    }

    private class LateApplication : Application() {
        fun attach(cacheRoot: File) {
            super.attachBaseContext(object : ContextWrapper(RuntimeEnvironment.getApplication()) {
                override fun getApplicationContext(): Context = this@LateApplication
                override fun getCacheDir(): File = cacheRoot
            })
        }

        override fun onCreate() {
            super.onCreate()
            Class.forName("app.smallthings.email.legacy.view.KoinModuleKt")
                .getMethod("initializeReaderImageStore", Application::class.java).invoke(null, this)
        }
    }
}
