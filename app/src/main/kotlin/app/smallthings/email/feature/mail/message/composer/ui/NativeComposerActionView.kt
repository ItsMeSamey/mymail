package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Rect
import android.text.InputType
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.android.R as DesignSystemR
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import app.smallthings.email.core.ui.theme.api.ReverbChoiceField
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.ui.compose.MailComposerForm
import app.smallthings.email.legacy.ui.compose.MailComposerForm.Slot
import app.smallthings.email.legacy.view.RecipientSelectView
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import kotlin.math.roundToInt
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.RaisedIconAction

/**
 * XML-facing action identity around an actual native button. Existing presenters keep installing
 * their View listener on this wrapper; the native button delivers that exact view and resource ID.
 */
class NativeComposerActionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private var caption: MaterialActionButton? = null
    private var icon: RaisedIconAction? = null
    private var ownerLifecycle: Lifecycle? = null
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP ||
            event == Lifecycle.Event.ON_DESTROY
        ) {
            cancelInput()
        }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        buildControl()
    }

    private fun activate() {
        if (isEnabled && isShown && hasWindowFocus()) performClick()
    }

    private fun cancelInput() {
        caption?.cancelInput()
        icon?.cancelInput()
    }

    private fun buildControl() {
        if (childCount != 0) return
        val view = if (id == R.id.quoted_text_show) {
            MaterialActionButton(context, MaterialActionButton.Role.NEUTRAL_TEXT, ::activate).also { caption = it }
        } else {
            val drawable = if (id == R.id.quoted_text_edit) DesignSystemR.drawable.ic_edit else DesignSystemR.drawable.ic_close
            RaisedIconAction(context, requireNotNull(ContextCompat.getDrawable(context, drawable)),
                contentDescription ?: "", androidx.appcompat.R.attr.isLightTheme).also { icon = it }
        }
        addView(view, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        bindAppearance()
    }

    private fun bindAppearance() {
        caption?.bind(context.getString(R.string.message_compose_show_quoted_text_action), isEnabled, context.nativeThemeIsDark())
        icon?.apply {
            contentDescription = this@NativeComposerActionView.contentDescription
            bindAction(this@NativeComposerActionView.isEnabled, ::activate)
        }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        bindAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        buildControl()
        bindAppearance()
        val next = findViewTreeLifecycleOwner()?.lifecycle
        if (next !== ownerLifecycle) {
            ownerLifecycle?.removeObserver(lifecycleObserver)
            ownerLifecycle = next
            next?.addObserver(lifecycleObserver)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) cancelInput()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) cancelInput()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE || !isShown) cancelInput()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    override fun onDetachedFromWindow() {
        // These controls hold no editor/model state; release input/animation owners on retirement.
        // A later reattachment creates only the button renderer, preserving this source action View.
        ownerLifecycle?.removeObserver(lifecycleObserver)
        ownerLifecycle = null
        caption?.close()
        caption = null
        icon?.cancelInput()
        icon?.bindAction(false) {}
        icon = null
        removeAllViews()
        super.onDetachedFromWindow()
    }
}

/** Native attachment surface around the existing source metadata, progress and image widgets. */
class NativeComposerAttachmentGroup @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private var group: MailFormGroup? = null

    override fun onFinishInflate() {
        super.onFinishInflate()
        if (group != null) return
        val rows = (0 until childCount).map(::getChildAt)
        val surface = MailFormGroup(context)
        removeAllViews()
        for (child in rows) surface.addView(child)
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        group = surface
        bindAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun bindAppearance() {
        val surface = group ?: return
        val dark = context.nativeThemeIsDark()
        val colors = context.nativeSemanticPalette(dark)
        surface.bindPalette(context.nativeReaderPalette(), dark)
        findViewById<TextView>(R.id.attachment_name).setTextColor(colors.onSurface)
        findViewById<TextView>(R.id.attachment_size).setTextColor(colors.onSurfaceVariant)
        findViewById<ImageView>(R.id.attachment_type).imageTintList = ColorStateList.valueOf(colors.onSurfaceVariant)
        findViewById<ImageView>(R.id.attachment_preview).setBackgroundColor(colors.surface)
        findViewById<NativeIndeterminateProgressView>(R.id.progressBar).setProgressColor(colors.primary)
    }
}

