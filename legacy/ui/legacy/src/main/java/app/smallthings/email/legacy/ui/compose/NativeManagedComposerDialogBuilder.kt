package app.smallthings.email.legacy.ui.compose

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ListAdapter
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import java.lang.ref.WeakReference
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Only the four legacy Activity-managed composer prompts use this builder.
 * Their framework Dialog/window and cached callback/adapter snapshots remain authoritative.
 */
class NativeManagedComposerDialogBuilder(private val context: Context) {
    private var title = ""
    private var message: String? = null
    private var positive: ManagedAction? = null
    private var negative: ManagedAction? = null
    private var adapter: ListAdapter? = null
    private var selection: DialogInterface.OnClickListener? = null

    fun setTitle(resource: Int) = apply { title = context.getString(resource) }
    fun setMessage(resource: Int) = apply { message = context.getString(resource) }
    fun setPositiveButton(resource: Int, listener: DialogInterface.OnClickListener) = apply {
        positive = ManagedAction(context.getString(resource), DialogInterface.BUTTON_POSITIVE, listener)
    }
    fun setNegativeButton(resource: Int, listener: DialogInterface.OnClickListener) = apply {
        negative = ManagedAction(context.getString(resource), DialogInterface.BUTTON_NEGATIVE, listener)
    }
    fun setAdapter(value: ListAdapter, listener: DialogInterface.OnClickListener) = apply {
        adapter = value
        selection = listener
    }
    fun create(): Dialog = ManagedComposerDialog(context, title, message, listOfNotNull(negative, positive),
        adapter, selection)
}

private data class ManagedAction(
    val label: String,
    val which: Int,
    val listener: DialogInterface.OnClickListener,
)

/**
 * A reusable real Dialog, not a proxy for a second native window. In particular, dismiss never
 * closes the retained controls: Activity.showDialog may show this exact cached object again.
 */
