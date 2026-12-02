package app.smallthings.email.compat.feature.account.setup.ui

import app.smallthings.email.compat.feature.account.common.ui.AccountStatusContentKey
import app.smallthings.email.compat.feature.account.common.ui.NativeAccountStatusContent
import android.app.Activity
import android.graphics.Canvas
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class SetupSnapshotFailureTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun drawingFailureKeepsCurrentBodyAndCommitsTargetWithoutAnimation() {
        val app = RuntimeEnvironment.getApplication()
        val resolver = app.contentResolver
        val scale = Settings.Global.getString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE)
        val numericScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val paused = ShadowChoreographer.isPaused()
        val controller = Robolectric.buildActivity(Activity::class.java)
        var host: NativeAccountStatusContent? = null
        var failDrawing = false
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            assertEquals(1f, readCachedAnimatorDurationScale(app), 0f)
            ShadowChoreographer.setPaused(false)
            controller.setup().visible().windowFocusChanged(true)
            ShadowChoreographer.setPaused(true)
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
                        try { Settings.Global.putString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale) }
                        finally { ShadowChoreographer.setPaused(paused) }
                    }
                }
            }
        }
    }
}
