package app.smallthings.email.visual

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.CoreComponentFactory

/** Keep the visual app's normal component factory except for explicitly owned large-text activities. */
@SuppressLint("RestrictedApi")
class VisualLargeTextComponentFactory : CoreComponentFactory() {
    override fun instantiateActivity(classLoader: ClassLoader, className: String, intent: Intent?): Activity {
        val owner = super.instantiateActivity(classLoader, className, intent)
        val component = intent?.component ?: return owner
        if (className == HOME && intent.hasExtra(COMPACT_EXTRA)) {
            check(Build.VERSION.SDK_INT == 36 && component.packageName == PACKAGE && component.className == HOME)
            check(intent.flags and REQUIRED_FLAGS == REQUIRED_FLAGS)
            val compact = intent.getStringExtra(COMPACT_EXTRA)
            check(compact in setOf(
                "reader-compact-ltr", "reader-compact-rtl", "reader-compact-rtl-2x",
                "reader-compact-multipart-image-ltr", "reader-compact-multipart-image-rtl-2x",
            ))
            val nonce = checkNotNull(intent.getStringExtra(NONCE_EXTRA))
            check(NONCE.matches(nonce) && nonce == intent.getStringExtra("email.visual.ownedDisplayNonce"))
            val dark = when (intent.getStringExtra("visualTheme")) {
                "light" -> false
                "dark" -> true
                else -> error("Compact home requires an explicit palette")
            }
            val large = when (intent.getStringExtra(MODE_EXTRA)) {
                LARGE_TEXT_MODE -> true
                REGULAR_TEXT_CONTROL -> false
                else -> error("Compact home requires an explicit scale mode")
            }
            owner.applyOverrideConfiguration(Configuration().apply {
                uiMode = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                fontScale = if (large) 2f else 1f
            })
            // Set the local DayNight choice before attachBaseContext; retain the real home Activity.
            (owner as AppCompatActivity).delegate.localNightMode =
                if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
            return owner
        }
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
        const val COMPACT_EXTRA = "email.visual.compactReaderFixture"
        private const val HOME = "app.smallthings.email.legacy.activity.MessageHomeActivity"
        const val MODE_EXTRA = "email.visual.largeTextMode"
        const val NONCE_EXTRA = "email.visual.ownedLargeTextNonce"
        const val LARGE_TEXT_MODE = "font-scale-2"

        const val REGULAR_TEXT_CONTROL = "font-scale-1-control"

        private const val NATIVE_THEME_FIXTURE = "app.smallthings.email.visual.NativeThemeFixtureActivity"
        private const val COMPOSER = "app.smallthings.email.legacy.activity.MessageCompose"
        private val PACKAGE = app.smallthings.email.android.BuildConfig.APPLICATION_ID.also {
            if (app.smallthings.email.android.BuildConfig.BUILD_TYPE == "benchmarkDelivery") {
                require(it in setOf("app.smallthings.email.visual.perf.c194baseline", "app.smallthings.email.visual.perf.c194candidate"))
            } else {
                require(it.matches(Regex("""app\.smallthings\.email\.visual(?:\.[a-z][a-z0-9]{0,23})?""")))
            }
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
