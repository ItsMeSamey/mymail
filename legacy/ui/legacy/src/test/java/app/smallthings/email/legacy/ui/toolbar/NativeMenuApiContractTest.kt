package app.smallthings.email.legacy.ui.toolbar

import android.annotation.SuppressLint
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailActionMode
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import app.smallthings.email.legacy.ui.compose.NativeComposerMenu
import app.smallthings.email.legacy.ui.compose.NativeComposerToolbar
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeMenuApiContractTest {
    @get:org.junit.Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private var previousChoreographerState: Pair<Boolean, Duration>? = null
    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var activity: AppCompatActivity
    private lateinit var toolbar: NativeComposerToolbar

    @Before
    fun setUp() {
        // Own virtual frames before native controls schedule their recurring work.
        previousChoreographerState = ShadowChoreographer.isPaused() to ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        activity = controller.get()
        activity.setTheme(androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar)
        // Bootstrap the empty window, then keep native frame time under test control.
        try {
            ShadowChoreographer.setPaused(false)
            controller.setup().visible().windowFocusChanged(true)
        } finally {
            ShadowChoreographer.setPaused(true)
        }
        toolbar = NativeComposerToolbar(activity)
        activity.setContentView(toolbar)
        activity.setSupportActionBar(toolbar)
        layout(toolbar)
        assertTrue("Toolbar must be attached", toolbar.isAttachedToWindow)
        assertTrue("Toolbar ancestors must be shown", toolbar.isShown)
        org.junit.Assert.assertEquals("Toolbar window must be visible", View.VISIBLE, toolbar.windowVisibility)
        assertTrue("Toolbar window must have focus", toolbar.hasWindowFocus())
    }

    @After
    fun tearDown() {
        try {
            if (::toolbar.isInitialized) toolbar.close()
        } finally {
            try {
                if (::controller.isInitialized) controller.pause().stop().destroy()
            } finally {
                previousChoreographerState?.let { (paused, frameDelay) ->
                    try { ShadowChoreographer.setFrameDelay(frameDelay) }
                    finally { ShadowChoreographer.setPaused(paused) }
                }
            }
        }
    }

    // Exercise the intentional AppCompat bridge, with an actual attached native popup.
    @SuppressLint("RestrictedApi")
    @Test
    fun nativeOverflowIsPendingOnlyWhileActuallyShowing() {
        val menu = toolbar.menu
        menu.add(Menu.NONE, 901, Menu.NONE, "Synthetic option")
        toolbar.bindMenu(menu)
        layout(toolbar)
        assertTrue(toolbar.canShowOverflowMenu())
        assertFalse(toolbar.isOverflowMenuShowPending())
        assertTrue(toolbar.showOverflowMenu())
        assertTrue(toolbar.isOverflowMenuShowing())
        assertTrue(toolbar.isOverflowMenuShowPending())
        assertTrue(toolbar.hideOverflowMenu())
        assertFalse(toolbar.isOverflowMenuShowing())
        assertFalse(toolbar.isOverflowMenuShowPending())
    }

    @SuppressLint("RestrictedApi")
    @Test
    fun nativeOverflowDoesNotInventPendingWorkForEmptyOrClosedMenu() {
        toolbar.bindMenu(toolbar.menu)
        layout(toolbar)
        assertFalse(toolbar.canShowOverflowMenu())
        assertFalse(toolbar.showOverflowMenu())
        assertFalse(toolbar.isOverflowMenuShowPending())
        toolbar.close()
        assertFalse(toolbar.canShowOverflowMenu())
        assertFalse(toolbar.isOverflowMenuShowPending())
    }

    @Test
    fun registeredPopupRetiresOnCloseOrAnchorDetachAndRejectsDetachedShow() {
        val menu = toolbar.menu
        menu.add(Menu.NONE, 902, Menu.NONE, "Synthetic lifecycle option")
        val closedPopup = NativeMailMenu(toolbar, menu)
        val detachedPopup = NativeMailMenu(toolbar, menu)
        val rejectedPopup = NativeMailMenu(toolbar, menu)
        try {
            closedPopup.show()
            assertTrue(closedPopup.isShowing)
            closedPopup.close()
            closedPopup.close()
            assertFalse(closedPopup.isShowing)
            closedPopup.show()
            assertFalse(closedPopup.isShowing)

            detachedPopup.show()
            assertTrue(detachedPopup.isShowing)
            activity.setContentView(FrameLayout(activity))
            assertFalse(toolbar.isAttachedToWindow)
            assertFalse(detachedPopup.isShowing)

            rejectedPopup.show()
            assertFalse(rejectedPopup.isShowing)
        } finally {
            closedPopup.close()
            detachedPopup.close()
            rejectedPopup.close()
        }
    }

    @Test
    fun composerPopupRetiresOnCloseOrAnchorDetachAndRejectsDetachedShow() {
        val menu = toolbar.menu
        menu.add(Menu.NONE, 902, Menu.NONE, "Synthetic lifecycle option")
        val closedPopup = NativeComposerMenu(toolbar, menu)
        val detachedPopup = NativeComposerMenu(toolbar, menu)
        val rejectedPopup = NativeComposerMenu(toolbar, menu)
        try {
            closedPopup.show()
            assertTrue(closedPopup.isShowing)
            closedPopup.close()
            closedPopup.close()
            assertFalse(closedPopup.isShowing)
            closedPopup.show()
            assertFalse(closedPopup.isShowing)

            detachedPopup.show()
            assertTrue(detachedPopup.isShowing)
            activity.setContentView(FrameLayout(activity))
            assertFalse(toolbar.isAttachedToWindow)
            assertFalse(detachedPopup.isShowing)

            rejectedPopup.show()
            assertFalse(rejectedPopup.isShowing)
        } finally {
            closedPopup.close()
            detachedPopup.close()
            rejectedPopup.close()
        }
    }

    @Test
    fun publicActionModeInflaterPreservesAppNamespaceActionViewClass() {
        toolbar.close()
        val normal = NativeMailToolbar(activity)
        val container = FrameLayout(activity).apply {
            addView(normal, FrameLayout.LayoutParams(-1, -2))
        }
        activity.setContentView(container)
        activity.setSupportActionBar(normal)
        layout(container)
        val callback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                mode.menuInflater.inflate(R.menu.message_list_option_menu, menu)
                return true
            }
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = true
            override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false
            override fun onDestroyActionMode(mode: ActionMode) = Unit
        }
        val mode = NativeMailActionMode.Controller(activity) { normal }.start(callback)!!
        try {
            // This view is specified with app:actionViewClass; framework-only inflation loses it.
            assertTrue(mode.menu.findItem(R.id.search).actionView is NativeSearchView)
        } finally {
            mode.finish()
            normal.close()
        }
    }

    private fun layout(view: View) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }
}
