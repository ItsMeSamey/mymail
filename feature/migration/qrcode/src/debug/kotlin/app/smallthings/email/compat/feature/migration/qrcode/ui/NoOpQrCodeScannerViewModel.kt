package app.smallthings.email.compat.feature.migration.qrcode.ui

import app.smallthings.email.compat.feature.migration.qrcode.domain.QrCodeDomainContract.UseCase
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.Effect
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.Event
import app.smallthings.email.compat.feature.migration.qrcode.ui.QrCodeScannerContract.State
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

internal class NoOpQrCodeScannerViewModel(
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState), QrCodeScannerContract.ViewModel {
    override val cameraUseCasesProvider = UseCase.CameraUseCasesProvider { emptyList() }

    override fun event(event: Event) = Unit
}