/**
 * Retained composer ScrollView: only app-owned underlay and plain-editor paint are rebound.
 * The page below mounts the controls before the Activity binds its draft and recipient presenters.
 */
class NativeComposerContentView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.scrollViewStyle,
) : ScrollView(context, attrs, defStyleAttr) {
    override fun onFinishInflate() {
        super.onFinishInflate()
        val page = getChildAt(0) as LinearLayout
        page.children.filterIsInstance<NativeComposerFieldGroup>().singleOrNull()?.let { mountPage(page, it) }
        bindPalette()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindPalette()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindPalette()
    }

    private fun bindPalette() {
        val dark = context.nativeThemeIsDark()
        val palette = context.nativeSemanticPalette(dark)
        background = context.nativePageBackground(dark)
        // Subject and recipients are already owned by NativeComposerFieldGroup.
        intArrayOf(R.id.message_content, R.id.upper_signature, R.id.quoted_text, R.id.lower_signature)
            .forEach { id -> findViewById<EditText>(id)?.bindNativeComposerPalette(palette) }
    }

    private fun mountPage(page: LinearLayout, headers: NativeComposerFieldGroup) {
        MailComposerForm.mount(MailComposerForm.Section.PAGE, page) { slot ->
            if (slot == Slot.HEADERS) headers else page.findViewById<View>(when (slot) {
                Slot.BODY -> R.id.message_content
                Slot.UPPER_SIGNATURE -> R.id.upper_signature
                Slot.UPPER_PREVIEW -> R.id.upper_signature_html_preview
                Slot.SHOW_QUOTE -> R.id.quoted_text_show
                Slot.QUOTE -> R.id.quoted_text_bar
                Slot.LOWER_SIGNATURE -> R.id.lower_signature
                Slot.LOWER_PREVIEW -> R.id.lower_signature_html_preview
                Slot.ATTACHMENTS -> R.id.attachments
                else -> error("Unexpected compose page control $slot")
            })
        }
    }
}

/**
 * Reverb chrome around existing composer controls.
 *
 * The recipient rows and Subject share one surface. Inflate it before presenters take ownership
 * of the editors, then bind palette changes to the same views.
 */
