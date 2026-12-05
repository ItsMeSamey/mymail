package app.smallthings.email.legacy.ui.toolbar

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailActionMode
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import app.smallthings.email.legacy.ui.compose.NativeComposerToolbar
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import org.smallthingz.ui.NativeRichTextView
import app.smallthings.email.legacy.ui.compose.ComposerTopBarLayout
import kotlin.math.roundToInt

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
    fun registeredPopupParksFocusWithoutHighlightingItsRoot() {
        val menu = toolbar.menu
        menu.add(Menu.NONE, 903, Menu.NONE, "Synthetic focus option")
        val popup = NativeMailMenu(toolbar, menu)
        try {
            popup.show()
            assertTrue("The Native Mail popup must own a registered window", popup.isShowing)
            val root = ReflectionHelpers.getField<ViewGroup>(popup, "popup")
            assertTrue("The registered popup retains native touch focus parking", root.isFocusable && root.isFocusableInTouchMode)
            assertEquals(ViewGroup.FOCUS_AFTER_DESCENDANTS, root.descendantFocusability)
            assertFalse("A registered Native Mail popup must not paint its root focus highlight", root.defaultFocusHighlightEnabled)
        } finally {
            popup.close()
        }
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
    fun composerOverflowDispatchesTheExistingMenuItemAndOmitsDirectActions() {
        val menu = toolbar.menu
        menu.add(Menu.NONE, R.id.add_attachment, Menu.NONE, "Attach")
        menu.add(Menu.NONE, R.id.send, Menu.NONE, "Send")
        var selected: MenuItem? = null
        val save = menu.add(Menu.NONE, R.id.save, Menu.NONE, "Save draft").setOnMenuItemClickListener {
            selected = it
            true
        }
        toolbar.bindMenu(menu)
        layout(toolbar)

        assertTrue(toolbar.showOverflowMenu())
        val popup = visiblePopup(ReflectionHelpers.getField(toolbar, "popup"))
        assertEquals(listOf(save.title), popupLabels(popup).map { it.text }.toList())
        assertTrue((popupLabels(popup).single().parent as View).performClick())
        assertSame(save, selected)
        assertFalse(toolbar.isOverflowMenuShowing())
    }

    @Test
    fun attachmentMenuDispatchesTheFileActionFromTheFrameworkMenuModel() {
        toolbar.menu.add(Menu.NONE, R.id.add_attachment, Menu.NONE, "Attach")
        toolbar.bindMenu(toolbar.menu)
        layout(toolbar)
        val anchor = toolbar.findViewById<View>(R.id.add_attachment)
        val model = PopupMenu(activity, anchor)
        model.menuInflater.inflate(R.menu.message_attachment_option, model.menu)
        model.menu.findItem(R.id.open_camera).isVisible = false
        var selected: MenuItem? = null
        model.setOnMenuItemClickListener {
            selected = it
            true
        }

        NativeMailMenu(anchor, model.menu).use { menu ->
            menu.show()
            val popup = visiblePopup(menu)
            val attachFile = model.menu.findItem(R.id.attach_file)
            assertEquals(listOf(attachFile.title), popupLabels(popup).map { it.text }.toList())
            assertTrue((popupLabels(popup).single().parent as View).performClick())
            assertSame(attachFile, selected)
            assertFalse(menu.isShowing)
        }
    }

    private fun visiblePopup(menu: NativeMailMenu): View {
        val popup = ReflectionHelpers.getField<View>(menu, "popup")
        layout(popup)
        val viewRoot = checkNotNull(ReflectionHelpers.callInstanceMethod<Any>(popup, "getViewRootImpl"))
        Shadow.extract<ShadowViewRootImpl>(viewRoot).callWindowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        assertTrue(popup.hasWindowFocus())
        return popup
    }

    private fun popupLabels(view: View): Sequence<NativeRichTextView> = sequence {
        if (view is NativeRichTextView) yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(popupLabels(view.getChildAt(index)))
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

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowComposerKeepsTheTitleAndActionsReadableWithoutReplacingThem() {
        toolbar.title = "Compose"
        toolbar.navigationIcon = ColorDrawable(Color.WHITE)
        val menu = toolbar.menu
        menu.add(Menu.NONE, R.id.add_attachment, Menu.NONE, "Attach")
        menu.add(Menu.NONE, R.id.send, Menu.NONE, "Send")
        menu.add(Menu.NONE, 903, Menu.NONE, "More")
        toolbar.bindMenu(menu)
        val content = toolbar.getChildAt(0) as ComposerTopBarLayout
        val heading = content.titleView
        val title = (heading as LinearLayout).getChildAt(0) as android.widget.TextView
        val actions = content.actionView
        val attachment = toolbar.findViewById<View>(R.id.add_attachment)
        val send = toolbar.findViewById<View>(R.id.send)
        fun dp(value: Int) = (value * toolbar.resources.displayMetrics.density).roundToInt()

        layout(toolbar, dp(360))
        val regularHeight = toolbar.height
        assertTrue(heading.top < actions.bottom)

        layout(toolbar, dp(224))
        assertTrue(
            "The native title (preferred width=${android.text.Layout.getDesiredWidth(title.text, title.paint)}) needs a row below " +
                "the actions (width=${actions.width}, bottom=${actions.bottom}) at ${toolbar.width}px",
            heading.top >= actions.bottom,
        )
        val layout = requireNotNull(title.layout)
        assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
        assertTrue(toolbar.height > regularHeight && heading.bottom <= toolbar.height)
        assertTrue(heading.width >= dp(72))
        assertTrue(content.navigationView.right <= actions.left)
        assertTrue(attachment.width >= dp(48) && send.width >= dp(48))
        assertTrue(actions.width >= dp(3 * 48))
        assertSame(attachment, toolbar.findViewById<View>(R.id.add_attachment))
        assertSame(send, toolbar.findViewById<View>(R.id.send))

        layout(toolbar, dp(360))
        assertTrue(heading.top < actions.bottom)
        org.junit.Assert.assertEquals(regularHeight, toolbar.height)

        toolbar.title = "Forward a copy to everyone with an attachment"
        layout(toolbar, dp(320))
        assertTrue(heading.top >= actions.bottom)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun composerInlineTitleUsesLogicalStartAndKeepsActionLanes() {
        toolbar.title = "Compose"
        toolbar.navigationIcon = ColorDrawable(Color.WHITE)
        toolbar.menu.add(Menu.NONE, R.id.add_attachment, Menu.NONE, "Attach")
        toolbar.menu.add(Menu.NONE, R.id.send, Menu.NONE, "Send")
        toolbar.menu.add(Menu.NONE, 903, Menu.NONE, "More")
        toolbar.bindMenu(toolbar.menu)
        val content = toolbar.getChildAt(0) as ComposerTopBarLayout
        val ui = activity.reverbUiEnvironment()
        val gap = (ui.appearance.toolbars.centeredPaddingDp * ui.textDensity.density).roundToInt()
        val inset = (ui.appearance.toolbars.centeredTitleStartDp * ui.textDensity.density).roundToInt()
        val width = (600 * ui.textDensity.density).roundToInt()
        layout(toolbar, width)
        assertEquals(maxOf(inset, content.navigationView.right + gap), content.titleView.left)
        assertTrue(content.titleView.right <= content.actionView.left - gap)
        toolbar.layoutDirection = View.LAYOUT_DIRECTION_RTL
        layout(toolbar, width)
        assertEquals(content.navigationView.left - gap, content.titleView.right)
        assertTrue(content.titleView.left >= content.actionView.right + gap)
    }

    private fun layout(view: View, width: Int = 640) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }
}
