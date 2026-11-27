package app.smallthings.email.visual

import android.app.Activity
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import kotlin.math.abs
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.text.view.ParagraphView

/** Checks the real in-window wheel, including its anchor, pending selection and terminal event. */
internal class AnchoredChoiceFixture(private val host: Activity, private val capture: WindowCapture) {
    private val decor = host.window.decorView as ViewGroup

    private fun bounds(view: View): Rect {
        val xy = IntArray(2).also(view::getLocationOnScreen)
        return Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
    }

    private fun visible(view: View) = view.isAttachedToWindow && view.isShown && view.getGlobalVisibleRect(Rect())

    private fun field(label: String) = decor.descendants.filterIsInstance<NativeDropdown<*>>().firstOrNull { field ->
        field.descendants.any { it.contentDescription?.toString() == label ||
            it is ParagraphView && it.getText().toString() == label }
    }

    private fun pane(label: String) = decor.descendants.filterIsInstance<ViewGroup>().singleOrNull {
        it.accessibilityPaneTitle?.toString() == label && visible(it)
    }

    private fun wheel(pane: ViewGroup): ViewGroup = pane.descendants.filterIsInstance<ViewGroup>().single {
        it.createAccessibilityNodeInfo()?.className == "android.widget.NumberPicker"
    }

    private fun admitted(row: NativeDropdown<*>) = visible(row) && row.isEnabled && row.isFocusable &&
        row.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES

    private fun selected(pane: ViewGroup) = wheel(pane).descendants.filterIsInstance<NativeDropdown<*>>()
        .singleOrNull { it.isSelected && admitted(it) }

    private fun name(view: View): String = checkNotNull(view.createAccessibilityNodeInfo()?.contentDescription).toString()

    private fun <T : Any> await(label: String, read: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 8_000
        do {
            capture.onMain(read)?.let { return it }
            SystemClock.sleep(40)
        } while (SystemClock.uptimeMillis() < end)
        error("Timed out waiting for " + label)
    }

    private fun guard() {
        IsolatedVisualDisplay.beforeLocalInput(host, decor)
        check(decor.isAttachedToWindow && decor.hasWindowFocus())
        val attached = WindowInspector.getGlobalWindowViews().filter {
            it.isAttachedToWindow && it.isShown && it.display?.displayId == decor.display?.displayId
        }
        check(attached.single() === decor) { "Unexpected window on the owned dropdown display" }
    }

    private fun scrimAtRest(pane: ViewGroup, expectedOpacity: Float): Boolean {
        val scrim = (0 until pane.childCount).map(pane::getChildAt).singleOrNull {
            it.isClickable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO
        } ?: return false
        return abs(scrim.alpha - expectedOpacity) <= .0001f
    }

    private fun open(label: String, requireSettledScrim: Boolean = false): Pair<ViewGroup, Rect> {
        val trigger = await(label) {
            check(decor.hasWindowFocus())
            val target = field(label)
            if (target != null) {
                target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
                target.takeIf { visible(it) && it.width > 0 && it.height > 0 && !it.isLayoutRequested }
            } else {
                val list = decor.descendants.firstOrNull { visible(it) && it.canScrollVertically(1) && (it is RecyclerView || it is ScrollView) }
                list?.scrollBy(0, maxOf(1, list.height / 3))
                null
            }
        }
        val (slot, terminalScrimOpacity) = capture.onMain {
            guard()
            val opacity = if (requireSettledScrim) {
                decor.context.reverbUiEnvironment().appearance.anchoredDropdown.scrimOpacity
            } else {
                null
            }
            bounds(trigger).also { check(trigger.performClick()) } to opacity
        }
        val shown = await("selected row at the anchor for " + label) {
            pane(label)?.takeIf { p ->
                val atAnchor = selected(p)?.let { row ->
                    bounds(row) == slot && row.windowToken === decor.windowToken
                } == true
                atAnchor && (terminalScrimOpacity == null || scrimAtRest(p, terminalScrimOpacity))
            }
        }
        return shown to slot
    }

    private fun rowAt(p: ViewGroup, slot: Rect) = wheel(p).descendants.filterIsInstance<NativeDropdown<*>>()
        .singleOrNull { admitted(it) && bounds(it) == slot }

    private fun scrollActions(p: ViewGroup) =
        checkNotNull(wheel(p).createAccessibilityNodeInfo()).actionList.map { it.id }

