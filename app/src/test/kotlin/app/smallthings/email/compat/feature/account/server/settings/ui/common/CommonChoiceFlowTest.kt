package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.app.Application
import android.content.res.Configuration
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersScreen
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import java.time.Duration
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeDropdown

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "ar-rEG-w320dp-h640dp")
class CommonChoiceFlowTest {
    @Test
    fun specialFolderChoicesStayHiddenDuringStatusAndConfigurationRebinds() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val options = listOf(SpecialFolderOption.None(true), SpecialFolderOption.None())
        val form = SpecialFoldersContract.FormState(options, options, options, options, options)
        val ready = SpecialFoldersContract.State(formState = form, isManualSetup = true, isLoading = false)
        val model = object : SpecialFoldersContract.ViewModel {
            override val state = MutableStateFlow(ready)
            override val effect = MutableSharedFlow<SpecialFoldersContract.Effect>()
            override fun event(event: SpecialFoldersContract.Event) = Unit
        }
        val brand = object : BrandNameProvider { override val brandName = "Email" }
        try {
            val screen = SpecialFoldersScreen(activity, activity, {}, {}, model, brand) as ViewGroup
            activity.setContentView(screen)
            fun checkChoices(state: SpecialFoldersContract.State, visible: Boolean) {
                model.state.value = state
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
                val fields = screen.descendants.filterIsInstance<NativeServerChoiceField<*>>().toList()
                assertEquals(5, fields.size)
                val visibility = if (visible) View.VISIBLE else View.GONE
                assertTrue(fields.all { it.visibility == visibility })
                screen.dispatchConfigurationChanged(Configuration(activity.resources.configuration))
                assertTrue(fields.all { it.visibility == visibility })
            }
            checkChoices(ready, true)
            checkChoices(ready.copy(isLoading = true), false)
            checkChoices(ready.copy(error = SpecialFoldersContract.Failure.LoadFoldersFailed(null)), false)
            checkChoices(ready.copy(isSuccess = true), false)
            checkChoices(ready, true)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun compactFieldsKeepContainerInsetsAndReturnFocusToTheOpeningControl() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        controller.windowFocusChanged(true)
        val activity = controller.get()
        val host = activity.findViewById<FrameLayout>(android.R.id.content)
        val owner = ReverbDropdownOwner(host)
        val page = FrameLayout(activity)
        activity.setContentView(page)
        val sibling = View(activity).apply { isFocusableInTouchMode = true }
        page.addView(sibling, FrameLayout.LayoutParams(40, 40))
        fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        val edits = mutableListOf<String>()
        try {
            for (focusSibling in listOf(false, true)) {
                val content = ReverbChoiceContent("Appearance", "Auto", listOf("Auto", "Light", "Dark")) { it }
                val field = owner.field(activity, content, onSelected = edits::add)
                val frame = FrameLayout.LayoutParams(224, -2).apply { leftMargin = 16; topMargin = 150 }
                page.addView(field.view, frame)
                idle()
                assertEquals(224, field.trigger.width)
                assertEquals(0, field.trigger.left)
                val previous = if (focusSibling) sibling else field.trigger
                assertTrue(previous.requestFocusFromTouch())
                assertTrue(field.trigger.performClick())
                assertTrue(owner.isExpanded)
                val popup = host.getChildAt(host.childCount - 1)
                popup.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
                popup.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
                field.suspendInput()
                var returned = false
                field.trigger.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
                    if (focused) returned = true
                }
                field.close()
                assertEquals(!focusSibling, returned)
                assertFalse(owner.isExpanded)
                assertFalse(field.trigger.performClick())
                if (focusSibling) assertTrue(sibling.isFocused)
                assertTrue(edits.isEmpty())
                page.removeView(field.view)
                idle()
            }
        } finally {
            owner.close()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun setupRejectsOldAuthAfterProviderChangeAndCommitsOnlyCurrentTypedValue() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        controller.windowFocusChanged(true)
        val activity = controller.get()
        val host = activity.findViewById<FrameLayout>(android.R.id.content)
        val owner = ReverbDropdownOwner(host)
        val context = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply { fontScale = 2f })
        var options = listOf(11, 22, 33)
        var selected = 11
        val changes = mutableListOf<Int>()
        lateinit var field: NativeServerChoiceField<Int>
        field = NativeServerChoiceField(context, owner, activity, "المصادقة", { options }, { selected }, { "خيار" }) {
            selected = it
            changes += it
            field.bind()
        }
        try {
            host.layoutDirection = View.LAYOUT_DIRECTION_RTL
            activity.setContentView(field)
            fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            idle()
            val choice = (0 until field.childCount).map(field::getChildAt).filterIsInstance<NativeDropdown<*>>().single()
            val trigger = choice
            assertTrue(trigger.height > 0)
            assertTrue(trigger.descendants.filterIsInstance<smallthingz.ui.text.view.ParagraphView>().any { it.getText() == "المصادقة" })
            fun open(): ViewGroup {
                assertTrue(trigger.performClick())
                assertTrue(owner.isExpanded)
                return host.getChildAt(host.childCount - 1) as ViewGroup
            }
            fun key(pane: View, code: Int) {
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) pane.dispatchKeyEvent(KeyEvent(action, code))
            }
            val obsolete = open()
            key(obsolete, KeyEvent.KEYCODE_DPAD_DOWN)
            options = listOf(11, 44, 55)
            field.bind()
            assertFalse(owner.isExpanded)
            key(obsolete, KeyEvent.KEYCODE_BACK)
            assertTrue(changes.isEmpty())
            idle()
            val current = open()
            key(current, KeyEvent.KEYCODE_DPAD_DOWN)
            assertTrue(changes.isEmpty())
            key(current, KeyEvent.KEYCODE_BACK)
            assertEquals(listOf(44), changes)
            idle()
            field.bind(enabled = false)
            trigger.performClick()
            assertFalse(owner.isExpanded)
            options = listOf(44)
            field.bind()
            assertEquals(View.GONE, choice.visibility)
            assertEquals(listOf(44), changes)
        } finally {
            field.close()
            owner.close()
            controller.pause().stop().destroy()
        }
    }
}
