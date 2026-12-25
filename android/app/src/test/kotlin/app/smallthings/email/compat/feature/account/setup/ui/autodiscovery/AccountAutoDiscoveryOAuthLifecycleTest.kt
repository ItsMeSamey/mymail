package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.input.BooleanInputField
import app.smallthings.email.core.validation.input.StringInputField
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import java.time.Duration
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class AccountAutoDiscoveryOAuthLifecycleTest {
    private val frameInterval = Duration.ofMillis(16)
    private var previousFrameDelay: Duration? = null
    private var previouslyPaused = false

    private fun paceFrames() {
        previouslyPaused = ShadowChoreographer.isPaused()
        previousFrameDelay = ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(frameInterval)
    }

    @After
    fun restoreFrameClock() {
        previousFrameDelay?.let { delay ->
            ShadowChoreographer.setFrameDelay(delay)
            ShadowChoreographer.setPaused(previouslyPaused)
        }
    }

    @Test
    fun `edited email launches under its current key and receives the result after registry restoration`() {
        val firstController = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val secondController = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val firstActivity = firstController.get()
        val secondActivity = secondController.get()
        val firstRegistry = RecordingRegistry()
        val oauthModel = OAuthModel()
        val setupModel = SetupModel(oauthModel)
        try {
            paceFrames()
            setupModel.showOAuth("first@example.test")
            val firstScreen = screen(RegistryContext(firstActivity, firstRegistry), firstActivity, setupModel)
            firstActivity.setContentView(firstScreen)
            advanceFrame()
            val firstChild = firstScreen.findViewWithTag<View>("AccountOAuthContent")
            assertThat(firstChild.isAttachedToWindow).isTrue()

            setupModel.initState(AccountAutoDiscoveryContract.State())
            advanceFrame()
            assertThat(firstChild.parent == null).isTrue()
            assertThat(!firstChild.isAttachedToWindow).isTrue()

            setupModel.showOAuth("second@example.test")
            advanceFrame()
            val secondChild = firstScreen.findViewWithTag<View>("AccountOAuthContent")
            assertThat(secondChild !== firstChild).isTrue()
            // The renderer retains retry and provider controls under GONE ancestors.
            // Require one actually shown action; hidden controls are not additional sign-in routes.
            val signIn = secondChild.buttons().filter { it.isShown }.single()
            assertThat(signIn.isAttachedToWindow).isTrue()
            assertThat(signIn.isEnabled).isTrue()
            assertThat(firstRegistry.launches).isEqualTo(emptyList<Int>())
            assertThat(signIn.performClick()).isTrue()
            advanceFrame()
            val requestCode = firstRegistry.launches.single()

            // Persist the real registry's key/request-code and in-flight-launch mappings.
            // The fake transport opens no external Activity or browser.
            val savedRegistry = Bundle()
            firstRegistry.onSaveInstanceState(savedRegistry)
            firstActivity.setContentView(FrameLayout(firstActivity))
            advanceFrame()
            val restoredRegistry = RecordingRegistry()
            restoredRegistry.onRestoreInstanceState(savedRegistry)
            secondActivity.setContentView(screen(
                RegistryContext(secondActivity, restoredRegistry), secondActivity, setupModel,
            ))
            advanceFrame()

            val result = Intent("test.synthetic.oauth.result").putExtra("marker", "second")
            assertThat(restoredRegistry.dispatchResult(requestCode, Activity.RESULT_OK, result)).isTrue()
            advanceFrame()
            assertThat(oauthModel.deliveries).isEqualTo(listOf("second@example.test:second"))

            // Reattaching the restored screen cannot replay an already delivered result.
            secondActivity.setContentView(FrameLayout(secondActivity))
            secondActivity.setContentView(screen(
                RegistryContext(secondActivity, restoredRegistry), secondActivity, setupModel,
            ))
            advanceFrame()
            assertThat(oauthModel.deliveries).isEqualTo(listOf("second@example.test:second"))
            assertThat(firstRegistry.launches).isEqualTo(listOf(requestCode))
            assertThat(restoredRegistry.launches).isEqualTo(emptyList<Int>())
        } finally {
            firstActivity.setContentView(FrameLayout(firstActivity))
            secondActivity.setContentView(FrameLayout(secondActivity))
            firstController.pause().stop().destroy()
            secondController.pause().stop().destroy()
        }
    }

    @Test
    fun `old browser cancellation cannot target a later attempt for the same email`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val registry = RecordingRegistry()
        val oauth = OAuthModel()
        val setup = SetupModel(oauth)
        try {
            paceFrames()
            setup.showOAuth("a@example.test")
            val root = screen(RegistryContext(activity, registry), activity, setup)
            activity.setContentView(root)
            advanceFrame()
            root.findViewWithTag<View>("AccountOAuthContent").buttons().single { it.isShown }.performClick()
            advanceFrame()
            val oldRequest = registry.launches.single()

            setup.initState(AccountAutoDiscoveryContract.State())
            advanceFrame()
            setup.showOAuth("b@example.test")
            advanceFrame()
            setup.initState(AccountAutoDiscoveryContract.State())
            advanceFrame()
            setup.showOAuth("a@example.test")
            advanceFrame()
            assertThat(registry.dispatchResult(
                oldRequest, Activity.RESULT_CANCELED,
                Intent("test.synthetic.old").putExtra("marker", "obsolete"),
            )).isTrue()
            advanceFrame()
            assertThat(oauth.deliveries).isEqualTo(emptyList<String>())

            root.findViewWithTag<View>("AccountOAuthContent").buttons().single { it.isShown }.performClick()
            advanceFrame()
            val currentRequest = registry.launches.last()
            assertThat(currentRequest != oldRequest).isTrue()
            assertThat(registry.dispatchResult(
                currentRequest, Activity.RESULT_OK,
                Intent("test.synthetic.current").putExtra("marker", "current"),
            )).isTrue()
            advanceFrame()
            assertThat(oauth.deliveries).isEqualTo(listOf("a@example.test:current"))
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    private fun screen(context: Context, owner: ComponentActivity, model: SetupModel): View =
        AccountAutoDiscoveryScreen(
            context, owner, onNext = {}, onBack = {},
            viewModel = model,
            brandNameProvider = object : BrandNameProvider { override val brandName = "Email" },
        )

    private class RegistryContext(
        base: Context,
        override val activityResultRegistry: ActivityResultRegistry,
    ) : ContextWrapper(base), ActivityResultRegistryOwner

    private class RecordingRegistry : ActivityResultRegistry() {
        val launches = mutableListOf<Int>()
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            launches += requestCode
        }
    }

    private class SetupModel(
        override val oAuthViewModel: OAuthModel,
    ) : BaseViewModel<AccountAutoDiscoveryContract.State, AccountAutoDiscoveryContract.Event,
        AccountAutoDiscoveryContract.Effect>(AccountAutoDiscoveryContract.State(), durableEffects = true),
        AccountAutoDiscoveryContract.ViewModel {
        override fun event(event: AccountAutoDiscoveryContract.Event) = Unit
        override fun initState(state: AccountAutoDiscoveryContract.State) = updateState { state }

        fun showOAuth(email: String) {
            oAuthViewModel.initState(AccountOAuthContract.State(hostname = "example.test", emailAddress = email))
            initState(AccountAutoDiscoveryContract.State(
                configStep = AccountAutoDiscoveryContract.ConfigStep.OAUTH,
                emailAddress = StringInputField(value = email),
                configurationApproved = BooleanInputField(value = true),
                isNextButtonVisible = false,
            ))
        }
    }

    private class OAuthModel : BaseViewModel<AccountOAuthContract.State, AccountOAuthContract.Event,
        AccountOAuthContract.Effect>(AccountOAuthContract.State(), durableEffects = true),
        AccountOAuthContract.ViewModel {
        val deliveries = mutableListOf<String>()
        override var attemptId = java.util.UUID.randomUUID().toString()
            private set
        override fun invalidate() { attemptId = java.util.UUID.randomUUID().toString() }
        override fun initState(state: AccountOAuthContract.State) {
            invalidate()
            updateState { state }
        }
        override fun event(event: AccountOAuthContract.Event) {
            when (event) {
                AccountOAuthContract.Event.SignInClicked ->
                    emitEffect(AccountOAuthContract.Effect.LaunchOAuth(Intent("test.synthetic.oauth.request"), attemptId))
                is AccountOAuthContract.Event.OnOAuthResult -> if (event.attemptId == attemptId) {
                    deliveries.add(state.value.emailAddress + ":" + event.data?.getStringExtra("marker"))
                }
                else -> Unit
            }
        }
    }

    private fun advanceFrame() = shadowOf(Looper.getMainLooper()).idleFor(frameInterval)

    private fun View.buttons(): List<View> = buildList {
        if (isClickable && importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES) {
            add(this@buttons)
            return@buildList
        }
        if (this@buttons is ViewGroup) {
            for (index in 0 until childCount) addAll(getChildAt(index).buttons())
        }
    }
}
