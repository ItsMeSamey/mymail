package app.smallthings.email.core.ui.theme.api

import android.view.View
import app.smallthings.email.android.R
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import org.smallthingz.ui.AnchoredChoiceMenu
import org.smallthingz.ui.AnchoredChoiceOptions
import org.smallthingz.ui.ChoiceAction
import org.smallthingz.ui.ChoiceDecoration

internal class MailChoiceValues<T>(val title: String, val selected: T, val options: List<T>, val label: (T) -> String)
internal class MailChoiceRows<T>(
    val minimumWidthDp: Int,
    val optionContent: (T, ChoiceDecoration?) -> ChoiceDecoration?,
    val footer: ChoiceAction? = null,
    val wrapAccountLabels: Boolean = false,
)

/** Maps immutable Mail identifiers to retained native choice ordinals for this opening only. */
internal class MailChoiceDropdown(
    private val anchor: View,
    mount: FrameLayout? = null,
    private val onVisibilityChanged: (Boolean) -> Unit = {},
) : AutoCloseable {
    private val dropdown = AnchoredChoiceMenu(anchor, mount)
    val isShowing get() = dropdown.isShowing

    fun <T> show(
        content: MailChoiceValues<T>,
        presentation: MailChoiceRows<T>,
        showSelectionMark: Boolean = true,
        onTerminal: () -> Unit = {},
        onSelected: (T) -> Unit,
    ) {
        close()
        val start = content.options.indexOf(content.selected)
        val choices = if (start > 0) content.options.drop(start) + content.options.take(start) else content.options.toList()
        val rows = AnchoredChoiceOptions(presentation.minimumWidthDp, showSelectionMark, presentation.footer,
            anchor.context.getString(R.string.mcp_previous), anchor.context.getString(R.string.mcp_next),
            presentation.wrapAccountLabels) { ordinal, old ->
            presentation.optionContent(choices[ordinal], old)
        }
        dropdown.show(content.title, choices.map(content.label), choices.indexOf(content.selected),
            anchor.context.nativeThemeIsDark(), rows, ::admitsInput, { onSelected(choices[it]) }) {
            onTerminal()
            onVisibilityChanged(false)
        }
        if (isShowing) onVisibilityChanged(true)
    }

    fun admitsInput(): Boolean = anchor.isAttachedToWindow && anchor.isShown && anchor.hasWindowFocus() &&
        anchor.findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false

    fun refresh() = dropdown.refresh()
    override fun close() = dropdown.close()
}
