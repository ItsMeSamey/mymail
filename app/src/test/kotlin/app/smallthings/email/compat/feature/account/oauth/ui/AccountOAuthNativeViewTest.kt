package app.smallthings.email.compat.feature.account.oauth.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.smallthings.email.compat.feature.account.oauth.domain.entity.OAuthResult
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import kotlin.test.Test
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class AccountOAuthNativeViewTest {
    @Test
    fun `enabling the root updates the actual native sign in action`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val owner = TestOwner()
        try {
            val root = AccountOAuthView(activity, owner, {}, TestViewModel(), isEnabled = false)
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(root.buttons().isNotEmpty()).isTrue()
            assertThat(root.buttons().all { !it.isEnabled }).isTrue()

            root.isEnabled = true
            assertThat(root.buttons().all { it.isEnabled }).isTrue()

            root.isEnabled = false
            assertThat(root.buttons().all { !it.isEnabled }).isTrue()
        } finally {
            activity.setContentView(FrameLayout(activity))
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `pending result survives detached stopped owner and is delivered once by active replacement`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val firstOwner = TestOwner()
        val replacementOwner = TestOwner()
        val viewModel = TestViewModel()
        val results = mutableListOf<OAuthResult>()
        try {
            val first = AccountOAuthView(activity, firstOwner, { results += it }, viewModel)
            activity.setContentView(first)
            viewModel.complete()
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(results).isEqualTo(emptyList<OAuthResult>())

            activity.setContentView(FrameLayout(activity))
            firstOwner.lifecycle.currentState = Lifecycle.State.DESTROYED
            val replacement = AccountOAuthView(activity, replacementOwner, { results += it }, viewModel)
            activity.setContentView(replacement)
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(results).isEqualTo(emptyList<OAuthResult>())

            replacementOwner.lifecycle.currentState = Lifecycle.State.STARTED
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(results).isEqualTo(listOf(OAuthResult.Failure(viewModel.attemptId)))

            replacementOwner.lifecycle.currentState = Lifecycle.State.CREATED
            replacementOwner.lifecycle.currentState = Lifecycle.State.STARTED
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(results).isEqualTo(listOf(OAuthResult.Failure(viewModel.attemptId)))
        } finally {
            activity.setContentView(FrameLayout(activity))
            if (firstOwner.lifecycle.currentState != Lifecycle.State.DESTROYED) {
                firstOwner.lifecycle.currentState = Lifecycle.State.DESTROYED
            }
            replacementOwner.lifecycle.currentState = Lifecycle.State.DESTROYED
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `terminal effect during attach detaches and cancels the old collector before later effects`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val owner = TestOwner()
        val viewModel = TestViewModel()
        val calls = mutableListOf<String>()
        try {
            val container = FrameLayout(activity)
            activity.setContentView(container)
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            viewModel.complete()
            shadowOf(Looper.getMainLooper()).idle()

            val first = AccountOAuthView(activity, owner, {
                calls += "old"
                // This runs synchronously while the pending effect is collected during attachment.
                container.removeAllViews()
            }, viewModel)
            container.addView(first)
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(first.parent == null).isTrue()
            assertThat(calls).isEqualTo(listOf("old"))

            // The route lifecycle remains STARTED, so detach must cancel the actual assigned job.
            viewModel.complete()
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(calls).isEqualTo(listOf("old"))

            val replacement = AccountOAuthView(activity, owner, { calls += "new" }, viewModel)
            container.addView(replacement)
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(calls).isEqualTo(listOf("old", "new"))
        } finally {
            activity.setContentView(FrameLayout(activity))
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            controller.pause().stop().destroy()
        }
    }

    private class TestOwner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.CREATED
        }
    }

    private class TestViewModel : BaseViewModel<
        AccountOAuthContract.State, AccountOAuthContract.Event, AccountOAuthContract.Effect,
    >(AccountOAuthContract.State(hostname = "example.com", emailAddress = "user@example.com"), durableEffects = true),
        AccountOAuthContract.ViewModel {
        override fun initState(state: AccountOAuthContract.State) = updateState { state }
        override val attemptId = "native-view-test"
        override fun invalidate() = Unit
        override fun event(event: AccountOAuthContract.Event) = Unit
        fun complete() = emitEffect(AccountOAuthContract.Effect.NavigateBack(attemptId))
    }

    private fun View.buttons(): List<View> = buildList {
        if (isClickable && importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES) {
            add(this@buttons)
            return@buildList
        }
        if (this@buttons is ViewGroup) {
            for (index in 0 until this@buttons.childCount) addAll(this@buttons.getChildAt(index).buttons())
        }
    }
}
