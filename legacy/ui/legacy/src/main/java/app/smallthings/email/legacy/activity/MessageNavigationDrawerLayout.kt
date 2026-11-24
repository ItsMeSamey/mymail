package app.smallthings.email.legacy.activity

import android.content.Context
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import app.smallthings.email.feature.navigation.drawer.api.R

/** Measures the drawer against its host, including split and resizable windows. */
class MessageNavigationDrawerLayout(context: Context, attrs: AttributeSet?) : DrawerLayout(context, attrs) {
    private val panel: View by lazy { findViewById(R.id.navigation_drawer_content) }
    private val preferredWidth by lazy { panel.layoutParams.width }
    private var cutout = Insets.NONE

    init {
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val next = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            if (cutout != next) {
                cutout = next
                requestLayout()
            }
            ViewCompat.dispatchApplyWindowInsets(panel, insets)
            insets
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val startInset = if (rtl) cutout.right else cutout.left
        val available = MeasureSpec.getSize(widthMeasureSpec)
        // DrawerLayout passes a fixed child width through even when its own window is smaller.
        panel.layoutParams.width = minOf(preferredWidth + startInset, available)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
