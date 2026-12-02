package app.smallthings.email.legacy.ui.base

import app.smallthings.email.android.R

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.annotation.LayoutRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.app.ActivityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type.displayCutout
import androidx.core.view.WindowInsetsCompat.Type.ime
import androidx.core.view.WindowInsetsCompat.Type.systemBars
import androidx.core.view.children
import androidx.core.view.updatePadding
import androidx.lifecycle.asLiveData
import app.smallthings.email.legacy.controller.push.PushController
import java.util.Locale
import kotlin.math.max
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import org.koin.android.ext.android.inject
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.graphics.NoiseDrawable

abstract class BaseActivity(
    private val themeType: ThemeType,
) : AppCompatActivity() {
    constructor() : this(ThemeType.DEFAULT)

    private val pushController: PushController by inject()
    protected val themeManager: ThemeManager by inject()
    private val appLanguageManager: AppLanguageManager by inject()

    private var overrideLocaleOnLaunch: Locale? = null
    private var windowBackdrop: NoiseDrawable? = null

    override fun attachBaseContext(baseContext: Context) {
        overrideLocaleOnLaunch = appLanguageManager.getOverrideLocale()

        val newBaseContext = overrideLocaleOnLaunch?.let { locale ->
            LocaleContextWrapper(baseContext, locale)
        } ?: baseContext

        super.attachBaseContext(newBaseContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        initializeTheme()
        initializePushController()

        bindNativeWindowAppearance()

        super.onCreate(savedInstanceState)

        setLayoutDirection()
        listenForAppLanguageChanges()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindNativeWindowAppearance()
    }

    override fun onResume() {
        super.onResume()
        bindNativeWindowAppearance()
    }

    private fun bindNativeWindowAppearance() {
        val darkTheme = nativeThemeIsDark()
        val colors = NativeUiAppearance.Default.resolveColorScheme(this, darkTheme)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
            navigationBarStyle = SystemBarStyle.auto(colors.surface, colors.surface) { darkTheme },
        )
        // Translucent dialog Activities keep their transparent window and owned modal surfaces.
        if (themeType == ThemeType.DEFAULT) {
            val backdrops = NativeUiAppearance.Default.backdrops
            val current = windowBackdrop
            if (current == null) {
                windowBackdrop = backdrops.windowBackground(colors).also(window::setBackgroundDrawable)
            } else {
                backdrops.bindWindowBackground(current, colors)
            }
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !darkTheme
            isAppearanceLightNavigationBars = !darkTheme
        }
    }

    // On Android 12+ the layout direction doesn't seem to be updated when recreating the activity. This is a problem
    // when switching from an LTR to an RTL language (or the other way around) using the language picker in the app.
    private fun setLayoutDirection() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.decorView.layoutDirection = resources.configuration.layoutDirection
        }
    }

    private fun listenForAppLanguageChanges() {
        appLanguageManager.overrideLocale.asLiveData().observe(this) { overrideLocale ->
            if (overrideLocale != overrideLocaleOnLaunch) {
                recreateCompat()
            }
        }
    }

    private fun initializeTheme() {
        val theme = when (themeType) {
            ThemeType.DEFAULT -> themeManager.appThemeResourceId
            ThemeType.DIALOG -> themeManager.translucentDialogThemeResourceId
        }
        setTheme(theme)
    }

    private fun initializePushController() {
        pushController.init()
    }

    /**
     * Sets the activity's content view to the specified layout resource and configures
     * the native toolbar host and Toolbar for edge-to-edge display.
     *
     * It expects the layout to contain the following views with the specified IDs:
     * - A ViewGroup with ID `R.id.coordinator_layout` as the root layout.
     * - An native toolbar host with ID `R.id.app_bar_layout` for the top app bar.
     * - A Toolbar with ID `R.id.toolbar` to be set as the support action bar.
     * - A ViewGroup with ID `R.id.content_container` to hold the main content of the activity or fragment.
     *
     * @param layoutResId The resource ID of the layout to be set as the content view.
     * @throws IllegalStateException if the required native toolbar host or Toolbar is not found.
     */
    protected fun setLayout(@LayoutRes layoutResId: Int) {
        setContentView(layoutResId)

        val coordinatorLayout = findViewById<ViewGroup>(R.id.coordinator_layout)
            ?: error("Email layouts must provide a ViewGroup with id='coordinator_layout'.")
        val appBarLayout = findViewById<ViewGroup>(R.id.app_bar_layout)
            ?: error("Email layouts must provide an native toolbar host with id='app_bar_layout'.")
        val toolbar = findViewById<Toolbar>(R.id.toolbar)
            ?: error("Email layouts must provide a Toolbar with id='toolbar'.")
        val contentContainer = findViewById<ViewGroup>(R.id.content_container)
            ?: error("Email layouts must provide a FrameLayout with id='content_container'.")

        setSupportActionBar(toolbar)

        ViewCompat.setOnApplyWindowInsetsListener(coordinatorLayout) { _, windowInsets ->
            val insets = windowInsets.getInsets(
                systemBars() or displayCutout(),
            )
            val imeInsets = windowInsets.getInsets(ime())

            appBarLayout.updatePadding(
                top = insets.top,
                left = insets.left,
                right = insets.right,
            )

            contentContainer.updatePadding(
                left = insets.left,
                right = insets.right,
                bottom = max(insets.bottom, imeInsets.bottom),
            )

            hideActionModeStatusGuard()

            WindowInsetsCompat.CONSUMED
        }
    }

    /**
     * Hides the status bar guard AppCompat draws while a contextual action mode is visible.
     *
     * With `windowActionModeOverlay` enabled, AppCompat offsets the contextual action bar below the status bar and
     * fills the space that is left over with an opaque view. It picks the colour of that view from the deprecated
     * `SYSTEM_UI_FLAG_LIGHT_STATUS_BAR` flag. On API 35 and above nothing sets that flag any more, because
     * `WindowInsetsControllerCompat` then applies the appearance only through `setSystemBarsAppearance()` instead of
     * mirroring it onto the old flag, so the guard always ends up black and hides the clock and the status icons.
     * This window is drawn edge-to-edge and the native toolbar host behind the guard already covers that area, so the guard
     * just needs to get out of the way.
     *
     * AppCompat updates the guard from its own insets listener on the sub decor, which runs before the insets reach the
     * layout installed by [setLayout]. Doing this from there means the guard is cleared again every time AppCompat
     * recolours it.
     */
    private fun hideActionModeStatusGuard() {
        val subDecor = findViewById<View>(android.R.id.content)?.parent as? ViewGroup ?: return

        // AppCompat adds the guard as an id-less, plain View child of the sub decor. The children it puts there
        // otherwise are the content frame and the contextual action bar, which are both ViewGroups with an id.
        // If that ever stops being unambiguous, leave every one of them alone rather than recolour a guess.
        subDecor.children
            .singleOrNull { it.javaClass == View::class.java && it.id == View.NO_ID }
            ?.setBackgroundColor(Color.TRANSPARENT)
    }

    protected fun recreateCompat() {
        ActivityCompat.recreate(this)
    }
}

enum class ThemeType {
    DEFAULT,
    DIALOG,
}
