package app.smallthings.email.legacy.ui.compose

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.mcp.ui.WindowTextInspection
import org.smallthingz.ui.MaterialActionButton
import kotlin.math.roundToInt

/** Indeterminate operation owned by the existing fragment and its cancellation listener. */
internal class ComposerProgressSheet(
    private val activity: Activity,
    title: String?,
    message: String?,
    private val canCancel: () -> Boolean,
    onCancel: (Dialog) -> Unit,
) : AutoCloseable {
    private val indicator = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = true
    }
    private val text = MailParagraph(activity, MailParagraphRole.BODY_MEDIUM,
        activity.nativeSemanticPalette().onSurfaceVariant).apply {
        setPlainText(message.orEmpty())
        isScreenReaderFocusable = true
    }
    private val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(indicator, LinearLayout.LayoutParams(-1, -2))
        addView(text, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = (12f * resources.displayMetrics.density).roundToInt()
        })
    }
    private val cancel = MaterialActionButton(activity, MaterialActionButton.Role.NEUTRAL_TEXT, ::requestCancel)
    private val footer = FrameLayout(activity).apply {
        addView(cancel, FrameLayout.LayoutParams(-2, -2, Gravity.END))
    }
    private val owner = PortableDialogWindow(
        activity, activity.window, title.orEmpty(), "", "", null, androidx.appcompat.R.attr.isLightTheme,
        takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
        contentSlots = SheetContentSlots(body, footer, ::refreshAppearance),
    ) { onCancel(dialog) }
    val dialog: Dialog get() = owner.dialog
    private val inspection = WindowTextInspection(requireNotNull(dialog.window).decorView) { dialog.isShowing }

    init {
        owner.setDismissalAdmission(canCancel)
        inspection.bind(text)
        refreshAppearance()
    }

    private fun requestCancel() {
        if (canCancel() && owner.acceptsContentAction()) owner.requestDismissal()
    }

    private fun refreshAppearance() {
        val palette = activity.nativeSemanticPalette()
        text.animateTextColor(palette.onSurfaceVariant)
        indicator.indeterminateTintList = ColorStateList.valueOf(palette.primary)
        bindCancel()
    }

    private fun bindCancel() {
        val allowed = canCancel()
        cancel.bind(activity.getString(android.R.string.cancel), allowed, activity.nativeThemeIsDark())
        cancel.visibility = if (allowed) View.VISIBLE else View.GONE
        if (!allowed) cancel.cancelInput()
    }

    fun refreshCancellation() {
        owner.refreshDismissalAdmission()
        bindCancel()
    }

    fun rebindEnvironment() = owner.rebindEnvironment()
    fun setOwnerResumed(resumed: Boolean) {
        if (!resumed) cancel.cancelInput()
        owner.setOwnerResumed(resumed)
    }

    override fun close() {
        inspection.close()
        cancel.close()
        owner.close()
    }
}
