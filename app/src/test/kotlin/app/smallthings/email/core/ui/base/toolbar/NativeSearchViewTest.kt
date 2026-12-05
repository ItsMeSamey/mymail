package app.smallthings.email.legacy.ui.toolbar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import app.smallthings.email.android.provider.TbThemeProvider
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import java.io.File
import java.time.Duration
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowChoreographer
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.ToolbarIconAction

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeSearchViewTest {
    @get:Rule
    val visibleWindow = RobolectricVisibleWindowRule()

    private var choreographerState: Pair<Boolean, Duration>? = null
    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var activity: AppCompatActivity
    private lateinit var toolbar: NativeMailToolbar
    private lateinit var search: NativeSearchView
    private val changes = mutableListOf<String>()
    private val submissions = mutableListOf<String>()

    @Before
    fun setUp() {
        choreographerState = ShadowChoreographer.isPaused() to ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        activity = controller.get()
        activity.setTheme(TbThemeProvider().appThemeResourceId)
        try {
            ShadowChoreographer.setPaused(false)
            controller.setup().visible().windowFocusChanged(true)
        } finally {
            ShadowChoreographer.setPaused(true)
        }
        toolbar = NativeMailToolbar(activity)
        activity.setContentView(FrameLayout(activity).apply {
            addView(toolbar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT))
        })
        activity.setSupportActionBar(toolbar)
        refresh()
        search = NativeSearchView(activity)
        search.queryHint = "Search"
        search.setOnQueryTextListener(object : NativeSearchView.OnQueryTextListener {
            override fun onQueryTextChange(query: String): Boolean {
                changes.add(query)
                return true
            }

            override fun onQueryTextSubmit(query: String): Boolean {
                submissions.add(query)
                return true
            }
        })
    }

    @After
    fun tearDown() {
        try {
            if (::toolbar.isInitialized) toolbar.close()
        } finally {
            try {
                if (::controller.isInitialized) controller.pause().stop().destroy()
            } finally {
                choreographerState?.let { (paused, frameDelay) ->
                    try {
                        ShadowChoreographer.setFrameDelay(frameDelay)
                    } finally {
                        ShadowChoreographer.setPaused(paused)
                    }
                }
            }
        }
    }

    @Test
    fun collapsedActionUsesItsOwnerAndBackClearsItsDraft() {
        val item = addSearch(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW)
        var allowExpansion = false
        var expansionRequests = 0
        var collapses = 0
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                expansionRequests++
                return allowExpansion
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                collapses++
                return true
            }
        })

        click("Search")
        assertEquals(1, expansionRequests)
        assertTrue(search.isIconified)
        assertFalse(item.isActionViewExpanded)

        allowExpansion = true
        click("Search")
        assertEquals(2, expansionRequests)
        assertTrue(item.isActionViewExpanded)
        assertNull(action(clearLabel()))
        val editor = focusedEditor()
        recordSearch("search-light-first")
        editor.append("Theme")
        assertEquals(listOf("Theme"), changes)

        // The newly shown action needs laid-out bounds before it has an accessibility node.
        refresh()
        recordSearch("search-light-settled")
        click(clearLabel())
        assertEquals("", search.query.toString())
        assertTrue(item.isActionViewExpanded)
        assertTrue(editor.hasFocus())
        assertNull(action(clearLabel()))

        editor.append("Display")
        val back = toolbar.collapseContentDescription?.toString() ?: activity.getString(
            androidx.appcompat.R.string.abc_action_bar_up_description,
        )
        click(back)
        assertEquals(1, collapses)
        assertFalse(item.isActionViewExpanded)
        assertTrue(search.isIconified)
        assertEquals(listOf("Theme", "", "Display", ""), changes)
    }

    @Test
    fun inlineSearchFocusesAfterMovingToHeadingAndSubmitsEditorText() {
        addSearch(MenuItem.SHOW_AS_ACTION_ALWAYS)
        click("Search")
        val editor = focusedEditor()
        editor.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
        assertTrue(submissions.isEmpty())

        editor.append("Subject")
        editor.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
        assertEquals(listOf("Subject"), submissions)
        assertEquals("Subject", search.query.toString())
        click(clearLabel())
        assertEquals("", search.query.toString())
        assertTrue(editor.hasFocus())

        click(activity.getString(androidx.appcompat.R.string.abc_action_mode_done))
        assertTrue(search.isIconified)
        assertEquals(listOf("Subject", ""), changes)
    }

    @Test
    fun restoringExpandedDraftAfterImeDismissalPreservesFocusWithoutShowingKeyboard() {
        val item = addSearch(MenuItem.SHOW_AS_ACTION_ALWAYS)
        val input = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val keyboard = shadowOf(input)

        click("Search")
        val old = focusedEditor()
        old.append("invoice")
        assertTrue(keyboard.isSoftInputVisible)
        input.hideSoftInputFromWindow(old.windowToken, 0)
        refresh()
        assertTrue(old.isFocused)
        assertFalse(keyboard.isSoftInputVisible)
        val state = search.draftInput
        assertEquals(NativeSearchView.Input.FOCUS_ONLY, state)

        val restored = NativeSearchView(activity)
        restored.restoreDraft(search.query.toString(), search.isIconified, state)
        item.actionView = restored
        toolbar.bindMenu(toolbar.menu)
        refresh()
        assertEquals("invoice", focusedEditor().text.toString())
        assertFalse("A restored hardware focus must not summon the IME", keyboard.isSoftInputVisible)
    }

    @Test
    fun restoringActiveKeyboardWaitsForTheEditorToBePresented() {
        val input = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val keyboard = shadowOf(input)
        search.restoreDraft("shipment", false, NativeSearchView.Input.WITH_IME)
        assertFalse(keyboard.isSoftInputVisible)
        addSearch(MenuItem.SHOW_AS_ACTION_ALWAYS)
        assertEquals("shipment", focusedEditor().text.toString())
        assertTrue(keyboard.isSoftInputVisible)
    }

    @Test
    fun explicitFocusClearIsHonoredWhileMovingTheInlineSearch() {
        addSearch(MenuItem.SHOW_AS_ACTION_ALWAYS)
        assertTrue(checkNotNull(action("Search")).performClick())
        search.clearFocus()
        refresh()

        assertFalse(search.isIconified)
        assertFalse(visibleEditor().hasFocus())
    }

    @Test
    @Config(qualifiers = "ar-ldrtl-night")
    fun largeRtlSearchRetainsItsEditorAndRestoredQueryAcrossMenuPreparation() {
        val previousScale = activity.resources.configuration.fontScale
        try {
            RuntimeEnvironment.setFontScale(2f)
            search.rebindEnvironment()
            toolbar.layoutDirection = View.LAYOUT_DIRECTION_RTL
            search.queryHint = "بحث البريد"
            val item = addSearch(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW)
            click("بحث البريد")
            recordSearch("search-dark-rtl-first")
            search.setQuery("موعد الاجتماع", false)
            val editor = focusedEditor()
            val palette = NativeSemanticPalette.resolve(activity, true)
            assertEquals(palette.onSurface, editor.currentTextColor)
            refresh()
            val clear = checkNotNull(action(clearLabel())) as ToolbarIconAction
            assertTrue(clear.left < editor.width / 2)
            assertTrue(clear.drawable != null && editor.compoundDrawablesRelative[0] != null)
            assertTrue(editor.height >= editor.lineHeight + editor.paddingTop + editor.paddingBottom)
            assertEquals(editor.length(), editor.selectionStart)

            toolbar.bindMenu(toolbar.menu)
            refresh()
            assertSame(editor, focusedEditor())
            assertEquals("موعد الاجتماع", search.query.toString())
            recordSearch("search-dark-rtl-settled")
            editor.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            assertEquals(listOf("موعد الاجتماع"), submissions)

            item.isEnabled = false
            refresh()
            assertFalse(editor.isEnabled)
            assertFalse(clear.performClick())
            assertEquals("موعد الاجتماع", search.query.toString())
        } finally {
            RuntimeEnvironment.setFontScale(previousScale)
        }
    }

    private fun addSearch(flags: Int) = toolbar.menu.add(Menu.NONE, 31, Menu.NONE, "Search").apply {
        setShowAsAction(flags)
        actionView = search
        refresh()
    }

    private fun refresh() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        toolbar.measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST),
        )
        toolbar.layout(0, 0, toolbar.measuredWidth, toolbar.measuredHeight)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    private fun visibleEditor(): EditText = descendants(toolbar).filterIsInstance<EditText>().single { it.isShown }

    private fun focusedEditor(): EditText = visibleEditor().also { assertTrue(it.hasFocus()) }

    private fun click(label: String) {
        assertTrue(checkNotNull(action(label)) { "Missing action named $label" }.performClick())
        refresh()
    }

    private fun action(label: String): View? = descendants(toolbar)
        .filterIsInstance<ToolbarIconAction>()
        .filter { it.isShown }
        .singleOrNull { action ->
            val node = action.createAccessibilityNodeInfo()
            try {
                node?.contentDescription?.toString() == label
            } finally {
                node?.recycle()
            }
        }

    private fun clearLabel() = activity.getString(androidx.appcompat.R.string.abc_searchview_description_clear)

    private fun recordSearch(label: String) {
        val folder = System.getProperty("emailGraphicsEvidenceDir") ?: return
        val frame = Bitmap.createBitmap(toolbar.width, toolbar.height, Bitmap.Config.ARGB_8888)
        try {
            toolbar.draw(Canvas(frame))
            File(folder, "$label.png").outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            frame.recycle()
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }
}
