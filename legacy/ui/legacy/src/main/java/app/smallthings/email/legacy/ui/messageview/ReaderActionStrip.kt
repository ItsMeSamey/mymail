package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import app.smallthings.email.compat.core.ui.legacy.designsystem.R as DesignSystemR
import app.smallthings.email.core.ui.nativeui.NativeXmlButton
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import org.xmlpull.v1.XmlPullParser
import smallthingz.ui.components.NativeMergedActionChild
import smallthingz.ui.components.NativeMergedActionLayout

/** Each binding owns its buttons; retiring the strip also retires outstanding input and accessibility actions. */
internal class ReaderActionStrip(
    private val context: Context,
    val owner: MessageContainerView?,
    val blocked: Boolean,
    val canReply: Boolean,
    activate: (Int) -> Unit,
) {
    private val ui = context.reverbUiEnvironment()

    private fun action(attrs: AttributeSet, label: Int, viewId: Int): NativeXmlButton =
        NativeXmlButton(context, attrs, ui).apply {
            id = viewId
            setText(label)
            this.label.setTextLayout(maxLines = Int.MAX_VALUE)
        }

    val reply: NativeXmlButton
    val forward: NativeXmlButton
    val images: NativeXmlButton

    init {
        // These three actions share an XML recipe and window, but own independent input and paint.
        context.resources.getLayout(R.layout.reader_footer_action).use { attrs ->
            while (attrs.next() != XmlPullParser.START_TAG) {
                check(attrs.eventType != XmlPullParser.END_DOCUMENT)
            }
            reply = action(attrs, R.string.reply_action, R.id.reader_footer_reply)
            forward = action(attrs, R.string.forward_action, R.id.reader_footer_forward)
            images = action(attrs, R.string.message_view_show_remote_images_action, R.id.reader_footer_images)
        }
        images.setLeadingIcon(ContextCompat.getDrawable(context, DesignSystemR.drawable.ic_image)?.mutate())
    }
    private val alternatives = object : FrameLayout(context), NativeMergedActionChild {
        override val actionMinimumWidthPx get() = maxOf(forward.actionMinimumWidthPx, images.actionMinimumWidthPx)
        override fun joinActionSurface() {
            forward.joinActionSurface()
            images.joinActionSurface()
        }
    }.apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(forward, FrameLayout.LayoutParams(-1, -1))
        addView(images, FrameLayout.LayoutParams(-1, -1))
    }
    val group = NativeMergedActionLayout(context, listOf(reply, alternatives),
        ui.colors, 14f, true)

    init {
        for (action in listOf(reply, forward, images)) {
            val visible = action === reply || action === (if (blocked) images else forward)
            val enabled = visible && owner != null && (action !== reply || canReply)
            if (enabled) action.setOnClickListener { activate(action.id) }
            action.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            action.isEnabled = enabled
            action.isClickable = enabled
            action.isFocusable = enabled
            action.importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    fun retire() {
        for (action in listOf(reply, forward, images)) {
            action.cancelInput()
            action.setOnClickListener(null)
            action.isEnabled = false
            action.isClickable = false
            action.isFocusable = false
            action.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        (group.parent as? ViewGroup)?.removeView(group)
    }
}
