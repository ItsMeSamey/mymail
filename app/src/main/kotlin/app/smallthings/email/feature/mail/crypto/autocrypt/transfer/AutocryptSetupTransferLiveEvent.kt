package app.smallthings.email.legacy.ui.endtoend

import android.app.PendingIntent
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.helper.SingleLiveEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.smallthings.email.feature.account.AccountId

class AutocryptSetupTransferLiveEvent(
    private val messagingController: MessagingController,
    private val eventScope: CoroutineScope = MainScope(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SingleLiveEvent<AutocryptSetupTransferResult>() {

    fun sendMessageAsync(accountId: AccountId, setupMsg: AutocryptSetupMessage) {
        eventScope.launch {
            val minimumDisplayTime = launch { delay(2000) }
            val result = try {
                withContext(ioDispatcher) {
                    messagingController.sendMessageBlocking(accountId, setupMsg.setupMessage)
                }
                AutocryptSetupTransferResult.Success(setupMsg.showTransferCodePi)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AutocryptSetupTransferResult.Failure(failure)
            }
            minimumDisplayTime.join()
            value = result
        }
    }
}

sealed class AutocryptSetupTransferResult {
    data class Success(val showTransferCodePi: PendingIntent) : AutocryptSetupTransferResult()
    data class Failure(val exception: Exception) : AutocryptSetupTransferResult()
}