private class ManagedComposerDialog(
    context: Context,
    private val heading: String,
    private val message: String?,
    private val actions: List<ManagedAction>,
    private val items: ListAdapter?,
    private val selection: DialogInterface.OnClickListener?,
) : Dialog(context) {
    private var ui = context.reverbUiEnvironment()
    private var retired = false
    private var actionRequested = false
    private val main = Handler(Looper.getMainLooper())
    private val activity = context.activity()
    private val lifecycle = (activity as? LifecycleOwner)?.lifecycle
    private var observer: LifecycleEventObserver? = null
    private val buttons = actions.map { action ->
        NativeMaterialButtonView(context,
            if (action.which == DialogInterface.BUTTON_POSITIVE) ui.appearance.buttons.filled
            else ui.appearance.buttons.neutralText, ui.textDensity, ui.fontResolver,
            onClick = { requestButton(action) },
        ).apply {
            id = if (action.which == DialogInterface.BUTTON_POSITIVE) android.R.id.button1 else android.R.id.button2
        }
    }
    private val titleView = paragraph(heading, ui.appearance.modals.floating.headlineRole)
    private val messageView = message?.let { paragraph(it, ui.appearance.modals.floating.summaryRole) }
    private val list = items?.let { adapter ->
        object : ListView(context) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                styleIdentityRows()
            }
        }.apply {
            id = android.R.id.list
            this.adapter = adapter
            divider = null
            setOnItemClickListener { _, _, position, _ ->
                if (!admitAction() || position !in 0 until adapter.count || !adapter.isEnabled(position)) {
                    return@setOnItemClickListener
                }
                actionRequested = true
                selection?.onClick(this@ManagedComposerDialog, position)
                dismiss()
            }
        }
    }
    private val body: View? = list ?: messageView?.let { text ->
        ScrollView(context).apply {
            id = android.R.id.message
            isFillViewport = false
            addView(text, ViewGroup.LayoutParams(-1, -2))
        }
    }
    private val footer = ManagedActions(context, buttons)
    private val content = ManagedContent(context, titleView, body, footer) { rebind() }
    private val surface = NativeGroupLayout(context, ui.appearance.modals.floating.cornerRadiusDp).apply {
        addRow(content, NativeGroupLayout.LayoutParams(-1, -2))
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setTitle(heading)
        setCanceledOnTouchOutside(true)
        setContentView(surface)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setGravity(Gravity.CENTER)
        activity?.let(::setOwnerActivity)
        val weakDialog = WeakReference(this)
        val cancellationObserver = object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                val dialog = weakDialog.get()
                if (dialog == null) {
                    source.lifecycle.removeObserver(this)
                } else when (event) {
                    Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> dialog.cancelInputs()
                    Lifecycle.Event.ON_DESTROY -> dialog.retire()
                    else -> Unit
                }
            }
        }
        observer = cancellationObserver
        lifecycle?.addObserver(cancellationObserver)
        rebind()
    }

    override fun onStart() {
        super.onStart()
        actionRequested = false
        rebind()
    }

    override fun onStop() {
        cancelInputs()
        super.onStop()
    }

    override fun hide() {
        cancelInputs()
        super.hide()
    }

    override fun dismiss() {
        cancelInputs()
        super.dismiss()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) cancelInputs()
    }

    private fun paragraph(text: String, role: NativeTypographyRole) = ParagraphView(
        context, ui.appearance.typography[role], ui.textDensity, ui.fontResolver, ui.colors.onSurface,
    ).apply {
        setText(text)
        isScreenReaderFocusable = true
    }

    private fun admitAction(): Boolean = !retired && !actionRequested && isShowing &&
        surface.isShown && window?.decorView?.hasWindowFocus() == true &&
        lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false

    private fun requestButton(action: ManagedAction) {
        if (!admitAction()) return
        actionRequested = true
        // AlertController dispatches the listener and then dismissal in separate main-loop messages.
        main.post { action.listener.onClick(this, action.which) }
        main.post { dismiss() }
    }

    private fun cancelInputs() {
        buttons.forEach(NativeMaterialButtonView::cancelInput)
        surface.cancelPendingInputEvents()
    }

    private fun retire() {
        if (retired) return
        retired = true
        cancelInputs()
        main.removeCallbacksAndMessages(null)
        buttons.forEach(NativeMaterialButtonView::close)
        observer?.let { lifecycle?.removeObserver(it) }
        observer = null
    }

    private fun rebind() {
        if (retired) return
        ui = context.reverbUiEnvironment()
        val floating = ui.appearance.modals.floating
        fun px(value: Float) = (value * ui.textDensity.density).roundToInt()
        surface.setPaletteImmediately(floating.surfaceColor(ui.colors), Color.TRANSPARENT)
        surface.elevation = px(floating.surfaceElevationDp).toFloat()
        content.setPadding(px(floating.horizontalPaddingDp), px(floating.topPaddingDp),
            px(floating.horizontalPaddingDp), px(floating.bottomPaddingDp))
        content.gap = px(floating.headingGapDp)
        titleView.setTypography(ui.appearance.typography[floating.headlineRole], ui.textDensity, ui.fontResolver)
        titleView.setTextColor(ui.colors.onSurface)
        messageView?.setTypography(ui.appearance.typography[floating.summaryRole], ui.textDensity, ui.fontResolver)
        messageView?.setTextColor(ui.colors.onSurfaceVariant)
        buttons.forEachIndexed { index, button ->
            button.bindTypography(ui.textDensity, ui.fontResolver)
            button.bind(actions[index].label, true, ui.colors.buttonPalette)
        }
        list?.setSelector(ControlStyle(context, ui.colors.pageControls).background())
        styleIdentityRows()
        val available = (activity?.window?.decorView?.width ?: 0).takeIf { it > 0 }
            ?: context.resources.displayMetrics.widthPixels
        val width = min(px(ui.appearance.modals.sheet.maxWidthDp),
            (available - 2 * px(floating.horizontalPaddingDp)).coerceAtLeast(1))
        window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        activity?.window?.attributes?.flags?.let { flags ->
            window?.setFlags(flags and WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        content.requestLayout()
    }

    private fun bindIdentityText(view: TextView, role: NativeTypographyRole, color: Int) {
        val style = ui.appearance.typography[role]
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.fontSize.value)
        val weight = style.fontWeight?.weight ?: 400
        view.typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(view.typeface, weight, false)
            else Typeface.create(view.typeface, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
        view.letterSpacing = if (style.letterSpacing.isSp) style.letterSpacing.value / style.fontSize.value else 0f
        TextViewCompat.setLineHeight(view, TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, style.lineHeight.value, context.resources.displayMetrics,
        ).roundToInt())
        view.setTextColor(color)
    }

    private fun styleIdentityRows() {
        val retainedList = list ?: return
        for (index in 0 until retainedList.childCount) {
            val row = retainedList.getChildAt(index)
            val header = !items!!.isEnabled(retainedList.firstVisiblePosition + index)
            row.findViewById<TextView>(R.id.name)?.let {
                bindIdentityText(it, if (header) NativeTypographyRole.TITLE_SMALL else NativeTypographyRole.BODY_LARGE,
                    ui.colors.onSurface)
            }
            row.findViewById<TextView>(R.id.description)?.let {
                bindIdentityText(it, NativeTypographyRole.BODY_MEDIUM, ui.colors.onSurfaceVariant)
            }
            // Header chips retain the real account color; only their surrounding surface changes.
            if (header) {
                row.setBackgroundColor(ui.colors.surfaceContainerHigh)
            }
        }
    }

}

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.takeIf { it !== this }?.activity()
    else -> null
}

