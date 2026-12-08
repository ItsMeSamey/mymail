package app.smallthings.email.compat.feature.onboarding.permissions.ui

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.core.android.permissions.Permission
import app.smallthings.email.compat.core.android.permissions.PermissionChecker
import app.smallthings.email.compat.core.android.permissions.PermissionState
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

class PermissionsViewModel(
    private val permissionChecker: PermissionChecker,
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BaseViewModel<State, Event, Effect>(initialState = State(isLoading = true), durableEffects = true), ViewModel {

    override fun event(event: Event) {
        when (event) {
            Event.LoadPermissionState -> handleOneTimeEvent(event, ::loadPermissionState)
            Event.AllowContactsPermissionClicked -> handleAllowContactsPermissionClicked()
            Event.AllowNotificationsPermissionClicked -> handleAllowNotificationsPermissionClicked()
            is Event.ContactsPermissionResult -> handleContactsPermissionResult(event.success)
            is Event.NotificationsPermissionResult -> handleNotificationsPermissionResult(event.success)
            Event.NextClicked -> handleNextClicked()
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

            val contactsUiPermissionState = when (contactsPermissionState) {
                PermissionState.GrantedImplicitly -> error("Unexpected case")
                PermissionState.Granted -> UiPermissionState.Granted
                PermissionState.Denied -> UiPermissionState.Unknown
            }
            val notificationsUiPermissionState = when (notificationsPermissionState) {
                PermissionState.GrantedImplicitly -> UiPermissionState.Unknown
                PermissionState.Granted -> UiPermissionState.Granted
                PermissionState.Denied -> UiPermissionState.Unknown
            }
            val isNotificationsPermissionVisible = notificationsPermissionState != PermissionState.GrantedImplicitly

            updateState { state ->
                state.copy(
                    isLoading = false,
                    contactsPermissionState = contactsUiPermissionState,
                    notificationsPermissionState = notificationsUiPermissionState,
                    isNotificationsPermissionVisible = isNotificationsPermissionVisible,
                )
            }
            updateNextButtonState()
        }
    }

    private fun handleAllowContactsPermissionClicked() {
        emitEffect(Effect.RequestContactsPermission)
    }

    private fun handleAllowNotificationsPermissionClicked() {
        emitEffect(Effect.RequestNotificationsPermission)
    }

    private fun handleContactsPermissionResult(success: Boolean) {
        updateState { state ->
            state.copy(
                contactsPermissionState = if (success) UiPermissionState.Granted else UiPermissionState.Denied,
            )
        }
        updateNextButtonState()
    }

    private fun handleNotificationsPermissionResult(success: Boolean) {
        updateState { state ->
            state.copy(
                notificationsPermissionState = if (success) UiPermissionState.Granted else UiPermissionState.Denied,
            )
        }
        updateNextButtonState()
    }

    private fun updateNextButtonState() {
        updateState { state ->
            val isContactsPermissionGranted = state.contactsPermissionState == UiPermissionState.Granted
            val isNotificationsPermissionGrantedOrHidden = !state.isNotificationsPermissionVisible ||
                state.notificationsPermissionState == UiPermissionState.Granted

            state.copy(
                isNextButtonVisible = isContactsPermissionGranted && isNotificationsPermissionGrantedOrHidden,
            )
        }
    }

    private fun handleNextClicked() {
        emitEffect(Effect.NavigateNext)
    }
}
