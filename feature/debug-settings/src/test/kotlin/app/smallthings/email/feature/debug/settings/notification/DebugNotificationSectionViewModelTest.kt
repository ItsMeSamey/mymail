package app.smallthings.email.feature.debug.settings.notification

import androidx.lifecycle.viewModelScope
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.debug.settings.notification.DebugNotificationSectionContract.Event
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class DebugNotificationSectionViewModelTest {
    @Test
    fun `monitor reports only changed notifications and keeps its snapshot when cleared`() = runTest {
        val first = mock<InAppNotification>()
        val second = mock<InAppNotification>()
        val updates = MutableStateFlow(setOf(first))
        val stream = object : InAppNotificationStream {
            override val notifications = updates
        }
        val accounts = MutableSharedFlow<List<AccountProfile>>(replay = 1)
        val repository = mock<AccountProfileRepository>()
        whenever(repository.getAll()).thenReturn(accounts)
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val model = DebugNotificationSectionViewModel(mock(), repository, mock(), stream, mock(), dispatcher, dispatcher)
        val firstShow = "Show in-app notification: ${first::class.realName}"
        val secondShow = "Show in-app notification: ${second::class.realName}"
        val firstHide = "Hide in-app notification: ${first::class.realName}"
        try {
            runCurrent()
            assertEquals(listOf("Ready to send notification", firstShow), model.state.value.notificationStatusLog.toList())

            accounts.emit(emptyList())
            runCurrent()
            assertEquals(listOf("Ready to send notification", firstShow), model.state.value.notificationStatusLog.toList())

            model.event(Event.ClearStatusLog)
            updates.value = setOf(first, second)
            runCurrent()
            assertEquals(listOf(secondShow), model.state.value.notificationStatusLog.toList())

            updates.value = setOf(second)
            runCurrent()
            assertEquals(listOf(secondShow, firstHide), model.state.value.notificationStatusLog.toList())
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
