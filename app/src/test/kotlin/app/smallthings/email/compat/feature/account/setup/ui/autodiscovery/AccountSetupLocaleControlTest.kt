package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import android.graphics.Rect
import android.os.Looper
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.ConfigStep
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.State
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.common.provider.BrandNameProvider
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import smallthingz.ui.components.NativeLabeledTextField
import smallthingz.ui.components.NativeMaterialButtonView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "ar-w411dp-h891dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class AccountSetupLocaleControlTest {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    @Test
    fun arabicSetupFieldsPasswordVisibilityAndRetry() {
        val expected = when (val arm = System.getenv("MAIL_SETUP_LOCALE_ARM") ?: "recovered") {
            "stock" -> listOf("Email address", "Password", "Show password", "Hide password", "Retry")
            "recovered" -> listOf("عنوان البريد الإلكتروني", "كلمة المرور", "عرض كلمة المرور", "إخفاء كلمة المرور", "إعادة المحاولة")
            else -> error("Unknown test arm $arm")
        }
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val model = FakeAccountAutoDiscoveryViewModel(State(configStep = ConfigStep.PASSWORD))
        val manager = activity.getSystemService(AccessibilityManager::class.java)
        val oldEnabled = manager.isEnabled
        val oldTouch = manager.isTouchExplorationEnabled
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        try {
            assertEquals("ar", activity.resources.configuration.locales[0].language)
            val root = AccountAutoDiscoveryScreen(
                activity, activity, onNext = {}, onBack = {}, viewModel = model,
                brandNameProvider = object : BrandNameProvider { override val brandName = "Email" },
            ) as ViewGroup
            activity.setContentView(root)
            controller.windowFocusChanged(true)
            settle()
            layoutScreen(root)
            fun editor(hint: String): EditText = root.descendants.filterIsInstance<EditText>()
                .single { it.isShown && hint in it.autofillHints.orEmpty() }
            val email = editor(View.AUTOFILL_HINT_EMAIL_ADDRESS)
            val password = editor(View.AUTOFILL_HINT_PASSWORD)
            val field = root.descendants.filterIsInstance<NativeLabeledTextField>().single { it.editor === password }
            val toggle = field.descendants.filterIsInstance<NativeMaterialButtonView>().single { it.isShown }
            assertEquals(expected[0], email.createAccessibilityNodeInfo().hintText.toString())
            assertEquals(expected[1], password.createAccessibilityNodeInfo().hintText.toString())
            assertEquals(expected[2], caption(toggle))
            assertTrue(toggle.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertNull(password.transformationMethod)
            assertEquals(expected[3], caption(toggle))
            assertTrue(toggle.performClick())
            assertTrue(password.transformationMethod is PasswordTransformationMethod)
            assertEquals(expected[2], caption(toggle))
            val next = root.descendants.filterIsInstance<NativeMaterialButtonView>()
                .single { it.isShown && it.label.getText().toString() == "التالي" }
            assertEquals("التالي", caption(next))
            assertTrue(next.performClick())
            assertEquals(Event.OnNextClicked, model.events.last())
            model.initState(State(error = AccountAutoDiscoveryContract.Error.NetworkError))
            settle()
            layoutScreen(root)
            assertTrue(!next.isShown)
            val retry = root.descendants.filterIsInstance<NativeMaterialButtonView>()
                .single { it.isShown && it.label.getText().toString() in listOf("إعادة المحاولة", "Retry") }
            assertEquals(expected[4], caption(retry))
            assertTrue(retry.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(Event.OnRetryClicked, model.events.last())
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
            shadowOf(manager).setTouchExplorationEnabled(oldTouch)
            shadowOf(manager).setEnabled(oldEnabled)
        }
    }

    private fun caption(button: NativeMaterialButtonView): String {
        assertTrue(button.isAttachedToWindow && button.isShown && button.isEnabled)
        assertEquals("Setup controls require a visible Android window", View.VISIBLE, button.windowVisibility)
        val painted = button.label.getText().toString()
        // The labelled field and its trailing slot are accessibility-NO wrappers.
        // Android's accessible parent registers the merged button rather than its painted child.
        button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)
        val chain = generateSequence<View>(button) { it.parent as? View }.joinToString(" / ") {
            "${it.javaClass.simpleName}(${it.width}x${it.height},alpha=${it.alpha},importance=${it.importantForAccessibility})"
        }
        assertTrue("Visible bounds for '$painted': $chain", button.getGlobalVisibleRect(Rect()))
        val owner = requireNotNull(button.parentForAccessibility as? ViewGroup) { "Missing accessibility parent: $chain" }
        val registered = ArrayList<View>().also(owner::addChildrenForAccessibility)
        assertTrue("Merged action '$painted' registered by its parent: $chain", button in registered)
        val node = requireNotNull(button.createAccessibilityNodeInfo()) { "Missing registered action '$painted': $chain" }
        try {
            assertTrue(node.isVisibleToUser)
            assertTrue(node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
            assertEquals(painted, node.contentDescription.toString())
        } finally {
            node.recycle()
        }
        return painted
    }

    private fun layoutScreen(root: ViewGroup) {
        val width = View.MeasureSpec.makeMeasureSpec(411, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
        root.measure(width, height)
        root.layout(0, 0, 411, 800)
    }

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }
}