private class ManagedActions(context: Context, private val buttons: List<NativeMaterialButtonView>) :
    LinearLayout(context) {
    init {
        gravity = Gravity.END
        buttons.forEach { addView(NativeButtonTouchTarget(it), LayoutParams(-2, -2)) }
        visibility = if (buttons.isEmpty()) View.GONE else View.VISIBLE
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val needed = buttons.sumOf {
            max(it.preferredWidth(false), (it.minimumTouchTargetDp * resources.displayMetrics.density).roundToInt())
        }
        orientation = if (needed <= MeasureSpec.getSize(widthMeasureSpec)) HORIZONTAL else VERTICAL
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** Measure fixed heading/actions first, then give the scrollable body the remaining window height. */
private class ManagedContent(
    context: Context,
    private val title: View,
    private val body: View?,
    private val footer: View,
    private val onEnvironmentChanged: () -> Unit,
) : ViewGroup(context) {
    var gap: Int = 0
    init {
        addView(title)
        body?.let(::addView)
        addView(footer)
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onEnvironmentChanged()
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val innerWidth = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val widthSpec = MeasureSpec.makeMeasureSpec(innerWidth, MeasureSpec.EXACTLY)
        val heightLimit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED)
            resources.displayMetrics.heightPixels else MeasureSpec.getSize(heightMeasureSpec)
        val limit = (heightLimit - paddingTop - paddingBottom).coerceAtLeast(0)
        title.measure(widthSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        footer.measure(widthSpec, MeasureSpec.makeMeasureSpec((limit - title.measuredHeight).coerceAtLeast(0), MeasureSpec.AT_MOST))
        val footerHeight = if (footer.visibility == GONE) 0 else footer.measuredHeight
        val gaps = (if (body != null) gap else 0) + (if (footer.visibility != GONE) gap else 0)
        body?.measure(widthSpec, MeasureSpec.makeMeasureSpec(
            (limit - title.measuredHeight - footerHeight - gaps).coerceAtLeast(0), MeasureSpec.AT_MOST))
        val height = paddingTop + title.measuredHeight + (body?.measuredHeight ?: 0) + footerHeight + gaps + paddingBottom
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var top = paddingTop
        fun place(view: View) {
            view.layout(paddingLeft, top, width - paddingRight, top + view.measuredHeight)
            top += view.measuredHeight
        }
        place(title)
        body?.let { top += gap; place(it) }
        if (footer.visibility != GONE) { top += gap; place(footer) }
    }
}
