package app.smallthings.email.compat.feature.account.setup.navigation

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.oauth.ui.fake.FakeAccountOAuthViewModel
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryValidator
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryViewModel
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountViewModel
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.core.ui.navigation.NativeNavigationHost
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class AccountSetupNavHostTest {
    private val stage = InMemoryAccountStateRepository()
    private var createModels = 0
    private var createRequests = 0

    @Before
    fun setUp() {
        startKoin {
            modules(module {
                single<BrandNameProvider> { object : BrandNameProvider { override val brandName = "Email" } }
                factory {
                    AccountAutoDiscoveryViewModel(
                        validator = AccountAutoDiscoveryValidator(),
                        getAutoDiscovery = { error("Discovery should not run without input") },
                        accountStateRepository = stage,
                        oAuthViewModel = FakeAccountOAuthViewModel(),
                    )
                }
                factory {
                    createModels++
                    CreateAccountViewModel(
                        createAccount = {
                            createRequests++
                            awaitCancellation()
                        },
                        accountStateRepository = stage,
                    )
                }
            })
        }
    }

    @After
    fun tearDown() = stopKoin()

    @Test
    fun coldRestoreRestartsInsteadOfCreatingAnAccountFromEmptyStage() {
        val saved = Bundle()
        Robolectric.buildActivity(SetupActivity::class.java).setup().use { controller ->
            enterCreation(controller.get())
            controller.saveInstanceState(saved)
        }
        stage.clear()

        Robolectric.buildActivity(SetupActivity::class.java).setup(saved).use { controller ->
            controller.get().attachHost()
            awaitStartedDestination(controller.get().host)
            assertEquals(NESTED_NAVIGATION_AUTO_CONFIG, controller.get().host.currentRoute)
            assertEquals(1, controller.get().host.backStackSize)
            assertEquals(1, createModels)
            assertEquals(1, createRequests)
        }
    }

    @Test
    fun recreationWithRetainedOwnerKeepsInFlightCreation() {
        Robolectric.buildActivity(SetupActivity::class.java).setup().use { controller ->
            enterCreation(controller.get())
            controller.recreate()
            controller.get().attachHost()
            awaitStartedDestination(controller.get().host)

            assertEquals("create-account", controller.get().host.currentRoute)
            assertEquals(2, controller.get().host.backStackSize)
            assertEquals(1, createModels)
            assertEquals(1, createRequests)
        }
    }

    private fun enterCreation(activity: SetupActivity) {
        activity.attachHost()
        stage.setEmailAddress("fixture@example.invalid")
        activity.host.navigate("create-account")
        awaitStartedDestination(activity.host) { createRequests == 1 }
        assertEquals(1, createModels)
        assertEquals(1, createRequests)
    }

    private fun awaitStartedDestination(host: NativeNavigationHost, ready: () -> Boolean = { true }) {
        val main = Looper.getMainLooper()
        val shadow = shadowOf(main)
        var reachedCheckpoint = false
        assertTrue(Handler(main).post { reachedCheckpoint = true })

        // Dispatch individual tasks because a live native progress indicator can keep posting frames.
        repeat(128) {
            val destination = host.getChildAt(0)
            val started = destination?.findViewTreeLifecycleOwner()?.lifecycle?.currentState
                ?.isAtLeast(Lifecycle.State.STARTED) == true
            if (reachedCheckpoint && destination?.isAttachedToWindow == true && started && ready()) return
            shadow.runOneTask()
        }
        throw AssertionError(
            "Setup destination did not become ready after 128 main-looper tasks " +
                "(route=${host.currentRoute}, models=$createModels, requests=$createRequests)",
        )
    }

    class SetupActivity : ComponentActivity() {
        lateinit var host: NativeNavigationHost
            private set

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            host = AccountSetupNavHost(this, this, onBack = {}, onFinish = {}) as NativeNavigationHost
        }

        fun attachHost() {
            // ActivityController drains the looper while making the activity visible.
            // Attach the real wizard after that drain so its animation is pumped one task at a time.
            setContentView(host)
        }
    }
}