class NativeComposerFieldGroup @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private var recipientRows = emptyList<View>()
    private var fields: MailFormGroup? = null
    private lateinit var subjectField: MailFormEditor
    private val validationLabels = mutableListOf<MailParagraph>()

    override fun onFinishInflate() {
        super.onFinishInflate()
        if (fields != null) return
        val dark = context.nativeThemeIsDark()
        val label = context.getText(R.string.message_compose_subject_hint)
        val content = MailFormGroup(context).apply { showDividers = SHOW_DIVIDER_NONE }
        val errorInk = context.nativeSemanticPalette(dark).error
        recipientRows = (0 until childCount).map(::getChildAt)
        val subject = EditText(context).apply {
            id = R.id.subject
            hint = label
            minHeight = (48f * resources.displayMetrics.density).roundToInt()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            nextFocusForwardId = R.id.message_content
        }
        subjectField = MailFormEditor(context, label.toString(), subject,
            R.style.TextAppearance_Email_BodySmall, R.style.TextAppearance_Email_BodyMedium)
        val inputSize = LegacyMail.fontSizes.messageComposeInput.toFloat()
        if (inputSize > 0) subject.textSize = inputSize
        val rows = mapOf(
            Slot.REPLY_DIVIDER to R.id.reply_to_divider,
            Slot.REPLY_TO to R.id.reply_to_wrapper,
            Slot.TO to R.id.to_wrapper,
            Slot.CC to R.id.cc_wrapper,
            Slot.AFTER_CC to R.id.cc_divider,
            Slot.BCC to R.id.bcc_wrapper,
            Slot.AFTER_BCC to R.id.bcc_divider,
        ).mapValues { (_, id) -> findViewById<View>(id) }
        val errors = mapOf(
            Slot.REPLY_ERROR to R.id.reply_to, Slot.TO_ERROR to R.id.to,
            Slot.CC_ERROR to R.id.cc, Slot.BCC_ERROR to R.id.bcc,
        ).mapValues { (_, id) -> createValidationLabel(findViewById<RecipientSelectView>(id), errorInk) }
        val sender = recipientRows.filterIsInstance<NativeComposerFromLayout>().single()
        // The two unconditional separators have identical paint and no presenter-owned identity.
        val separators = recipientRows.filter { it.javaClass == View::class.java && it.id == View.NO_ID }.iterator()
        MailComposerForm.mount(MailComposerForm.Section.HEADER, content) { slot ->
            when (slot) {
                Slot.FROM -> sender
                Slot.TO_DIVIDER, Slot.AFTER_TO -> separators.next()
                Slot.SUBJECT -> subjectField
                else -> rows[slot] ?: errors.getValue(slot)
            }
        }
        check(childCount == 0) { "Unbound compose header control" }
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        fields = content
        bindPalette()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindPalette()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindPalette()
    }

    private fun createValidationLabel(editor: RecipientSelectView, errorInk: Int): MailParagraph {
        val label = MailParagraph(context, MailParagraphRole.BODY_SMALL, errorInk).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            isVisible = false
        }
        editor.setRecipientErrorListener { message, reveal ->
            label.setPlainText(message?.toString().orEmpty())
            label.isVisible = message != null && editor.isShown
            if (message != null && reveal) {
                val focusPending = !editor.hasFocus()
                // Visibility changes can leave both rows unmeasured until the next traversal.
                doOnPreDraw {
                    if (editor.isShown && label.isShown && editor.error == message) {
                        if (focusPending && !editor.hasFocus()) editor.requestFocus()
                        if (editor.hasFocus()) revealValidation(editor, label)
                    }
                }
                postInvalidateOnAnimation()
            }
        }
        validationLabels += label
        return label
    }

    private fun revealValidation(editor: View, label: View) {
        val editorBounds = Rect().also(editor::getDrawingRect)
        val labelBounds = Rect().also(label::getDrawingRect)
        offsetDescendantRectToMyCoords(editor, editorBounds)
        offsetDescendantRectToMyCoords(label, labelBounds)
        editorBounds.union(labelBounds)
        requestRectangleOnScreen(editorBounds, true)
    }

    private fun bindPalette() {
        val content = fields ?: return
        val dark = context.nativeThemeIsDark()
        // Plain retained TextViews change ink immediately, so their underlay must change atomically too.
        val reader = context.nativeReaderPalette()
        val colors = context.nativeSemanticPalette(dark)
        content.bindPalette(reader, dark)
        subjectField.bindPalette(reader, colors.error)
        recipientRows.forEach { bindTextAndDividers(it, colors, colors.outlineVariant) }
        val supportingPadding = (4f * resources.displayMetrics.density).roundToInt()
        validationLabels.forEach { label ->
            label.setPaddingRelative(0, 0, 0, supportingPadding)
            label.animateTextColor(colors.error)
        }
    }

    private fun bindTextAndDividers(view: View, colors: NativeSemanticPalette, divider: Int) {
        when {
            view is EditText -> view.bindNativeComposerPalette(colors)
            view is TextView -> {
                val content = view.id == R.id.identity
                view.setTextColor(if (content) colors.onSurface else colors.onSurfaceVariant)
                if (view is NativeXmlTextView) {
                    view.setExplicitHintTextColor(colors.onSurfaceVariant)
                } else {
                    view.setHintTextColor(colors.onSurfaceVariant)
                }
                // Do not replace text, token spans, cursor selection, focus or app listeners.
            }
            view.javaClass == View::class.java -> view.setBackgroundColor(divider)
            view is ViewGroup -> {
                for (index in 0 until view.childCount) bindTextAndDividers(view.getChildAt(index), colors, divider)
            }
        }
    }
}

