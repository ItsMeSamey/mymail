package app.smallthings.email.feature.account.settings.impl.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.GradientDrawable
import android.os.Parcelable
import android.util.SparseArray
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.R
import org.koin.core.parameter.parametersOf
import org.koin.mp.KoinPlatform
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import app.smallthings.email.core.ui.theme.api.nativeColorScheme

/** Theme wrappers keep rendering resources, but Activity APIs belong to their underlying owner. */
internal fun Context.nativeAccountActivity(): Activity {
    var candidate: Context = this
    while (candidate is ContextWrapper) {
        if (candidate is Activity) return candidate
        candidate = candidate.baseContext
    }
    return requireNotNull(candidate as? Activity) {
        "Account settings require an Activity-backed context"
    }
}

/** ViewModels are scoped to the navigation entry, retaining edits across configuration changes. */
internal inline fun <reified VM : ViewModel> nativeAccountViewModel(
    owner: ViewModelStoreOwner,
    key: String,
    accountId: AccountId,
): VM = ViewModelProvider(owner, object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        KoinPlatform.getKoin().get<VM> { parametersOf(accountId) } as T
})[key, VM::class.java]

/**
 * Observe only while the route is visible. Terminal effects remain queued in the route ViewModel
 * while stopped or detached, and are acknowledged after their foreground handler returns.
 */
internal fun <S, E, F> nativeAccountSettingsHost(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    viewModel: UnidirectionalViewModel<S, E, F>,
    onEffect: (F) -> Unit,
    content: (S, (E) -> Unit, View?) -> View,
): View = FrameLayout(context).apply {
    var collection: Job? = null
    fun render(state: S) {
        val previous = if (childCount == 0) null else getChildAt(0)
        val hierarchy = SparseArray<Parcelable>()
        previous?.saveHierarchyState(hierarchy)
        val next = content(state, viewModel::event, previous)
        if (next !== previous) {
            removeAllViews()
            addView(next, FrameLayout.LayoutParams(-1, -1))
            next.restoreHierarchyState(hierarchy)
        }
        // Keep retained roots attached so provider-owned state and motion can survive.
        // Child identity and reconciliation remain the provider's responsibility.
    }
    render(viewModel.state.value)
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            collection?.cancel()
            val attachedCollection = lifecycleOwner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
                lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    launch { viewModel.state.collect { render(it) } }
                    launch { viewModel.collectEffects(onEffect) }
                }
            }
            // Publish before starting: a queued terminal effect may synchronously detach this view.
            collection = attachedCollection
            attachedCollection.start()
        }
        override fun onViewDetachedFromWindow(view: View) {
            collection?.cancel()
            collection = null
        }
    })
}

internal fun nativeRemoveAccountAction(
    context: Context,
    subtitle: String?,
    appNameProvider: AppNameProvider,
    onAccountRemove: () -> Unit,
): View {
    val palette = context.nativeColorScheme().pageControls
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (value * density).toInt()
    return NativeText(context, palette, NativeTextStyle(sizeSp = 24f)).apply {
        text = "⋮"
        gravity = Gravity.CENTER
        contentDescription = context.getString(R.string.account_settings_remove_account_action)
        layoutParams = android.view.ViewGroup.LayoutParams(dp(48), dp(48))
        isFocusable = true
        setOnClickListener { anchor ->
            PopupMenu(context, anchor).apply {
                menu.add(R.string.account_settings_remove_account_action)
                setOnMenuItemClickListener {
                    var dialog: NativeFloatingDialog? = null
                    dialog = NativeFloatingDialog(
                        anchor = anchor,
                        density = density,
                        onDismiss = { dialog?.dismiss() },
                    ) { windowContext, _, dismiss ->
                        val column = LinearLayout(windowContext).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(24), dp(24), dp(24), dp(16))
                            background = GradientDrawable().apply {
                                cornerRadius = dp(28).toFloat()
                                setColor(context.nativeColorScheme().surfaceContainerHigh)
                            }
                        }
                        column.addView(NativeText(windowContext, palette, NativeTextStyle(sizeSp = 24f)).apply {
                            text = context.getString(R.string.account_settings_account_delete_dlg_title)
                        })
                        column.addView(NativeText(windowContext, palette, NativeTextStyle(sizeSp = 14f)).apply {
                            text = context.getString(
                                R.string.account_settings_account_delete_dlg_instructions_fmt,
                                subtitle.orEmpty(), appNameProvider.appName,
                            )
                            setPadding(0, dp(16), 0, dp(24))
                        })
                        val actions = LinearLayout(windowContext).apply { gravity = Gravity.END }
                        fun action(label: Int, click: () -> Unit): View =
                            NativeText(windowContext, palette, NativeTextStyle(sizeSp = 14f, weight = 500)).apply {
                                text = context.getString(label)
                                gravity = Gravity.CENTER
                                minHeight = dp(48)
                                setPadding(dp(16), 0, dp(16), 0)
                                isFocusable = true
                                setOnClickListener { click() }
                            }
                        actions.addView(action(R.string.account_settings_cancel_action) { dismiss() })
                        actions.addView(action(R.string.account_settings_okay_action) {
                            dialog?.dismiss()
                            onAccountRemove()
                        })
                        column.addView(actions)
                        NativeFloatingDialogContent(column, bindWindowAccessibility = {}, dispose = {})
                    }
                    dialog?.show()
                    true
                }
                show()
            }
        }
    }
}
