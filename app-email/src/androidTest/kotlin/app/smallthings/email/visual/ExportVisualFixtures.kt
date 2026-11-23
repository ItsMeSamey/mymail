package app.smallthings.email.visual

import android.content.Context
import android.view.View
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.legacy.ui.settings.export.SettingsExportContract
import app.smallthings.email.legacy.ui.settings.export.SettingsListItem

/** Existing export renderer with synthetic selection values and an inert event callback. */
internal object ExportVisualFixtures {
    val ids = setOf("export-selection-populated")

    fun create(host: FragmentActivity, id: String): View {
        require(id in ids)
        val state = SettingsExportContract.State(
            settingsList = listOf(
                SettingsListItem.GeneralSettings(selected = true),
                SettingsListItem.Account(0, "Personal preview", "alex@example.invalid", selected = true),
                SettingsListItem.Account(1, "Work preview", "alex@work.example.invalid", selected = false),
            ),
        )
        // The renderer is module-internal; reflection is confined to instrumentation.
        val type = Class.forName("app.smallthings.email.legacy.ui.settings.export.NativeSettingsExportView")
        val constructor = type.declaredConstructors.single {
            it.parameterCount == 2 && it.parameterTypes[0] == Context::class.java
        }.apply { isAccessible = true }
        val dispatch: (SettingsExportContract.Event) -> Unit = {}
        val view = constructor.newInstance(host, dispatch) as View
        type.getDeclaredMethod("render", SettingsExportContract.State::class.java)
            .apply { isAccessible = true }.invoke(view, state)
        return view
    }
}
