package app.smallthings.email.legacy.ui.compose

import android.app.Dialog
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.android.R as DesignSystemR
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.mcp.ui.WindowTextInspection
import kotlin.math.roundToInt

internal class ComposerCryptoSheet private constructor(
    anchor: View,
    title: String,
    parts: List<Part>,
    actions: List<Action>,
    private val canCancel: () -> Boolean,
    private val onCancel: (Dialog) -> Unit,
) : AutoCloseable {
    private data class Part(val text: String = "", val icon: Int = 0, val tint: Int = 0, val diagram: Boolean = false)
    private data class Action(val label: Int, val which: Int, val listener: DialogInterface.OnClickListener?)
    private val context = anchor.context
    private val paragraphs = mutableListOf<MailParagraph>()
    private val icons = mutableListOf<Pair<ImageView,Int>>()
    private val positive = actions.single { it.which == DialogInterface.BUTTON_POSITIVE }
    private val negative = actions.singleOrNull { it.which == DialogInterface.BUTTON_NEGATIVE }
    private var closed = false
    private var delivered = false
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        parts.forEach { part ->
            val row = when {
                part.diagram -> LinearLayout(context).apply {
                    gravity = Gravity.CENTER
                    addView(icon(DesignSystemR.drawable.ic_no_encryption, R.attr.openpgp_dark_grey))
                    addView(icon(DesignSystemR.drawable.ic_chevron_right, 0))
                    addView(icon(DesignSystemR.drawable.ic_lock, R.attr.openpgp_green))
                }
                part.icon != 0 -> LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                    addView(icon(part.icon, part.tint))
                    addView(paragraph(part.text), LinearLayout.LayoutParams(0, -2, 1f).apply {
                        marginStart = gap()
                    })
                }
                else -> paragraph(part.text)
            }
            addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private val owner = PortableDialogWindow(
        context, requireNotNull(context.findActivity()).window, title, "",
        context.getString((negative ?: positive).label), negative?.let { context.getString(positive.label) },
        androidx.appcompat.R.attr.isLightTheme,
        takeover = ((anchor.rootView.findViewTreeLifecycleOwner() as? ReverbSheetWindowOwner)
            ?: context.findActivity() as? ReverbSheetWindowOwner)?.sheetWindowListener,
        contentSlots = SheetContentSlots.withWindowActions(column, ::refreshAppearance),
    ) { decision -> deliver(decision) }
    val dialog: Dialog get() = owner.dialog
    private val inspection = WindowTextInspection(requireNotNull(dialog.window).decorView) {
        !closed && dialog.isShowing
    }
    init {
        owner.setDismissalAdmission(canCancel)
        owner.setImmediateChoiceAdmission { !canCancel() }
        fun bind(view: View) {
            if (view is TextView) inspection.bind(view)
            if (view is ViewGroup) for (index in 0 until view.childCount) bind(view.getChildAt(index))
        }
        bind(requireNotNull(dialog.window).decorView)
        refreshAppearance()
    }

    private fun deliver(decision: SheetDecision) {
        if (closed || delivered) return
        delivered = true
        if (decision == SheetDecision.CANCEL) {
            if (canCancel()) onCancel(dialog)
        } else {
            val chosen = if (decision == SheetDecision.PRIMARY) positive else negative ?: positive
            chosen.listener?.onClick(dialog, chosen.which)
        }
    }

    private fun gap() = (12f * context.resources.displayMetrics.density).roundToInt()
    private fun paragraph(text: String) =
        MailParagraph(context, MailParagraphRole.BODY_MEDIUM, context.nativeSemanticPalette().onSurfaceVariant).apply {
            setPlainText(text)
            isScreenReaderFocusable = true
            paragraphs += this
        }

    private fun icon(drawable: Int, tint: Int) = ImageView(context).apply {
        setImageResource(drawable)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        icons += this to tint
    }

    private fun refreshAppearance() {
        val ink = context.nativeSemanticPalette().onSurfaceVariant
        paragraphs.forEach { it.animateTextColor(ink) }
        for (index in 0 until column.childCount) {
            val row = column.getChildAt(index)
            val params = row.layoutParams as LinearLayout.LayoutParams
            params.topMargin = if (index == 0) 0 else gap()
            row.layoutParams = params
        }
        icons.forEach { (icon, tint) ->
            val color = if (tint == 0) ink else context.obtainStyledAttributes(intArrayOf(tint)).let {
                try { it.getColor(0, ink) } finally { it.recycle() }
            }
            icon.imageTintList = ColorStateList.valueOf(color)
        }
    }

    fun rebindEnvironment() = owner.rebindEnvironment()
    fun setOwnerResumed(resumed: Boolean) = owner.setOwnerResumed(resumed)
    fun refreshCancellation() = owner.refreshDismissalAdmission()
    override fun close() {
        if (closed) return
        closed = true
        inspection.close()
        owner.close()
    }

    companion object {
        fun crypto(anchor: View, prompt: NativeCryptoPrompt, positiveLabel: Int,
            positive: DialogInterface.OnClickListener?, negativeLabel: Int,
            negative: DialogInterface.OnClickListener?, canCancel: () -> Boolean,
            onCancel: (Dialog) -> Unit): ComposerCryptoSheet {
            val context = anchor.context
            fun text(id: Int) = Part(context.getString(id))
            fun positiveBullet(id: Int) = Part(context.getString(id), DesignSystemR.drawable.ic_add_circle,
                R.attr.tintColorBulletPointPositive)
            fun negativeBullet(id: Int) = Part(context.getString(id), DesignSystemR.drawable.ic_do_not_disturb_on,
                R.attr.tintColorBulletPointNegative)
            val (title, parts) = when (prompt) {
                NativeCryptoPrompt.ENABLED_ERROR -> R.string.openpgp_enabled_error_title to
                    listOf(text(R.string.openpgp_enabled_error_msg))
                NativeCryptoPrompt.ENCRYPTION_DESCRIPTION -> R.string.openpgp_encryption to listOf(
                    text(R.string.openpgp_description_text1), Part(diagram = true),
                    text(R.string.openpgp_description_text2), text(R.string.openpgp_description_text3),
                )
                NativeCryptoPrompt.INLINE -> R.string.openpgp_inline_title to listOf(
                    text(R.string.openpgp_inline_text), positiveBullet(R.string.openpgp_inline_plus_compat),
                    negativeBullet(R.string.openpgp_inline_minus_transit), negativeBullet(R.string.openpgp_inline_minus_attach),
                )
                NativeCryptoPrompt.SIGN_ONLY -> R.string.openpgp_dialog_sign_only_title to listOf(
                    text(R.string.openpgp_dialog_sign_only_text),
                    positiveBullet(R.string.openpgp_dialog_sign_only_plus_verified),
                    negativeBullet(R.string.openpgp_dialog_sign_only_minus_break),
                    negativeBullet(R.string.openpgp_dialog_sign_only_minus_attach),
                    Part(context.getString(R.string.openpgp_dialog_sign_only_neutral_encsigned),
                        DesignSystemR.drawable.ic_adjust, R.attr.tintColorBulletPointNeutral),
                )
            }
            val actions = buildList {
                if (negativeLabel != 0) add(Action(negativeLabel, DialogInterface.BUTTON_NEGATIVE, negative))
                if (positiveLabel != 0) add(Action(positiveLabel, DialogInterface.BUTTON_POSITIVE, positive))
            }
            return ComposerCryptoSheet(anchor, context.getString(title), parts, actions, canCancel, onCancel)
        }
    }
}
