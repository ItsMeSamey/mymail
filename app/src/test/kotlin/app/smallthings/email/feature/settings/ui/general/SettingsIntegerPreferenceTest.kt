package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.smallthingz.ui.SettingsIntegerSlider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SettingsIntegerPreferenceTest {
    @get:Rule val windows = RobolectricVisibleWindowRule()

    @Test fun androidXRetainsTheRangeIncrementAndValueAcrossHolderRebinds() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get().apply { setTheme(R.style.Theme_Email_Light) }
            val preference = ReverbSeekBarPreference(activity).apply {
                title = "Interval"
                min = 10
                max = 50
                seekBarIncrement = 5
                value = 20
                showSeekBarValue = true
            }
            val root = LayoutInflater.from(activity).inflate(preference.layoutResource, FrameLayout(activity), false)
            val holder = PreferenceViewHolder.createInstanceForTests(root)
            preference.onBindViewHolder(holder)
            activity.setContentView(root)
            host.visible().windowFocusChanged(true)
            val slider = root.findViewById<SettingsIntegerSlider>(androidx.preference.R.id.seekbar)
            assertEquals(10, slider.progress)
            assertEquals(40, slider.max)
            assertEquals(5, slider.keyProgressIncrement)
            assertTrue(slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
            assertEquals(25, preference.value)
            preference.onBindViewHolder(holder)
            assertSame(slider, root.findViewById(androidx.preference.R.id.seekbar))
            assertEquals("25", root.findViewById<TextView>(androidx.preference.R.id.seekbar_value).text.toString())
        }
    }

    @Test fun cancelledDragsKeepTheStoredValueButACompletedDragCommits() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get().apply { setTheme(R.style.Theme_Email_Light) }
            val preference = ReverbSeekBarPreference(activity).apply {
                min = 1
                max = 10
                value = 1
                updatesContinuously = false
            }
            val root = LayoutInflater.from(activity).inflate(preference.layoutResource, FrameLayout(activity), false)
            preference.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(root))
            activity.setContentView(root)
            host.visible().windowFocusChanged(true)
            val slider = root.findViewById<SettingsIntegerSlider>(androidx.preference.R.id.seekbar)
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int, fraction: Float) {
                val x = slider.paddingLeft + (slider.width - slider.paddingLeft - slider.paddingRight) * fraction
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, slider.height / 2f, 0)
                try { slider.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            fun drag() {
                touch(MotionEvent.ACTION_DOWN, 0.1f)
                touch(MotionEvent.ACTION_MOVE, 0.8f)
                assertTrue(slider.isUserInteractionActive && slider.progress > 0)
                assertEquals(1, preference.value)
            }
            drag()
            touch(MotionEvent.ACTION_CANCEL, 0.8f)
            assertEquals(0, slider.progress)
            assertEquals(1, preference.value)
            drag()
            slider.onWindowFocusChanged(false)
            assertEquals(0, slider.progress)
            assertEquals(1, preference.value)
            slider.onWindowFocusChanged(true)
            drag()
            touch(MotionEvent.ACTION_UP, 0.8f)
            assertTrue(preference.value > 1)
            assertEquals(slider.progress + preference.min, preference.value)
            val committed = preference.value
            touch(MotionEvent.ACTION_DOWN, 0.8f)
            touch(MotionEvent.ACTION_MOVE, 0.2f)
            assertTrue(slider.isUserInteractionActive && slider.progress + preference.min != committed)
            activity.setContentView(FrameLayout(activity))
            assertTrue(!slider.isAttachedToWindow && !slider.isUserInteractionActive)
            assertEquals(committed, preference.value)
        }
    }
}
