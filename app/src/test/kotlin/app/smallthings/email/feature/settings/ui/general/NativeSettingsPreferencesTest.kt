package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.KeyEvent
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
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.settings.account.AccountAvatarPreference
import app.smallthings.email.legacy.ui.settings.account.FolderListPreference
import java.time.Duration
import java.util.Locale
import kotlin.math.roundToInt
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
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.NativeChoiceField
import org.smallthingz.ui.SettingsActionRow
import android.widget.EditText
import app.smallthings.email.core.ui.setting.dialog.SettingsSegments
import org.smallthingz.ui.SettingsToggleRow
import org.smallthingz.ui.NativeSettingsLabel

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
        val hour = editor.findViewById<EditText>(R.id.settings_time_hour_input)
        val minute = editor.findViewById<EditText>(R.id.settings_time_minute_input)
        hour.setText("2")
        minute.setText("")
        hour.setSelection(1)
        assertNull(editor.validate())
        val state = editor.saveState()
        editor.close()
        drafts.clear()
        val restored = NativeSettingsTimeEditor(context(), ReverbTimeValue(21, 30), true, state, { drafts += it })
        assertEquals("2", restored.findViewById<EditText>(R.id.settings_time_hour_input).text.toString())
        assertEquals("", restored.findViewById<EditText>(R.id.settings_time_minute_input).text.toString())
        assertEquals(1, restored.findViewById<EditText>(R.id.settings_time_hour_input).selectionStart)
        assertNull(restored.validate())
        assertTrue(drafts.isEmpty())
        restored.close()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `storage legend exposes actual labels values and shares through native accessibility nodes`() {
        val context = context()
        val preference = checkNotNull(PreferenceManager(context)
            .inflateFromResource(context, R.xml.general_settings_storage, null)
            .findPreference<StorageUsagePreference>("storage_usage"))
        preference.usage = syntheticOverview(50, 25, 25)
        val holder = bind(preference)
        val views = descendants(holder.itemView).toList()
        val chart = views.filterIsInstance<StorageChartView>().single()
        val total = views.filterIsInstance<SettingsActionRow>().single()
        assertEquals(View.VISIBLE, chart.visibility)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, chart.importantForAccessibility)
        assertEquals(context.getString(R.string.storage_data_and_cache, context.storageSize(100)),
            total.titleView.createAccessibilityNodeInfo().text.toString())
        val labels = context.getString(R.string.storage_android_data_breakdown,
            context.storageSize(75), context.storageSize(25))
        assertEquals(labels, total.detailView.createAccessibilityNodeInfo().text.toString())

        preference.usage = syntheticOverview(50, null, 25).copy(estimated = true)
        preference.onBindViewHolder(holder)
        assertEquals(View.VISIBLE, chart.visibility)
        assertEquals(context.getString(R.string.storage_measured_files, context.storageSize(75)),
            total.titleView.createAccessibilityNodeInfo().text.toString())
        assertEquals(context.getString(R.string.storage_android_unavailable), total.detailView.createAccessibilityNodeInfo().text.toString())
    }

    @Test
    @Config(sdk = [29])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `toggle retains the native track and thumb surface when the window changes theme`() {
        val activity = controller.get()
        activity.setTheme(app.smallthings.email.android.R.style.Theme2_Main_Light)
        var writes = 0
        val preference = ReverbSwitchPreference(activity).apply {
            title = "Sync"
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ -> writes++; true }
        }
        val holder = bind(preference)
        val row = descendants(holder.itemView).filterIsInstance<SettingsToggleRow>().single()
        val mark = descendants(row).filterIsInstance<SettingsSwitchMark>().single()
        fun verifyWindowSurface(dark: Boolean): Int {
            assertEquals(dark, activity.nativeThemeIsDark())
            mark.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            mark.layout(0, 0, mark.measuredWidth, mark.measuredHeight)
            val bitmap = android.graphics.Bitmap.createBitmap(mark.width, mark.height, android.graphics.Bitmap.Config.ARGB_8888)
            mark.draw(android.graphics.Canvas(bitmap))
            val color = bitmap.getPixel(mark.width / 2, mark.height / 2)
            assertTrue(android.graphics.Color.alpha(color) > 0)
            return color
        }
        val light = verifyWindowSurface(dark = false)
        activity.setTheme(app.smallthings.email.android.R.style.Theme2_Main_Dark)
        preference.onBindViewHolder(holder)
        assertSame(row, descendants(holder.itemView).filterIsInstance<SettingsToggleRow>().single())
        assertSame(mark, descendants(row).filterIsInstance<SettingsSwitchMark>().single())
        assertNotEquals(light, verifyWindowSurface(dark = true))
        assertEquals(0, writes)
        assertTrue(row.performClick())
        assertTrue(preference.isChecked)
        assertEquals(1, writes)
    }

    @Test
    fun `rebound switch cannot forward an old platform click to the replacement preference`() {
        val first = ReverbSwitchPreference(context()).apply { title = "First" }
        val next = ReverbSwitchPreference(context()).apply { title = "Next" }
        val holder = bind(first)
        fun row() = descendants(holder.itemView).filterIsInstance<SettingsToggleRow>().single()
        val old = row()
        old.setOnClickListener { next.onBindViewHolder(holder) }
        old.performClick()
        assertNotSame(old, row())
        assertFalse(first.isChecked)
        assertFalse(next.isChecked)
        assertTrue(row().performClick())
        assertTrue(next.isChecked)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `cached switch keeps its labels and restores scaled rich text without activating`() {
        val base = context().createConfigurationContext(Configuration().apply { fontScale = 1f })
        val themed = ContextThemeWrapper(base, R.style.Theme_Email_Light)
        val span = android.text.style.UnderlineSpan()
        val description = android.text.SpannableString("تفاصيل").apply {
            setSpan(span, 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val preference = ReverbSwitchPreference(themed).apply { title = "Sync"; summary = description }
        val holder = bind(preference)
        val row = descendants(holder.itemView).filterIsInstance<SettingsToggleRow>().single()
        val (title, detail) = descendants(row).filterIsInstance<org.smallthingz.ui.NativeRichTextView>().toList()
        fun verify(label: org.smallthingz.ui.NativeRichTextView, size: Float, height: Float, tracking: Float) {
            val metrics = org.smallthingz.ui.NativeSurfaceMaterial.textMetrics(themed, size, height)
            assertEquals(metrics.sizePx, label.textSize, .001f)
            assertEquals(metrics.lineHeightPxF - label.paint.getFontMetricsInt(null), label.lineSpacingExtra, .001f)
            assertEquals(tracking / size, label.letterSpacing, .0001f)
        }
        val parent = holder.itemView.parent as ViewGroup
        val oldSize = title.textSize
        parent.removeView(holder.itemView)
        val resources = themed.resources
        resources.updateConfiguration(Configuration(resources.configuration).apply { fontScale = 1.6f }, resources.displayMetrics)
        parent.addView(holder.itemView)
        assertSame(row, descendants(holder.itemView).filterIsInstance<SettingsToggleRow>().single())
        assertSame(title, descendants(row).filterIsInstance<org.smallthingz.ui.NativeRichTextView>().first())
        verify(title, 16f, 24f, .5f)
        verify(detail, 12f, 16f, .4f)
        assertTrue(title.textSize > oldSize)
        assertEquals(0, (detail.text as android.text.Spanned).getSpanStart(span))
        assertEquals("Sync, تفاصيل", row.createAccessibilityNodeInfo().text.toString())
        preference.summary = null
        preference.onBindViewHolder(holder)
        assertEquals(View.GONE, detail.visibility)
        assertEquals("Sync", row.createAccessibilityNodeInfo().text.toString())
        assertFalse(preference.isChecked)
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
        val toggle = descendants(holder.itemView).filterIsInstance<SettingsToggleRow>().single()
        assertTrue(toggle.isAttachedToWindow && toggle.isShown)
        assertTrue(toggle.performClick())
        assertEquals(1, changes)
        assertEquals(1, clicks)
        assertFalse(preference.isChecked)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `scroll detach retains the native action while a recycled owner cannot receive stale clicks`() {
        var firstClicks = 0
        var nextClicks = 0
        val base = context().createConfigurationContext(Configuration().apply { fontScale = 1f })
        val themed = ContextThemeWrapper(base, R.style.Theme_Email_Light)
        val first = ReverbActionPreference(themed).apply {
            title = "First"
            summary = "Detail"
            onPreferenceClickListener = Preference.OnPreferenceClickListener { firstClicks++; true }
        }
        val holder = bind(first)
        fun currentRow() = descendants(holder.itemView).filterIsInstance<SettingsActionRow>().single()
        val original = currentRow()
        val titleSize = original.titleView.textSize
        val detailSize = original.detailView.textSize
        val titleInk = original.titleView.currentTextColor
        val detailInk = original.detailView.currentTextColor
        val parent = holder.itemView.parent as ViewGroup
        parent.removeView(holder.itemView)
        val resources = themed.resources
        resources.updateConfiguration(Configuration(resources.configuration).apply { fontScale = 1.6f }, resources.displayMetrics)
        first.title = "Updated while detached"
        original.performClick()
        assertEquals(0, firstClicks)
        parent.addView(holder.itemView)
        assertSame(original, currentRow())
        assertEquals(first.title, original.titleView.text.toString())
        assertTrue(original.titleView.textSize > titleSize)
        assertTrue(original.detailView.textSize > detailSize)
        assertEquals(titleInk, original.titleView.currentTextColor)
        assertEquals(detailInk, original.detailView.currentTextColor)
        original.performClick()
        assertEquals(1, firstClicks)

        val next = ReverbActionPreference(themed).apply {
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
        val toggle = descendants(holder.itemView).filterIsInstance<SettingsToggleRow>().single()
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

        assertEquals(1, content.filterIsInstance<NativeChoiceField>().size)
        assertTrue(content.none { it is SettingsActionRow })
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

        assertEquals(1, content.filterIsInstance<NativeChoiceField>().size)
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

        val dropdown = descendants(bind(preference).itemView).filterIsInstance<NativeChoiceField>().single()

        assertTrue(dropdown.isShown)
        assertEquals("MISSING", preference.value)
        assertEquals(0, changes)
    }

    @Test
    fun `disabled folder field retains the selected provider name and never exposes choices`() {
        val preference = FolderListPreference(context()).apply {
            title = "Trash folder"
            entries = arrayOf("None", "Deleted Items")
            entryValues = arrayOf("MANUAL|", "MANUAL|42")
            value = "MANUAL|42"
            isEnabled = true
        }
        val holder = bind(preference)
        assertEquals(1, descendants(holder.itemView).filterIsInstance<NativeChoiceField>().count())

        preference.isEnabled = false
        preference.onBindViewHolder(holder)
        val row = descendants(holder.itemView).filterIsInstance<SettingsActionRow>().single()
        assertEquals("Deleted Items", row.detailView.text.toString())
        assertFalse(row.isEnabled)
        assertTrue(descendants(holder.itemView).none { it is NativeChoiceField })
        assertEquals("MANUAL|42", preference.value)

        // A newer account revision may change the ID before the next catalog arrives.
        preference.value = "MANUAL|84"
        assertEquals(null, preference.summary)
        preference.setFolders(emptyList())
        preference.onBindViewHolder(holder)
        assertEquals(1, descendants(holder.itemView).filterIsInstance<NativeChoiceField>().count())
        assertEquals("MANUAL|84", preference.value)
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
        val row = descendants(holder.itemView).filterIsInstance<SettingsActionRow>().single()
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
            val row = descendants(host).filterIsInstance<SettingsActionRow>().single()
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
        var committed = DisplayCoreSettings(appTheme = AppTheme.DARK)
        val state = MutableStateFlow(committed)
        val settings = object : DisplayCoreSettingsPreferenceManager {
            override fun getConfig() = committed
            override fun getConfigFlow() = state
            override fun save(config: DisplayCoreSettings) {
                committed = config
                state.value = config
            }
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
                        settings.save(committed.copy(appTheme = AppTheme.LIGHT))
                    }
                    override fun getString(key: String, defValue: String?) =
                        when (committed.appTheme) {
                            AppTheme.DARK -> "dark"
                            AppTheme.LIGHT -> "light"
                            AppTheme.FOLLOW_SYSTEM -> "follow_system"
                        }
                }
                onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value ->
                    requests += value as String
                    accept
                }
            }
            PreferenceManager(context()).createPreferenceScreen(context()).addPreference(pref)
            val holder = bind(pref)
            val row = holder.itemView as ViewGroup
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
            fun trigger() = descendants(row).filterIsInstance<NativeChoiceField>().single { it.isShown }.inputTarget
            fun bounds(view: View) = Rect(0, 0, view.width, view.height).also {
                row.offsetDescendantRectToMyCoords(view, it)
            }
            val inset = (16 * row.resources.displayMetrics.density).roundToInt()
            fun options(): List<View> {
                val field = trigger()
                val safeFrame = Rect().also(field::getWindowVisibleDisplayFrame)
                val windowTop = IntArray(2).also(window::getLocationOnScreen)[1]
                val fieldTop = IntArray(2).also(field::getLocationOnScreen)[1]
                val above = fieldTop - maxOf(safeFrame.top, windowTop)
                val below = minOf(safeFrame.bottom, windowTop + window.height) - fieldTop - field.height
                assertTrue("Theme fixture needs two rows above and one below the ${field.height}px anchor: $above/$below px",
                    above >= 2 * field.height && below >= field.height)
                check(field.performClick())
                fun visible() = descendants(window).filter {
                    it.isShown && it.isFocusable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                        it.createAccessibilityNodeInfo().contentDescription?.toString() in setOf("Auto", "Light", "Dark")
                }.toList()
                await("three actionable options") { visible().size == 3 }
                return visible()
            }
            fun light(rows: List<View>) = rows.single { it.createAccessibilityNodeInfo().contentDescription == "Light" }

            resize(224)
            val anchor = trigger()
            val visibleTop = Rect().also(anchor::getWindowVisibleDisplayFrame).top
            val windowTop = IntArray(2).also(window::getLocationOnScreen)[1]
            // Dark is the last option. An anchor at the top cannot expose the two rows above it.
            val topMargin = (visibleTop - windowTop).coerceAtLeast(0) + 2 * anchor.height
            row.layoutParams = (row.layoutParams as FrameLayout.LayoutParams).apply { this.topMargin = topMargin }
            await("theme row moved away from the safe top edge") { row.top >= topMargin && !row.isLayoutRequested }
            val compactBounds = bounds(trigger())
            assertEquals(inset, compactBounds.left)
            assertEquals(row.width - inset, compactBounds.right)
            val hiddenChoices = descendants(row).filterIsInstance<SettingsSegments>().single()
            assertFalse(hiddenChoices.isShown)
            assertTrue(light(options()).performClick())
            await("vetoed choice dismissed") { !owner.isExpanded }
            assertEquals(listOf("light"), requests)
            assertTrue(writes.isEmpty())
            val opened = options()
            assertEquals("Dark", opened.single { it.isSelected }.createAccessibilityNodeInfo().contentDescription)
            accept = true
            val popup = window.getChildAt(window.childCount - 1) as ViewGroup
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                assertTrue(popup.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_UP)))
            }
            // A different writer commits Auto before the row's flow collector receives the change.
            committed = committed.copy(appTheme = AppTheme.FOLLOW_SYSTEM)
            val scrim = (0 until popup.childCount).map(popup::getChildAt).single {
                it.isClickable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            assertTrue(scrim.performClick())
            await("stale theme choice dismissed") { !owner.isExpanded }
            assertEquals(AppTheme.FOLLOW_SYSTEM, committed.appTheme)
            assertEquals(listOf("light"), requests)
            assertTrue(writes.isEmpty())
            val next = options()
            assertEquals("Auto", next.single { it.isSelected }.createAccessibilityNodeInfo().contentDescription)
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
            assertEquals("Light", (0 until hiddenChoices.childCount).map(hiddenChoices::getChildAt).single { it.isSelected }.contentDescription)
            assertTrue((0 until hiddenChoices.childCount).map { hiddenChoices.getChildAt(it).top }.distinct().size == 1)
            val selector = hiddenChoices.parent as ViewGroup
            val titleBounds = bounds(descendants(selector).filterIsInstance<app.smallthings.email.core.ui.nativeui.MailParagraph>().single())
            val capsuleBounds = bounds(hiddenChoices)
            val rtl = selector.layoutDirection == View.LAYOUT_DIRECTION_RTL
            assertEquals(inset, if (rtl) row.width - titleBounds.right else titleBounds.left)
            assertEquals(inset, if (rtl) capsuleBounds.left else row.width - capsuleBounds.right)
            assertTrue(titleBounds.top < capsuleBounds.bottom && capsuleBounds.top < titleBounds.bottom)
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

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wideningAnOpenAvatarPreferenceRestoresTheWideSelectorWithoutEditing() = withAvatarDropdownFrames {
        val menu = openNarrowAvatarMenu { assertTrue(it.requestFocusFromTouch()) }
        val row = menu.holder.itemView
        // Let the attached window traverse both the resized preference and its live sibling overlay.
        resizePreferenceRow(row, 360)
        val choices = descendants(row).filterIsInstance<app.smallthings.email.core.ui.setting.dialog.SettingsSegments>().single()
        awaitDropdown { choices.isShown && choices.width > 0 && !checkNotNull(dropdownOwner).isExpanded }
        assertTrue(choices.hasFocus())
        assertFalse(menu.iconOption.isAttachedToWindow)
        menu.iconOption.performClick()
        assertTrue(menu.edits.isEmpty())
        assertTrue(choices.getChildAt(0).isSelected)
        val iconLabel = row.context.getString(R.string.account_settings_avatar_mode_icon)
        val icon = descendants(choices).filterIsInstance<org.smallthingz.ui.MaterialActionButton>().single { it.label == iconLabel }
        assertTrue(icon.performClick())
        assertEquals(listOf(AvatarEditorTarget.ICON), menu.edits)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wideningAvatarPreferencePreservesOtherKeyboardFocus() = withAvatarDropdownFrames {
        val other = View(context()).apply { isFocusableInTouchMode = true }
        val menu = openNarrowAvatarMenu {
            val window = controller.get().findViewById<FrameLayout>(android.R.id.content)
            window.addView(other, FrameLayout.LayoutParams(1, 1))
            assertTrue(other.requestFocusFromTouch())
        }
        resizePreferenceRow(menu.holder.itemView, 360)
        awaitDropdown { !checkNotNull(dropdownOwner).isExpanded && !menu.iconOption.isAttachedToWindow }
        assertTrue(other.isFocused)
        assertTrue(menu.edits.isEmpty())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun unchangedAvatarPreferenceRebindKeepsAnOpenOptionActionable() = withAvatarDropdownFrames {
        val menu = openNarrowAvatarMenu()
        menu.preference.onBindViewHolder(menu.holder)
        assertTrue(checkNotNull(dropdownOwner).isExpanded)
        assertTrue(menu.iconOption.isShown && menu.iconOption.isAttachedToWindow)
        assertTrue(menu.edits.isEmpty())
        assertTrue(menu.iconOption.performClick())
        awaitDropdown { !checkNotNull(dropdownOwner).isExpanded }
        assertEquals(listOf(AvatarEditorTarget.ICON), menu.edits)
    }

    private fun withAvatarDropdownFrames(block: () -> Unit) {
        val wasPaused = ShadowChoreographer.isPaused()
        val oldDelay = ShadowChoreographer.getFrameDelay()
        try {
            // Step real animation callbacks without letting a pending callback advance the shadow clock itself.
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            block()
        } finally {
            try {
                controller.get().setContentView(FrameLayout(context()))
            } finally {
                ShadowChoreographer.setFrameDelay(oldDelay)
                ShadowChoreographer.setPaused(wasPaused)
            }
        }
    }

    private data class OpenAvatarMenu(
        val preference: AccountAvatarPreference,
        val holder: PreferenceViewHolder,
        val iconOption: View,
        val edits: List<AvatarEditorTarget>,
    )

    private fun openNarrowAvatarMenu(beforeOpen: (View) -> Unit = {}): OpenAvatarMenu {
        val edits = mutableListOf<AvatarEditorTarget>()
        val pref = AccountAvatarPreference(context()).apply {
            bindAvatar(Avatar.Monogram(AccountIdFactory.create(), "AM"), Color.BLUE)
            onEditAvatar = { edits += it }
        }
        val holder = bind(pref)
        val row = holder.itemView
        resizePreferenceRow(row, 224)
        val trigger = descendants(row).filterIsInstance<NativeChoiceField>().single { it.isShown }.inputTarget
        beforeOpen(trigger)
        assertTrue(trigger.isEnabled && trigger.performClick())
        val overlayHost = controller.get().findViewById<FrameLayout>(android.R.id.content)
        val iconLabel = row.context.getString(R.string.account_settings_avatar_mode_icon)
        fun visibleIcon() = descendants(overlayHost).singleOrNull {
            it !== trigger && it.isShown && it.isFocusable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                it.createAccessibilityNodeInfo().contentDescription == iconLabel
        }
        awaitDropdown { checkNotNull(dropdownOwner).isExpanded && visibleIcon() != null }
        assertTrue(edits.isEmpty())
        return OpenAvatarMenu(pref, holder, checkNotNull(visibleIcon()), edits)
    }

    private fun resizePreferenceRow(row: View, widthDp: Int) {
        row.layoutParams = row.layoutParams.apply { width = (widthDp * row.resources.displayMetrics.density).toInt() }
        awaitDropdown { row.width == row.layoutParams.width && !row.isLayoutRequested }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun versionedDropdownOnlyOffersChoicesWhileItsOwnerHasARevision() {
        val delivered = mutableListOf<String>()
        val preference = twoChoices(context(), "Count").apply {
            onBoundChoice = { _, id -> delivered += id }
        }
        val holder = bind(preference)
        fun assertReadOnly() {
            val views = descendants(holder.itemView).toList()
            assertTrue(views.none { it is NativeChoiceField })
            val row = views.filterIsInstance<SettingsActionRow>().single()
            assertFalse(row.isClickable)
            assertFalse(row.isFocusable)
        }
        assertReadOnly()

        preference.boundChoiceVersion = Any()
        preference.onBindViewHolder(holder)
        val trigger = dropdownOf(holder)
        awaitDropdown { trigger.width > 0 && trigger.isShown }
        assertTrue(trigger.performClick())
        awaitDropdown { checkNotNull(dropdownOwner).isExpanded }

        preference.boundChoiceVersion = null
        preference.onBindViewHolder(holder)
        assertReadOnly()
        assertFalse(checkNotNull(dropdownOwner).isExpanded)
        assertTrue(delivered.isEmpty())

        preference.boundChoiceVersion = Any()
        preference.onBindViewHolder(holder)
        assertNotSame(trigger, dropdownOf(holder))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun versionedDropdownDeliversItsOpeningRevisionBeforeTheHolderRebinds() {
        val openingRevision = Any()
        val delivered = mutableListOf<Pair<Any, String>>()
        val preference = twoChoices(context(), "Count").apply {
            boundChoiceVersion = openingRevision
            onBoundChoice = { revision, id -> delivered += revision to id }
        }
        val holder = bind(preference)
        val trigger = dropdownOf(holder)
        val window = controller.get().findViewById<FrameLayout>(android.R.id.content)
        awaitDropdown { trigger.width > 0 && trigger.isShown }
        assertTrue(trigger.performClick())
        fun stagedOption() = descendants(window).singleOrNull {
            it.isShown && it.isFocusable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                it.createAccessibilityNodeInfo().contentDescription == "Two"
        }
        awaitDropdown { stagedOption() != null }
        val option = checkNotNull(stagedOption())

        // The observer has updated the preference. Its manually held row still shows the opening snapshot.
        preference.boundChoiceVersion = Any()
        preference.value = "two"
        assertTrue(checkNotNull(dropdownOwner).isExpanded)
        assertTrue(descendants(trigger).filterIsInstance<android.widget.TextView>().any { it.text.toString() == "One" })
        assertTrue(option.performClick())
        awaitDropdown { !checkNotNull(dropdownOwner).isExpanded }

        assertEquals(listOf(openingRevision to "two"), delivered)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun retiredVersionedChoiceCannotFallBackToTheOrdinaryPreferenceSetter() {
        val delivered = mutableListOf<String>()
        val writes = mutableListOf<String>()
        val preference = twoChoices(context(), "Count").apply {
            boundChoiceVersion = Any()
            onBoundChoice = { _, id -> delivered += id }
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value ->
                writes += value.toString()
                true
            }
        }
        val holder = bind(preference)
        val trigger = dropdownOf(holder)
        val window = controller.get().findViewById<FrameLayout>(android.R.id.content)
        awaitDropdown { trigger.width > 0 && trigger.isShown }
        assertTrue(trigger.performClick())
        fun option() = descendants(window).singleOrNull {
            it.isShown && it.isFocusable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                it.createAccessibilityNodeInfo().contentDescription == "Two"
        }
        awaitDropdown { option() != null }
        // Hold the adapter bind so the native option still carries its retired owner's revision.
        preference.onBoundChoice = null
        preference.boundChoiceVersion = null
        assertTrue(requireNotNull(option()).performClick())
        awaitDropdown { !checkNotNull(dropdownOwner).isExpanded }
        assertEquals("one", preference.value)
        assertTrue(delivered.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cachedDropdownDetachRetiresOnlyItsOwnPopupAndKeepsSiblingChoiceActionable() {
        val page = FrameLayout(context())
        controller.get().setContentView(page)
        val owner = ReverbDropdownOwner(page).also { dropdownOwner = it }
        val bindings = PreferenceRowBindings()
        val first = twoChoices(page.context, "First")
        val second = twoChoices(page.context, "Second")
        val writes = mutableListOf<String>()
        second.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value -> writes += value.toString(); true }
        val a = addDropdown(page, owner, bindings, first, 0)
        val b = addDropdown(page, owner, bindings, second, 100)
        val window = controller.get().findViewById<FrameLayout>(android.R.id.content)
        val old = dropdownOf(a)
        val bTrigger = dropdownOf(b)
        fun open(trigger: View): View {
            awaitDropdown { trigger.width > 0 && trigger.isShown }
            check(trigger.performClick())
            fun action() = descendants(window).singleOrNull {
                it.isShown && it.isFocusable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                    it.createAccessibilityNodeInfo().contentDescription == "Two"
            }
            awaitDropdown { action() != null }
            return checkNotNull(action())
        }

        val ownOption = open(old)
        a.prepareCachedDropdownDetach()
        page.removeView(a.itemView)
        assertFalse(owner.isExpanded)
        assertFalse(ownOption.performClick())
        page.addView(a.itemView)
        val rebuilt = dropdownOf(a)
        assertNotSame(old, rebuilt)
        assertFalse(old.performClick())
        assertEquals("one", first.value)

        val siblingOption = open(bTrigger)
        assertTrue(siblingOption.requestFocusFromTouch())
        a.prepareCachedDropdownDetach()
        page.removeView(a.itemView)
        a.releaseCachedPreferenceDropdown()
        assertNull(a.reverbDropdownOwner())
        assertSame(owner, b.reverbDropdownOwner())
        assertTrue(owner.isExpanded)
        assertTrue(siblingOption.isFocused)
        assertFalse(rebuilt.performClick())
        assertTrue(siblingOption.performClick())
        awaitDropdown { !owner.isExpanded }
        assertEquals(listOf("two"), writes)
        assertEquals("two", second.value)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Suppress("DEPRECATION")
    fun categoryRetainsMeasuredTextOnRebindAndRefreshesDetachedFontChanges() {
        val base = context().createConfigurationContext(Configuration().apply { fontScale = 1f })
        val themed = ContextThemeWrapper(base, R.style.Theme_Email_Light)
        val pref = ReverbPreferenceCategory(themed).apply { title = "Account settings" }
        val holder = bind(pref)
        val label = descendants(holder.itemView).filterIsInstance<NativeSettingsLabel>().single()
        awaitDropdown { label.layout != null && label.height > 0 }
        val layout = checkNotNull(label.layout)
        val initialHeight = label.height

        pref.onBindViewHolder(holder)
        assertSame(layout, label.layout)
        assertTrue(androidx.core.view.ViewCompat.isAccessibilityHeading(label))

        val page = holder.itemView.parent as ViewGroup
        val params = holder.itemView.layoutParams
        page.removeView(holder.itemView)
        val resources = themed.resources
        resources.updateConfiguration(Configuration(resources.configuration).apply { fontScale = 2f }, resources.displayMetrics)
        page.addView(holder.itemView, params)
        awaitDropdown { label.height > initialHeight && label.layout != null }
        assertNotSame(layout, label.layout)
        assertEquals("Account settings", label.getText().toString())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Suppress("DEPRECATION")
    fun cachedDropdownRefreshesDetachedChangesAndRetiresOnPreferenceOrOwnerReplacement() {
        val base = context().createConfigurationContext(Configuration().apply { setLocale(Locale.US) })
        val themed = ContextThemeWrapper(base, R.style.Theme_Email_Light)
        val page = FrameLayout(themed)
        controller.get().setContentView(page)
        val owner = ReverbDropdownOwner(page).also { dropdownOwner = it }
        val pref = twoChoices(themed, "Count")
        val holder = addDropdown(page, owner, PreferenceRowBindings(), pref, 0)
        val field = dropdownOf(holder)
        awaitDropdown { field.width > 0 && field.height > 0 }
        fun fillLightness(): Float {
            val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.translate(-field.width / 2f, -3f)
                field.draw(canvas)
                return Color.luminance(bitmap.getPixel(0, 0))
            } finally {
                bitmap.recycle()
            }
        }
        val initialHeight = field.height
        val initialLightness = fillLightness()
        holder.prepareCachedDropdownDetach()
        page.removeView(holder.itemView)
        assertFalse(field.performClick())

        val translated = "Afficher tous les résultats disponibles pour cette recherche"
        pref.entries = arrayOf("Un", translated)
        pref.value = "two"
        themed.setTheme(R.style.Theme_Email_Dark)
        val resources = themed.resources
        resources.updateConfiguration(Configuration(resources.configuration).apply {
            setLocale(Locale.FRANCE)
            fontScale = 1.25f
        }, resources.displayMetrics)
        val width = (180 * resources.displayMetrics.density).toInt()
        page.addView(holder.itemView, FrameLayout.LayoutParams(width, -2))
        awaitDropdown {
            holder.itemView.width == width && field.height > initialHeight && fillLightness() < initialLightness
        }
        assertSame(field, dropdownOf(holder))
        assertTrue(descendants(field).filterIsInstance<android.widget.TextView>().any { it.text.toString() == translated })
        assertEquals(Locale.FRANCE, field.resources.configuration.locales[0])
        assertEquals(1.25f, field.resources.configuration.fontScale, 0f)

        val other = twoChoices(themed, "Other")
        other.onBindViewHolder(holder)
        val nextField = dropdownOf(holder)
        assertNotSame(field, nextField)
        assertFalse(field.performClick())
        val nextOwner = ReverbDropdownOwner(page)
        try {
            bindReverbDropdownOwner(holder, nextOwner)
            other.onBindViewHolder(holder)
            assertNotSame(nextField, dropdownOf(holder))
            assertFalse(nextField.performClick())
            assertEquals("one", other.value)
            assertEquals("two", pref.value)
        } finally {
            holder.releaseCachedPreferenceDropdown()
            nextOwner.close()
        }
    }

    private fun twoChoices(context: Context, label: String) = ReverbDropdownPreference(context).apply {
        title = label
        entries = arrayOf("One", "Two")
        entryValues = arrayOf("one", "two")
        value = "one"
    }

    private fun addDropdown(
        page: FrameLayout,
        owner: ReverbDropdownOwner,
        bindings: PreferenceRowBindings,
        preference: ReverbDropdownPreference,
        topDp: Int,
    ): PreferenceViewHolder {
        val row = LayoutInflater.from(page.context).inflate(preference.layoutResource, page, false)
        val holder = PreferenceViewHolder.createInstanceForTests(row)
        bindReverbDropdownOwner(holder, owner, bindings)
        preference.onBindViewHolder(holder)
        page.addView(row, FrameLayout.LayoutParams(-1, -2).apply {
            topMargin = (topDp * page.resources.displayMetrics.density).toInt()
        })
        return holder
    }

    private fun dropdownOf(holder: PreferenceViewHolder) =
        descendants(holder.itemView).filterIsInstance<NativeChoiceField>().single().inputTarget

    private fun awaitDropdown(ready: () -> Boolean) {
        repeat(90) {
            if (ready()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        assertTrue("Dropdown did not reach expected state", ready())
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
