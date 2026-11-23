package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import app.smallthings.email.core.android.testing.mvi.BaseFakeViewModel
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.Effect
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.Event
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.State
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerContract.ViewModel

internal class FakeDrawerViewModel(
    initialState: State = State(),
) : BaseFakeViewModel<State, Event, Effect>(initialState), ViewModel
