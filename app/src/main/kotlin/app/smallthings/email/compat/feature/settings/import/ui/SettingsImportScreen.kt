package app.smallthings.email.compat.feature.settings.import.ui

import android.view.View
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeWindowBackdrop
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import app.smallthings.email.android.R

/** Native host for the compatible import workflow, including password and OAuth activation. */
fun SettingsImportScreen(
    activity: FragmentActivity,
    onImportSuccess: () -> Unit,
    onBack: () -> Unit,
): View = ImportScreenView(activity, onImportSuccess, onBack)

private class ImportScreenView(
    private val activity: FragmentActivity,
    onImportSuccess: () -> Unit,
    private val onBack: () -> Unit,
) : LinearLayout(activity), AutoCloseable {
    private val toolbar = ImportToolbar(activity, activity.getString(R.string.settings_import_title), onBack)
    private val backdrop = NativeWindowBackdrop(0, activity.importDark)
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
        background = backdrop
        bindAppearance()
        addView(toolbar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val host = FragmentContainerView(activity).apply { id = R.id.settings_import_content_host }
        addView(host, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        bindImportFragmentHost(activity, host, onImportSuccess, onBack)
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
        val dark = activity.importDark
        val palette = NativeReaderPalette.resolve(activity, dark)
        backdrop.bind(palette.background, dark)
        toolbar.bind(palette, dark)
    }

    override fun close() {
        if (closed) return
        closed = true
        observedLifecycle?.removeObserver(lifecycleObserver)
        observedLifecycle = null
        toolbar.cancelInput()
    }
}

private const val IMPORT_FRAGMENT_TAG = "email-settings-import"

/** Fragment lifecycle binding kept independent of the toolbar for retained-route regression coverage. */
internal fun View.bindImportFragmentHost(
    activity: FragmentActivity,
    host: FragmentContainerView,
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
                    .replace(host.id, fragmentClass, null, IMPORT_FRAGMENT_TAG)
                    .commitNow()
            }
        }
    })
}
