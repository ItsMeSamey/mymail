package app.smallthings.email.compat.feature.settings.import.ui

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import app.smallthings.email.compat.feature.settings.importing.R
import app.smallthings.email.core.ui.theme.api.nativeBackIcon
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeCenteredTopBarLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.text.view.ParagraphView

/** Native host for the compatible import workflow, including password and OAuth activation. */
fun SettingsImportScreen(
    activity: FragmentActivity,
    action: SettingsImportAction,
    onImportSuccess: () -> Unit,
    onBack: () -> Unit,
): View = ImportScreenView(activity, action, onImportSuccess, onBack)

private class ImportScreenView(
    private val activity: FragmentActivity,
    action: SettingsImportAction,
    onImportSuccess: () -> Unit,
    onBack: () -> Unit,
) : LinearLayout(activity), AutoCloseable {
    private var ui = activity.reverbUiEnvironment()
    private val appearance = ui.appearance
    private val title = ParagraphView(activity, appearance.typography[appearance.toolbars.centeredTitleRole],
        ui.textDensity, ui.fontResolver, appearance.toolbars.contentColor(ui.colors)).apply {
        setText(activity.getString(R.string.settings_import_title))
    }
    private val back = NativeMaterialButtonView(activity, appearance.buttons.raisedIcon,
        ui.textDensity, ui.fontResolver, onClick = onBack).apply {
        contentDescription = activity.getString(androidx.appcompat.R.string.abc_action_bar_up_description)
        setLeadingIcon(activity.nativeBackIcon())
        bind("", true, ui.colors.buttonPalette)
    }
    private val toolbar = NativeCenteredTopBarLayout(activity, ui.textDensity.density,
        NativeButtonTouchTarget(back), title, View(activity), appearance.toolbars)
    private val backdrop = appearance.backdrops.attachPage(this, ui.colors)
    private var closed = false
    private var observedLifecycle: Lifecycle? = null
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> bindAppearance()
            Lifecycle.Event.ON_DESTROY -> close()
            else -> Unit
        }
    }

    init {
        orientation = VERTICAL
        toolbar.setBackgroundColor(appearance.toolbars.backgroundColor(ui.colors))
        addView(toolbar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val host = FragmentContainerView(activity).apply { id = R.id.settings_import_content_host }
        addView(host, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        bindImportFragmentHost(activity, host, action, onImportSuccess, onBack)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val owner = findViewTreeLifecycleOwner()?.lifecycle ?: activity.lifecycle
        if (observedLifecycle !== owner) {
            observedLifecycle?.removeObserver(lifecycleObserver)
            observedLifecycle = owner
            owner.addObserver(lifecycleObserver)
        }
        bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun bindAppearance() {
        if (closed) return
        ui = activity.reverbUiEnvironment()
        appearance.backdrops.bindPage(backdrop, ui.colors)
        toolbar.bindStyle(ui.textDensity.density, appearance.toolbars)
        toolbar.setBackgroundColor(appearance.toolbars.backgroundColor(ui.colors))
        title.setTypography(appearance.typography[appearance.toolbars.centeredTitleRole], ui.textDensity, ui.fontResolver)
        title.animateTextColor(appearance.toolbars.contentColor(ui.colors))
        back.bindTypography(ui.textDensity, ui.fontResolver)
        back.bind("", true, ui.colors.buttonPalette)
    }

    override fun close() {
        if (closed) return
        closed = true
        observedLifecycle?.removeObserver(lifecycleObserver)
        observedLifecycle = null
        back.close()
    }
}

private const val IMPORT_FRAGMENT_TAG = "email-settings-import"

/** Fragment lifecycle binding kept independent of the toolbar for retained-route regression coverage. */
internal fun View.bindImportFragmentHost(
    activity: FragmentActivity,
    host: FragmentContainerView,
    action: SettingsImportAction,
    onImportSuccess: () -> Unit,
    onBack: () -> Unit,
    fragmentClass: Class<out androidx.fragment.app.Fragment> = SettingsImportFragment::class.java,
) {
    observeAttachmentLifecycle(onDetached = {
        activity.supportFragmentManager.clearFragmentResultListener(SettingsImportFragment.FRAGMENT_RESULT_KEY)
        if (!activity.isChangingConfigurations && !activity.isFinishing &&
            !activity.supportFragmentManager.isStateSaved && !activity.supportFragmentManager.isDestroyed) {
            activity.supportFragmentManager.findFragmentByTag(IMPORT_FRAGMENT_TAG)?.let { fragment ->
                activity.supportFragmentManager.beginTransaction().remove(fragment).commit()
            }
        }
    }, onAttached = {
        activity.supportFragmentManager.setFragmentResultListener(
            SettingsImportFragment.FRAGMENT_RESULT_KEY,
            activity,
        ) { _, result ->
            if (result.getBoolean(SettingsImportFragment.FRAGMENT_RESULT_ACCOUNT_IMPORTED, false)) {
                onImportSuccess()
            } else {
                onBack()
            }
        }
        host.post {
            val manager = activity.supportFragmentManager
            if (!host.isAttachedToWindow || manager.isStateSaved || manager.isDestroyed || activity.isFinishing) return@post
            // A retained route may reattach before its queued detach removal was executed.
            manager.executePendingTransactions()
            if (!host.isAttachedToWindow || manager.isStateSaved || manager.isDestroyed) return@post
            if (activity.supportFragmentManager.findFragmentByTag(IMPORT_FRAGMENT_TAG) == null) {
                activity.supportFragmentManager.beginTransaction()
                    .setReorderingAllowed(true)
                    .replace(host.id, fragmentClass, action.toBundle(), IMPORT_FRAGMENT_TAG)
                    .commitNow()
            }
        }
    })
}
