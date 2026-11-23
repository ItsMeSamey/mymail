package app.smallthings.email.feature.mcp.ui

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.feature.mcp.fixture.McpFixtureApplication
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

/** Opt-in, Activity-local stress configuration; no system setting or Application resource mutation. */
internal fun mcpFontScaleOverride(): Float? {
    val value = InstrumentationRegistry.getArguments().getString("mcpFontScale") ?: return null
    check(value == "2.0")
    check(InstrumentationRegistry.getInstrumentation().targetContext.packageName == McpFixtureApplication.PACKAGE)
    return 2.0f
}

internal fun requireLargeMcpFont(context: Context) {
    check(mcpFontScaleOverride() == 2.0f)
    check(context.resources.configuration.fontScale == 2.0f)
}

/** Real visible geometry of this owned View; never a display-wide accessibility query. */
internal fun requireMcpTouchTarget(view: View): Rect {
    check(view.isAttachedToWindow && view.isLaidOut && view.isShown)
    val point = IntArray(2).also(view::getLocationOnScreen)
    val bounds = Rect(point[0], point[1], point[0] + view.width, point[1] + view.height)
    val visible = Rect()
    check(view.getGlobalVisibleRect(visible) && visible.contains(bounds)) { "Synthetic target is clipped." }
    val minimum = (48f * view.resources.displayMetrics.density).roundToInt()
    check(bounds.width() >= minimum && bounds.height() >= minimum) { "Custom target is smaller than 48dp." }
    return bounds
}

internal fun requireMcpLabelFits(label: ParagraphView) {
    val paragraph = checkNotNull(label.currentParagraph) { "Native label has not laid out." }
    check(!paragraph.didExceedMaxLines)
    check(paragraph.height <= label.height - label.paddingTop - label.paddingBottom + 1f)
    val availableWidth = label.width - label.paddingLeft - label.paddingRight
    check(paragraph.lineCount > 0)
    check(paragraph.getLineEnd(paragraph.lineCount - 1) == label.getText().length)
    for (line in 0 until paragraph.lineCount) {
        check(!paragraph.isLineEllipsized(line))
        check(paragraph.getLineLeft(line) >= -1f && paragraph.getLineRight(line) <= availableWidth + 1f)
    }
}

/** Inspect complete visible custom labels; partial scroll-edge rows remain explicit coverage gaps. */
internal fun mcpLargeTextMetrics(root: View): JSONObject {
    requireLargeMcpFont(root.context)
    val inspected = JSONArray()
    var partial = 0
    fun visit(view: View) {
        if (!view.isShown) return
        if (view is ParagraphView && view.getText().isNotBlank()) {
            val visible = Rect()
            if (view.getGlobalVisibleRect(visible)) {
                val point = IntArray(2).also(view::getLocationOnScreen)
                val full = Rect(point[0], point[1], point[0] + view.width, point[1] + view.height)
                if (visible.contains(full)) {
                    requireMcpLabelFits(view)
                    inspected.put(JSONObject().put("text", view.getText())
                        .put("boundsPx", JSONArray(listOf(full.left, full.top, full.right, full.bottom)))
                        .put("lineCount", checkNotNull(view.currentParagraph).lineCount))
                } else {
                    partial++
                }
            }
        }
        if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
    }
    visit(root)
    check(inspected.length() > 0)
    return JSONObject().put("fontScale", root.resources.configuration.fontScale.toDouble())
        .put("density", root.resources.displayMetrics.density.toDouble())
        .put("fullyVisibleNativeLabels", inspected).put("partialViewportLabelsNotQualified", partial)
}
