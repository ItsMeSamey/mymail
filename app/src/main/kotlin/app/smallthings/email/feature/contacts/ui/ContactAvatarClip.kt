package app.smallthings.email.legacy.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Path
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout

/** Square avatar host. Android clips attached GPU layers and the reusable path clips software captures. */
internal open class ContactAvatarClip(context: Context) : FrameLayout(context) {
    private val circle = Path()

    init {
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        circle.rewind()
        circle.addOval(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        invalidateOutline()
    }

    override fun draw(canvas: Canvas) {
        if (canvas.isHardwareAccelerated && isAttachedToWindow) {
            super.draw(canvas)
            return
        }
        val saved = canvas.save()
        try {
            canvas.clipPath(circle)
            super.draw(canvas)
        } finally {
            canvas.restoreToCount(saved)
        }
    }
}
