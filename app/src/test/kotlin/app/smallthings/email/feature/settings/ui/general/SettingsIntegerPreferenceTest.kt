package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.view.KeyEvent
import android.view.LayoutInflater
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
}
