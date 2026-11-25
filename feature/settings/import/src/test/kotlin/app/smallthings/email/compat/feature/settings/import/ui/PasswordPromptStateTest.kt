package app.smallthings.email.compat.feature.settings.import.ui

import android.app.Application
import android.os.Parcelable
import android.util.SparseArray
import android.widget.EditText
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.feature.settings.importing.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PasswordPromptStateTest {
    @Test
    fun `password editors retain live text but do not save it in the dialog hierarchy`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val parent = LinearLayout(context)
        val ids = listOf(R.id.settings_import_incoming_server_password, R.id.settings_import_outgoing_server_password)
        val editors = ids.map { id ->
            EditText(context).apply {
                configureImportPasswordInput(id)
                setText("synthetic-private-draft")
                parent.addView(this)
            }
        }
        val ordinary = EditText(context).apply {
            id = android.view.View.generateViewId()
            setText("ordinary state")
            parent.addView(this)
        }

        val state = SparseArray<Parcelable>()
        parent.saveHierarchyState(state)

        assertNotNull(state[ordinary.id])
        ids.forEach { assertNull(state[it]) }
        editors.forEach { assertEquals("synthetic-private-draft", it.text.toString()) }
    }
}
