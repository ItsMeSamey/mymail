package app.smallthings.email.visual

import android.animation.ValueAnimator
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.ui.base.R as BaseR
import app.smallthings.email.legacy.ui.settings.account.AccountNameDialogFragment
import app.smallthings.email.legacy.ui.settings.account.AccountNamePreference
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeStandardIconButtonView

@RunWith(AndroidJUnit4::class)
class SheetCloseAdmissionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun accountNameRejectsRetainedAcceptDuringClose() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-sheet-close")
        check(args.getString("visualFixture") == "sheet-close-admission")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        VisualFixtureAdapter.assertIsolatedPackage(context)
        fun noLiveActivity() = instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
                monitor.getActivitiesInStage(stage).none { it.packageName == context.packageName }
            })
        }
        noLiveActivity()
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val manager = GlobalContext.get().get<LegacyAccountManager>()
                fun name() = checkNotNull(manager.findById(session.accountId)).profile.name
                val original = name()
                val draft = "Synthetic pending rename"
                check(original != draft)
                val activity = IsolatedVisualDisplay.startActivity(
                    Intent(context, AccountSettingsActivity::class.java).putExtra("accountUuid", session.accountId.toString())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                ) as AccountSettingsActivity
                val fm = activity.supportFragmentManager
                val preference = await("active account preferences") { capture.onMain {
                    fm.fragments.filterIsInstance<AccountSettingsFragment>().singleOrNull { it.isResumed }
                        ?.findPreference<AccountNamePreference>("account_description")
                        ?.takeIf { activity.window.decorView.hasWindowFocus() && it.isEnabled }
                } }

                fun open(): Controls {
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(activity, activity.window.decorView)
                        preference.performClick()
                    }
                    return await("focused, laid-out account name sheet") { capture.onMain {
                        val sheet = fm.fragments.filterIsInstance<AccountNameDialogFragment>().singleOrNull()?.dialog
                            as? NativeActionSheet ?: return@onMain null
                        val window = sheet.window?.decorView as? ViewGroup ?: return@onMain null
                        val editor = window.findViewById<EditText>(android.R.id.edit) ?: return@onMain null
                        val acceptLabel = preference.positiveButtonText?.toString() ?: context.getString(BaseR.string.okay_action)
                        val accept = window.descendants.filterIsInstance<NativeMaterialButtonView>()
                            .singleOrNull { it.label.getText().toString() == acceptLabel } ?: return@onMain null
                        val headerClose = window.descendants.filterIsInstance<NativeStandardIconButtonView>().singleOrNull()
                            ?.descendants?.singleOrNull { it.hasOnClickListeners() && it.isShown } ?: return@onMain null
                        Controls(sheet, editor, headerClose, accept).takeIf {
                            sheet.hasCurrentWindowFocus && sheet.acceptsContentActions && headerClose.isLaidOut &&
                                accept.isLaidOut && editor.text.toString() == original
                        }
                    } }
                }

                fun awaitClosed(controls: Controls) {
                    await("sheet dismissal and preference callback") { capture.onMain {
                        true.takeIf { !controls.sheet.isShowing && !controls.accept.isAttachedToWindow &&
                            fm.fragments.none { it is AccountNameDialogFragment } && activity.window.decorView.hasWindowFocus() }
                    } }
                }

                val first = open()
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(activity, checkNotNull(first.sheet.window).decorView)
                    first.editor.setText(draft)
                    first.editor.isCursorVisible = false
                }
                capture.captureDialog(activity, first.sheet, "sheet-close-admission")
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(activity, checkNotNull(first.sheet.window).decorView)
                    check(ValueAnimator.areAnimatorsEnabled() && first.accept.isEnabled && first.sheet.acceptsContentActions)
                    check(first.close.performClick())
                    // Both calls run on this turn while the old Window and its valid editor still have focus.
                    check(first.sheet.isShowing && first.sheet.hasCurrentWindowFocus && !first.sheet.acceptsContentActions)
                    check(!first.accept.performClick())
                }
                awaitClosed(first)
                check(name() == original)
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(activity, activity.window.decorView)
                    check(!first.accept.performClick())
                }

                val second = open()
                var allowHide = true
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(activity, checkNotNull(second.sheet.window).decorView)
                    second.editor.setText(draft)
                    second.sheet.setDismissalAdmission { allowHide }
                    check(second.close.performClick() && !second.sheet.acceptsContentActions)
                    allowHide = false
                    second.sheet.refreshDismissalAdmission()
                }
                await("interrupted hide returns input to the same sheet") { capture.onMain {
                    true.takeIf { second.sheet.hasCurrentWindowFocus && second.sheet.acceptsContentActions }
                } }
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(activity, checkNotNull(second.sheet.window).decorView)
                    allowHide = true
                    second.sheet.refreshDismissalAdmission()
                    check(second.accept.performClick())
                }
                awaitClosed(second)
                await("only the fresh confirmation persisted") { true.takeIf { name() == draft } }
                session.assertOwnedAccountsOnly()
            }
        } finally {
            try { noLiveActivity() } finally { session.close() }
        }
        instrumentation.sendStatus(0, Bundle().apply { putString("sheetCloseAdmission", "pass") })
    }

    private data class Controls(
        val sheet: NativeActionSheet,
        val editor: EditText,
        val close: View,
        val accept: NativeMaterialButtonView,
    )

    private fun <T : Any> await(description: String, read: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 12_000
        do {
            read()?.let { return it }
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for $description")
    }
}
