package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.controller.push.PushController
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import java.io.File
import java.time.Duration
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.smallthingz.ui.SettingsToggleRow
import android.util.TypedValue
import kotlin.math.roundToInt

@Config(application = ReaderTestApp::class, sdk = [28], qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MessageListPreviewScreenTest : LegacyUiRobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun previewLinesPersistOnDismissAndSplitViewIsNotConfigurable() = withSettings { app ->
        val key = "messagelist_preview_lines"
        lateinit var accepted: String
        open(app, "display_preferences") { screen ->
            val choice = requireNotNull(screen.findPreference<PortableChoicePreference>(key))
            val field = screen.item(key).descendants.filterIsInstance<org.smallthingz.ui.NativeChoiceField>().single()
            val original = choice.value
            val openingIndex = choice.findIndexOfValue(original)
            check(openingIndex >= 0)
            val next = if (openingIndex == 0) 1 else openingIndex - 1
            val action = if (next > openingIndex) android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            assertThat(field.getChildAt(0).performClick()).isTrue()
            await { choice.isExpanded }
            val root = screen.requireActivity().window.decorView as ViewGroup
            val pane = root.descendants.filterIsInstance<ViewGroup>().single { it.accessibilityPaneTitle == choice.title }
            val picker = pane.descendants.single { it.createAccessibilityNodeInfo().className == "android.widget.NumberPicker" }
            assertThat(picker.performAccessibilityAction(action, null)).isTrue()
            assertThat(choice.value).isEqualTo(original)
            screen.requireActivity().onBackPressedDispatcher.onBackPressed()
            val id = choice.entryValues[next].toString()
            await { !choice.isExpanded && choice.value == id }
            accepted = id
        }
        open(app, "display_preferences") { screen ->
            assertThat(screen.findPreference<Preference>("splitview_mode") == null).isTrue()
            assertThat(requireNotNull(screen.findPreference<PortableChoicePreference>(key)).value).isEqualTo(accepted)
        }
    }

    @Test
    fun displayControlChangesRealSampleAndSurvivesReopening() = withSettings { app ->
        open(app, "display_preferences") { screen ->
            val activity = screen.requireActivity() as GeneralSettingsActivity
            val sample = screen.preview()
            assertThat(screen.item("message_list_sample").descendants.none { it.javaClass.name == "smallthingz.ui.components.NativeGroupLayout" }).isTrue()
            assertThat(sample.importantForAccessibility).isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            val subject = app.getString(R.string.settings_sample_subject)
            val senderChoice = requireNotNull(screen.findPreference<ReverbCheckBoxPreference>("messagelist_sender_above_subject"))
            val wasSenderFirst = senderChoice.isChecked
            assertThat(sample.firstLine() == subject).isEqualTo(!wasSenderFirst)
            val toggle = screen.item(senderChoice.key).descendants.filterIsInstance<SettingsToggleRow>().single()
            assertThat(toggle.requestFocusFromTouch()).isTrue()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                assertThat(toggle.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_CENTER))).isTrue()
            }
            await { senderChoice.isChecked != wasSenderFirst }
            val lines = requireNotNull(screen.findPreference<ListPreference>("messagelist_preview_lines"))
            lines.value = "0"
            await {
                val row = screen.preview()
                (row.firstLine() == subject) == wasSenderFirst &&
                    !row.secondLine().text.contains(app.getString(R.string.settings_sample_excerpt))
            }
            val withoutExcerpt = screen.sampleDescription().createAccessibilityNodeInfo().contentDescription.toString().lines()
            assertThat(withoutExcerpt[1]).isEqualTo(screen.preview().firstLine())
            assertThat(withoutExcerpt.contains(app.getString(R.string.settings_sample_excerpt))).isFalse()
            lines.value = "2"
            await { screen.preview().secondLine().maxLines == 2 }
            val description = screen.sampleDescription()
            assertThat(description.isClickable).isFalse()
            assertThat((description as ViewGroup).descendantFocusability).isEqualTo(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
            assertThat(description.contentDescription.contains(app.getString(R.string.settings_sample_excerpt))).isTrue()
            capture("display-light", screen)
            requireNotNull(screen.findPreference<Preference>("font_size")).performClick()
            val fonts = activity.screen()
            assertThat(fonts.findPreference<ListPreference>("message_list_subject_font") != null).isTrue()
            activity.onBackPressedDispatcher.onBackPressed()
            val reopened = activity.screen()
            assertThat(reopened.preview().firstLine() == subject).isEqualTo(wasSenderFirst)
            assertThat(reopened.preview().secondLine().maxLines).isEqualTo(2)
        }
    }

    @Test
    fun threadedPreviewExposesItsVisibleMessageCountOnce() = withSettings { app ->
        open(app, "display_preferences") { screen ->
            val threaded = requireNotNull(screen.findPreference<ReverbCheckBoxPreference>("threaded_view"))
            val countLabel = app.resources.getQuantityString(R.plurals.account_setup_options_email_display_count_messages, 3, 3)

            for (grouped in listOf(true, false, true)) {
                if (threaded.isChecked != grouped) threaded.performClick()
                await {
                    val count = screen.preview().findViewById<TextView>(R.id.message_list_thread_count)
                    threaded.isChecked == grouped && count.visibility == (if (grouped) View.VISIBLE else View.GONE)
                }
                val item = screen.item("message_list_sample")
                if (grouped) {
                    assertThat(item.findViewById<TextView>(R.id.message_list_thread_count).text.toString()).isEqualTo("3")
                }
                val summary = screen.sampleDescription()
                val spoken = summary.createAccessibilityNodeInfo().contentDescription.toString().lines()
                assertThat(spoken.count { it == countLabel }).isEqualTo(if (grouped) 1 else 0)
                assertThat(screen.preview().importantForAccessibility)
                    .isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-night")
    fun narrowDarkFontScreenUsesCurrentRolesAtDoubleTextSize() = withSettings(dark = true) { app ->
        open(app, "font_size") { screen ->
            val senderFirst = (screen.preferenceManager.preferenceDataStore as GeneralSettingsDataStore)
                .getBoolean("messagelist_sender_above_subject", false)
            val firstKey = if (senderFirst) "message_list_sender_font" else "message_list_subject_font"
            fun pixels(size: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size.toFloat(), screen.resources.displayMetrics)
            fun size() = screen.preview().findViewById<TextView>(R.id.message_list_first_line).textSize
            val choice = requireNotNull(screen.findPreference<ListPreference>(firstKey))
            choice.value = "10"
            await { size() == pixels(10) }
            choice.value = "22"
            await { size() == pixels(22) }
            val secondKey = if (senderFirst) "message_list_subject_font" else "message_list_sender_font"
            requireNotNull(screen.findPreference<ListPreference>(secondKey)).value = "20"
            await {
                val text = screen.preview().secondLine().text as Spanned
                val span = text.getSpans(0, text.length, AbsoluteSizeSpan::class.java).singleOrNull()
                span != null && !span.dip && span.size == pixels(20).roundToInt()
            }
            val date = requireNotNull(screen.findPreference<ListPreference>("message_list_date_font"))
            date.value = "18"
            val preview = requireNotNull(screen.findPreference<ListPreference>("message_list_preview_font"))
            preview.value = "16"
            await {
                val row = screen.preview()
                row.findViewById<TextView>(R.id.message_list_date).textSize == pixels(18) &&
                    row.secondLine().textSize == pixels(16)
            }
            val row = screen.preview()
            val bounds = Rect()
            assertThat(row.getGlobalVisibleRect(bounds) && bounds.height() == row.height && bounds.width() == row.width).isTrue()
            capture("fonts-dark-2x", screen)
        }
    }

    private fun NativeMessageItemView.firstLine() = findViewById<TextView>(R.id.message_list_first_line).text.toString()
    private fun NativeMessageItemView.secondLine() = findViewById<TextView>(R.id.message_list_second_line)

    private fun PreferenceFragmentCompat.item(key: String): ViewGroup {
        val list = listView
        val position = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
        check(position >= 0)
        fun current() = list.findViewHolderForAdapterPosition(position)?.itemView as? ViewGroup
        val visible = Rect()
        if (current()?.let { it.getGlobalVisibleRect(visible) && visible.height() == it.height } != true) {
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
        }
        await { current()?.isShown == true && !list.hasPendingAdapterUpdates() && !list.isLayoutRequested }
        return requireNotNull(current())
    }

    private fun PreferenceFragmentCompat.preview(): NativeMessageItemView =
        item("message_list_sample").descendants.filterIsInstance<NativeMessageItemView>().single()

    private fun PreferenceFragmentCompat.sampleDescription(): View =
        item("message_list_sample").descendants.single {
            it.isScreenReaderFocusable && it.contentDescription?.startsWith(getString(R.string.settings_message_list_sample)) == true
        }

    private fun await(ready: () -> Boolean) {
        repeat(160) {
            if (ready()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            Thread.yield()
        }
        check(ready()) { "The settings row did not settle" }
    }

    private fun capture(name: String, screen: PreferenceFragmentCompat) {
        val view = screen.requireActivity().window.decorView
        val list = screen.listView
        val position = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition("message_list_sample")
        list.findFocus()?.clearFocus()
        list.stopScroll()
        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
        var consecutive = 0
        fun holder() = list.findViewHolderForAdapterPosition(position)?.itemView as? ViewGroup
        await {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            val item = holder()
            val shown = Rect()
            val stable = item != null && item.getGlobalVisibleRect(shown) && item.height == shown.height() &&
                list.scrollState == RecyclerView.SCROLL_STATE_IDLE && !list.isComputingLayout &&
                !list.isLayoutRequested && !list.hasPendingAdapterUpdates() && list.itemAnimator?.isRunning != true
            consecutive = if (stable) consecutive + 1 else 0
            consecutive >= 3
        }
        val item = requireNotNull(holder())
        val row = item.descendants.filterIsInstance<NativeMessageItemView>().single()
        val next = requireNotNull(list.findViewHolderForAdapterPosition(position + 1)).itemView
        fun top(v: View) = IntArray(2).also(v::getLocationInWindow)[1]
        val second = row.secondLine()
        val layout = requireNotNull(second.layout)
        val last = minOf(layout.lineCount, second.maxLines) - 1
        val lineBottom = layout.getLineBottom(last)
        val inkBottom = top(second) + second.totalPaddingTop - second.scrollY + lineBottom
        val metrics = "line=$last lineBottom=$lineBottom textY=${top(second)} textH=${second.height} " +
            "padding=${second.totalPaddingTop} scroll=${second.scrollY} ink=$inkBottom rowY=${top(row)} " +
            "rowH=${row.height} itemY=${top(item)} itemH=${item.height} nextY=${top(next)}"
        val folder = System.getProperty("mail.settings.previewCaptureDir")
        if (folder != null) {
            File(folder).mkdirs()
            File(folder, "$name-bounds.txt").writeText(metrics)
        }
        check(inkBottom <= top(second) + second.height && inkBottom <= top(row) + row.height &&
            inkBottom <= top(item) + item.height && inkBottom <= top(next)) { metrics }
        if (folder == null) return
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            File(folder).mkdirs()
            File(folder, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun GeneralSettingsActivity.screen(): PreferenceFragmentCompat {
        supportFragmentManager.executePendingTransactions()
        val fragment = supportFragmentManager.findFragmentById(R.id.generalSettingsContainer) as PreferenceFragmentCompat
        await { fragment.isResumed && fragment.view?.isAttachedToWindow == true }
        return fragment
    }

    private fun open(app: Application, section: String, body: (PreferenceFragmentCompat) -> Unit) {
        val control = Robolectric.buildActivity(GeneralSettingsActivity::class.java, GeneralSettingsActivity.getIntent(app, section))
        try {
            ShadowChoreographer.setPaused(false)
            try {
                control.setup().visible()
                await { control.get().window.decorView.isAttachedToWindow }
                control.windowFocusChanged(true)
            } finally {
                ShadowChoreographer.setPaused(true)
            }
            val manager = control.get().supportFragmentManager
            manager.executePendingTransactions()
            body(manager.findFragmentById(R.id.generalSettingsContainer) as PreferenceFragmentCompat)
        } finally {
            control.close()
        }
    }

    private fun withSettings(dark: Boolean = false, body: (Application) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val before = Configuration(app.resources.configuration)
        val theme = if (dark) R.style.Theme_Email_Dark else R.style.Theme_Email_Light
        if (dark) app.resources.updateConfiguration(Configuration(before).apply { fontScale = 2f }, app.resources.displayMetrics)
        loadKoinModules(module {
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn theme } }
            single<FeatureFlagProvider> { FeatureFlagProvider { FeatureFlagResult.Disabled } }
        })
        val paused = ShadowChoreographer.isPaused()
        val delay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            body(app)
        } finally {
            ShadowChoreographer.setPaused(paused)
            ShadowChoreographer.setFrameDelay(delay)
            if (dark) app.resources.updateConfiguration(before, app.resources.displayMetrics)
        }
    }
}
