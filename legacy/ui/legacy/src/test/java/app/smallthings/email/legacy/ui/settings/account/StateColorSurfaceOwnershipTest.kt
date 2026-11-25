package app.smallthings.email.legacy.ui.settings.account

import android.app.Application
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import smallthingz.ui.controls.StateColorSurface

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StateColorSurfaceOwnershipTest {
    @Test
    fun nullTintInstallationKeepsTheLiveMaskAndRadiusWithEachView() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val color = ColorStateList.valueOf(Color.BLUE)
        fun RippleDrawable.mask() = findDrawableByLayerId(android.R.id.mask) as GradientDrawable

        // This SDK must exercise View's real tint-installation mutation for the test to be meaningful.
        val frameworkView = View(context)
        val frameworkMask = GradientDrawable()
        val frameworkRipple = RippleDrawable(color, null, frameworkMask)
        frameworkView.backgroundTintList = null
        frameworkView.background = frameworkRipple
        try {
            assertNotSame(frameworkMask, frameworkRipple.mask())
        } finally {
            frameworkView.background = null
        }

        fun surface(view: View) = StateColorSurface(
            view, color, color, color, color, radiusPx = 4f, strokePx = 1f,
            animateState = false, publishInk = { _, _, _ -> },
        )
        val firstView = View(context)
        val secondView = View(context)
        val first = surface(firstView)
        val second = surface(secondView)
        try {
            val firstMask = first.background.mask()
            val secondMask = second.background.mask()
            assertNotSame(firstMask, secondMask)

            firstView.backgroundTintList = null
            secondView.backgroundTintList = null
            firstView.background = first.background
            secondView.background = second.background
            val firstInstalled = firstView.background as RippleDrawable
            val secondInstalled = secondView.background as RippleDrawable
            assertSame(firstMask, firstInstalled.mask())
            assertSame(secondMask, secondInstalled.mask())

            first.bind(color, color, color, color, radiusPx = 13f, strokePx = 1f)
            assertEquals(13f, firstInstalled.mask().cornerRadius, 0f)
            assertEquals(4f, secondInstalled.mask().cornerRadius, 0f)
        } finally {
            firstView.background = null
            secondView.background = null
            first.close()
            second.close()
        }
    }
}
