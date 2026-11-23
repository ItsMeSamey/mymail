package app.smallthings.email.legacy.ui.navigation

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.graphics.drawable.DrawerArrowDrawable
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.FloatingWindow
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import app.smallthings.email.legacy.ui.R

/**
 * Binds the existing native toolbar's ActionBar host to a controller whose destinations always show Up.
 * These owners have no drawer or top-level destinations; navigation and back-stack ownership stay in NavController.
 */
internal fun AppCompatActivity.bindNativeActionBarToNavigation(controller: NavController) {
    NativeActionBarNavigationBinding(this, controller)
}

internal class NativeActionBarNavigationBinding(
    private val activity: AppCompatActivity,
    private val controller: NavController,
) : NavController.OnDestinationChangedListener, DefaultLifecycleObserver {
    private val lifecycle = activity.lifecycle
    private val delegate = checkNotNull(activity.drawerToggleDelegate)
    private val themedContext = delegate.actionBarThemedContext
    private var upArrow: DrawerArrowDrawable? = null
    private var closed = false

    init {
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) {
            closed = true
        } else {
            lifecycle.addObserver(this)
            if (!closed) controller.addOnDestinationChangedListener(this)
        }
    }

    // Keep the pinned navigation-common formatter: resource arguments, null labels, and missing-key errors
    // must have the same behavior as the retired NavigationUI listener.
    override fun onDestinationChanged(controller: NavController, destination: NavDestination, arguments: Bundle?) {
        if (closed || destination is FloatingWindow) return

        val actionBar = checkNotNull(activity.supportActionBar)
        destination.fillInLabel(themedContext, arguments)?.let { actionBar.title = it }

        val arrow = upArrow ?: DrawerArrowDrawable(themedContext).apply {
            // Both callers always show Up, so no hamburger-to-arrow morph is possible.
            progress = 1f
            upArrow = this
        }
        actionBar.setDisplayHomeAsUpEnabled(true)
        delegate.setActionBarUpIndicator(arrow, R.string.native_navigation_up_description)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        close()
    }

    fun close() {
        if (closed) return
        closed = true
        controller.removeOnDestinationChangedListener(this)
        lifecycle.removeObserver(this)
    }
}
