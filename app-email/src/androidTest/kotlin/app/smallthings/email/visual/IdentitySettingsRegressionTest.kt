package app.smallthings.email.visual

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.Filterable
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.activity.ChooseIdentity
import app.smallthings.email.legacy.activity.EditIdentity
import app.smallthings.email.legacy.activity.ManageIdentities
import app.smallthings.email.legacy.ui.R
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.text.view.ParagraphView

@RunWith(AndroidJUnit4::class)
class IdentitySettingsRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun filteredIdentityCanBeMovedToTopAndEdited() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-identity-settings")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        VisualFixtureAdapter.assertIsolatedPackage(context)

        val fixture = HomeOverviewVisualFixtures.seed(context)
        try {
            val accountId = fixture.accountId
            val manager = GlobalContext.get().get<LegacyAccountManager>()
            val first = Identity(description = "First synthetic identity", name = "First", email = "first@example.invalid")
            val second = Identity(
                description = "Second synthetic identity",
                name = "Second",
                email = "second@example.invalid",
                signature = "Retained disabled signature",
            )
            fixture.assertOwnedAccountsOnly()
            checkNotNull(manager.updateSync(accountId) { it.copy(identities = listOf(first, second)) })

            IsolatedVisualDisplay.runIfRequested {
                val host = IsolatedVisualDisplay.startActivity(
                    Intent(context, ManageIdentities::class.java).putExtra(ChooseIdentity.EXTRA_ACCOUNT, accountId.toString()),
                )
                val capture = WindowCapture(instrumentation, { listOf(accountId.toString()) }, fixture::assertOwnedAccountsOnly)
                val decor = host.window.decorView
                val list = host.findViewById<ListView>(android.R.id.list)
                await(capture, "both identity rows") { rows(list).takeIf { decor.hasWindowFocus() && it.size == 2 } }
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(host, decor)
                    (list.adapter as Filterable).filter.filter("Second")
                }
                val filtered = await(capture, "filtered second identity") {
                    rows(list).singleOrNull()?.takeIf { it.titleView.text.toString() == second.description }
                }
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(host, decor)
                    check(filtered.detailView.text.toString() == second.email)
                    check(filtered.performLongClick())
                }

                val moveToTop = context.getString(R.string.manage_identities_move_top_action)
                val menu = await(capture, "identity action menu") {
                    WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { root ->
                        if (root !== decor && root.display?.displayId == decor.display?.displayId &&
                            root.context.packageName == context.packageName && root.hasWindowFocus() && root is ViewGroup) {
                            root.descendants.firstOrNull { visible(it) && label(it) == moveToTop }?.let { root to it }
                        } else null
                    }
                }
                capture.onMain { click(host, menu.first, menu.second) }
                val moved = await(capture, "second identity at the top after refresh") {
                    val visibleRows = rows(list)
                    visibleRows.firstOrNull()?.takeIf {
                        decor.hasWindowFocus() && visibleRows.size == 2 && it.titleView.text.toString() == second.description
                    }
                }
                check(manager.findById(accountId)?.identities == listOf(second, first))
                capture.onMain { click(host, decor, moved) }

                val editor = await(capture, "editor for the moved identity") {
                    ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<EditIdentity>().singleOrNull {
                            it.taskId == host.taskId && it.window.decorView.hasWindowFocus()
                        }?.also { IsolatedVisualDisplay.checkChild(host, it, EditIdentity::class.java.name) }
                }
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(editor, editor.window.decorView)
                    check(editor.findViewById<EditText>(R.id.email).text.toString() == second.email)
                    editor.findViewById<EditText>(R.id.name).setText("Edited")
                }
                val save = await(capture, "enabled Save action") {
                    editor.findViewById<View>(R.id.edit_identity_save)?.takeIf { visible(it) && it.isEnabled }
                }
                capture.onMain { click(editor, editor.window.decorView, save) }
                await(capture, "editor dismissed after Save") {
                    Unit.takeIf { editor.isDestroyed && decor.hasWindowFocus() }
                }
                check(manager.findById(accountId)?.identities == listOf(second.copy(name = "Edited"), first))
                fixture.assertOwnedAccountsOnly()
            }
        } finally {
            fixture.close()
        }
    }

    private fun rows(list: ListView) = list.descendants.filterIsInstance<NativeSettingsRow>().filter(::visible).toList()

    private fun visible(view: View) = view.isShown && view.width > 0 && view.height > 0 && view.getGlobalVisibleRect(Rect())

    private fun label(view: View) = when (view) {
        is TextView -> view.text
        is ParagraphView -> view.getText()
        else -> view.contentDescription
    }?.toString()

    private fun click(owner: Activity, decor: View, target: View) {
        IsolatedVisualDisplay.beforeLocalInput(owner, decor)
        val action = generateSequence(target) { it.parent as? View }.first { it.isClickable && it.isEnabled }
        check(action.rootView === decor && visible(action) && action.performClick())
    }

    private fun <T : Any> await(capture: WindowCapture, description: String, find: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            capture.onMain(find)?.let { return it }
            SystemClock.sleep(32)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Timed out waiting for $description.")
    }
}
