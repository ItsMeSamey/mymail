package app.smallthings.email.feature.account.settings.impl.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Parcelable
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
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
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.R
import org.koin.core.parameter.parametersOf
import org.koin.mp.KoinPlatform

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

internal fun bindWithSettingTransition(existingView: View?, visibleParts: Any, bind: () -> View): View {
    val previous = existingView?.getTag(R.id.account_settings_visible_parts)
    if (existingView is ViewGroup && existingView.isLaidOut && previous != null && previous != visibleParts &&
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled())
    ) {
        TransitionManager.beginDelayedTransition(
            existingView,
            AutoTransition().apply {
                ordering = TransitionSet.ORDERING_TOGETHER
                duration = 160L
            },
        )
    }
    return bind().apply { setTag(R.id.account_settings_visible_parts, visibleParts) }
}
