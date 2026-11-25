package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceViewHolder
import androidx.appcompat.app.AppCompatActivity
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingKey
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettings
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.account.FolderListPreference
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowChoreographer
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeSegmentedChoice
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
    private var dropdownOwner: ReverbDropdownOwner? = null

    @Before
    fun setUp() {
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Legacy_Test)
        // Admit actual native row activation through a real attached, visible owner.
        controller.setup().visible().windowFocusChanged(true)
    }

    @After
    fun tearDown() {
        dropdownOwner?.close()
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
    fun `scroll detach retains the native action while a recycled owner cannot receive stale clicks`() {
        var firstClicks = 0
        var nextClicks = 0
        val first = ReverbActionPreference(context()).apply {
            title = "First"
            onPreferenceClickListener = Preference.OnPreferenceClickListener { firstClicks++; true }
        }
        val holder = bind(first)
        fun currentRow() = descendants(holder.itemView).filterIsInstance<NativeSettingsRow>().single()
        val original = currentRow()
        val parent = holder.itemView.parent as ViewGroup
        parent.removeView(holder.itemView)
        first.title = "Updated while detached"
        original.performClick()
        assertEquals(0, firstClicks)
        parent.addView(holder.itemView)
        assertSame(original, currentRow())
        assertEquals(first.title, original.titleView.text.toString())
        original.performClick()
        assertEquals(1, firstClicks)

        val next = ReverbActionPreference(context()).apply {
            title = "Next"
            onPreferenceClickListener = Preference.OnPreferenceClickListener { nextClicks++; true }
        }
        next.onBindViewHolder(holder)
        assertNotSame(original, currentRow())
        original.performClick()
        assertEquals(1, firstClicks)
        assertEquals(0, nextClicks)
        currentRow().performClick()
        assertEquals(1, nextClicks)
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
    fun `dropdown preferences use a full row even with two choices`() {
        val preference = ReverbDropdownPreference(context()).apply {
            title = "Show split screen"
            entries = arrayOf("Only in landscape", "Always")
            entryValues = arrayOf("LANDSCAPE", "ALWAYS")
            value = "LANDSCAPE"
        }

        val content = descendants(bind(preference).itemView).toList()

        assertEquals(1, content.filterIsInstance<NativeDropdown<*>>().size)
        assertTrue(content.none { it is NativeSettingsRow })
        assertEquals("LANDSCAPE", preference.value)
    }

    @Test
    fun `a legacy contextual list uses the native dropdown directly`() {
        val preference = ReverbListPreference(context()).apply {
            key = "post_remove_navigation"
            title = "After removing a message"
            entries = arrayOf("Message list", "Previous", "Next")
            entryValues = arrayOf("LIST", "PREVIOUS", "NEXT")
            value = "PREVIOUS"
        }

        val content = descendants(bind(preference).itemView).toList()

        assertEquals(1, content.filterIsInstance<NativeDropdown<*>>().size)
        assertFalse(preference.supportsReverbChoiceSheet())
        assertEquals("PREVIOUS", preference.value)
    }

    @Test
    fun `a missing stored choice keeps the remaining option reachable without writing on bind`() {
        var changes = 0
        val preference = ReverbDropdownPreference(context()).apply {
            title = "Folder"
            entries = arrayOf("None")
            entryValues = arrayOf("NONE")
            value = "MISSING"
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ -> changes++; true }
        }

        val dropdown = descendants(bind(preference).itemView).filterIsInstance<NativeDropdown<*>>().single()

        assertTrue(dropdown.isShown)
        assertEquals("MISSING", preference.value)
        assertEquals(0, changes)
    }

    @Test
    fun `special folder load error and retry hide cached choices until the new result arrives`() {
        val preference = FolderListPreference(context()).apply {
            title = "Archive folder"
            entries = arrayOf("None", "Cached Archive")
            entryValues = arrayOf("MANUAL|", "MANUAL|42")
            value = "MANUAL|42"
            isEnabled = true
        }
        val holder = bind(preference)
        assertEquals(1, descendants(holder.itemView).filterIsInstance<NativeDropdown<*>>().count())

        preference.setFolderLoadFailed(true)
        preference.onBindViewHolder(holder)
        val error = descendants(holder.itemView).filterIsInstance<NativeSettingsRow>().single()
        assertEquals(context().getString(R.string.special_folders_unavailable), error.detailView.text.toString())
        assertFalse(error.isEnabled)
        assertTrue(descendants(holder.itemView).none { it is NativeDropdown<*> })

        preference.setFolderLoadFailed(false)
        preference.onBindViewHolder(holder)
        val loading = descendants(holder.itemView).filterIsInstance<NativeSettingsRow>().single()
        assertEquals(context().getString(R.string.special_folders_loading), loading.detailView.text.toString())
        assertFalse(loading.isEnabled)

        preference.setFolders(emptyList())
        preference.onBindViewHolder(holder)
        assertEquals(1, descendants(holder.itemView).filterIsInstance<NativeDropdown<*>>().count())
        assertEquals("MANUAL|42", preference.value)
    }

    @Test
    fun `collapsing a dependent control preserves its checked value`() {
        val parent = ReverbCheckBoxPreference(context())
        val dependent = ReverbDependentCheckBoxPreference(context()).apply { isChecked = true }

        dependent.onDependencyChanged(parent, true)
        assertFalse(dependent.isVisible)
        assertFalse(dependent.isEnabled)

        dependent.onDependencyChanged(parent, false)
        assertTrue(dependent.isVisible)
        assertTrue(dependent.isEnabled)
        assertTrue(dependent.isChecked)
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

    @Test
    fun `native activation preserves the bound framework click pipeline without parent click feedback`() {
        data class Case(
            val enabled: Boolean = true,
            val selectable: Boolean = true,
            val handled: Boolean = false,
            val treeHandled: Boolean = false,
        )
        val cases = listOf(
            Case(), Case(handled = true), Case(treeHandled = true),
            Case(enabled = false), Case(selectable = false),
        )
        for (case in cases) {
            val fragment = ClickContractFragment().apply {
                preferenceEnabled = case.enabled
                preferenceSelectable = case.selectable
                handleClick = case.handled
                handleTreeClick = case.treeHandled
            }
            controller.get().supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, fragment).commitNow()
            val host = ClickTrackingHost(context())
            LayoutInflater.from(context()).inflate(R.layout.preference_reverb, host, true)
            val holder = PreferenceViewHolder.createInstanceForTests(host)
            fragment.action.onBindViewHolder(holder)
            val content = controller.get().findViewById<ViewGroup>(android.R.id.content)
            content.addView(host, ViewGroup.LayoutParams(-1, -2))
            val row = descendants(host).filterIsInstance<NativeSettingsRow>().single()
            assertTrue(row.isAttachedToWindow && row.isShown)
            val activated = row.performClick()
            if (case.enabled) assertTrue(activated)
            if (!case.enabled || !case.selectable) {
                // Exercise the framework gate too, even if native input admission already stopped activation.
                assertTrue(host.callOnClick())
            }
            val expected = when {
                !case.enabled || !case.selectable -> emptyList()
                case.handled -> listOf("onClick", "listener")
                else -> listOf("onClick", "listener", "tree")
            }
            assertEquals(expected, fragment.events)
            val expectedIntent = case.enabled && case.selectable && !case.handled && !case.treeHandled
            val launched = shadowOf(controller.get()).nextStartedActivity
            assertEquals(if (expectedIntent) "test.preference.ACTION" else null, launched?.action)
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertEquals(0, host.performClickCalls)
            content.removeView(host)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun adaptiveThemeDropdownCommitsOnlyAcceptedChoicesAndRetiresOnResizeAndDetach() {
        val state = MutableStateFlow(DisplayCoreSettings(appTheme = AppTheme.DARK))
        val settings = object : DisplayCoreSettingsPreferenceManager {
            override fun getConfig() = state.value
            override fun getConfigFlow() = state
            override fun save(config: DisplayCoreSettings) { state.value = config }
            override fun reloadImported(keys: Set<DisplayCoreSettingKey>) = Unit
        }
        val writes = mutableListOf<String>()
        val requests = mutableListOf<String>()
        var accept = false
        val frame = Duration.ofMillis(16)
        val wasPaused = ShadowChoreographer.isPaused()
        val oldDelay = ShadowChoreographer.getFrameDelay()
        startKoin { modules(module { single<DisplayCoreSettingsPreferenceManager> { settings } }) }
        try {
            val pref = ApplicationThemePreference(context()).apply {
                key = "theme"
                preferenceDataStore = object : PreferenceDataStore() {
                    override fun putString(key: String, value: String?) {
                        check(key == "theme" && value == "light")
                        writes += value
                        settings.save(state.value.copy(appTheme = AppTheme.LIGHT))
                    }
                    override fun getString(key: String, defValue: String?) =
                        if (state.value.appTheme == AppTheme.DARK) "dark" else "light"
                }
                onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value ->
                    requests += value as String
                    accept
                }
            }
            PreferenceManager(context()).createPreferenceScreen(context()).addPreference(pref)
            val holder = bind(pref)
            val row = holder.itemView
            val window = controller.get().findViewById<FrameLayout>(android.R.id.content)
            val owner = checkNotNull(dropdownOwner)
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(frame)
            fun await(reason: String, ready: () -> Boolean) {
                repeat(60) {
                    if (ready()) return
                    shadowOf(Looper.getMainLooper()).idleFor(frame)
                }
                check(ready()) { reason }
            }
            fun resize(dp: Int) {
                row.layoutParams = row.layoutParams.apply { width = (dp * row.resources.displayMetrics.density).toInt() }
                await("row resized to ${dp}dp") { row.width == row.layoutParams.width && !row.isLayoutRequested }
            }
            fun trigger() = descendants(row).filterIsInstance<NativeDropdown<*>>().single { it.isShown }
            fun options(): List<NativeDropdown<*>> {
                check(trigger().performClick())
                fun visible() = descendants(window).filterIsInstance<NativeDropdown<*>>().filter {
                    it.isShown && it.isFocusable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                        it.createAccessibilityNodeInfo().contentDescription?.toString() in setOf("Auto", "Light", "Dark")
                }.toList()
                await("three actionable options") { visible().size == 3 }
                return visible()
            }
            fun light(rows: List<NativeDropdown<*>>) = rows.single { it.createAccessibilityNodeInfo().contentDescription == "Light" }

            resize(224)
            val hiddenChoices = descendants(row).filterIsInstance<NativeSegmentedChoice>().single()
            assertFalse(hiddenChoices.isShown)
            assertTrue(light(options()).performClick())
            await("vetoed choice dismissed") { !owner.isExpanded }
            assertEquals(listOf("light"), requests)
            assertTrue(writes.isEmpty())
            val next = options()
            assertEquals("Dark", next.single { it.isSelected }.createAccessibilityNodeInfo().contentDescription)
            accept = true
            assertTrue(light(next).performClick())
            await("committed Light") { !owner.isExpanded && settings.getConfig().appTheme == AppTheme.LIGHT }
            assertTrue(trigger().requestFocusFromTouch())
            val previous = options()
            val stale = light(previous)
            assertTrue(stale.isSelected)
            resize(360)
            assertFalse(owner.isExpanded)
            assertFalse(stale.isAttachedToWindow)
            assertFalse(stale.performClick())
            assertTrue(hiddenChoices.isShown)
            assertTrue(hiddenChoices.hasFocus())
            assertEquals("LIGHT", hiddenChoices.selectedId)
            assertTrue((0 until hiddenChoices.childCount).map { hiddenChoices.getChildAt(it).top }.distinct().size == 1)
            val dormantChip = hiddenChoices.getChildAt(0)
            dormantChip.isPressed = true
            resize(224)
            assertFalse(dormantChip.isPressed)
            dormantChip.performClick()
            assertEquals(listOf("light", "light"), requests)
            val other = View(context()).apply { isFocusableInTouchMode = true }
            window.addView(other, FrameLayout.LayoutParams(1, 1))
            assertTrue(other.requestFocusFromTouch())
            options()
            resize(360)
            assertTrue(other.isFocused)
            resize(224)
            val last = light(options())
            window.removeView(row)
            assertFalse(owner.isExpanded)
            assertFalse(last.isAttachedToWindow)
            assertFalse(last.performClick())
            assertEquals(listOf("light", "light"), requests)
            assertEquals(listOf("light"), writes)
        } finally {
            controller.get().setContentView(FrameLayout(context()))
            ShadowChoreographer.setFrameDelay(oldDelay)
            ShadowChoreographer.setPaused(wasPaused)
            stopKoin()
        }
    }

    private class ClickTrackingHost(context: Context) : FrameLayout(context) {
        var performClickCalls = 0
            private set
        override fun performClick(): Boolean {
            performClickCalls++
            return super.performClick()
        }
    }

    class ClickContractFragment : PreferenceFragmentCompat() {
        var preferenceEnabled = true
        var preferenceSelectable = true
        var handleClick = false
        var handleTreeClick = false
        val events = mutableListOf<String>()
        lateinit var action: Preference
            private set

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            action = object : Preference(requireContext()) {
                override fun onClick() { events += "onClick" }
                override fun onBindViewHolder(holder: PreferenceViewHolder) {
                    super.onBindViewHolder(holder)
                    bindNative(holder, this)
                }
            }.apply {
                key = "click_contract"
                title = "Action"
                layoutResource = R.layout.preference_reverb
                isEnabled = preferenceEnabled
                isSelectable = preferenceSelectable
                intent = Intent("test.preference.ACTION")
                onPreferenceClickListener = Preference.OnPreferenceClickListener {
                    events += "listener"
                    handleClick
                }
            }
            preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
                addPreference(action)
            }
        }

        override fun onPreferenceTreeClick(preference: Preference): Boolean {
            events += "tree"
            return handleTreeClick
        }
    }

    private fun bind(preference: Preference): PreferenceViewHolder {
        val root = LayoutInflater.from(preference.context).inflate(
            preference.layoutResource, FrameLayout(preference.context), false,
        )
        dropdownOwner?.close()
        dropdownOwner = ReverbDropdownOwner(root)
        val holder = PreferenceViewHolder.createInstanceForTests(root).apply {
            bindReverbDropdownOwner(this, dropdownOwner)
            preference.onBindViewHolder(this)
        }
        controller.get().setContentView(root)
        assertTrue(root.isAttachedToWindow && root.isShown)
        return holder
    }

    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(descendants(root.getChildAt(index)))
    }
}
