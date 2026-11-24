package app.smallthings.email.visual

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsFragment
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.text.view.ParagraphView

@RunWith(AndroidJUnit4::class)
class HomeControlsInteractionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun exerciseControls() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixtureScope") == "isolated-demo-controls")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        val id = checkNotNull(args.getString("visualFixture"))
        check(id in setOf("home-sort-control", "settings-display-controls", "settings-interaction-controls"))
        VisualFixtureAdapter.assertIsolatedPackage(context)
        instrumentation.runOnMainSync { check(liveActivities().isEmpty()) }
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, ownedSyntheticAccountIds = { listOf(session.accountId.toString()) }) {
                    session.assertOwnedAccountsOnly()
                }
                check(capture.onMain { liveActivities().isEmpty() })
                val intent = when (id) {
                    "home-sort-control" -> session.homeIntent()
                    "settings-display-controls" -> GeneralSettingsActivity.getIntent(context, "display_preferences")
                    else -> GeneralSettingsActivity.getIntent(context, "interaction_preferences")
                }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val owner = IsolatedVisualDisplay.startActivity(intent)
                val decor = owner.window.decorView
                fun click(root: View, label: String) = clickLabel(owner, root, label, capture)
                fun popup(): View = awaitValue("focused secondary window") {
                    capture.onMain {
                        IsolatedVisualDisplay.checkActivity(owner)
                        WindowInspector.getGlobalWindowViews().singleOrNull { root ->
                            root !== decor && root.display?.displayId == decor.display?.displayId &&
                                root.context.packageName == context.packageName && root.isAttachedToWindow &&
                                root.isShown && root.hasWindowFocus() && root.width > 0 && root.height > 0
                        }
                    }
                }
                if (id == "home-sort-control") {
                    val manager = GlobalContext.get().get<LegacyAccountManager>()
                    val original = checkNotNull(manager.findById(session.accountId)).sortType
                    val next = if (original == SortType.SORT_SUBJECT) SortType.SORT_SENDER else SortType.SORT_SUBJECT
                    val choice = if (next == SortType.SORT_SENDER) R.string.sort_by_sender else R.string.sort_by_subject
                    awaitValue("populated inbox") {
                        capture.onMain { owner.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.message_list)
                            ?.takeIf { it.childCount > 0 && it.isShown && decor.hasWindowFocus() } }
                    }
                    val sortLabel = owner.getString(R.string.sort_by)
                    val direct = capture.onMain { owner.findViewById<View>(R.id.set_sort)?.isShown == true }
                    if (direct) {
                        click(decor, sortLabel)
                    } else {
                        click(decor, owner.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description))
                        click(popup(), sortLabel)
                    }
                    val menu = popup()
                    capture.captureViewWindow(owner, menu, "home-sort-options")
                    val started = SystemClock.elapsedRealtime()
                    click(menu, owner.getString(choice))
                    awaitValue("saved account sort order") {
                        manager.findById(session.accountId)?.takeIf { it.sortType == next }
                    }
                    reportTime("sortClickToAccountObservedMs", started)
                    awaitValue("sorted rows and item animations to finish") {
                        capture.onMain {
                            owner.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.message_list)
                                ?.takeIf { it.childCount > 0 && !it.isComputingLayout && !it.isAnimating &&
                                    !it.hasPendingAdapterUpdates() && decor.hasWindowFocus() }
                        }
                    }
                    try {
                        capture.captureActivity(owner, id)
                    } catch (failure: IllegalStateException) {
                        if (failure.message != "Fixture pixels have not settled; no screenshot was saved.") throw failure
                        // Sorting starts a list reload and transient feedback. Retry the full unchanged pixel proof once.
                        capture.captureActivity(owner, id)
                    }
                } else {
                    val host = owner as GeneralSettingsActivity
                    val fragment = awaitValue("attached preferences") {
                        capture.onMain {
                            host.supportFragmentManager.fragments.filterIsInstance<GeneralSettingsFragment>()
                                .singleOrNull { it.isVisible && it.view != null && it.listView.childCount > 0 && decor.hasWindowFocus() }
                        }
                    }
                    val display = id == "settings-display-controls"
                    val key = if (display) "message_list_date_time_format" else "post_remove_navigation"
                    val pref = capture.onMain { checkNotNull(fragment.findPreference<ListPreference>(key)) }
                    val original = capture.onMain { checkNotNull(pref.value) }
                    val choices = capture.onMain { pref.entryValues.map { it.toString() }.zip(pref.entries.map { it.toString() }).toMap() }
                    val newValue = choices.keys.first { it != original }
                    fun choose(value: String, screenshot: Boolean) {
                        reveal(fragment, key, capture)
                        click(decor, capture.onMain { pref.title.toString() })
                        val window = popup()
                        if (screenshot) capture.captureViewWindow(owner, window, "$id-options")
                        click(window, choices.getValue(value))
                        awaitValue("preference selection committed") {
                            capture.onMain { pref.takeIf { it.value == value && decor.hasWindowFocus() } }
                        }
                    }
                    try {
                        choose(newValue, true)
                    } finally {
                        if (capture.onMain { pref.value == newValue }) choose(original, false)
                    }
                    if (display) {
                        val toggleKey = "messagelist_show_contact_picture"
                        val dependentKey = "messagelist_colorize_missing_contact_pictures"
                        val toggle = capture.onMain { checkNotNull(fragment.findPreference<TwoStatePreference>(toggleKey)) }
                        val dependent = capture.onMain { checkNotNull(fragment.findPreference<Preference>(dependentKey)) }
                        val checked = capture.onMain { toggle.isChecked }
                        fun change(expected: Boolean) {
                            reveal(fragment, toggleKey, capture)
                            click(decor, capture.onMain { toggle.title.toString() })
                            awaitValue("dependent preference visibility") {
                                capture.onMain {
                                    val position = (fragment.listView.adapter as PreferencePositionCallback)
                                        .getPreferenceAdapterPosition(dependentKey)
                                    toggle.takeIf { it.isChecked == expected && dependent.isVisible == expected &&
                                        ((position >= 0) == expected) }
                                }
                            }
                        }
                        try {
                            change(!checked)
                        } finally {
                            if (capture.onMain { toggle.isChecked != checked }) change(checked)
                        }
                    }
                    capture.captureActivity(owner, id)
                }
            }
        } finally {
            // The private display finishes its owned activities before the fixture removes the synthetic account.
            var clear = false
            instrumentation.runOnMainSync { clear = liveActivities().isEmpty() }
            check(clear) { "A live visual activity still owns the account." }
            session.close()
        }
    }

    private fun liveActivities(): List<Activity> = Stage.values().filter { it != Stage.DESTROYED }.flatMap {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it)
    }.filter { it.packageName == context.packageName }

    private fun reveal(fragment: GeneralSettingsFragment, key: String, capture: WindowCapture) {
        val position = capture.onMain {
            val list = fragment.listView
            val position = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
            check(position >= 0)
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
            position
        }
        awaitValue("visible preference row $key") {
            capture.onMain { fragment.listView.findViewHolderForAdapterPosition(position)?.itemView?.takeIf { it.isShown && it.isLaidOut } }
        }
    }

    private fun clickLabel(owner: Activity, decor: View, label: String, capture: WindowCapture) {
        val root = IsolatedVisualDisplay.ownedRoot(capture.automation, owner, decor)
        val labels = linkedSetOf<String>()
        var total = 0
        var visibleCount = 0
        var matches = 0
        var action: AccessibilityNodeInfo? = null
        fun inspect(node: AccessibilityNodeInfo) {
            check(node.packageName?.toString() == context.packageName && node.windowId == root?.windowId)
            total++
            if (node.isVisibleToUser) visibleCount++
            val text = listOfNotNull(node.text, node.contentDescription, node.hintText).flatMap { it.lines() }.map(String::trim)
            if (node.isVisibleToUser) labels += text.filter { it.isNotBlank() }
            if (label in text) {
                matches++
                var current: AccessibilityNodeInfo? = node
                while (current != null && current.packageName?.toString() == context.packageName &&
                    current.windowId == root?.windowId
                ) {
                    if (current.isVisibleToUser && current.isEnabled && current.isClickable &&
                        current.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
                    ) {
                        if (action == null) action = current
                        break
                    }
                    current = current.parent
                }
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(::inspect)
        }
        root?.let(::inspect)
        instrumentation.sendStatus(0, Bundle().apply {
            putString("visualControlSemantics", "label=$label window=${root?.windowId} nodes=$total visible=$visibleCount " +
                "labelMatches=$matches actionable=${action != null} labels=${labels.take(20).joinToString(" | ")}")
        })
        action?.let { button ->
            IsolatedVisualDisplay.beforeSemanticInput(owner, decor, button)
            check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Semantic action rejected for '$label'." }
            return
        }
        val target = awaitValue("visible control '$label' in the retained window") {
            capture.onMain {
                fun visible(view: View): Boolean = view.isShown && view.isAttachedToWindow &&
                    view.isEnabled && view.getLocalVisibleRect(Rect())
                fun matchingView(view: View): View? {
                    if (!visible(view)) return null
                    if (view is ViewGroup) {
                        for (index in 0 until view.childCount) {
                            matchingView(view.getChildAt(index))?.let { return it }
                        }
                    }
                    val text = when (view) {
                        is TextView -> view.text
                        is ParagraphView -> view.getText()
                        else -> null
                    }
                    val node = view.createAccessibilityNodeInfo()
                    val labels = listOf(text, view.contentDescription, view.tooltipText, node?.text, node?.contentDescription)
                    return view.takeIf {
                        labels.any { value -> value?.toString()?.lineSequence()?.any { it.trim() == label } == true }
                    }
                }
                if (decor === owner.window.decorView && label == owner.getString(R.string.sort_by)) {
                    owner.findViewById<View>(R.id.set_sort)?.takeIf(::visible)
                } else {
                    matchingView(decor)
                }
            }
        }
        capture.onMain {
            check(target.rootView === decor && target.isAttachedToWindow && target.isShown && target.isEnabled)
            IsolatedVisualDisplay.beforeLocalInput(owner, decor)
            val visible = Rect()
            check(target.getLocalVisibleRect(visible) && !visible.isEmpty)
            val origin = IntArray(2).also(decor::getLocationInWindow)
            val position = IntArray(2).also(target::getLocationInWindow)
            val x = position[0] - origin[0] + visible.exactCenterX()
            val y = position[1] - origin[1] + visible.exactCenterY()
            check(x >= 0 && x < decor.width && y >= 0 && y < decor.height)
            val start = SystemClock.uptimeMillis()
            fun dispatch(action: Int): Boolean {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
                return try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    decor.dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
            }
            // Local coordinates in this one verified window. Android's normal hit testing owns dispatch.
            val down = dispatch(MotionEvent.ACTION_DOWN)
            val up = dispatch(MotionEvent.ACTION_UP)
            check(down && up) { "Control '$label' did not consume the local gesture." }
        }
    }

    private fun reportTime(key: String, start: Long) {
        instrumentation.sendStatus(0, Bundle().apply { putLong(key, SystemClock.elapsedRealtime() - start) })
    }

    private fun <T : Any> awaitValue(label: String, block: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 10_000
        do {
            block()?.let { return it }
            SystemClock.sleep(35)
        } while (SystemClock.uptimeMillis() < end)
        error("Timed out waiting for $label.")
    }
}
