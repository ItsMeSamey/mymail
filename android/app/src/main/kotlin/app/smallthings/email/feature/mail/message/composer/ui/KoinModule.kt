package app.smallthings.email.legacy.ui.compose

import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.style.CharacterStyle
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.android.R as BaseR
import app.smallthings.email.android.R as DesignSystemR
import app.smallthings.email.backend.ComposerNavigation
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.dialog.NativeSheetEdge
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.mcp.ui.WindowTextInspection
import app.smallthings.email.legacy.fragment.NativeLegacyDialogSheet
import kotlin.math.roundToInt
import org.koin.dsl.module

val composeModule = module {
    factory { IntentDataMapper() }
}

object ComposerControls {
    enum class Mode { COMPOSE, REPLY, REPLY_ALL, FORWARD, FORWARD_AS_ATTACHMENT, EDIT_DRAFT }
    enum class Focus { TO, SUBJECT, BODY }
    enum class RecipientEvent { LEAVE, EXPAND, CC_ERROR, BCC_ERROR }
    enum class Action {
        ATTACH, SEND, CONTACTS, SAVE, DISCARD, RECEIPT, ENABLE_ENCRYPTION, DISABLE_ENCRYPTION,
        ENABLE_SIGN_ONLY, DISABLE_SIGN_ONLY, ENABLE_INLINE, DISABLE_INLINE
    }

    class MenuPlan(
        private val hasDrafts: Boolean,
        private val busy: Boolean,
        private val contacts: Boolean,
        private val providerReady: Boolean,
        private val encrypt: Boolean,
        private val signOnly: Boolean,
        private val inlineMode: Boolean,
        private val hideSignOnly: Boolean,
    ) {
        fun visible(action: Action) = when (action) {
            Action.CONTACTS -> contacts
            Action.ENABLE_ENCRYPTION -> providerReady && !encrypt
            Action.DISABLE_ENCRYPTION -> providerReady && encrypt
            Action.ENABLE_SIGN_ONLY -> providerReady && !hideSignOnly && !signOnly
            Action.DISABLE_SIGN_ONLY -> providerReady && !hideSignOnly && signOnly
            Action.ENABLE_INLINE -> providerReady && !inlineMode && (encrypt || signOnly)
            Action.DISABLE_INLINE -> providerReady && inlineMode
            else -> true
        }

        fun enabled(action: Action) = !busy && visible(action) && (action != Action.SAVE || hasDrafts)
    }

    @JvmStatic
    fun editorFocus(toAdded: Boolean, subjectPresent: Boolean) = when {
        !toAdded -> Focus.TO
        !subjectPresent -> Focus.SUBJECT
        else -> Focus.BODY
    }

    data class Fields(val cc: Boolean, val bcc: Boolean) {
        val expander get() = !cc || !bcc
    }

    fun fields(event: RecipientEvent, ccVisible: Boolean, bccVisible: Boolean, ccContent: Boolean, bccContent: Boolean) =
        when (event) {
            RecipientEvent.EXPAND -> Fields(true, true)
            RecipientEvent.LEAVE -> Fields(ccVisible && ccContent, bccVisible && bccContent)
            RecipientEvent.CC_ERROR -> Fields(true, bccVisible)
            RecipientEvent.BCC_ERROR -> Fields(ccVisible, true)
        }

    class AttachmentRow(@JvmField val named: Boolean, complete: Boolean, image: Boolean) {
        @JvmField val loading = !complete
        @JvmField val preview = complete && image
    }
}

object MailComposerForm {
    enum class Section { HEADER, PAGE }
    enum class Slot {
        FROM, REPLY_DIVIDER, REPLY_TO, REPLY_ERROR, TO_DIVIDER, TO, TO_ERROR, AFTER_TO,
        CC, CC_ERROR, AFTER_CC, BCC, BCC_ERROR, AFTER_BCC, SUBJECT,
        HEADERS, BODY, UPPER_SIGNATURE, UPPER_PREVIEW, SHOW_QUOTE, QUOTE,
        LOWER_SIGNATURE, LOWER_PREVIEW, ATTACHMENTS
    }

    private val sections = Slot.entries.partition { it.ordinal < Slot.HEADERS.ordinal }
    private val rules = setOf(Slot.REPLY_DIVIDER, Slot.TO_DIVIDER, Slot.AFTER_TO, Slot.AFTER_CC, Slot.AFTER_BCC)

