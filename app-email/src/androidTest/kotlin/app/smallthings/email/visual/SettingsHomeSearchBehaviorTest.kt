package app.smallthings.email.visual

import android.content.Intent
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsFragment
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.components.NativeTopBarAction

@RunWith(AndroidJUnit4::class)
class SettingsHomeSearchBehaviorTest {
    @Test
    fun backReturnsToTheScreenThatOpenedSearchAcrossRecreation() = MailBehaviorFixture.run("settings-home-search") {
        val home = launch(Intent(context, SettingsActivity::class.java)) as SettingsActivity

        fun clickSearch(activity: androidx.activity.ComponentActivity) {
            val decor = activity.window.decorView as ViewGroup
            tap(activity, decor) {
                decor.descendants.filterIsInstance<NativeTopBarAction>().singleOrNull { button ->
                    visible(button) && button.descendants.any { it.contentDescription == string("search_action") }
                }?.accessibilityAction
            }
        }

        fun awaitChild(previous: GeneralSettingsActivity? = null): GeneralSettingsActivity {
            var found: GeneralSettingsActivity? = null
            until("focused settings search activity") {
                capture.onMain {
                    found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<GeneralSettingsActivity>()
                        .singleOrNull { it !== previous && it.window.decorView.hasWindowFocus() }
                    found?.also {
                        IsolatedVisualDisplay.checkChild(home, it, GeneralSettingsActivity::class.java.name)
                    } != null
                }
            }
            return checkNotNull(found)
        }

        fun awaitEditor(activity: GeneralSettingsActivity): EditText {
            var field: EditText? = null
            until("visible settings search editor") {
                capture.onMain {
                    field = (activity.window.decorView as ViewGroup).descendants.filterIsInstance<EditText>()
                        .singleOrNull(::visible)
                    field != null
                }
            }
            return checkNotNull(field)
        }

        fun back(activity: GeneralSettingsActivity) {
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(activity, activity.window.decorView)
                activity.onBackPressedDispatcher.onBackPressed()
            }
        }

        fun awaitHome(previous: GeneralSettingsActivity) {
            until("return to settings home") {
                capture.onMain { previous.isDestroyed && home.window.decorView.hasWindowFocus() }
            }
        }

        fun awaitDisplay(activity: GeneralSettingsActivity) {
            until("visible Display settings result") {
                capture.onMain {
                    activity.supportFragmentManager.fragments.filterIsInstance<GeneralSettingsFragment>()
                        .any { it.isVisible && it.preferenceScreen?.key == "display_preferences" }
                }
            }
        }

        try {
            clickSearch(home)
            val initial = awaitChild()
            awaitEditor(initial)
            back(initial)
            awaitHome(initial)

            clickSearch(home)
            val search = awaitChild()
            val field = awaitEditor(search)
            val label = string("settings_language_label")
            capture.onMain { field.setText(label) }
            click(search, search.window.decorView, label)
            awaitDisplay(search)

            capture.onMain { search.recreate() }
            val result = awaitChild(previous = search)
            awaitDisplay(result)
            clickSearch(result)
            awaitEditor(result)
            back(result)
            awaitDisplay(result)
            check(capture.onMain { !result.isFinishing && !result.isDestroyed })
            back(result)
            awaitHome(result)
        } finally {
            if (capture.onMain { !home.isFinishing && !home.isDestroyed }) finish(home)
        }
    }
}
