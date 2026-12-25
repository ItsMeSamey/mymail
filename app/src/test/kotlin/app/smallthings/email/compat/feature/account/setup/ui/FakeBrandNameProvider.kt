package app.smallthings.email.compat.feature.account.setup.ui

import android.app.Activity
import android.graphics.Canvas
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.smallthings.email.compat.feature.account.common.ui.AccountContentSize
import app.smallthings.email.compat.feature.account.common.ui.AccountStatusContentKey
import app.smallthings.email.compat.feature.account.common.ui.AccountStatusMotion
import app.smallthings.email.compat.feature.account.common.ui.NativeAccountStatusContent
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract
import app.smallthings.email.core.android.testing.RobolectricFrameRule
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

internal object FakeBrandNameProvider : BrandNameProvider {
    override val brandName: String = "Fake Brand Name"
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class NativeSetupAttachmentTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `synchronous queued navigation detaches before another effect or initialization`() = runTest {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val container = FrameLayout(activity)
        activity.setContentView(container)
        val testSubject = View(activity)
        container.addView(testSubject)
        assertThat(testSubject.isAttachedToWindow).isTrue()
        val owner = StartedOwner()
        val model = TestViewModel()
        val delivered = mutableListOf<String>()
        var renderCount = 0
        var initializeCount = 0
        model.send("detach")
        model.send("second")

        testSubject.observeSetup(
            owner = owner,
            model = model,
            effect = {
                delivered += it
                if (it == "detach") container.removeView(testSubject)
            },
            render = { renderCount++ },
            initialize = { initializeCount++ },
        )
        runCurrent()

        // The screen disappears, but its owner deliberately remains STARTED.
        assertThat(owner.lifecycle.currentState).isEqualTo(Lifecycle.State.STARTED)
        assertThat(delivered).isEqualTo(listOf("detach"))
        assertThat(renderCount).isEqualTo(0)
        assertThat(initializeCount).isEqualTo(0)
        model.send("while detached")
        runCurrent()
        assertThat(delivered).isEqualTo(listOf("detach"))

        // Reattachment consumes the still-pending entries once, without leaking the old collector.
        container.addView(testSubject)
        runCurrent()
        assertThat(delivered).isEqualTo(listOf("detach", "second", "while detached"))
        assertThat(renderCount).isEqualTo(1)
        assertThat(initializeCount).isEqualTo(1)

        container.removeView(testSubject)
        owner.destroy()
        controller.pause().stop().destroy()
    }

    private class StartedOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.STARTED
        }
        override val lifecycle: Lifecycle = registry

        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private class TestViewModel : BaseViewModel<Unit, Unit, String>(
        initialState = Unit,
        durableEffects = true,
    ) {
        override fun event(event: Unit) = Unit
        fun send(effect: String) = emitEffect(effect)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class SetupSnapshotFailureTest {
    @get:Rule val frames = RobolectricFrameRule()
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun drawingFailureKeepsCurrentBodyAndCommitsTargetWithoutAnimation() {
        val app = RuntimeEnvironment.getApplication()
        val resolver = app.contentResolver
        val scale = Settings.Global.getString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE)
        val numericScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val controller = Robolectric.buildActivity(Activity::class.java)
        var host: NativeAccountStatusContent? = null
        var failDrawing = false
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            assertEquals(1f, Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f), 0f)
            frames.focusEmptyWindow { controller.setup().visible().windowFocusChanged(true) }
            val activity = controller.get()
            var captureAttempted = false
            val body = object : FrameLayout(activity) {
                override fun draw(canvas: Canvas) {
                    if (failDrawing) {
                        captureAttempted = true
                        throw OutOfMemoryError("Synthetic transition capture failure")
                    }
                    super.draw(canvas)
                }
            }
            val content = NativeAccountStatusContent(activity, body).also { host = it }
            val owner = object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle = registry
            }
            owner.registry.currentState = Lifecycle.State.STARTED
            content.bindOwner(owner)
            activity.setContentView(content)
            content.begin(AccountStatusContentKey(false, null))
            content.rendered()
            content.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
            content.layout(0, 0, 200, 100)
            failDrawing = true
            content.begin(AccountStatusContentKey(true, null))
            failDrawing = false
            content.rendered()
            assertTrue(captureAttempted)
            assertSame(content, body.parent)
            assertEquals(1, content.childCount)
            assertEquals(1f, body.alpha, 0f)
            assertEquals(1f, body.scaleX, 0f)
        } finally {
            failDrawing = false
            try { host?.close() }
            finally {
                try { controller.pause().stop().destroy() }
                finally {
                    try { Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, numericScale) }
                    finally {
                        Settings.Global.putString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
                    }
                }
            }
        }
    }
}

class SetupStatusMotionTest {
    private val content = AccountStatusContentKey(false, null)
    private val loading = AccountStatusContentKey(true, null)

