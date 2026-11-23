package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.legacy.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import smallthingz.ui.text.view.ParagraphView

/** Real AndroidX binding owns itemView.id; renderer containers must survive as descendants. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ReverbPreferenceHolderContractTest {
    private val context: Context
        get() = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_Legacy_Test)

    @Test
    fun `category first bind and rebind retain visible heading after AndroidX assigns root ID`() {
        val preference = ReverbPreferenceCategory(context).apply { title = "Display category" }
        val holder = newHolder(preference)
        preference.onBindViewHolder(holder)
        val host = requireHost(holder, R.id.reverb_preference_content)
        assertEquals(1, host.childCount)
        val content = host.getChildAt(0) as ViewGroup
        val label = content.getChildAt(0) as ParagraphView
        assertEquals("Display category", label.getText().toString())

        val rootId = View.generateViewId()
        preference.setViewId(rootId)
        preference.title = "Updated category"
        preference.onBindViewHolder(holder)
        assertEquals(rootId, holder.itemView.id)
        assertEquals("Updated category", label.getText().toString())
        assertEquals(1, requireHost(holder, R.id.reverb_preference_content).childCount)
    }

    @Test
    fun `native row and slider hosts survive uncached first bind and root ID reassignment`() {
        val context = context
        val preferences = listOf(
            ReverbActionPreference(context),
            ReverbCheckBoxPreference(context),
            ReverbListPreference(context).apply {
                entries = arrayOf("One", "Two")
                entryValues = arrayOf("one", "two")
                value = "one"
            },
            ReverbSeekBarPreference(context),
        )
        preferences.forEach { preference ->
            preference.title = "Setting"
            val rootId = View.generateViewId()
            preference.setViewId(rootId)
            val holder = newHolder(preference)
            // Do not cache the custom host in PreferenceViewHolder before the actual superclass bind.
            preference.onBindViewHolder(holder)
            val host = requireHost(holder, R.id.reverb_preference_content)
            assertEquals(rootId, holder.itemView.id)
            assertEquals(1, host.childCount)
            bindNativePreferenceEdges(holder, first = true, last = true)
            preference.onBindViewHolder(holder)
            assertEquals(1, requireHost(holder, R.id.reverb_preference_content).childCount)
        }
    }

    @Test
    fun `theme selector host survives real superclass binding with default and explicit root ID`() {
        val preference = Preference(context).apply { layoutResource = R.layout.preference_application_theme }
        val holder = newHolder(preference)
        preference.onBindViewHolder(holder)
        requireHost(holder, R.id.application_theme_selector)
        val rootId = View.generateViewId()
        preference.setViewId(rootId)
        preference.onBindViewHolder(holder)
        assertEquals(rootId, holder.itemView.id)
        requireHost(holder, R.id.application_theme_selector)
    }

    private fun newHolder(preference: Preference): PreferenceViewHolder {
        val root = LayoutInflater.from(preference.context).inflate(
            preference.layoutResource, FrameLayout(preference.context), false,
        )
        return PreferenceViewHolder.createInstanceForTests(root)
    }

    private fun requireHost(holder: PreferenceViewHolder, id: Int): FrameLayout {
        val host = requireNotNull(holder.findViewById(id)) as FrameLayout
        assertNotSame(holder.itemView, host)
        assertEquals(id, host.id)
        assertTrue(host.visibility == View.VISIBLE)
        return host
    }
}
