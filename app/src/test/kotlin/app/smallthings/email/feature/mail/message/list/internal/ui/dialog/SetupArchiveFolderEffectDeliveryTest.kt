package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Effect
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.Event
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract.State
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SetupArchiveFolderEffectDeliveryTest {
    @Test
    fun `completion while stopped is delivered once after resume and not replayed after another view attachment`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val testSubject = TestArchiveViewModel()
        try {
            val delivered = mutableListOf<Effect>()
            val firstView = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                testSubject.collectEffects { delivered += it }
            }
            // repeatOnLifecycle cancels this collector when the screen stops or its view is replaced.
            firstView.cancelAndJoin()
            testSubject.completeFolderCreation()
            runCurrent()

            assertThat(delivered).isEmpty()
            assertThat(testSubject.state.value).isEqualTo(State.Closed())

            val resumedView = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                testSubject.collectEffects { delivered += it }
            }
            runCurrent()
            assertThat(delivered).isEqualTo(listOf(Effect.DismissDialog))
            resumedView.cancelAndJoin()

            val replacementView = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                testSubject.collectEffects { delivered += it }
            }
            runCurrent()
            assertThat(delivered).isEqualTo(listOf(Effect.DismissDialog))
            replacementView.cancelAndJoin()
        } finally {
            testSubject.dispose()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `clearing the owning view model discards pending dismissal instead of delivering it to a later owner`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val testSubject = TestArchiveViewModel()
        try {
            testSubject.completeFolderCreation()
            runCurrent()
            testSubject.dispose()

            val delivered = mutableListOf<Effect>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                testSubject.collectEffects { delivered += it }
            }
            runCurrent()
            assertThat(delivered).isEmpty()
        } finally {
            testSubject.dispose()
            Dispatchers.resetMain()
        }
    }

    private class TestArchiveViewModel : SetupArchiveFolderDialogContract.ViewModel(
        State.CreateArchiveFolder(folderName = "Archive"),
    ) {
        override fun event(event: Event) = Unit

        fun completeFolderCreation() {
            updateState { State.Closed() }
            emitEffect(Effect.DismissDialog)
        }

        fun dispose() = onCleared()
    }
}
