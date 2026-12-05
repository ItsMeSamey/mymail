package app.smallthings.email.android

import android.content.res.Configuration
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.ancestors
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsValidator
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsValidator
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.setup.navigation.NESTED_NAVIGATION_AUTO_CONFIG
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.compat.feature.onboarding.welcome.ui.OnboardingWelcomeTestTags.TEST_TAG_BTN_WELCOME_GET_STARTED
import app.smallthings.email.core.ui.navigation.NativeNavigationHost
import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import app.smallthings.email.core.ui.theme.api.MailChoiceRows
import app.smallthings.email.core.ui.theme.api.MailChoiceValues
import app.smallthings.email.legacy.ui.messageview.DisplayRecipients
import app.smallthings.email.legacy.ui.messageview.ReaderHeaderNames
import app.smallthings.email.legacy.view.MessageHeader
import java.util.Locale
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.smallthingz.ui.ChoiceAction
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeChoiceField
import org.smallthingz.ui.SettingsToggleRow

@RunWith(AndroidJUnit4::class)
class PortPresentationAcceptanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before
    fun requireIsolatedPackages() {
        check(instrumentation.targetContext.packageName == "app.smallthings.email.nativeqa")
        check(instrumentation.context.packageName == "app.smallthings.email.nativeqa.test")
    }

    @Test
    fun readerHeaderStacksDateAndExposesRecipientsAcrossWidths() {
        val recipients = listOf("Alexandra Rowan Evergreen Longstreet", "Harbor Reports", "Cedar Archive")
        accountSetupScenario().use { scenario ->
            scenario.onActivity { activity ->
                val configuration = Configuration(activity.resources.configuration).apply {
                    setLocale(Locale.US)
                    fontScale = 1f
                }
                val context = ContextThemeWrapper(activity.createConfigurationContext(configuration), R.style.Theme_Email_Light)
                val header = LayoutInflater.from(context).inflate(R.layout.message_view_header, null) as MessageHeader
                header.layoutDirection = View.LAYOUT_DIRECTION_LTR
                header.setSubject("Synthetic port receipt")
                header.setSenderInToolbar(true)
                header.bindNames(ReaderHeaderNames("Avery <avery@example.invalid>", DisplayRecipients(recipients, recipients.size)))
                activity.setContentView(header)
                assertTrue(header.isAttachedToWindow)
                val row = header.findViewById<View>(R.id.recipients)
                val names = header.findViewById<TextView>(R.id.recipient_names)
                val overflow = header.findViewById<TextView>(R.id.recipient_count)
                val date = header.findViewById<TextView>(R.id.date).apply { text = "Tuesday, 17 September 2024" }
                val density = context.resources.displayMetrics.density
                fun layout(widthDp: Int) {
                    val width = (widthDp * density).roundToInt()
                    header.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    )
                    header.layout(0, 0, width, header.measuredHeight)
                }

                layout(180)
                assertTrue("Narrow date must stack below the recipient row", date.top >= row.bottom)
                assertEquals(View.VISIBLE, overflow.visibility)
                assertTrue(overflow.left >= names.right && overflow.right <= row.width)
                val countPrefix = context.getString(R.string.message_view_additional_recipient_prefix)
                assertEquals("${countPrefix}2", overflow.createAccessibilityNodeInfo().text.toString())
                assertTrue(recipients.first() in names.createAccessibilityNodeInfo().text.toString())

                layout(800)
                assertEquals("Wide date must share the recipient row", row.top, date.top)
                assertTrue(row.right <= date.left)
                assertEquals(View.GONE, overflow.visibility)
                val allNames = context.getString(R.string.message_view_recipients_format, recipients.joinToString())
                assertEquals(allNames, names.createAccessibilityNodeInfo().text.toString())
            }
        }
    }

    @Test
    fun serverFormsGroupRowsAndFocusTheAccessibleValidationError() {
        accountSetupScenario().use { scenario ->
            lateinit var form: ViewGroup
            scenario.onActivity { activity ->
                val model = IncomingServerSettingsViewModel(
                    mode = InteractionMode.Create,
                    validator = IncomingServerSettingsValidator(),
                    accountStateRepository = InMemoryAccountStateRepository(),
                )
                form = IncomingServerSettingsScreen(activity, activity, { error("Unexpected incoming submission") }, {}, model) as ViewGroup
                activity.setContentView(form)
            }
            scenario.onActivity {
                assertGroups(form)
                assertFalse(form.editor(R.string.account_server_settings_incoming_imap_prefix_label).isShown)
                val label = form.context.getString(R.string.account_server_settings_incoming_imap_namespace_label)
                val namespace = form.descendants.filterIsInstance<SettingsToggleRow>().single {
                    it.createAccessibilityNodeInfo().text.toString() == label
                }
                assertTrue(namespace.performClick())
            }
            scenario.onActivity {
                assertTrue(form.editor(R.string.account_server_settings_incoming_imap_prefix_label).isShown)
                triggerValidation(form)
            }
            scenario.onActivity { assertValidation(form) }

            lateinit var model: OutgoingServerSettingsViewModel
            scenario.onActivity { activity ->
                model = OutgoingServerSettingsViewModel(
                    mode = InteractionMode.Create,
                    validator = OutgoingServerSettingsValidator(),
                    accountStateRepository = InMemoryAccountStateRepository(),
                )
                form = OutgoingServerSettingsScreen(activity, activity, { error("Unexpected outgoing submission") }, {}, model) as ViewGroup
                activity.setContentView(form)
            }
            scenario.onActivity {
                assertGroups(form)
                model.event(OutgoingServerSettingsContract.Event.AuthenticationTypeChanged(AuthenticationType.None))
            }
            scenario.onActivity {
                val username = form.editor(R.string.account_server_settings_username_label)
                val password = form.editor(R.string.account_server_settings_password_input_label)
                assertFalse(username.isShown)
                assertFalse(password.isShown)
                val certificate = form.editor(R.string.account_server_settings_client_certificate_label)
                assertSame(username.group(), certificate.group())
                assertTrue(certificate.isShown)
                val port = form.editor(R.string.account_server_settings_port_label)
                assertEquals(EditorInfo.IME_ACTION_DONE, port.imeOptions and EditorInfo.IME_MASK_ACTION)
                assertEquals(View.NO_ID, port.nextFocusForwardId)
                assertTrue(certificate.createAccessibilityNodeInfo().isClickable)
                assertTrue(certificate.requestFocus())
                model.event(OutgoingServerSettingsContract.Event.PortChanged(2525L))
            }
            scenario.onActivity {
                assertTrue(form.editor(R.string.account_server_settings_client_certificate_label).isFocused)
                model.event(OutgoingServerSettingsContract.Event.SecurityChanged(ConnectionSecurity.None))
            }
            scenario.onActivity {
                val certificate = form.editor(R.string.account_server_settings_client_certificate_label)
                assertFalse(certificate.isShown)
                assertEquals(View.GONE, certificate.group().visibility)
                assertTrue(form.editor(R.string.account_server_settings_port_label).isFocused)
                triggerValidation(form)
            }
            scenario.onActivity { assertValidation(form) }
        }
    }

    @Test
    fun anchoredMenuShowsCurrentFirstAndDeliversOneSelectionOrFooterAction() {
        val north = "North"
        val south = "South"
        val footer = "Add a choice"
        val values = listOf(north, south)
        val selections = mutableListOf<String>()
        var commands = 0
        accountSetupScenario().use { scenario ->
            lateinit var anchor: Button
            lateinit var menu: MailChoiceDropdown
            scenario.onActivity { activity ->
                anchor = Button(activity).apply { text = "Choose" }
                val host = FrameLayout(activity)
                host.addView(anchor, FrameLayout.LayoutParams(-2, -2))
                activity.setContentView(host)
                menu = MailChoiceDropdown(anchor)
                anchor.setOnClickListener {
                    menu.show(
                        MailChoiceValues("Choices", selections.lastOrNull() ?: south, values) { it },
                        MailChoiceRows(180, { _, _ -> null }, ChoiceAction(footer, { null }) { commands++ }),
                        onSelected = { selections.add(it) },
                    )
                }
            }
            scenario.await("laid-out anchor in the focused activity") { anchor.isLaidOut && menu.admitsInput() }
            scenario.onActivity { assertTrue(anchor.performClick()) }

            fun rows(activity: FeatureLauncherActivity) = activity.findViewById<ViewGroup>(android.R.id.content)
                .descendants.filter { it.contentDescription?.toString() in values + footer }.toList()

            scenario.await("open dropdown with an accessible footer") { activity ->
                rows(activity).any { it.contentDescription == footer && it.isFocusable && it.isLaidOut }
            }
            scenario.onActivity { activity ->
                val options = rows(activity)
                assertEquals(listOf(south, north, footer), options.map { it.contentDescription.toString() })
                assertTrue(options.first().createAccessibilityNodeInfo().isSelected)
                val next = options[1]
                if (!next.isFocusable) {
                    assertTrue((next.parent as View).performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
                }
            }
            scenario.await("alternative exposed") { activity ->
                rows(activity).any { it.contentDescription == north && it.isShown && it.isFocusable }
            }
            scenario.onActivity { activity ->
                assertTrue(rows(activity).single { it.contentDescription == north }.performClick())
            }
            scenario.await("selection dismissed the menu") { !menu.isShowing }
            scenario.onActivity { activity ->
                assertEquals(listOf(north), selections)
                assertEquals(0, commands)
                assertTrue(rows(activity).isEmpty())
                assertTrue(anchor.performClick())
            }
            scenario.await("footer enabled on reopening") { activity ->
                rows(activity).any { it.contentDescription == footer && it.isEnabled && it.isFocusable }
            }
            scenario.onActivity { activity ->
                val options = rows(activity)
                assertEquals(listOf(north, south, footer), options.map { it.contentDescription.toString() })
                assertTrue(options.last().performClick())
                assertFalse(menu.isShowing)
                assertEquals(1, commands)
                assertEquals(listOf(north), selections)
            }
        }
    }

    @Test
    fun onboardingRestoresLocalSetupInputAndBackReturnsToWelcome() {
        val intent = FeatureLauncherActivity.getIntent(instrumentation.targetContext, FeatureLauncherTarget.Onboarding)
        val address = "sample@example.invalid"
        ActivityScenario.launch<FeatureLauncherActivity>(intent).use { scenario ->
            fun welcome(activity: FeatureLauncherActivity) =
                activity.window.decorView.findViewWithTag<View>(TEST_TAG_BTN_WELCOME_GET_STARTED)

            fun setupEditor(activity: FeatureLauncherActivity): EditText? {
                val root = activity.window.decorView as ViewGroup
                val host = root.descendants.filterIsInstance<NativeNavigationHost>().firstOrNull {
                    it.currentRoute == NESTED_NAVIGATION_AUTO_CONFIG && it.isShown
                } ?: return null
                return host.descendants.filterIsInstance<EditText>().firstOrNull { it.isShown }
            }

            scenario.await("welcome screen") { welcome(it)?.isShown == true }
            scenario.onActivity { assertTrue(welcome(it).performClick()) }
            scenario.await("account setup email editor") { setupEditor(it) != null }
            scenario.onActivity { checkNotNull(setupEditor(it)).setText(address) }
            scenario.recreate()
            scenario.await("restored setup email editor") { setupEditor(it)?.text.toString() == address }
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            scenario.await("Back returned to welcome") { !it.isFinishing && welcome(it)?.isShown == true }
        }
    }

    private fun ActivityScenario<FeatureLauncherActivity>.await(
        description: String,
        ready: (FeatureLauncherActivity) -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            var found = false
            onActivity { found = ready(it) }
            if (found) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for $description")
    }

    private fun accountSetupScenario(): ActivityScenario<FeatureLauncherActivity> {
        val intent = FeatureLauncherActivity.getIntent(instrumentation.targetContext, FeatureLauncherTarget.AccountSetup)
        return ActivityScenario.launch(intent)
    }

    private fun ViewGroup.editor(label: Int): EditText {
        val caption = descendants.filterIsInstance<TextView>().single {
            it.labelFor != View.NO_ID && it.text.toString() == context.getString(label)
        }
        return findViewById(caption.labelFor)
    }

    private fun View.group() = ancestors.filterIsInstance<MailFormGroup>().first()

    private fun assertGroups(form: ViewGroup) {
        val server = form.editor(R.string.account_server_settings_server_label)
        val port = form.editor(R.string.account_server_settings_port_label)
        val username = form.editor(R.string.account_server_settings_username_label)
        val password = form.editor(R.string.account_server_settings_password_input_label)
        fun choice(label: Int): NativeChoiceField {
            val caption = form.context.getString(label)
            return form.descendants.filterIsInstance<NativeChoiceField>().single {
                it.isShown && it.inputTarget.contentDescription.toString().startsWith("$caption, ")
            }
        }
        val security = choice(R.string.account_server_settings_security_label)
        val authentication = choice(R.string.account_server_settings_authentication_label)
        assertTrue(form.isAttachedToWindow && server.isShown && port.isShown && password.isShown)
        assertSame(security.group(), authentication.group())
        assertSame(server.group(), port.group())
        assertNotSame(security.group(), port.group())
        assertSame(username.group(), password.group())
    }

    private fun triggerValidation(form: ViewGroup) {
        val server = form.editor(R.string.account_server_settings_server_label)
        assertTrue(server.text.isEmpty())
        assertFalse(server.createAccessibilityNodeInfo().isContentInvalid)
        assertTrue(form.editor(R.string.account_server_settings_port_label).requestFocus())
        assertTrue(form.descendants.filterIsInstance<MaterialActionButton>().single {
            it.contentDescription == form.context.getString(R.string.account_common_button_next)
        }.performClick())
    }

    private fun assertValidation(form: ViewGroup) {
        val server = form.editor(R.string.account_server_settings_server_label)
        assertTrue("Next must move focus from Port to the invalid Server field", server.isFocused)
        val expected = form.context.getString(R.string.account_server_settings_validation_error_server_required)
        val node = server.createAccessibilityNodeInfo()
        assertTrue(node.isContentInvalid)
        assertEquals(expected, node.error.toString())
        val decoration = server.ancestors.filterIsInstance<MailFormEditor>().first()
        assertTrue(decoration.supportingView.isShown)
        assertEquals(expected, decoration.supportingView.text.toString())
    }
}
