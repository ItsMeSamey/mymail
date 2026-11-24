package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.ui.R
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class ComposeFromDropdownCaptureTest {
    @Test
    fun exerciseFromDropdown() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixtureScope") == "isolated-demo-compose-from")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixture") == "compose-from-dropdown")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)

        val session = HomeOverviewVisualFixtures.seed(context)
        val component = ComponentName(context, MessageCompose::class.java)
        val pm = context.packageManager
        val initial = pm.getComponentEnabledSetting(component)
        try {
            val accountManager = GlobalContext.get().get<LegacyAccountManager>()
            val identities = listOf(
                Identity(name = "Personal", email = "one@example.invalid", signature = FIRST, signatureUse = true),
                Identity(name = "Projects", email = "two@example.invalid", signature = SECOND, signatureUse = true),
            )
            session.assertOwnedAccountsOnly()
            checkNotNull(accountManager.updateSync(session.accountId) { it.copy(identities = identities) })
            val info = pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
            check(!info.exported && info.applicationInfo.uid == android.os.Process.myUid())
            pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)

            IsolatedVisualDisplay.runIfRequested {
                val host = IsolatedVisualDisplay.startActivity(Intent(context, MessageCompose::class.java)
                    .setAction(MessageCompose.ACTION_COMPOSE)
                    .putExtra(MessageCompose.EXTRA_ACCOUNT, session.accountId.toString())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MessageCompose
                val decor = host.window.decorView as ViewGroup
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val label = host.getString(R.string.recipient_from)
                try {
                    awaitReady {
                        capture.onMain {
                            val field = host.findViewById<View>(R.id.identity_dropdown)
                            field?.isLaidOut == true && field.isShown && decor.hasWindowFocus()
                        }
                    }
                    // A same-ID refresh must not route identity changes through account/draft migration.
                    val accountField = MessageCompose::class.java.getDeclaredField("account").apply { isAccessible = true }
                    val draftField = MessageCompose::class.java.getDeclaredField("draftMessageId").apply { isAccessible = true }
                    val originalAccount = capture.onMain { accountField.get(host) as LegacyAccount }
                    check(originalAccount.id == session.accountId)
                    var laidOutChoicesChecked = false
                    fun signature(): String {
                        check(accountField.get(host) === originalAccount)
                        check(draftField.get(host) == null)
                        if (!laidOutChoicesChecked) {
                            val pane = decor.descendants.filterIsInstance<ViewGroup>().singleOrNull {
                                it.isAttachedToWindow && it.accessibilityPaneTitle?.toString() == label
                            }
                            if (pane != null) {
                                checkFullIdentityLabels(pane)
                                laidOutChoicesChecked = true
                            }
                        }
                        return listOf(R.id.upper_signature, R.id.lower_signature)
                            .map { host.findViewById<EditText>(it).text.toString() }
                            .single { it == FIRST || it == SECOND }
                    }
                    capture.onMain {
                        decor.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        check(signature() == FIRST)
                        val width = host.findViewById<View>(R.id.identity_dropdown).width
                        val minimum = (160f * host.resources.displayMetrics.density).roundToInt()
                        check(width >= minimum) { "The From picker is too narrow for the device fixture." }
                        check(host.findViewById<View>(R.id.reply_to_wrapper).visibility == View.GONE)
                    }
                    session.assertOwnedAccountsOnly()
                    val refreshed = checkNotNull(accountManager.updateSync(session.accountId) {
                        it.copy(displayCount = it.displayCount + 1)
                    })
                    check(refreshed.id == originalAccount.id && refreshed.displayCount != originalAccount.displayCount)
                    AnchoredChoiceFixture(host, capture).exercise(label, "compose-from-dropdown", readValue = ::signature)
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(host, decor)
                        check(signature() == FIRST)
                        check(laidOutChoicesChecked)
                        check(host.findViewById<View>(R.id.reply_to_expander).performClick())
                        check(host.findViewById<View>(R.id.reply_to_wrapper).isShown)
                        check(decor.descendants.none { it.accessibilityPaneTitle?.toString() == label })
                        check(signature() == FIRST)
                        check(host.findViewById<EditText>(R.id.subject).text.isEmpty())
                        check(host.findViewById<EditText>(R.id.message_content).text.isEmpty())
                    }
                    check(accountManager.findById(session.accountId)?.identities == identities)
                } finally {
                    val pane = capture.onMain {
                        decor.descendants.filterIsInstance<ViewGroup>().singleOrNull {
                            it.isAttachedToWindow && it.accessibilityPaneTitle?.toString() == label
                        }?.also {
                            IsolatedVisualDisplay.beforeLocalInput(host, decor)
                            host.onBackPressedDispatcher.onBackPressed()
                        }
                    }
                    if (pane != null) awaitReady { capture.onMain { !pane.isAttachedToWindow } }
                    closeSyntheticComposer(host, capture, session)
                }
            }
        } finally {
            try { session.close() } finally { pm.setComponentEnabledSetting(component, initial, PackageManager.DONT_KILL_APP) }
        }
    }

    private fun checkFullIdentityLabels(pane: ViewGroup) {
        val labels = pane.descendants.filterIsInstance<ParagraphView>().toList()
        for (identity in listOf("Personal <one@example.invalid>", "Projects <two@example.invalid>")) {
            val value = labels.single { it.getText() == identity }
            val paragraph = checkNotNull(value.currentParagraph)
            check(!paragraph.didExceedMaxLines && paragraph.lineCount > 0) { "A sender choice was clipped." }
            check(paragraph.getLineEnd(paragraph.lineCount - 1) == identity.length)
            check(paragraph.height <= value.height - value.paddingTop - value.paddingBottom + 1f)
            val width = value.width - value.paddingLeft - value.paddingRight
            for (line in 0 until paragraph.lineCount) {
                check(!paragraph.isLineEllipsized(line))
                check(paragraph.getLineLeft(line) >= -1f && paragraph.getLineRight(line) <= width + 1f)
            }
        }
    }

    private fun awaitReady(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { "The owned Compose dropdown did not reach its expected window state." }
            SystemClock.sleep(32)
        }
    }

    private companion object {
        const val FIRST = "Primary synthetic signature"
        const val SECOND = "Projects synthetic signature"
    }
}
