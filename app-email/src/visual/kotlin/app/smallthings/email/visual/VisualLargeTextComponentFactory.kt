package app.smallthings.email.visual

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import androidx.core.app.CoreComponentFactory

/** Keep the visual app's normal component factory except for explicitly owned large-text activities. */
@SuppressLint("RestrictedApi")
class VisualLargeTextComponentFactory : CoreComponentFactory() {
    override fun instantiateActivity(classLoader: ClassLoader, className: String, intent: Intent?): Activity {
        val owner = super.instantiateActivity(classLoader, className, intent)
        val component = intent?.component ?: return owner
        if (Build.VERSION.SDK_INT != 36 || component.packageName != PACKAGE ||
            component.className != className || className !in ACTIVITIES ||
            intent.flags and REQUIRED_FLAGS != REQUIRED_FLAGS
        ) return owner
        val scale = when (intent.getStringExtra(MODE_EXTRA)) {
            LARGE_TEXT_MODE -> 2f
            REGULAR_TEXT_CONTROL -> if (className == COMPOSER) 1f else return owner
            else -> return owner
        }
        if (intent.getStringExtra(NONCE_EXTRA)?.let(NONCE::matches) == true) {
            // ActivityThread has not attached this Activity or requested its resources yet.
            val configuration = Configuration().apply {
                fontScale = scale
                if (className == NATIVE_THEME_FIXTURE) {
                    uiMode = when (intent.getStringExtra("visualTheme")) {
                        "light" -> Configuration.UI_MODE_NIGHT_NO
                        "dark" -> Configuration.UI_MODE_NIGHT_YES
                        else -> error("A themed reader fixture requires an explicit palette")
                    }
                }
            }
            owner.applyOverrideConfiguration(configuration)
        }
        return owner
    }

    companion object {
        const val MODE_EXTRA = "email.visual.largeTextMode"
        const val NONCE_EXTRA = "email.visual.ownedLargeTextNonce"
        const val LARGE_TEXT_MODE = "font-scale-2"

        const val REGULAR_TEXT_CONTROL = "font-scale-1-control"

        private const val NATIVE_THEME_FIXTURE = "app.smallthings.email.visual.NativeThemeFixtureActivity"
        private const val COMPOSER = "app.smallthings.email.legacy.activity.MessageCompose"
        private val PACKAGE = app.smallthings.email.android.BuildConfig.APPLICATION_ID.also {
            require(it.matches(Regex("""app\.smallthings\.email\.visual(?:\.[a-z][a-z0-9]{0,23})?""")))
        }
        private const val REQUIRED_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        private val NONCE = Regex("[0-9a-f]{16}")
        private val ACTIVITIES = setOf(
            "app.smallthings.email.legacy.ui.settings.SettingsActivity",
            "app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity",
            NATIVE_THEME_FIXTURE,
            COMPOSER,
        )
    }
}
