package app.smallthings.email.readerqa

import android.content.Context
import android.content.res.Configuration
import android.view.View
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.EmailApp
import app.smallthings.email.legacy.ui.base.ActivityContextOverride
import java.util.Locale

internal const val PREF_LARGE = "large"
internal const val PREF_DIRECTION = "direction"
internal const val DIRECTION_SYSTEM = "system"
internal const val DIRECTION_LTR = "ltr"
internal const val DIRECTION_RTL = "rtl"

internal fun Context.qaPreferences() = getSharedPreferences("reader_qa", Context.MODE_PRIVATE)

/** Local activity configuration only; no system setting or production application hook is enabled. */
class ReaderQaApplication : EmailApp(), ActivityContextOverride {
    override fun overrideActivityContext(baseContext: Context): Context {
        if (!BuildConfig.DEBUG || BuildConfig.BUILD_TYPE != "readerUiQa" ||
            packageName != READER_QA_VALIDATION_PACKAGE
        ) return baseContext
        val preferences = qaPreferences()
        val large = preferences.getBoolean(PREF_LARGE, false)
        val direction = preferences.getString(PREF_DIRECTION, DIRECTION_SYSTEM)
        if (!large && direction != DIRECTION_LTR && direction != DIRECTION_RTL) return baseContext
        val override = Configuration().apply {
            if (large) fontScale = 2f
            when (direction) {
                DIRECTION_LTR -> setLayoutDirection(Locale.ENGLISH)
                DIRECTION_RTL -> setLayoutDirection(Locale("ar"))
            }
        }
        // Materialize a pending app-language wrapper before applying direction: its locale
        // assignment would otherwise overwrite the explicit direction in this configuration.
        val localized = baseContext.createConfigurationContext(Configuration())
        val configured = localized.createConfigurationContext(override)
        val effective = configured.resources.configuration
        val inherited = localized.resources.configuration
        check(effective.fontScale == if (large) 2f else inherited.fontScale)
        check(effective.locales == inherited.locales)
        val expectedDirection = when (direction) {
            DIRECTION_LTR -> View.LAYOUT_DIRECTION_LTR
            DIRECTION_RTL -> View.LAYOUT_DIRECTION_RTL
            else -> inherited.layoutDirection
        }
        check(effective.layoutDirection == expectedDirection)
        return configured
    }
}
