package app.smallthings.email.legacy.ui.messagedetails

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import app.smallthings.email.core.ui.theme.api.reverbActionSheet
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import android.widget.TextView
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.NativeActionDescriptionView
import kotlin.math.roundToInt

/** One native modal around the retained details list and its authoritative app models. */
internal class MessageDetailsSheet(anchor: View, onDismiss: () -> Unit) : AutoCloseable {
    private var closed = false
    private var dismissRequested = false
    private var ownedDialog: NativeActionSheet? = null
    private val initial = anchor.context.reverbUiEnvironment()
    private val closeDescription = NativeActionDescriptionView(
        anchor.context, anchor.context.getString(android.R.string.cancel),
    )
    private val closeImage = ImageView(anchor.context).apply { setImageResource(Icons.Outlined.Close) }
    private val closeGlyph = FrameLayout(anchor.context).apply {
        addView(closeImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(closeDescription, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    val dialog = reverbActionSheet(
        anchor,
        initial.appearance.actionSheetStyle(initial.textDensity, initial.fontResolver, initial.colors),
        anchor.context.getString(R.string.message_details_toolbar_title),
        {
            if (!closed && !dismissRequested && ownedDialog?.isShowing == true) {
                dismissRequested = true
                onDismiss()
            }
        },
        NativeActionSheetIcon(
            closeGlyph,
            { cursor, node -> closeDescription.bindAccessibility(cursor) { node(closeGlyph) } },
            { tint -> closeImage.imageTintList = ColorStateList.valueOf(tint) },
        ),
    ).also { ownedDialog = it }

    val content: View = LayoutInflater.from(dialog.context).inflate(R.layout.message_bottom_sheet, null, false)
    val recyclerView: RecyclerView = content.findViewById(R.id.message_details_list)
    private val group = initial.appearance.groupSurfaces.settingsGroup.create(dialog.context).apply {
        addRow(content, NativeGroupLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private val body = DetailsInteropFrame(dialog.context).apply {
        addView(group, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private val footer = DetailsInteropFrame(dialog.context)
    private var rowControls = ControlStyle(dialog.context, initial.colors.pageControls)
    private val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    private val footerInput = NativeAndroidInteropNode(footer, footer.nativeInteropRequests)
    private val childListener = object : RecyclerView.OnChildAttachStateChangeListener {
        override fun onChildViewAttachedToWindow(view: View) = bindRow(view)
        override fun onChildViewDetachedFromWindow(view: View) = Unit
    }

    init {
        val nativeContent = dialog.contentContext
        dialog.setContent(
            body, footer,
            listOf(
                nativeContent.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
                nativeContent.hit(footer, listOf(footerInput), minimumTouchTarget = Size.Zero),
            ),
            // The retained RecyclerView owns scrolling and recycling. No nested native viewport.
            scrollable = false,
        )
        val flags = anchor.context.findActivity()?.window?.attributes?.flags ?: 0
        if (flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        recyclerView.addOnChildAttachStateChangeListener(childListener)
        body.onConfiguration = ::rebindEnvironment
        rebindEnvironment()
    }

    fun rebindEnvironment() {
        if (closed) return
        val ui = dialog.context.reverbUiEnvironment()
        dialog.updateStyle(ui.appearance.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        rowControls = ControlStyle(dialog.context, ui.colors.pageControls)
        val recipe = ui.appearance.groupSurfaces.settingsGroup
        // Android labels publish ink immediately, so the native surface changes in that same frame.
        recipe.bindImmediately(group, ui.colors)
        content.findViewById<NativeIndeterminateProgressView>(R.id.message_details_progress).setProgressColor(ui.colors.primary)
        bindRow(content.findViewById(R.id.message_details_error), ui)
        for (index in 0 until recyclerView.childCount) bindRow(recyclerView.getChildAt(index), ui)
    }

    private fun bindRow(view: View, ui: ReverbUiEnvironment = dialog.context.reverbUiEnvironment()) {
        if (closed) return
        when (view) {
            is TextView -> {
                val role = when (view.id) {
                    R.id.name -> NativeTypographyRole.BODY_LARGE
                    R.id.title, R.id.extra -> NativeTypographyRole.LABEL_MEDIUM
                    R.id.date, R.id.crypto_status_description -> NativeTypographyRole.BODY_SMALL
                    else -> NativeTypographyRole.BODY_MEDIUM
                }
                val style = ui.appearance.typography[role]
                view.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.fontSize.value)
                val weight = style.fontWeight?.weight ?: 400
                view.typeface = if (Build.VERSION.SDK_INT >= 28) {
                    Typeface.create(view.typeface, weight, false)
                } else {
                    Typeface.create(view.typeface, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
                }
                view.letterSpacing = if (style.letterSpacing.isSp) {
                    style.letterSpacing.value / style.fontSize.value
                } else {
                    0f
                }
                TextViewCompat.setLineHeight(view, TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP, style.lineHeight.value, view.resources.displayMetrics,
                ).roundToInt())
                val muted = view.id in listOf(R.id.email, R.id.date, R.id.extra, R.id.crypto_status_description)
                view.setTextColor(if (muted) ui.colors.muted else ui.colors.ink)
            }
            is ImageView -> {
                when (view.id) {
                    R.id.menu_add_contact, R.id.menu_overflow -> {
                        view.imageTintList = ColorStateList.valueOf(ui.colors.ink)
                        val start = view.paddingStart
                        val top = view.paddingTop
                        val end = view.paddingEnd
                        val bottom = view.paddingBottom
                        view.background = rowControls.background()
                        view.setPaddingRelative(start, top, end, bottom)
                    }
                    R.id.folder_icon -> view.imageTintList = ColorStateList.valueOf(ui.colors.ink)
                }
                // Contact pictures and crypto status tints retain their semantic owners.
            }
            is ViewGroup -> for (index in 0 until view.childCount) bindRow(view.getChildAt(index), ui)
            else -> if (view.javaClass == View::class.java) {
                val retained = view.background as? NoiseDrawable
                if (retained == null) {
                    view.background = NativeForeground.foregroundBackground(ui.colors.pageControls, ui.colors.border)
                } else {
                    NativeForeground.bindForegroundBackground(retained, ui.colors.pageControls, ui.colors.border)
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        body.onConfiguration = {}
        recyclerView.removeOnChildAttachStateChangeListener(childListener)
        recyclerView.adapter = null
        try { bodyInput.close() } finally { footerInput.close() }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.takeUnless { it === this }?.findActivity()
    else -> null
}

private class DetailsInteropFrame(context: Context) : FrameLayout(context), NativeAndroidInteropHost {
    override val nativeInteropRequests = NativeAndroidInteropRequests()
    var onConfiguration: () -> Unit = {}
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        nativeInteropRequests.request(disallowIntercept)
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onConfiguration()
    }
}
