package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.animation.ValueAnimator
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.MailFormEditor
import android.os.Bundle
import android.os.Looper
import android.os.Parcelable
import android.util.SparseArray
import android.provider.Settings
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.descendants
import org.smallthingz.ui.RaisedIconAction
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.android.R
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.FakeOutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsScreen
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import kotlin.test.Test
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.server.settings.ui.common.AuthenticationError
import app.smallthings.email.feature.account.server.settings.ui.common.Authenticator
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeServerFormTest {
    @Test
    fun `detached form releases owner and regains back priority on reattach`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val owner = object : LifecycleOwner {
            override val lifecycle: LifecycleRegistry = LifecycleRegistry(this)
        }
        owner.lifecycle.currentState = Lifecycle.State.RESUMED
        // The shared lifecycle scope keeps its own observer until the owner is destroyed.
        owner.lifecycleScope
        shadowOf(Looper.getMainLooper()).idle()
        val baselineObservers = owner.lifecycle.observerCount
        val events = mutableListOf<String>()
        fun fallback(name: String) = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { events += name }
        }
        val dispatcher = activity.onBackPressedDispatcher
        val first = fallback("first")
        val second = fallback("second")
        dispatcher.addCallback(first)
        try {
            val form = NativeServerForm(activity, "Server", owner, { events += "form" }, {})
            form.collect {}
            assertThat(owner.lifecycle.observerCount).isEqualTo(baselineObservers)
            dispatcher.onBackPressed()
            activity.setContentView(form)
            dispatcher.onBackPressed()
            activity.setContentView(FrameLayout(activity))
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(owner.lifecycle.observerCount).isEqualTo(baselineObservers)
            dispatcher.addCallback(second)
            dispatcher.onBackPressed()
            activity.setContentView(form)
            dispatcher.onBackPressed()
            activity.setContentView(FrameLayout(activity))
            dispatcher.onBackPressed()
            assertThat(events).isEqualTo(listOf("first", "form", "second", "form", "second"))
        } finally {
            first.remove()
            second.remove()
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `state binding does not dispatch edits or replace selection`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val form = NativeServerForm(activity, "Server", activity, {}, {})
            val edits = mutableListOf<String>()
            val field = form.field(ServerEditorRole.Server) { edits += it }
            form.collect {}
            activity.setContentView(form)
            form.bind { field.bind("one.example") }
            assertThat(edits).isEqualTo(emptyList<String>())
            field.editor.setSelection(3)
            form.bind { field.bind("one.example") }
            assertThat(field.editor.selectionStart).isEqualTo(3)
            field.editor.setText("two.example")
            assertThat(edits).isEqualTo(listOf("two.example"))
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `retiring a focused authentication field moves focus to a visible editor and updates IME order`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val form = NativeServerForm(activity, "Server", activity, {}, {})
            val server = form.field(ServerEditorRole.Server) {}
            val user = form.field(ServerEditorRole.Username) {}
            val secret = form.password(InteractionMode.Edit) {}
            form.collect {}
            activity.setContentView(form)
            form.bind {
                server.bind("smtp.example.invalid")
                user.bind("fixture@example.invalid")
                secret.bind("fixture-only")
            }
            assertThat(user.editor.requestFocus()).isTrue()
            form.bind {
                user.bind("fixture@example.invalid", visible = false)
                secret.bind("fixture-only", visible = false)
            }
            assertThat(server.editor.isFocused).isTrue()
            assertThat(server.editor.imeOptions).isEqualTo(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
            form.bind { user.bind("fixture@example.invalid") }
            assertThat(server.editor.nextFocusForwardId).isEqualTo(user.editor.id)
            form.bind { server.bind("", error = "Enter a server") }
            assertThat(user.editor.requestFocus()).isTrue()
            user.editor.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
            assertThat(server.editor.isFocused).isTrue()
            assertThat(user.editor.imeOptions).isEqualTo(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `client identity controls share one group and only visible custom fields have dividers`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val form = NativeServerForm(activity, "Client identity", activity, {}, {})
            val toggle = form.toggle(R.string.account_server_settings_incoming_imap_send_client_info_label) {}
            val profile = form.selector(R.string.account_server_settings_client_profile,
                { listOf("mobile", "desktop", "custom") }, { it }, { "mobile" }) {}
            val name = form.field(ServerEditorRole.ClientName) {}
            val version = form.field(ServerEditorRole.ClientVersion) {}
            form.collect(joinIdentityRows = true) {}
            activity.setContentView(form)
            val rows = form.body.getChildAt(0) as MailFormGroup
            assertThat(form.body.childCount).isEqualTo(1)
            assertThat(List(rows.childCount, rows::getChildAt)).isEqualTo(
                listOf<View>(toggle, profile, name.container, version.container),
            )

            fun dividers(): List<Boolean> {
                rows.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                rows.layout(0, 0, rows.measuredWidth, rows.measuredHeight)
                var lastBottom: Int? = null
                return List(rows.childCount) { index ->
                    val child = rows.getChildAt(index)
                    if (child.visibility == View.GONE) false else {
                        val divided = lastBottom?.let { child.top > it } ?: false
                        lastBottom = child.bottom
                        divided
                    }
                }
            }
            form.bind {
                name.bind("draft", visible = false)
                version.bind("", visible = false)
            }
            assertThat(dividers()).isEqualTo(listOf(false, true, false, false))
            form.bind {
                toggle.visibility = View.GONE
                name.bind("draft")
                version.bind("")
            }
            assertThat(dividers()).isEqualTo(listOf(false, false, true, true))
            assertThat(name.editor.text.toString()).isEqualTo("draft")
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `recreated outgoing form restores the focused field and caret without replacing its current model`() {
        fun show(activity: FragmentActivity, username: String, secret: String): Pair<EditText, EditText> {
            val model = FakeOutgoingServerSettingsViewModel(InteractionMode.Edit, OutgoingServerSettingsContract.State(
                server = StringInputField("smtp.example.invalid"), username = StringInputField(username),
                password = StringInputField(secret),
            ))
            val form = OutgoingServerSettingsScreen(activity, activity, {}, {}, model) as ViewGroup
            activity.setContentView(form)
            shadowOf(Looper.getMainLooper()).idle()
            val editors = form.descendants.filterIsInstance<EditText>().toList()
            return editors.single { it.text.toString() == username } to editors.single { it.text.toString() == secret }
        }
        val state = Bundle()
        Robolectric.buildActivity(FragmentActivity::class.java).setup().visible().use { first ->
            val user = show(first.get(), "first@example.invalid", "initial-fixture").first
            assertThat(user.requestFocus()).isTrue()
            user.setSelection(3, 8)
            first.saveInstanceState(state)
        }
        val next = Bundle()
        Robolectric.buildActivity(FragmentActivity::class.java).setup(state).visible().use { second ->
            val (user, secret) = show(second.get(), "second@example.invalid", "second-fixture")
            assertThat(user.isFocused).isTrue()
            assertThat(user.selectionStart).isEqualTo(3)
            assertThat(user.selectionEnd).isEqualTo(8)
            assertThat(user.text.toString()).isEqualTo("second@example.invalid")
            assertThat(secret.requestFocus()).isTrue()
            secret.setSelection(4)
            second.saveInstanceState(next)
        }
        Robolectric.buildActivity(FragmentActivity::class.java).setup(next).visible().use { third ->
            val secret = show(third.get(), "third@example.invalid", "third-fixture").second
            assertThat(secret.isFocused).isTrue()
            assertThat(secret.text.toString()).isEqualTo("third-fixture")
            assertThat(secret.selectionStart == 4).isFalse()
            assertThat(secret.transformationMethod is PasswordTransformationMethod).isTrue()
        }
    }

    @Test
    fun `password remains live while excluded from saved native hierarchy`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val form = NativeServerForm(activity, "Server", activity, {}, {})
            val ordinary = form.field(ServerEditorRole.Server) {}
            val password = form.password(InteractionMode.Edit) {}
            form.collect {}
            activity.setContentView(form)
            form.bind {
                ordinary.bind("synthetic.example.invalid")
                password.bind("synthetic-secret")
            }

            val hierarchy = SparseArray<Parcelable>()
            form.saveHierarchyState(hierarchy)

            assertThat(hierarchy.indexOfKey(ordinary.editor.id) >= 0).isTrue()
            assertThat(hierarchy[password.editor.id]).isNull()
            assertThat(password.editor.text.toString()).isEqualTo("synthetic-secret")
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `failed authentication keeps existing password masked`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val form = NativeServerForm(activity, "Server", activity, {}, {})
            var attempts = 0
            val field = form.password(
                mode = InteractionMode.Edit,
                authenticator = Authenticator {
                    attempts++
                    Outcome.Failure(AuthenticationError.NotAvailable)
                },
            ) {}
            form.collect {}
            activity.setContentView(form)
            form.bind { field.bind("private-password") }
            form.eye().performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(attempts).isEqualTo(1)
            assertThat(field.editor.transformationMethod is PasswordTransformationMethod).isTrue()
            assertThat(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE).isEqualTo(0)
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `successful reveal is secure and detach masks it again`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val form = NativeServerForm(activity, "Server", activity, {}, {})
            val field = form.password(
                mode = InteractionMode.Edit,
                authenticator = Authenticator { Outcome.Success(Unit) },
            ) {}
            form.collect {}
            activity.setContentView(form)
            form.bind { field.bind("private-password") }
            form.eye().performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertThat(field.editor.transformationMethod).isNull()
            assertThat(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0).isTrue()

            activity.setContentView(FrameLayout(activity))
            assertThat(field.editor.transformationMethod is PasswordTransformationMethod).isTrue()
            assertThat(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE).isEqualTo(0)
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `hiding and detaching do not clear a preexisting secure window flag`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            val form = NativeServerForm(activity, "Server", activity, {}, {})
            val field = form.password(
                mode = InteractionMode.Edit,
                authenticator = Authenticator { Outcome.Success(Unit) },
            ) {}
            form.collect {}
            activity.setContentView(form)
            form.bind { field.bind("private-password") }
            form.eye().performClick()
            shadowOf(Looper.getMainLooper()).idle()
            form.eye().performClick()
            activity.setContentView(FrameLayout(activity))
            assertThat(field.editor.transformationMethod is PasswordTransformationMethod).isTrue()
            assertThat(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0).isTrue()
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }


    @Test
    fun `user line breaks are stripped while state binding remains unchanged`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val edits = mutableListOf<String>()
            val form = NativeServerForm(activity, "Server", activity, {}, {})
            val field = form.field(ServerEditorRole.Server) { edits += it }
            form.collect {}
            activity.setContentView(form)
            form.bind { field.bind("state\r\nvalue") }
            assertThat(field.editor.text.toString()).isEqualTo("state\r\nvalue")
            assertThat(edits).isEqualTo(emptyList<String>())
            field.editor.setText("one\r\n.example")
            assertThat(field.editor.text.toString()).isEqualTo("one.example")
            assertThat(edits).isEqualTo(listOf("one.example"))
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `validation hides authentication warning without restarting its expiry`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        val resolver = activity.contentResolver
        val scaleKey = Settings.Global.ANIMATOR_DURATION_SCALE
        val originalScaleSetting = Settings.Global.getString(resolver, scaleKey)
        val previousScale = Settings.Global.getFloat(resolver, scaleKey, 1f)
        val wasPaused = org.robolectric.shadows.ShadowChoreographer.isPaused()
        val previousDelay = org.robolectric.shadows.ShadowChoreographer.getFrameDelay()
        try {
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
            // This test advances the warning timer, not decorative motion. Native color
            // transitions mix real nanoTime with Robolectric's virtual frame timestamps.
            assertThat(Settings.Global.putFloat(resolver, scaleKey, 0f)).isTrue()
            assertThat(ValueAnimator.areAnimatorsEnabled()).isFalse()
            val form = NativeServerForm(activity, "Server", activity, {}, {})
            val field = form.password(InteractionMode.Edit,
                Authenticator { Outcome.Failure(AuthenticationError.NotAvailable) }) {}
            form.collect {}
            activity.setContentView(form)
            form.bind { field.bind("private-password") }
            form.eye().performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val warning = activity.getString(R.string.account_server_settings_password_authentication_screen_lock_required)
            assertThat(field.decoration.supportingView.text.toString()).isEqualTo(warning)
            form.bind { field.bind("private-password", "Invalid password") }
            assertThat(field.decoration.supportingView.text.toString()).isEqualTo("Invalid password")
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
            form.bind { field.bind("private-password") }
            assertThat(field.decoration.supportingView.text.toString()).isEqualTo(warning)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
            assertThat(field.decoration.supportingView.visibility).isEqualTo(View.GONE)
            assertThat(field.editor.transformationMethod is PasswordTransformationMethod).isTrue()
        } finally {
            try {
                activity.setContentView(FrameLayout(activity))
                controller.pause().stop().destroy()
            } finally {
                // putFloat restores Robolectric's animator gate; putString also restores
                // the original setting representation, including an absent setting.
                Settings.Global.putFloat(resolver, scaleKey, previousScale)
                Settings.Global.putString(resolver, scaleKey, originalScaleSetting)
                org.robolectric.shadows.ShadowChoreographer.setFrameDelay(previousDelay)
                org.robolectric.shadows.ShadowChoreographer.setPaused(wasPaused)
            }
        }
    }

    @Test
    fun `group palette rebinding retains focused editor and selection`() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val form = NativeServerForm(activity, "Server", activity, {}, {})
            val field = form.field(ServerEditorRole.Server) {}
            form.collect {}
            activity.setContentView(form)
            form.bind { field.bind("one.example") }
            field.editor.requestFocus()
            field.editor.setSelection(2, 5)
            val original = field.editor
            form.dispatchConfigurationChanged(android.content.res.Configuration(activity.resources.configuration))
            form.bind { field.bind("one.example", "Invalid server") }
            assertThat(field.editor === original).isTrue()
            assertThat(field.editor.hasFocus()).isTrue()
            assertThat(field.editor.selectionStart).isEqualTo(2)
            assertThat(field.editor.selectionEnd).isEqualTo(5)
        } finally {
            activity.setContentView(FrameLayout(activity))
            controller.pause().stop().destroy()
        }
    }

    private fun View.eye(): RaisedIconAction {
        if (this is RaisedIconAction && (
            contentDescription == context.getString(R.string.account_server_settings_password_show_action) ||
                contentDescription == context.getString(R.string.account_server_settings_password_hide_action)
        )) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                val eye = runCatching { child.eye() }.getOrNull()
                if (eye != null) return eye
            }
        }
        error("Password visibility action missing")
    }
}
