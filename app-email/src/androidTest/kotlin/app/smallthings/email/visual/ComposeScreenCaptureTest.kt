package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.ui.R
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Whole offline composer Activity on a private display, using an owned synthetic account. */
@RunWith(AndroidJUnit4::class)
class ComposeScreenCaptureTest {
    @Test
    fun exerciseComposer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-composer")
        check(args.getString("visualFixture") == "compose-fields")
        check(!args.getString("visualSourceRevision").isNullOrBlank())

        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        val component = ComponentName(context, MessageCompose::class.java)
        val pm = context.packageManager
        val initial = pm.getComponentEnabledSetting(component)
        try {
            val info = pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
            check(!info.exported && info.applicationInfo.uid == android.os.Process.myUid())
            // Demo seeding bypasses AccountCreator, which normally enables the composer.
            pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            IsolatedVisualDisplay.runIfRequested {
                val intent = Intent(context, MessageCompose::class.java)
                    .setAction(MessageCompose.ACTION_COMPOSE)
                    .putExtra(MessageCompose.EXTRA_ACCOUNT, session.accountId.toString())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val owner = IsolatedVisualDisplay.startActivity(intent) as MessageCompose
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                try {
                    val decor = owner.window.decorView
                    lateinit var subject: EditText
                    lateinit var body: EditText
                    await("compose editors") {
                        capture.onMain {
                            val s = owner.findViewById<EditText>(R.id.subject)
                            val b = owner.findViewById<EditText>(R.id.message_content)
                            if (s != null && b != null && s.isLaidOut && b.isLaidOut && decor.hasWindowFocus()) {
                                subject = s
                                body = b
                                true
                            } else false
                        }
                    }
                    fun select(field: EditText) {
                        IsolatedVisualDisplay.beforeLocalInput(owner, decor)
                        check(field.requestFocus())
                        check(field.isFocused)
                        field.isCursorVisible = false
                    }
                    fun type(field: EditText, value: String) {
                        select(field)
                        val input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
                        try {
                            check(input.commitText(value, 1))
                            check(field.text.toString() == value)
                        } finally {
                            input.closeConnection()
                        }
                    }
                    fun frame(name: String) {
                        val info = capture.onMain {
                            fun bounds(v: View): String {
                                val r = Rect()
                                val visible = v.getGlobalVisibleRect(r)
                                return JSONObject().put("visible", visible).put("rect", r.toShortString()).put("height", v.height).toString()
                            }
                            val insets = ViewCompat.getRootWindowInsets(decor)
                            JSONObject().put("state", name).put("subject", bounds(subject)).put("body", bounds(body))
                                .put("subjectFocus", subject.hasFocus()).put("bodyFocus", body.hasFocus())
                                .put("subjectLength", subject.length()).put("bodyLength", body.length())
                                .put("imeVisible", insets?.isVisible(WindowInsetsCompat.Type.ime()))
                                .put("imeBottom", insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom)
                                .put("navigationBottom", insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom)
                                .put("windowWidth", decor.width).put("windowHeight", decor.height)
                        }
                        instrumentation.sendStatus(0, Bundle().apply { putString("composeFieldGeometry", info.toString()) })
                        capture.captureActivity(owner, name)
                    }
                    capture.onMain {
                        decor.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        owner.currentFocus?.let { (it as? EditText)?.isCursorVisible = false }
                        check(subject.text.isEmpty() && body.text.isEmpty())
                        owner.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(decor.windowToken, 0)
                    }
                    frame("compose-empty")
                    capture.onMain {
                        type(subject, "Quarterly review and next steps for the project")
                        subject.setSelection(0)
                    }
                    frame("compose-subject-focused")
                    capture.onMain {
                        type(body, "Here are the next steps from our offline review.")
                    }
                    frame("compose-filled")
                } finally {
                    closeSyntheticComposer(owner, capture, session)
                }
            }
        } finally {
            try { session.close() } finally {
                pm.setComponentEnabledSetting(component, initial, PackageManager.DONT_KILL_APP)
            }
        }
    }

    private fun await(description: String, predicate: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!predicate()) {
            check(SystemClock.uptimeMillis() < end) { "Timed out waiting for $description." }
            SystemClock.sleep(32)
        }
    }
}
