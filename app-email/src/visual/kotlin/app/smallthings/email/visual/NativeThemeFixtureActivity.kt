package app.smallthings.email.visual

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import app.smallthings.email.core.ui.theme.api.ThemeProvider
import org.koin.core.context.GlobalContext

/** Visual-build-only isolated host; no mail router, push initialization or stored settings updates. */
class NativeThemeFixtureActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        check(intent.getBooleanExtra("visualCapture", false))
        val mode = intent.getStringExtra("visualTheme")
        check(mode == "light" || mode == "dark")
        delegate.localNightMode = if (mode == "dark") AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        val provider = GlobalContext.get().get<ThemeProvider>()
        setTheme(if (mode == "dark") provider.appDarkThemeResourceId else provider.appLightThemeResourceId)
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
    }
}