    internal fun mount(section: Section, target: LinearLayout, control: (Slot) -> View?) {
        check(!target.isAttachedToWindow)
        val slots = if (section == Section.HEADER) sections.first else sections.second
        val density = target.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        target.orientation = LinearLayout.VERTICAL
        slots.forEachIndexed { index, slot ->
            val child = checkNotNull(control(slot)) { "Missing compose control $slot" }
            val params = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                when {
                    slot in rules -> height = dp(1).coerceAtLeast(1)
                    slot == Slot.SUBJECT -> topMargin = dp(6)
                    section == Section.HEADER -> {
                        marginStart = dp(12)
                        marginEnd = dp(12)
                    }
                    slot == Slot.BODY -> {
                        topMargin = dp(8)
                        weight = 1f
                    }
                    slot == Slot.SHOW_QUOTE -> {
                        width = WRAP_CONTENT
                        gravity = Gravity.END
                    }
                    slot == Slot.ATTACHMENTS -> {
                        topMargin = dp(8)
                        bottomMargin = dp(8)
                    }
                }
            }
            if (target.getChildAt(index) === child) {
                child.layoutParams = params
            } else {
                (child.parent as? ViewGroup)?.removeView(child)
                target.addView(child, index, params)
            }
        }
        check(target.childCount == slots.size)
    }

    enum class QuoteMode { NONE, SHOW, HIDE }

    @JvmStatic
    fun bindQuote(mode: QuoteMode, html: Boolean, reveal: View, group: View, text: View, preview: View, edit: View) {
        val shown = mode == QuoteMode.SHOW
        reveal.isVisible = mode == QuoteMode.HIDE
        group.isVisible = shown
        text.isVisible = shown && !html
        preview.isVisible = shown && html
        edit.isVisible = shown && html
    }
}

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

/** A restored prompt remains tied to the compose account and draft that the user saw. */
class ComposerDraftDialog : DialogFragment() {
    enum class Kind(
        internal val title: Int,
        private val message: Int,
        internal val confirm: Int,
        internal val secondary: Int,
        private val sheet: Int,
    ) {
        SAVE_OR_DISCARD(R.string.save_or_discard_draft_message_dlg_title,
            R.string.save_or_discard_draft_message_instructions_fmt, R.string.save_draft_action,
            R.string.discard_action, ComposerNavigation.SAVE_OR_DISCARD),
        DISCARD_WITHOUT_DRAFT_FOLDER(R.string.confirm_discard_draft_message_title,
            R.string.confirm_discard_draft_message, R.string.discard_action,
            BaseR.string.cancel_action, ComposerNavigation.WITHOUT_FOLDER),
        CONFIRM_DISCARD(R.string.dialog_confirm_delete_title, R.string.dialog_confirm_delete_message,
            R.string.dialog_confirm_delete_confirm_button, R.string.dialog_confirm_delete_cancel_button,
            ComposerNavigation.CONFIRM_DISCARD);

        internal fun plan(draftId: Long?, up: Boolean) = SheetPlan(ComposerNavigation.draftPanelV1(sheet, draftId != null, up))
        internal fun entryEdge(navigateUp: Boolean): NativeSheetEdge = plan(null, navigateUp).edge
        internal fun message(draftId: Long?): Int = message(plan(draftId, false))
        internal fun message(plan: SheetPlan): Int =
            if (plan.hasSavedCopy) R.string.save_or_discard_draft_message_changes else message
        internal fun decision(which: Int, draftId: Long?): Decision? = plan(draftId, false).decision(which)
    }
    enum class Decision { SAVE, DISCARD, KEEP_SAVED_DRAFT, DISCARD_WITH_NOTICE }

    @JvmInline
    internal value class SheetPlan(private val wire: Int) {
        val hasSavedCopy get() = wire and 64 != 0
        val edge get() = if (wire and 128 != 0) NativeSheetEdge.TOP else NativeSheetEdge.BOTTOM
        val focusButton get() = if (wire and 256 != 0) DialogInterface.BUTTON_NEGATIVE else DialogInterface.BUTTON_POSITIVE
        fun decision(which: Int): Decision? = when (when (which) {
            DialogInterface.BUTTON_POSITIVE -> wire and 7
            DialogInterface.BUTTON_NEGATIVE -> (wire ushr 3) and 7
            else -> 0
        }) {
            1 -> Decision.SAVE
            2 -> Decision.KEEP_SAVED_DRAFT
            3 -> Decision.DISCARD
            4 -> Decision.DISCARD_WITH_NOTICE
            else -> null
        }
    }

    interface Listener {
        fun onDraftDecision(decision: Decision, accountId: String, draftId: Long?, navigateUp: Boolean)
    }

