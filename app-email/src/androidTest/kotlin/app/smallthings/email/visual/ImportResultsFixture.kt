package app.smallthings.email.visual

import android.app.Activity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Binds synthetic result values through the real import fragment's existing private UI binder.
 * Reflection stays in instrumentation: production visibility and workflow code remain unchanged.
 * No import ViewModel event, document read, authorization action or account write is invoked.
 */
internal object ImportResultsFixture {
    private val labels = listOf(
        "Imported preview", "Password required preview", "Sign-in required preview", "Skipped preview", "Failed preview",
    )

    /** Must be called on the main thread after the real empty import overview is visible. */
    fun bind(activity: Activity): AutoCloseable {
        val fragment = importFragment(activity)
        val prefix = if (VisualFixtureAdapter.sourceKind == "fork") {
            "app.smallthings.email.compat.feature.settings.import.ui"
        } else {
            "app.k9mail.feature.settings.import.ui"
        }
        val modelClass = Class.forName("$prefix.SettingsImportUiModel")
        val statusClass = Class.forName("$prefix.ImportStatus")
        val generalClass = Class.forName("$prefix.SettingsListItem\$GeneralSettings")
        val accountClass = Class.forName("$prefix.SettingsListItem\$Account")
        val model = modelClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val rows = mutableListOf<Any>(generalClass.getDeclaredConstructor().newInstance())
        labels.forEachIndexed { index, label ->
            rows += accountClass.getDeclaredConstructor(Integer.TYPE, String::class.java).newInstance(index, label)
        }
        modelClass.getDeclaredMethod("initializeSettingsList", List::class.java).invoke(model, rows)
        val statuses = listOf(
            "IMPORT_SUCCESS", "IMPORT_SUCCESS", "IMPORT_SUCCESS_PASSWORD_REQUIRED",
            "IMPORT_SUCCESS_AUTHORIZATION_REQUIRED", "NOT_SELECTED", "IMPORT_FAILURE",
        )
        statuses.forEachIndexed { index, status ->
            val value = checkNotNull(statusClass.enumConstants.firstOrNull { (it as Enum<*>).name == status })
            modelClass.getDeclaredMethod("setSettingsListState", Integer.TYPE, statusClass).invoke(model, index, value)
        }
        modelClass.getDeclaredMethod("updateCloseButtonAndImportStatusText").invoke(model)
        // Production creates its ViewHolder locally; the private extension is a Fragment method.
        val update = fragment.javaClass.declaredMethods.single {
            it.name == "updateUi" && it.parameterTypes.size == 2 && it.parameterTypes[1] == modelClass
        }.apply { isAccessible = true }
        val holder = update.parameterTypes[0].getDeclaredConstructor(View::class.java)
            .apply { isAccessible = true }.newInstance(fragment.requireView())
        update.invoke(fragment, holder, model)

        // Keep this render-only result fixture from dispatching user input into the real workflow.
        val window = activity.window
        val original = checkNotNull(window.callback)
        val blocked = object : Window.Callback by original {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean = true
            override fun dispatchKeyEvent(event: KeyEvent): Boolean = true
            override fun dispatchKeyShortcutEvent(event: KeyEvent): Boolean = true
        }
        window.callback = blocked
        return AutoCloseable {
            if (window.callback === blocked) window.callback = original
        }
    }

    /** Must be called on the main thread; replay of the real VM's empty state fails this guard. */
    fun isApplied(activity: Activity): Boolean {
        val root = importFragment(activity).view ?: return false
        val descendants = views(root).toList()
        return descendants.filterIsInstance<RecyclerView>().any { it.adapter?.itemCount == 6 } &&
            descendants.filterIsInstance<TextView>().any { it.isShown && it.text.toString() == labels.first() }
    }

    private fun importFragment(activity: Activity): Fragment {
        val manager = (activity as FragmentActivity).supportFragmentManager
        fun fragments(manager: FragmentManager): List<Fragment> =
            manager.fragments.filter { it.isAdded }.flatMap { listOf(it) + fragments(it.childFragmentManager) }
        return fragments(manager).single {
            it.isVisible && it.javaClass.name.endsWith(".feature.settings.import.ui.SettingsImportFragment")
        }
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }
}
