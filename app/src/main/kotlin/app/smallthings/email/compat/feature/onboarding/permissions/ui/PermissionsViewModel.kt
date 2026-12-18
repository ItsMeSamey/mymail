package app.smallthings.email.compat.feature.onboarding.permissions.ui

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.core.android.permissions.Permission
import app.smallthings.email.compat.core.android.permissions.PermissionChecker
import app.smallthings.email.compat.feature.onboarding.Onboarding
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.Effect
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.Event
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.State
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.UiPermissionState
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.ViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

private val effects = arrayOf<Effect>(
    Effect.RequestContactsPermission, Effect.RequestNotificationsPermission, Effect.NavigateNext,
)

class PermissionsViewModel(
    private val permissionChecker: PermissionChecker,
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BaseViewModel<State, Event, Effect>(initialState = State(isLoading = true), durableEffects = true), ViewModel {

    override fun event(event: Event) {
        when (event) {
            Event.LoadPermissionState -> handleOneTimeEvent(event, ::loadPermissionState)
            Event.AllowContactsPermissionClicked -> emitEffect(effects[Onboarding.AllowContacts()])
            Event.AllowNotificationsPermissionClicked -> emitEffect(effects[Onboarding.AllowNotifications()])
            is Event.ContactsPermissionResult -> receive(Onboarding.ContactsResult, event.success)
            is Event.NotificationsPermissionResult -> receive(Onboarding.NotificationsResult, event.success)
            Event.NextClicked -> emitEffect(effects[Onboarding.Next()])
        }
    }

    private fun loadPermissionState() {
        viewModelScope.launch {
            val (contactsPermissionState, notificationsPermissionState) = withContext(backgroundDispatcher) {
                arrayOf(
                    permissionChecker.checkPermission(Permission.Contacts),
                    permissionChecker.checkPermission(Permission.Notifications),
                )
            }

            val rows = Onboarding.Checked(contactsPermissionState.ordinal, notificationsPermissionState.ordinal)
            publish { it.rows(rows, loading = false, visible = rows and 16 != 0) }
        }
    }

    private fun State.rows(bits: Int, loading: Boolean, visible: Boolean) = copy(
        isLoading = loading,
        contactsPermissionState = UiPermissionState.entries[bits and 3],
        notificationsPermissionState = UiPermissionState.entries[bits ushr 2 and 3],
        isNotificationsPermissionVisible = visible,
    )

    private fun receive(input: Onboarding, success: Boolean) = publish {
        val bits = input(it.contactsPermissionState.ordinal, it.notificationsPermissionState.ordinal, success)
        it.rows(bits, it.isLoading, it.isNotificationsPermissionVisible)
    }

    private fun publish(change: (State) -> State) {
        updateState(change)
        // Keep both observable publications. A reentrant result may have
        // replaced either row before this update, so project the current pair.
        updateState {
            val next = Onboarding.Footer(
                it.contactsPermissionState.ordinal, it.notificationsPermissionState.ordinal, it.isNotificationsPermissionVisible,
            )
            it.copy(isNextButtonVisible = next != 0)
        }
    }
}
