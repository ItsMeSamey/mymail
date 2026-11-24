package app.smallthings.email.visual

import android.app.Activity
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.ScrollView
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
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

    private fun selected(pane: ViewGroup) = wheel(pane).descendants.filterIsInstance<NativeDropdown<*>>()
        .singleOrNull { it.isSelected && visible(it) }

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

    private fun open(label: String): Pair<ViewGroup, Rect> {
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
        val slot = capture.onMain {
            guard()
            bounds(trigger).also { check(trigger.performClick()) }
        }
        val shown = await("selected row at the anchor for " + label) {
            pane(label)?.takeIf { p ->
                selected(p)?.let { row -> bounds(row) == slot && row.windowToken === decor.windowToken } == true
            }
        }
        return shown to slot
    }

    private fun rowAt(p: ViewGroup, slot: Rect) = wheel(p).descendants.filterIsInstance<NativeDropdown<*>>()
        .singleOrNull { visible(it) && bounds(it) == slot }

    private fun browse(p: ViewGroup, slot: Rect): String {
        val before = capture.onMain { name(checkNotNull(selected(p))) }
        capture.onMain {
            guard()
            val wheel = wheel(p)
            val actions = checkNotNull(wheel.createAccessibilityNodeInfo()).actionList.map { it.id }
            val step = listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD).first { it in actions }
            check(wheel.performAccessibilityAction(step, null))
        }
        return await("a different wheel draft") { rowAt(p, slot)?.let(::name)?.takeUnless { it == before } }
    }

    private fun cancel(p: ViewGroup) {
        capture.onMain {
            guard()
            val handled = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map {
                decor.dispatchKeyEvent(KeyEvent(it, KeyEvent.KEYCODE_BACK))
            }
            check(handled.any { it })
        }
        await("cancelled wheel") { true.takeIf { !p.isAttachedToWindow && decor.hasWindowFocus() } }
    }

    private fun acceptDraft(p: ViewGroup, slot: Rect) {
        capture.onMain {
            guard()
            val row = checkNotNull(rowAt(p, slot))
            check(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        }
        await("committed wheel") { true.takeIf { !p.isAttachedToWindow && decor.hasWindowFocus() } }
    }

    /** The optional oracle reads the actual isolated durable setting (or renderer model). */
    fun exercise(label: String, id: String, readValue: (() -> String)? = null, commit: Boolean = true, restore: Boolean = true) {
        val originalValue = readValue?.let { capture.onMain(it) }
        val (first, slot) = open(label)
        val original = capture.onMain { name(checkNotNull(selected(first))) }
        capture.captureActivity(host, id)
        val newLabel = browse(first, slot)
        check(originalValue == readValue?.let { capture.onMain(it) })
        cancel(first)
        check(originalValue == readValue?.let { capture.onMain(it) })
        val (second, nextSlot) = open(label)
        check(capture.onMain { name(checkNotNull(selected(second))) == original })
        if (commit) {
            check(browse(second, nextSlot) == newLabel)
            acceptDraft(second, nextSlot)
            if (readValue != null) await("committed typed setting") { readValue().takeUnless { it == originalValue } }
            val (third, _) = open(label)
            check(capture.onMain { name(checkNotNull(selected(third))) == newLabel })
            if (restore) {
                capture.onMain {
                    guard()
                    val initial = wheel(third).descendants.filterIsInstance<NativeDropdown<*>>()
                        .single { name(it) == original }
                    check(initial.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                }
                await("restored original value") { true.takeIf { !third.isAttachedToWindow && (readValue == null || readValue() == originalValue) } }
            } else cancel(third)
        } else cancel(second)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("anchoredChoice", "field=" + label + " anchor=" + slot.toShortString() +
                " draftCancelled=true explicitCommit=" + commit + " restored=" + (commit && restore))
        })
    }
}