    private fun browse(p: ViewGroup, slot: Rect, direction: Int? = null): String {
        val before = capture.onMain { name(checkNotNull(rowAt(p, slot))) }
        capture.onMain {
            guard()
            val wheel = wheel(p)
            val actions = scrollActions(p)
            val step = direction ?: listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD).first { it in actions }
            check(step in actions)
            check(wheel.performAccessibilityAction(step, null))
        }
        return await("a different wheel draft") { rowAt(p, slot)?.let(::name)?.takeUnless { it == before } }
    }

    private fun cancel(p: ViewGroup) {
        capture.onMain {
            guard()
            val handled = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map {
                decor.dispatchKeyEvent(KeyEvent(it, KeyEvent.KEYCODE_ESCAPE))
            }
            check(handled.any { it })
        }
        await("cancelled wheel") { true.takeIf { !p.isAttachedToWindow && decor.hasWindowFocus() } }
    }

    private fun tapOutside(pane: ViewGroup) {
        capture.onMain {
            guard()
            val picker = bounds(wheel(pane))
            val overlay = bounds(pane)
            val x = when {
                picker.left > overlay.left + 1 -> 1f
                picker.right < overlay.right - 1 -> pane.width - 1f
                else -> error("Account dropdown must leave a visible outside tap target")
            }
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, pane.height * .5f, 0)
                try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    check(pane.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
        }
        await("outside tap dismissed the wheel") { true.takeIf { !pane.isAttachedToWindow && decor.hasWindowFocus() } }
    }

    private fun acceptDraft(p: ViewGroup, slot: Rect, expected: String) {
        await("accessible option " + expected + " at the anchor") {
            val row = rowAt(p, slot)?.takeIf { name(it) == expected } ?: return@await null
            guard()
            check(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            true
        }
        await("committed wheel") { true.takeIf { !p.isAttachedToWindow && decor.hasWindowFocus() } }
    }

    private fun restoreOriginal(p: ViewGroup, slot: Rect, original: String) {
        for (step in listOf(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
            while (capture.onMain { step in scrollActions(p) }) {
                if (browse(p, slot, step) == original) {
                    acceptDraft(p, slot, original)
                    return
                }
            }
        }
        error("Original option is no longer available in the wheel: " + original)
    }

    fun exerciseDispatcherBack(label: String, original: String, next: String, readValue: () -> Int) {
        val activity = host as ComponentActivity
        val (menu, slot) = open(label, requireSettledScrim = true)
        check(capture.onMain { readValue() == 25 && name(checkNotNull(selected(menu))) == original })
        check(browse(menu, slot, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == next)
        capture.onMain {
            guard()
            check(!activity.isFinishing && !activity.isDestroyed && activity.window.decorView === decor)
            check(pane(label) === menu && menu.windowToken === decor.windowToken)
            val draft = checkNotNull(rowAt(menu, slot))
            check(name(draft) == next && !draft.isSelected && readValue() == 25)
            activity.onBackPressedDispatcher.onBackPressed()
        }
        await("dispatcher Back committed the browsed option in the same activity") {
            check(!activity.isFinishing && !activity.isDestroyed && activity.window.decorView === decor)
            true.takeIf { !menu.isAttachedToWindow && pane(label) == null && decor.hasWindowFocus() && readValue() == 50 }
        }
        val (reopened, reopenedSlot) = open(label)
        check(capture.onMain { name(checkNotNull(selected(reopened))) == next && readValue() == 50 })
        restoreOriginal(reopened, reopenedSlot, original)
        await("restored account choice after dispatcher Back") {
            true.takeIf { !reopened.isAttachedToWindow && decor.hasWindowFocus() && readValue() == 25 }
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("dropdownDispatcherBack", "pending=50 before=25 committed=50 reopened=50 restored=25")
        })
    }

    fun exerciseExternalOwnerChange(
        label: String,
        originalLabel: String,
        stagedLabel: String,
        externalLabel: String,
        readValue: () -> String,
        originalValue: String,
        stagedValue: String,
        externalValue: String,
        changeOwner: (String) -> Unit,
    ) {
        val (menu, slot) = open(label)
        check(capture.onMain { name(checkNotNull(selected(menu))) == originalLabel && readValue() == originalValue })
        check(browse(menu, slot, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == stagedLabel)
        capture.onMain {
            guard()
            check(readValue() == originalValue)
            changeOwner(externalValue)
        }
        await("external owner change retired the staged wheel") {
            check(readValue() == externalValue)
            true.takeIf { !menu.isAttachedToWindow && pane(label) == null }
        }
        val activity = host as ComponentActivity
        val (reopened, reopenedSlot) = open(label)
        check(capture.onMain { name(checkNotNull(selected(reopened))) == externalLabel && readValue() == externalValue })
        check(browse(reopened, reopenedSlot, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == stagedLabel)
        capture.onMain {
            guard()
            check(readValue() == externalValue)
            changeOwner(originalValue)
            // No main-loop turn has elapsed for the collector/RecyclerView to retire this wheel.
            check(pane(label) === reopened && name(checkNotNull(rowAt(reopened, reopenedSlot))) == stagedLabel)
            activity.onBackPressedDispatcher.onBackPressed()
            check(readValue() == originalValue)
        }
        await("stale Back dismissal left the current owner value intact") {
            check(readValue() == originalValue && !activity.isFinishing)
            true.takeIf { !reopened.isAttachedToWindow }
        }

        val (fresh, freshSlot) = open(label)
        check(capture.onMain { name(checkNotNull(selected(fresh))) == originalLabel })
        check(browse(fresh, freshSlot, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == stagedLabel)
        capture.onMain {
            guard()
            activity.onBackPressedDispatcher.onBackPressed()
        }
        await("fresh Back dismissal committed the staged choice") {
            true.takeIf { !fresh.isAttachedToWindow && readValue() == stagedValue }
        }
    }

    /** A finger on the painted overflow affordance should expose the clipped option for inspection. */
    fun exerciseBottomOverflowCue(label: String, original: String, next: String, readValue: () -> Int) {
        check(capture.onMain(readValue) == 25)
        val (menu, slot) = open(label)
        val density = decor.resources.displayMetrics.density
        val scrimOpacity = capture.onMain { decor.context.reverbUiEnvironment().appearance.anchoredDropdown.scrimOpacity }
        fun target() = wheel(menu).descendants.filterIsInstance<NativeDropdown<*>>().singleOrNull { name(it) == next }
        fun clip(): Rect = Rect().also { decor.getWindowVisibleDisplayFrame(it) }.apply {
            check(intersect(bounds(decor)) && intersect(bounds(wheel(menu))))
        }
        fun cue(): Pair<Float, Float>? {
            check(pane(label) === menu && menu.windowToken === decor.windowToken)
            if (!scrimAtRest(menu, scrimOpacity)) return null
            val choice = target() ?: return null
            val screen = bounds(decor)
            val view = clip()
            val row = bounds(choice)
            val selected = selected(menu) ?: return null
            check(screen.width() == 720 && screen.height() == 1008 && density == 2f)
            if (name(selected) != original || bounds(selected) != slot || row.top != slot.bottom ||
                row.height() != slot.height() || row.left != slot.left || row.right != slot.right ||
                view.bottom != screen.bottom || view.bottom !in (row.top + 1) until row.bottom ||
                choice.isFocusable || choice.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS ||
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD !in scrollActions(menu)) return null
            // NativeAnchoredDropdown draws the bottom chevron vertex at the center, 5 dp inside the safe edge.
            val x = view.exactCenterX()
            val y = view.bottom - 5f * density
            check(row.contains(x.toInt(), y.toInt()) && view.contains(x.toInt(), y.toInt()))
            return (x - screen.left) to (y - screen.top)
        }
        fun tap(point: Pair<Float, Float>, verifyTarget: (Int) -> Unit) {
            val token = capture.onMain { guard(); checkNotNull(decor.windowToken) }
            val down = SystemClock.uptimeMillis()
            fun dispatch(action: Int) = capture.onMain {
                guard()
                check(decor.windowToken === token)
                verifyTarget(action)
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.first, point.second, 0)
                try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    check(decor.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
            dispatch(MotionEvent.ACTION_DOWN)
            SystemClock.sleep(32)
            dispatch(MotionEvent.ACTION_UP)
        }

        val point = await("settled lower overflow over the clipped option") { cue() }
        tap(point) { action ->
            if (action == MotionEvent.ACTION_DOWN) check(cue() == point && readValue() == 25)
        }

        val settled = await("overflow tap outcome") {
            val saved = readValue()
            val open = pane(label) === menu
            val full = open && target()?.let { !it.isSelected && admitted(it) && clip().contains(bounds(it)) } == true
            if (saved != 25 || !open || full) Triple(saved, open, full) else null
        }
        val (initialSaved, paneOpen, full) = settled
        var saved = initialSaved
        if (!paneOpen && saved == 25) {
            // A closed popup already fails. Allow the owner's queued account write to
            // finish so the diagnostic distinguishes an unintended commit from closure alone.
            val until = SystemClock.uptimeMillis() + 2_000
            while (saved == 25 && SystemClock.uptimeMillis() < until) {
                SystemClock.sleep(40)
                saved = capture.onMain(readValue)
            }
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("dropdownEdgeTap", "x=${point.first} y=${point.second} initialSaved=$initialSaved saved=$saved paneOpen=$paneOpen optionFullyVisible=$full")
        })
        check(saved == 25 && paneOpen && full) { "Overflow tap changed the choice or failed to reveal the clipped option: $settled (last saved=$saved)" }
        cancel(menu)
        check(capture.onMain(readValue) == 25)
        val (reopened, reopenedSlot) = open(label)
        check(capture.onMain { name(checkNotNull(selected(reopened))) == original && readValue() == 25 })
        check(browse(reopened, reopenedSlot, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == next)

        fun fullOption(): NativeDropdown<*>? {
            if (pane(label) !== reopened || reopened.windowToken !== decor.windowToken) return null
            val visible = Rect().also(decor::getWindowVisibleDisplayFrame)
            if (!visible.intersect(bounds(decor)) || !visible.intersect(bounds(wheel(reopened)))) return null
            return rowAt(reopened, reopenedSlot)?.takeIf { option ->
                option.windowToken === decor.windowToken && !option.isSelected &&
                    name(option) == next && visible.contains(bounds(option))
            }
        }

        val option = await("fully visible uncommitted option " + next) { fullOption() }
        val optionPoint = capture.onMain {
            val screen = bounds(decor)
            val row = bounds(option)
            (row.exactCenterX() - screen.left) to (row.exactCenterY() - screen.top)
        }
        var readyAtRelease = false
        tap(optionPoint) { action ->
            val ready = fullOption() === option && readValue() == 25
            if (action == MotionEvent.ACTION_DOWN) check(ready)
            else readyAtRelease = ready
        }
        check(readyAtRelease) { "Choice changed before the touchscreen release" }
        await("touch committed the revealed option and closed the wheel") {
            true.takeIf { !reopened.isAttachedToWindow && decor.hasWindowFocus() && readValue() == 50 }
        }

        val (confirmed, confirmedSlot) = open(label)
        check(capture.onMain { name(checkNotNull(selected(confirmed))) == next && readValue() == 50 })
        restoreOriginal(confirmed, confirmedSlot, original)
        await("restored the original saved option") {
            true.takeIf { !confirmed.isAttachedToWindow && decor.hasWindowFocus() && readValue() == 25 }
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("dropdownOptionTap", "fullyVisible=true committed=50 reopened=50 restored=25")
        })
    }

    /** The optional oracle reads the actual isolated durable setting (or renderer model). */
    fun exercise(label: String, id: String, readValue: (() -> String)? = null, commit: Boolean = true, restore: Boolean = true) {
        val originalValue = readValue?.let { capture.onMain(it) }
        if (id == "dropdown-account") {
            val (untouched, _) = open(label)
            tapOutside(untouched)
            check(originalValue == readValue?.let { capture.onMain(it) })
        }
        val accountCapture = id == "dropdown-account"
        val (first, slot) = open(label, requireSettledScrim = accountCapture)
        val original = capture.onMain { name(checkNotNull(selected(first))) }
        if (accountCapture) capture.captureAccountDropdown(host) else capture.captureActivity(host, id)
        val newLabel = browse(first, slot)
        check(originalValue == readValue?.let { capture.onMain(it) })
        cancel(first)
        check(originalValue == readValue?.let { capture.onMain(it) })
        val (second, nextSlot) = open(label)
        check(capture.onMain { name(checkNotNull(selected(second))) == original })
        if (commit) {
            check(browse(second, nextSlot) == newLabel)
            if (id == "dropdown-account") tapOutside(second) else acceptDraft(second, nextSlot, newLabel)
            if (readValue != null) await("committed typed setting") { readValue().takeUnless { it == originalValue } }
            val (third, thirdSlot) = open(label)
            check(capture.onMain { name(checkNotNull(selected(third))) == newLabel })
            if (restore) {
                restoreOriginal(third, thirdSlot, original)
                await("restored original value") { true.takeIf { !third.isAttachedToWindow && (readValue == null || readValue() == originalValue) } }
            } else cancel(third)
        } else cancel(second)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("anchoredChoice", "field=" + label + " anchor=" + slot.toShortString() +
                " draftCancelled=true explicitCommit=" + commit + " restored=" + (commit && restore))
        })
    }
}
