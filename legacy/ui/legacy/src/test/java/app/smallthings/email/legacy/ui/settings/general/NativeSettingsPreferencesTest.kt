package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import androidx.appcompat.app.AppCompatActivity
import app.smallthings.email.legacy.ui.R
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeTextField
import smallthingz.ui.components.NativeToggleRow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeSettingsPreferencesTest {
    private lateinit var controller: ActivityController<AppCompatActivity>

    @Before
    fun setUp() {
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Legacy_Test)
        // Admit actual native row activation through a real attached, visible owner.
        controller.setup().visible().windowFocusChanged(true)
    }

    @After
    fun tearDown() {
        controller.pause().stop().destroy()
    }

    private fun context(): Context = controller.get()

    @Test
    fun `wall clock storage remains ASCII HH colon mm`() {
        assertEquals("00:05", ReverbTimeValue(0, 5).encode())
        assertEquals("23:59", ReverbTimeValue(23, 59).encode())
        assertEquals(ReverbTimeValue(7, 5), ReverbTimeValue.parse("7:5"))
        assertNull(ReverbTimeValue.parse("24:00"))
        assertNull(ReverbTimeValue.parse("23:60"))
    }

    @Test
    fun `localized digits and twelve hour noon and midnight validate correctly`() {
        assertEquals(ReverbTimeValue(0, 5), ReverbTimeValue.fromDisplay("12", "05", false, false))
        assertEquals(ReverbTimeValue(12, 5), ReverbTimeValue.fromDisplay("12", "05", false, true))
        assertEquals(ReverbTimeValue(23, 59), ReverbTimeValue.fromDisplay("٢٣", "٥٩", true, false))
        assertNull(ReverbTimeValue.fromDisplay("0", "05", false, false))
        assertNull(ReverbTimeValue.fromDisplay("", "05", true, false))
    }

    @Test
    fun `native time editor preserves invalid raw draft and selection without confirmation`() {
        val drafts = mutableListOf<ReverbTimeValue>()
        val editor = NativeSettingsTimeEditor(context(), ReverbTimeValue(21, 30), true, null, { drafts += it })
        val hour = editor.findViewById<NativeTextField>(R.id.settings_time_hour_input)
        val minute = editor.findViewById<NativeTextField>(R.id.settings_time_minute_input)
        hour.setText("2")
        minute.setText("")
        hour.setSelection(1)
        assertNull(editor.validate())
        val state = editor.saveState()
        editor.close()
        drafts.clear()
        val restored = NativeSettingsTimeEditor(context(), ReverbTimeValue(21, 30), true, state, { drafts += it })
        assertEquals("2", restored.findViewById<NativeTextField>(R.id.settings_time_hour_input).text.toString())
        assertEquals("", restored.findViewById<NativeTextField>(R.id.settings_time_minute_input).text.toString())
        assertEquals(1, restored.findViewById<NativeTextField>(R.id.settings_time_hour_input).selectionStart)
        assertNull(restored.validate())
        assertTrue(drafts.isEmpty())
        restored.close()
    }

    @Test
    fun `toggle dispatch preserves rejected change and invokes preference click exactly once`() {
        var changes = 0
        var clicks = 0
        val preference = ReverbCheckBoxPreference(context()).apply {
            title = "Provider"
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value ->
                assertEquals(true, value)
                changes++
                false
            }
            onPreferenceClickListener = Preference.OnPreferenceClickListener { clicks++; true }
        }
        val holder = bind(preference)
        val toggle = descendants(holder.itemView).filterIsInstance<NativeToggleRow>().single()
        assertTrue(toggle.isAttachedToWindow && toggle.isShown)
        assertTrue(toggle.performClick())
        assertEquals(1, changes)
        assertEquals(1, clicks)
        assertFalse(preference.isChecked)
    }

    @Test
    fun `specialized provider click remains authoritative after the ordinary toggle`() {
        var clicks = 0
        val preference = ReverbCheckBoxPreference(context()).apply {
            title = "Provider"
            onPreferenceClickListener = Preference.OnPreferenceClickListener {
                clicks++
                isChecked = false
                true
            }
        }
        val holder = bind(preference)
        val toggle = descendants(holder.itemView).filterIsInstance<NativeToggleRow>().single()
        assertTrue(toggle.isAttachedToWindow && toggle.isShown)
        assertTrue(toggle.performClick())
        assertEquals(1, clicks)
        assertFalse(preference.isChecked)
    }

    @Test
    fun `forceAction list dispatch keeps the full specialized dialog and never commits inline choice`() {
        var dialogs = 0
        var changes = 0
        val preference = object : ListPreference(context()) {
            override fun onClick() { dialogs++ }
        }.apply {
            layoutResource = R.layout.preference_reverb
            title = "Vibration"
            entries = arrayOf("One", "Two")
            entryValues = arrayOf("one", "two")
            value = "one"
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ -> changes++; true }
        }
        val holder = bind(preference)
        bindNative(holder, preference, forceAction = true)
        val row = descendants(holder.itemView).filterIsInstance<NativeSettingsRow>().single()
        assertTrue(row.isAttachedToWindow && row.isShown)
        assertTrue(row.performClick())
        assertEquals(1, dialogs)
        assertEquals(0, changes)
        assertEquals("one", preference.value)
    }

    private fun bind(preference: Preference): PreferenceViewHolder {
        val root = LayoutInflater.from(preference.context).inflate(
            preference.layoutResource, FrameLayout(preference.context), false,
        )
        val holder = PreferenceViewHolder.createInstanceForTests(root).also(preference::onBindViewHolder)
        controller.get().setContentView(root)
        assertTrue(root.isAttachedToWindow && root.isShown)
        return holder
    }

    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(descendants(root.getChildAt(index)))
    }
}