    private var sheet: NativeLegacyDialogSheet? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val kind = Kind.valueOf(requireNotNull(args.getString(KIND)))
        val draftId = if (args.containsKey(DRAFT)) args.getLong(DRAFT) else null
        val up = args.getBoolean(NAVIGATE_UP)
        val plan = kind.plan(draftId, up)
        val owner = NativeLegacyDialogSheet.confirmation(
            requireActivity(), getString(kind.title), getString(kind.message(plan)),
            getString(kind.confirm), getString(kind.secondary), plan.focusButton,
            { which ->
                plan.decision(which)?.let { decision ->
                    (activity as? Listener)?.onDraftDecision(decision, requireNotNull(args.getString(ACCOUNT)), draftId, up)
                }
                dismissAllowingStateLoss()
            },
            { dismissAllowingStateLoss() },
            plan.edge,
        )
        sheet = owner
        return owner.dialog
    }

    override fun onStart() {
        super.onStart()
        sheet?.rebindEnvironment()
    }

    override fun onResume() {
        super.onResume()
        sheet?.setOwnerResumed(true)
    }

    override fun onPause() {
        sheet?.setOwnerResumed(false)
        super.onPause()
    }

    override fun onDestroyView() {
        sheet?.close()
        sheet = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "composer-draft-decision"
        private const val KIND = "kind"
        private const val ACCOUNT = "account"
        private const val DRAFT = "draft"
        private const val NAVIGATE_UP = "navigateUp"

        @JvmStatic
        fun open(manager: FragmentManager, kind: Kind, accountId: String, draftId: Long?, navigateUp: Boolean) {
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            ComposerDraftDialog().apply {
                arguments = Bundle().apply {
                    putString(KIND, kind.name)
                    putString(ACCOUNT, accountId)
                    if (draftId != null) putLong(DRAFT, draftId)
                    putBoolean(NAVIGATE_UP, navigateUp)
                }
            }.showNow(manager, TAG)
        }
    }
}

/** Presentation identity only; prompt decisions remain with the original Fragment callbacks. */
enum class NativeCryptoPrompt {
    ENABLED_ERROR,
    ENCRYPTION_DESCRIPTION,
    INLINE,
    SIGN_ONLY,
}

/**
 * Paint-only native decoration for the original autocomplete/alternate Android rows.
 * The background leaves suggestion selection with ListView and alternate actions with their children.
 */
class NativeRecipientDropdownRow private constructor(
    context: Context,
    attrs: AttributeSet?,
    private val chrome: RecipientChromePalette,
) : LinearLayout(context, attrs) {
    init { setWillNotDraw(false) }
    @JvmOverloads
    constructor(context: Context, attrs: AttributeSet? = null) : this(context, attrs, RecipientChromePalette(context))

    /** Each match has a distinct span range; the row owns a single live palette for all of them. */
    fun createHighlightSpan(): CharacterStyle = NativeRecipientHighlightSpan(chrome)

    override fun onFinishInflate() {
        super.onFinishInflate()
        bindChrome(force = true)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindChrome(force = true)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindChrome(force = true)
    }

    override fun onDraw(canvas: Canvas) {
        bindChrome()
        super.onDraw(canvas)
    }

    private fun bindChrome(force: Boolean = false) {
        val changed = chrome.refresh()
        if (!changed && !force) return
        val selected = chrome.surface(chrome.colors.surfaceContainerHighest, chrome.accent, 12)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_selected), selected)
            addState(intArrayOf(android.R.attr.state_pressed), selected)
        }
        for (index in 0 until childCount) recolor(getChildAt(index))
    }

    private fun recolor(view: View) {
        when (view) {
            is TextView -> {
                val secondary = view.id == R.id.text2 || view.id == R.id.alternate_header_label ||
                    view.id == R.id.alternate_address_label
                view.setTextColor(if (secondary) chrome.colors.onSurfaceVariant else chrome.colors.onSurface)
            }
            is ImageView -> when (view.id) {
                // Photos, contact badges and crypto availability/error states are not rebound here.
                R.id.alternate_remove, R.id.button_copy_email_address -> {
                    view.imageTintList = ColorStateList.valueOf(chrome.colors.onSurfaceVariant)
                    view.background = actionBackground()
                }
            }
            is ViewGroup -> {
                if (view.id == R.id.alternate_container_item) view.background = actionBackground()
                for (index in 0 until view.childCount) recolor(view.getChildAt(index))
            }
        }
    }

    private fun actionBackground() = RippleDrawable(ColorStateList.valueOf(chrome.colors.primary),
        chrome.surface(chrome.colors.surfaceContainerHigh, chrome.colors.outlineVariant, 12), null)
}
