package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import app.smallthings.email.compat.core.ui.legacy.designsystem.R as DesignSystemR
import app.smallthings.email.core.ui.nativeui.NativeXmlButton
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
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
    private fun action(label: Int): NativeXmlButton {
        val button = LayoutInflater.from(context).inflate(R.layout.reader_footer_action, null) as NativeXmlButton
        button.setText(label)
        button.label.setTextLayout(maxLines = Int.MAX_VALUE)
        return button
    }

    val reply = action(R.string.reply_action).apply { id = R.id.reader_footer_reply }
    val forward = action(R.string.forward_action).apply { id = R.id.reader_footer_forward }
    val images = action(R.string.message_view_show_remote_images_action).apply {
        id = R.id.reader_footer_images
        setLeadingIcon(ContextCompat.getDrawable(context, DesignSystemR.drawable.ic_image)?.mutate())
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
        context.reverbUiEnvironment().colors, 14f, true)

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