/** Keeps the sender picker wide while retaining the separate Reply-To and crypto targets. */
class NativeComposerFromLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private lateinit var senderLane: View
    private lateinit var actions: View
    private lateinit var staticSender: View

    override fun onFinishInflate() {
        super.onFinishInflate()
        senderLane = getChildAt(0)
        actions = getChildAt(1)
        staticSender = senderLane.findViewById(R.id.identity)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val senderLayout = senderLane.layoutParams as LayoutParams
        val actionsLayout = actions.layoutParams as LayoutParams
        val hasPicker = staticSender.visibility == GONE
        val stacked = if (hasPicker && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            measureChildWithMargins(actions, widthMeasureSpec, 0, heightMeasureSpec, 0)
            val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val inlineSender = available - actions.measuredWidth - actionsLayout.leftMargin - actionsLayout.rightMargin
            inlineSender < (160f * resources.displayMetrics.density).roundToInt()
        } else {
            false
        }

        orientation = if (stacked) VERTICAL else HORIZONTAL
        senderLayout.width = if (stacked) LayoutParams.MATCH_PARENT else 0
        senderLayout.weight = if (stacked) 0f else 1f
        senderLayout.gravity = if (stacked) Gravity.START else Gravity.CENTER_VERTICAL
        actionsLayout.gravity = if (stacked) Gravity.END else Gravity.CENTER_VERTICAL
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** Adapts live account/identity choices to the library's explicit-activation dropdown. */
class NativeComposerIdentityDropdown(
    private val host: FrameLayout,
    private val staticLabel: TextView,
    private val staticValue: TextView,
    private val accounts: LegacyAccountManager,
    private val canSelect: BooleanSupplier,
    private val onChoice: BiConsumer<LegacyAccount, Identity>,
) : AutoCloseable {
    private data class Sender(val accountId: AccountId, val identity: Identity, val draftSnapshot: Boolean = false)

    private val group = ReverbDropdownOwner(host) { canSelect.asBoolean }
    private var field: ReverbChoiceField<Sender>? = null
    private var current: Sender? = null

    fun bind(account: LegacyAccount, identity: Identity, draftSnapshot: Boolean = false) =
        bind(Sender(account.id, identity, draftSnapshot))

    private fun bind(selected: Sender) {
        current = selected
        val available = accounts.findAll()
        val choices = if (available.none { it.id == selected.accountId }) emptyList() else buildSet<Sender> {
            for (source in available) for (identity in source.identities) {
                if (!identity.email.isNullOrBlank()) add(Sender(source.id, identity))
            }
        }.toList()
        val missingAddress = host.resources.getString(R.string.account_setup_auto_discovery_validation_error_email_address_required)
        // Display matches never replace a draft's signature or Reply-To.
        val selectedOption = if (!selected.draftSnapshot) selected else choices.singleOrNull {
            it.accountId == selected.accountId && it.identity.email == selected.identity.email &&
                it.identity.name.orEmpty() == selected.identity.name.orEmpty()
        } ?: selected
        val content = ReverbChoiceContent(
            staticLabel.text.toString(), selectedOption, choices,
            optionLabel = { sender -> sender.identity.senderAddressLabel.ifEmpty { missingAddress } },
        )
        group.bindTheme()
        val control = field?.also { it.bind(content) } ?: group.field(host.context, content, onSelected = ::choose)
            .also {
                field = it
                host.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT))
            }
        staticValue.text = selected.identity.senderAddressLabel.ifEmpty { missingAddress }
        val fallback = if (control.view.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        staticLabel.visibility = fallback
        staticValue.visibility = fallback
    }

    private fun choose(sender: Sender) {
        val selected = current ?: return
        if (!canSelect.asBoolean || sender == selected || sender.draftSnapshot) return
        val source = accounts.findById(selected.accountId)
        val target = if (source == null || selected.accountId == sender.accountId) source else accounts.findById(sender.accountId)
        val identity = target?.identities?.firstOrNull { it == sender.identity && !it.email.isNullOrBlank() }
        if (current !== selected || !canSelect.asBoolean) return
        if (target == null || identity == null) bind(selected) else onChoice.accept(target, identity)
    }

    fun dismiss(): Boolean {
        val wasExpanded = group.isExpanded
        group.dismiss()
        return wasExpanded
    }

    override fun close() {
        field?.close()
        field = null
        current = null
        group.close()
    }
}
