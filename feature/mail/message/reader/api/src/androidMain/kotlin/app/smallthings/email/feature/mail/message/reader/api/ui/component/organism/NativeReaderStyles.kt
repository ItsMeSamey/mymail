package app.smallthings.email.feature.mail.message.reader.api.ui.component.organism

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import app.smallthings.email.core.ui.theme.api.reverbActionSheet
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mail.message.reader.api.R
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.view.NativeActionDescriptionView

fun readerControlPalette(context: Context): ControlPalette = context.reverbUiEnvironment().colors.settingsControls

fun Dialog.acceptsReaderSheetAction(): Boolean = this is NativeActionSheet && isShowing && acceptsContentActions

/** One native library window owns sheet input, scrolling, motion and lifetime. */
fun showReaderSheet(
    anchor: View,
    content: View,
    onDismiss: () -> Unit,
    title: String = "",
    actions: View? = null,
    onPaletteChange: (ReverbUiEnvironment) -> Unit = {},
    onDispose: () -> Unit = {},
): Dialog {
    val context = anchor.context
    val initial = context.reverbUiEnvironment()
    val closeDescription = NativeActionDescriptionView(context, context.getString(android.R.string.cancel))
    val closeImage = ImageView(context).apply { setImageResource(R.drawable.reader_sheet_close) }
    val closeGlyph = FrameLayout(context).apply {
        addView(closeImage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(closeDescription, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    lateinit var sheet: NativeActionSheet
    sheet = reverbActionSheet(
        anchor,
        initial.appearance.modals.actionSheetStyle(initial.textDensity, initial.fontResolver, initial.colors),
        title.ifBlank { context.getString(R.string.reader_actions_title) },
        { sheet.dismiss() },
        NativeActionSheetIcon(
            closeGlyph,
            { cursor, node -> closeDescription.bindAccessibility(cursor) { node(closeGlyph) } },
            { tint -> closeImage.imageTintList = ColorStateList.valueOf(tint) },
        ),
    )
    val body = ReaderInteropFrame(sheet.context).apply {
        addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    val footer = ReaderInteropFrame(sheet.context).apply {
        actions?.let { addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
    }
    val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    val footerInput = NativeAndroidInteropNode(footer, footer.nativeInteropRequests)
    val nativeContent = sheet.contentContext
    sheet.setContent(
        body,
        footer,
        listOf(
            nativeContent.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
            nativeContent.hit(footer, listOf(footerInput), minimumTouchTarget = Size.Zero),
        ),
        scrollable = true,
    )
    fun bindCurrentPalette() {
        val current = sheet.context.reverbUiEnvironment()
        sheet.updateStyle(current.appearance.modals.actionSheetStyle(current.textDensity, current.fontResolver, current.colors))
        onPaletteChange(current)
    }
    body.onConfiguration = ::bindCurrentPalette
    val hostFlags = context.readerActivity()?.window?.attributes?.flags ?: 0
    if (hostFlags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
        sheet.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    var disposed = false
    sheet.setOnDismissListener {
        if (!disposed) {
            disposed = true
            body.onConfiguration = {}
            try {
                bodyInput.close()
            } finally {
                try {
                    footerInput.close()
                } finally {
                    try { onDispose() } finally { onDismiss() }
                }
            }
        }
    }
    bindCurrentPalette()
    sheet.show()
    return sheet
}

private tailrec fun Context.readerActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.takeUnless { it === this }?.readerActivity()
    else -> null
}

private class ReaderInteropFrame(context: Context) : FrameLayout(context), NativeAndroidInteropHost {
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
