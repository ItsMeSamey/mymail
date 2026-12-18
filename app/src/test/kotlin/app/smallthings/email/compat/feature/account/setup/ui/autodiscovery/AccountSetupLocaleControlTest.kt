package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import android.graphics.Rect
import android.os.Looper
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.oauth.ui.FakeAccountOAuthViewModel
import app.smallthings.email.core.validation.input.BooleanInputField
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.ConfigStep
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.State
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.common.provider.BrandNameProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import app.smallthings.email.core.android.testing.RobolectricFrameRule
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.RaisedIconAction
import org.smallthingz.ui.MaterialActionButton

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "ar-w411dp-h891dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class AccountSetupLocaleControlTest {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    @get:Rule
    val frames = RobolectricFrameRule()

    private fun openActivity() = frames.focusEmptyWindow {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().visible().apply { windowFocusChanged(true) }
    }

    @Test
    fun arabicSetupFieldsPasswordVisibilityAndRetry() {
        val expected = when (val arm = System.getenv("MAIL_SETUP_LOCALE_ARM") ?: "recovered") {
            "stock" -> listOf("Email address", "Password", "Show password", "Hide password", "Retry")
            "recovered" -> listOf("عنوان البريد الإلكتروني", "كلمة المرور", "عرض كلمة المرور", "إخفاء كلمة المرور", "إعادة المحاولة")
            else -> error("Unknown test arm $arm")
        }
        val controller = openActivity()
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
            settle()
            layoutScreen(root)
            fun editor(hint: String): EditText = root.descendants.filterIsInstance<EditText>()
                .single { it.isShown && hint in it.autofillHints.orEmpty() }
            val email = editor(View.AUTOFILL_HINT_EMAIL_ADDRESS)
            val password = editor(View.AUTOFILL_HINT_PASSWORD)
            val field = root.descendants.filterIsInstance<MailFormEditor>().single { password in it.descendants }
            val toggle = field.descendants.filterIsInstance<RaisedIconAction>().single { it.isShown }
            assertEquals(expected[0], email.createAccessibilityNodeInfo().hintText.toString())
            assertEquals(expected[1], password.createAccessibilityNodeInfo().hintText.toString())
            assertEquals(expected[2], caption(toggle))
            assertTrue(toggle.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            assertNull(password.transformationMethod)
            assertEquals(expected[3], caption(toggle))
            assertTrue(toggle.performClick())
            assertTrue(password.transformationMethod is PasswordTransformationMethod)
            assertEquals(expected[2], caption(toggle))
            val next = root.descendants.filterIsInstance<MaterialActionButton>()
                .single { it.isShown && it.label.toString() == "التالي" }
            assertEquals("التالي", caption(next))
            assertTrue(next.performClick())
            assertEquals(Event.OnNextClicked, model.events.last())
            model.initState(State(error = AccountAutoDiscoveryContract.Error.NetworkError))
            settle()
            layoutScreen(root)
            assertTrue(!next.isShown)
            val retry = root.descendants.filterIsInstance<MaterialActionButton>()
                .single { it.isShown && it.label.toString() in listOf("إعادة المحاولة", "Retry") }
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

    @Test fun addressNextOnlyBeforeProviderChoice() {
        openActivity().use { window ->
            val activity = window.get()
            val model = FakeAccountAutoDiscoveryViewModel()
            val root = AccountAutoDiscoveryScreen(activity, activity, {}, {}, model, app.smallthings.email.compat.feature.account.setup.ui.FakeBrandNameProvider) as ViewGroup
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            val address = root.descendants.filterIsInstance<EditText>().single { it.isShown }
            address.setText("sender@example.invalid")
            assertEquals(Event.EmailAddressChanged("sender@example.invalid"), model.events.last())
            assertTrue(root.descendants.filterIsInstance<android.widget.Button>().none { it.isShown })
            val next = root.descendants.filterIsInstance<MaterialActionButton>().single { it.isShown && it.label == activity.getString(app.smallthings.email.android.R.string.account_common_button_next) }
            next.performClick()
            assertEquals(Event.OnNextClicked, model.events.last())
            model.initState(State(isLoading = true))
            shadowOf(Looper.getMainLooper()).idle()
            val oauth = model.oAuthViewModel as FakeAccountOAuthViewModel
            oauth.initState(AccountOAuthContract.State(isGoogleSignIn = true))
            model.initState(State(configStep = ConfigStep.OAUTH, configurationApproved = BooleanInputField(true)))
            shadowOf(Looper.getMainLooper()).idle()
            val branded = root.descendants.filterIsInstance<android.widget.Button>().single { it.isShown }
            assertTrue(branded.compoundDrawablesRelative.first() != null)
            assertTrue(branded.performClick())
            assertEquals(listOf(AccountOAuthContract.Event.SignInClicked), oauth.events)
            model.initState(State(error = AccountAutoDiscoveryContract.Error.NetworkError))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(!branded.isAttachedToWindow)
            branded.performClick()
            assertEquals(1, oauth.events.size)
            root.descendants.filterIsInstance<MaterialActionButton>().single {
                it.isShown && it.label == activity.getString(R.string.account_setup_auto_discovery_result_header_subtitle_configuration_not_found)
            }.performClick()
            assertEquals(Event.OnEditConfigurationClicked, model.events.last())
        }
    }

    @Test
    @Config(sdk = [28], qualifiers = "ar-w320dp-h426dp-night-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun shortDarkAddressPageKeepsNextAndEditorVisibleAtDoubleFontScale() {
        openActivity().use { window ->
            val activity = window.get()
            val configuration = android.content.res.Configuration(activity.resources.configuration).apply { fontScale = 2f }
            val themed = android.view.ContextThemeWrapper(activity, R.style.Theme_Email_Dark).apply {
                applyOverrideConfiguration(configuration)
            }
            val root = AccountAutoDiscoveryScreen(themed, activity, {}, {}, FakeAccountAutoDiscoveryViewModel(),
                app.smallthings.email.compat.feature.account.setup.ui.FakeBrandNameProvider) as ViewGroup
            root.layoutDirection = View.LAYOUT_DIRECTION_RTL
            activity.setContentView(root)
            shadowOf(Looper.getMainLooper()).idle()
            root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(426, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 320, 426)
            val field = root.descendants.filterIsInstance<EditText>().single { it.isShown }
            assertTrue(field.getGlobalVisibleRect(Rect()))
            val next = root.descendants.filterIsInstance<MaterialActionButton>().single {
                it.isShown && it.label == themed.getString(R.string.account_common_button_next)
            }
            val bounds = Rect()
            assertTrue(next.getGlobalVisibleRect(bounds))
            assertEquals(next.height, bounds.height())
            assertTrue(next.width > 0)
            System.getenv("MAIL_SETUP_FRAME")?.let { path ->
                val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    root.draw(android.graphics.Canvas(bitmap))
                    java.io.File(path).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                } finally { bitmap.recycle() }
            }
        }
    }

    private fun caption(button: View): String {
        assertTrue(button.isAttachedToWindow && button.isShown && button.isEnabled)
        assertEquals("Setup controls require a visible Android window", View.VISIBLE, button.windowVisibility)
        val painted = (button as? MaterialActionButton)?.label?.toString() ?: button.contentDescription.toString()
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
        frames.advance(500)
    }
}