    @Test
    fun `source key ignores form and success changes but keeps actual error identity`() {
        val initial = AccountAutoDiscoveryContract.State()
        assertEquals(setupStatusContentKey(initial), setupStatusContentKey(initial.copy(
            configStep = AccountAutoDiscoveryContract.ConfigStep.PASSWORD, isSuccess = true,
        )))
        assertNotEquals(setupStatusContentKey(initial.copy(error = AccountAutoDiscoveryContract.Error.NetworkError)),
            setupStatusContentKey(initial.copy(error = AccountAutoDiscoveryContract.Error.UnknownError)))
        val folders = SpecialFoldersContract.State(isLoading = false,
            error = SpecialFoldersContract.Failure.LoadFoldersFailed("first"))
        assertNotEquals(setupStatusContentKey(folders), setupStatusContentKey(folders.copy(
            error = SpecialFoldersContract.Failure.LoadFoldersFailed("second"),
        )))
        assertEquals(setupStatusContentKey(folders), setupStatusContentKey(folders.copy(isSuccess = true)))
        assertNotEquals(setupStatusContentKey(CreateAccountContract.State()),
            setupStatusContentKey(CreateAccountContract.State(isLoading = false)))
    }

    @Test
    fun `same key updates never create a new actor or animate an ordinary resize`() {
        val motion = AccountStatusMotion()
        motion.target(content, animate = false)
        motion.measured(AccountContentSize(300, 200))
        val retained = motion.current
        assertFalse(motion.target(content.copy(), animate = true))
        motion.measured(AccountContentSize(300, 260))
        assertSame(retained, motion.current)
        assertEquals(AccountContentSize(300, 260), motion.size)
        assertFalse(motion.running)
    }

    @Test
    fun `enter keeps source delay and scale while previous content fades`() {
        val motion = transition()
        motion.frame(0L, 1f)
        motion.frame(89_000_000L, 1f)
        assertEquals(0f, motion.current!!.alpha.value, 0f)
        assertEquals(0.92f, motion.current!!.scale.value, 0f)
        motion.frame(200_000_000L, 1f)
        assertTrue(motion.current!!.alpha.value in 0.01f..0.99f)
        motion.frame(2_000_000_000L, 1f)
        assertEquals(1f, motion.current!!.alpha.value, 0f)
        assertEquals(1, motion.layers.size)
        assertEquals(AccountContentSize(300, 340), motion.size)
        assertFalse(motion.running)
    }

    @Test
    fun `reversal retains actor and sampled alpha instead of restarting invisible`() {
        val motion = transition()
        motion.frame(0L, 1f)
        motion.frame(35_000_000L, 1f)
        val original = motion.layers.first { it.key == content }
        val alpha = original.alpha.value
        motion.target(content, animate = true)
        assertSame(original, motion.current)
        assertEquals(alpha, motion.current!!.alpha.value, 0f)
        motion.frame(35_000_000L, 1f)
        assertEquals(alpha, motion.current!!.alpha.value, 0.0001f)
        motion.frame(51_000_000L, 1f)
        // Exit changes the same scale target1 to spring400; it must not keep enter delay90.
        assertTrue(motion.layers.first { it.key == loading }.scale.value > 0.92f)
    }

    @Test
    fun `duration scale changes integrate deltas once in both directions`() {
        val changing = transition()
        changing.frame(0L, 0.5f)
        changing.frame(50_000_000L, 0.5f) //100ms source time
        changing.frame(150_000_000L, 1f) //200ms source time
        val reference = transition()
        reference.frame(0L, 1f)
        reference.frame(200_000_000L, 1f)
        assertEquals(reference.current!!.alpha.value, changing.current!!.alpha.value, 0.0001f)
        assertEquals(reference.size, changing.size)
        changing.frame(175_000_000L, 0.5f) //250ms source time
        reference.frame(250_000_000L, 1f)
        assertEquals(reference.current!!.alpha.value, changing.current!!.alpha.value, 0.0001f)
    }

    @Test
    fun `paused time does not advance and zero scale finishes all actors and size`() {
        val motion = transition()
        motion.frame(0L, 1f)
        motion.frame(120_000_000L, 1f)
        val alpha = motion.current!!.alpha.value
        motion.pauseClock()
        motion.frame(20_000_000_000L, 1f)
        assertEquals(alpha, motion.current!!.alpha.value, 0f)
        motion.frame(20_001_000_000L, 0f)
        assertFalse(motion.running)
        assertEquals(1, motion.layers.size)
        assertEquals(1f, motion.current!!.alpha.value, 0f)
        assertEquals(AccountContentSize(300, 340), motion.size)
    }

    @Test
    fun `detachment settlement removes all outgoing actors without forgetting current key`() {
        val motion = transition()
        motion.frame(0L, 1f)
        motion.frame(120_000_000L, 1f)
        motion.finish()
        assertEquals(loading, motion.current!!.key)
        assertEquals(1, motion.layers.size)
        assertFalse(motion.running)
        assertFalse(motion.target(loading, animate = true))
    }

    private fun transition() = AccountStatusMotion().apply {
        target(content, animate = false)
        measured(AccountContentSize(300, 200))
        target(loading, animate = true)
        measured(AccountContentSize(300, 340))
    }
}
