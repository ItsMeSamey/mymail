package app.smallthings.email.visual

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.ui.theme.api.ThemeProvider
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.legacy.ui.settings.general.ApplicationThemePreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.core.context.GlobalContext

/** Actual production preference/controller with immutable, non-persistent test settings. */
internal class NativeThemeSelectorFixture(context: Context, dark: Boolean) : AutoCloseable {
    private val koin = GlobalContext.get()
    private val originalSettings = koin.get<GeneralSettingsManager>()
    private val originalTheme = koin.get<ThemeManager>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val defaults = GeneralSettings(object : PlatformConfigProvider { override val isDebug = false })
    private val config = defaults.copy(display = defaults.display.copy(
        coreSettings = defaults.display.coreSettings.copy(appTheme = if (dark) AppTheme.DARK else AppTheme.LIGHT),
    ))
    private val settings = object : GeneralSettingsManager {
        private val state = MutableStateFlow(config)
        override fun getConfig() = state.value
        override fun getConfigFlow() = state
        override fun getSettings() = getConfig()
        override fun getSettingsFlow() = getConfigFlow()
        override fun save(config: GeneralSettings): Unit = error("Capture cannot persist or change settings.")
    }
    // Do not call init(): it would change the process-wide AppCompat night mode.
    private val theme = ThemeManager(context, koin.get<ThemeProvider>(), settings, scope)
    private var root: View? = null
    private var closed = false

    init {
        try {
            koin.declare<GeneralSettingsManager>(settings, allowOverride = true)
            koin.declare<ThemeManager>(theme, allowOverride = true)
        } catch (failure: Throwable) {
            // Construction can fail before the caller receives an AutoCloseable fixture.
            fun rollback(block: () -> Unit) {
                try { block() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            }
            rollback { koin.declare<GeneralSettingsManager>(originalSettings, allowOverride = true) }
            rollback { koin.declare<ThemeManager>(originalTheme, allowOverride = true) }
            rollback { scope.cancel() }
            closed = true
            throw failure
        }
    }

    fun create(context: Context, parent: ViewGroup): View {
        check(root == null)
        val preference = ApplicationThemePreference(context).apply {
            key = "visual-capture-theme"
            isPersistent = false
            onPreferenceChangeListener = androidx.preference.Preference.OnPreferenceChangeListener { _, _ -> false }
        }
        val view = LayoutInflater.from(context).inflate(preference.layoutResource, parent, false)
        preference.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(view))
        root = view
        return view
    }

    fun assertUnchanged() {
        check(!closed && koin.get<GeneralSettingsManager>() === settings && koin.get<ThemeManager>() === theme)
        check(settings.getConfig() == config)
    }

    override fun close() {
        if (closed) return
        var failure: Throwable? = null
        fun attempt(block: () -> Unit) {
            try { block() } catch (error: Throwable) {
                val previous = failure
                if (previous == null) failure = error else previous.addSuppressed(error)
            }
        }
        fun closeChildren(view: View) {
            if (view is AutoCloseable) {
                view.close()
                return
            }
            if (view is ViewGroup) for (index in view.childCount - 1 downTo 0) closeChildren(view.getChildAt(index))
        }
        try {
            attempt { assertUnchanged() }
            attempt { root?.let(::closeChildren) }
        } finally {
            attempt { koin.declare<GeneralSettingsManager>(originalSettings, allowOverride = true) }
            attempt { koin.declare<ThemeManager>(originalTheme, allowOverride = true) }
            attempt { scope.cancel() }
            closed = true
        }
        failure?.let { throw it }
    }
}
