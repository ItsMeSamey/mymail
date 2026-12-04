package app.smallthings.email.core.ui.theme.api

import app.smallthings.email.android.R
import android.app.Activity
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import java.time.Duration
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.components.NativeCircularProgress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeIndeterminateProgressViewTest {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private lateinit var controller: ActivityController<Activity>
    private lateinit var activity: Activity
    private lateinit var root: FrameLayout
    private var previousScale = 1f

    @Before
    fun setUp() {
        controller = Robolectric.buildActivity(Activity::class.java)
        activity = controller.get()
        activity.setTheme(android.R.style.Theme_Material_Light_NoActionBar)
        previousScale = Settings.Global.getFloat(
            activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        )
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        controller.setup().visible()
        root = FrameLayout(activity)
        activity.setContentView(root)
        // Complete the paused window traversal before testing native visibility admission.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        assertTrue(root.isAttachedToWindow)
        assertEquals(View.VISIBLE, root.windowVisibility)
    }

    @After
    fun tearDown() {
        root.removeAllViews()
        controller.pause().stop().destroy()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, previousScale)
    }

    @Test
    fun `default small and large retain framework wrap dimensions and indeterminate mode`() {
        listOf(
            android.R.attr.progressBarStyle,
            android.R.attr.progressBarStyleSmall,
            android.R.attr.progressBarStyleLarge,
        ).forEach { style ->
            val original = ProgressBar(activity, null, style)
            val native = NativeIndeterminateProgressView(activity, null, style)
            assertTrue(original.isIndeterminate)
            val limit = View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.AT_MOST)
            original.measure(limit, limit)
            native.measure(limit, limit)
            assertEquals(original.measuredWidth, native.measuredWidth)
            assertEquals(original.measuredHeight, native.measuredHeight)
        }
    }

    @Test
    fun `distinct XML width and height bounds retain framework measurements`() {
        val attrs = Robolectric.buildAttributeSet()
            .addAttribute(android.R.attr.minWidth, "29dp")
            .addAttribute(android.R.attr.maxWidth, "37dp")
            .addAttribute(android.R.attr.minHeight, "43dp")
            .addAttribute(android.R.attr.maxHeight, "61dp")
            .build()
        val original = ProgressBar(activity, attrs)
        val native = NativeIndeterminateProgressView(activity, attrs)
        val limit = View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.AT_MOST)
        original.measure(limit, limit)
        native.measure(limit, limit)
        assertTrue(original.measuredWidth != original.measuredHeight)
        assertEquals(original.measuredWidth, native.measuredWidth)
        assertEquals(original.measuredHeight, native.measuredHeight)
    }

    @Test
    fun `fixed attachment and save bounds contain one centered square native indicator`() {
        listOf(32 to 32, 40 to 40, 80 to 40).forEach { (width, height) ->
            val native = NativeIndeterminateProgressView(activity)
            native.setPadding(2, 3, 4, 5)
            native.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            native.layout(0, 0, width, height)
            assertEquals(width, native.width)
            assertEquals(height, native.height)
            assertEquals(1, native.childCount)
            val child = native.getChildAt(0)
            assertTrue(child is NativeCircularProgress)
            assertEquals(child.width, child.height)
            assertEquals(2 + (width - 6 - child.width) / 2, child.left)
            assertEquals(3 + (height - 8 - child.height) / 2, child.top)
        }
    }

    @Test
    fun `explicit lifecycle stops and resumes the same native child across detach`() {
        val owner = TestOwner()
        owner.registry.currentState = Lifecycle.State.CREATED
        val native = NativeIndeterminateProgressView(activity).apply { bindOwner(owner) }
        root.addView(native, FrameLayout.LayoutParams(40, 40))
        assertTrue(native.isAttachedToWindow)
        val child = native.getChildAt(0) as NativeCircularProgress
        assertFalse(presentationActive(child))
        owner.registry.currentState = Lifecycle.State.STARTED
        assertTrue(presentationActive(child))
        owner.registry.currentState = Lifecycle.State.CREATED
        assertFalse(presentationActive(child))
        owner.registry.currentState = Lifecycle.State.STARTED
        root.removeView(native)
        assertFalse(presentationActive(child))
        assertNull(ReflectionHelpers.getField<Any?>(child, "frameJob"))
        root.addView(native, FrameLayout.LayoutParams(40, 40))
        assertSame(child, native.getChildAt(0))
        assertTrue(presentationActive(child))
        owner.registry.currentState = Lifecycle.State.DESTROYED
        assertFalse(presentationActive(child))
    }

    @Test
    fun `rebinding owner retires old observer and detached owners cannot restart work`() {
        val first = TestOwner().apply { registry.currentState = Lifecycle.State.STARTED }
        val second = TestOwner().apply { registry.currentState = Lifecycle.State.CREATED }
        val native = NativeIndeterminateProgressView(activity).apply { bindOwner(first) }
        root.addView(native, FrameLayout.LayoutParams(40, 40))
        val child = native.getChildAt(0) as NativeCircularProgress
        native.bindOwner(second)
        assertFalse(presentationActive(child))
        first.registry.currentState = Lifecycle.State.RESUMED
        assertFalse(presentationActive(child))
        second.registry.currentState = Lifecycle.State.STARTED
        assertTrue(presentationActive(child))
        root.removeView(native)
        second.registry.currentState = Lifecycle.State.RESUMED
        assertFalse(presentationActive(child))
    }

    @Test
    fun `one accessible progress role preserves label without fabricated percentage`() {
        val native = NativeIndeterminateProgressView(activity).apply {
            id = android.R.id.empty
            contentDescription = "Loading accounts"
        }
        root.addView(native, FrameLayout.LayoutParams(40, 40))
        assertTrue(native.isAttachedToWindow)
        val info = requireNotNull(native.createAccessibilityNodeInfo())
        try {
            assertEquals("android.widget.ProgressBar", info.className)
            assertEquals("Loading accounts", info.contentDescription)
            assertNull(info.rangeInfo)
            assertEquals(
                activity.getString(R.string.email_shared_in_progress),
                AccessibilityNodeInfoCompat.wrap(info).stateDescription,
            )
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, native.getChildAt(0).importantForAccessibility)
        } finally {
            info.recycle()
        }
    }

    @Test
    fun `XML style host discovers and follows the view tree lifecycle owner`() {
        val owner = TestOwner().apply { registry.currentState = Lifecycle.State.CREATED }
        root.setViewTreeLifecycleOwner(owner)
        val native = NativeIndeterminateProgressView(activity)
        root.addView(native, FrameLayout.LayoutParams(40, 40))
        val child = native.getChildAt(0) as NativeCircularProgress
        assertTrue(native.isAttachedToWindow)
        assertFalse(presentationActive(child))
        owner.registry.currentState = Lifecycle.State.STARTED
        assertTrue(presentationActive(child))
        owner.registry.currentState = Lifecycle.State.DESTROYED
        assertFalse(presentationActive(child))
    }

    @Test
    fun `enabled animation schedules a fresh native job after reattachment`() {
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val owner = TestOwner().apply { registry.currentState = Lifecycle.State.STARTED }
        val native = NativeIndeterminateProgressView(activity).apply { bindOwner(owner) }
        root.addView(native, FrameLayout.LayoutParams(40, 40))
        val child = native.getChildAt(0) as NativeCircularProgress
        assertTrue(native.isAttachedToWindow)
        assertTrue(native.isShown)
        assertTrue(child.isAttachedToWindow)
        assertTrue(child.isShown)
        assertEquals(View.VISIBLE, child.windowVisibility)
        assertTrue(presentationActive(child))
        val first = requireNotNull(ReflectionHelpers.getField<Job?>(child, "frameJob"))
        assertTrue(first.isActive)
        root.removeView(native)
        assertTrue(first.isCancelled)
        assertNull(ReflectionHelpers.getField<Job?>(child, "frameJob"))
        root.addView(native, FrameLayout.LayoutParams(40, 40))
        assertSame(child, native.getChildAt(0))
        assertTrue(child.isAttachedToWindow)
        assertTrue(child.isShown)
        assertEquals(View.VISIBLE, child.windowVisibility)
        assertTrue(presentationActive(child))
        val next = requireNotNull(ReflectionHelpers.getField<Job?>(child, "frameJob"))
        assertFalse(first === next)
        assertTrue(next.isActive)
        owner.registry.currentState = Lifecycle.State.CREATED
        assertTrue(next.isCancelled)
        assertNull(ReflectionHelpers.getField<Job?>(child, "frameJob"))
    }

    private fun presentationActive(child: NativeCircularProgress): Boolean =
        ReflectionHelpers.getField(child, "presentationActive")

    private class TestOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }
}
