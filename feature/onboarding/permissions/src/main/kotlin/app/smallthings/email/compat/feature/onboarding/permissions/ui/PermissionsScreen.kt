package app.smallthings.email.compat.feature.onboarding.permissions.ui

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.Effect
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.Event
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import app.smallthings.email.core.common.provider.BrandNameProvider

/** Retained permission UI with activity-result and collection ownership scoped to attachment. */
fun PermissionsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    viewModel: PermissionsContract.ViewModel,
    brandNameProvider: BrandNameProvider,
    onNext: () -> Unit,
): View {
    val activity = context.componentActivity()
    val content = PermissionsContent(context, brandNameProvider.brandName, viewModel::event)
    val root = content.view
    val showProgress = Runnable {
        if (viewModel.state.value.isLoading) content.showProgress()
    }
    val attachment = object : View.OnAttachStateChangeListener {
        private var collection: Job? = null
        private var contactsLauncher: ActivityResultLauncher<String>? = null
        private var notificationsLauncher: ActivityResultLauncher<String>? = null
        private var back: OnBackPressedCallback? = null
        override fun onViewAttachedToWindow(view: View) {
            // This registry overload supports a screen opened after the activity has STARTED.
            contactsLauncher = activity.activityResultRegistry.register("email.onboarding.contacts", RequestPermission()) {
                viewModel.event(Event.ContactsPermissionResult(it))
            }
            notificationsLauncher = activity.activityResultRegistry.register("email.onboarding.notifications", RequestPermission()) {
                viewModel.event(Event.NotificationsPermissionResult(it))
            }
            back = object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = viewModel.event(Event.NextClicked)
            }.also { activity.onBackPressedDispatcher.addCallback(lifecycleOwner, it) }
            val observer = lifecycleOwner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
                lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    content.refreshAppearance()
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        viewModel.collectEffects { effect ->
                            ensureActive()
                            when (effect) {
                                Effect.RequestContactsPermission -> contactsLauncher?.launch(Manifest.permission.READ_CONTACTS)
                                Effect.RequestNotificationsPermission -> {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notificationsLauncher?.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        viewModel.event(Event.NotificationsPermissionResult(true))
                                    }
                                }
                                Effect.NavigateNext -> onNext()
                            }
                        }
                    }
                    // A queued terminal effect can detach this view synchronously.
                    ensureActive()
                    launch {
                        viewModel.state.collect { state ->
                            content.bind(state)
                            root.removeCallbacks(showProgress)
                            if (state.isLoading) root.postDelayed(showProgress, 500)
                        }
                    }
                    viewModel.event(Event.LoadPermissionState)
                }
            }
            // Publish ownership before start can synchronously deliver a queued effect.
            collection = observer
            if (root.isAttachedToWindow) {
                observer.start()
            } else {
                collection = null
                observer.cancel()
            }
        }
        override fun onViewDetachedFromWindow(view: View) = dispose()
        fun dispose() {
            collection?.cancel()
            collection = null
            contactsLauncher?.unregister()
            notificationsLauncher?.unregister()
            contactsLauncher = null
            notificationsLauncher = null
            back?.remove()
            back = null
            root.removeCallbacks(showProgress)
        }
    }
    if (lifecycleOwner.lifecycle.currentState == Lifecycle.State.DESTROYED) {
        content.close()
        return root
    }
    root.addOnAttachStateChangeListener(attachment)
    lifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            attachment.dispose()
            root.removeOnAttachStateChangeListener(attachment)
            content.close()
            owner.lifecycle.removeObserver(this)
        }
    })
    return root
}

private tailrec fun Context.componentActivity(): ComponentActivity = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.componentActivity()
    else -> error("PermissionsScreen requires an activity context")
}
