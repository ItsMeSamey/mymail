package app.smallthings.email.legacy.ui.messagelist

import android.os.Bundle
import android.os.Parcel
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.controller.MessagingControllerWrapper
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.GlobalContext.startKoin
import org.koin.core.context.GlobalContext.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class LegacyMessageListThreadingTest : RobolectricTest() {
    private val messagingController = mock<MessagingControllerWrapper>()
    private val stage = mock<(List<MessageReference>, Boolean) -> Unit>()
    private val settingsManager = mock<GeneralSettingsManager>()
    private var threadedViewEnabled = false
    private val accountId = AccountIdFactory.create()
    private val messages = listOf(MessageReference(accountId, folderId = 1L, uid = "synthetic-message"))

    @Before
    fun setUp() {
        val initialSettings = GeneralSettings(platformConfigProvider = mock())
        whenever(settingsManager.getConfig()).thenAnswer {
            val display = initialSettings.display
            initialSettings.copy(display = display.copy(inboxSettings = display.inboxSettings.copy(
                isThreadedViewEnabled = threadedViewEnabled,
            )))
        }
        startKoin {
            modules(module {
                single { messagingController }
                single { settingsManager }
            })
        }
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun flatSearchKeepsIndividualActionsAfterSettingsEmissionsAndRestoration() {
        val fragment = createFragment(allowThreading = false)

        assertFalse(fragment.applyThreadingPreference(true))
        fragment.onDeleteConfirmed(messages, stage = stage)
        fragment.archiveAfterValidation(messages)

        val restored = recreateFromArguments(fragment.requireArguments())
        assertFalse(restored.applyThreadingPreference(false))
        assertFalse(restored.applyThreadingPreference(true))
        restored.onDeleteConfirmed(messages, stage = stage)
        restored.archiveAfterValidation(messages)

        verifyIndividualActions(count = 2)
    }

    @Test
    fun singleThreadDetailIsFlatEvenWhenGroupingIsRequested() {
        val fragment = createFragment(allowThreading = true, isThreadDisplay = true)

        assertFalse(fragment.applyThreadingPreference(true))
        fragment.onDeleteConfirmed(messages, stage = stage)
        fragment.archiveAfterValidation(messages)

        verifyIndividualActions()
    }

    @Test
    fun restoredOrdinaryFolderCanSwitchBetweenThreadAndMessageActions() {
        val original = createFragment(allowThreading = true)
        val fragment = recreateFromArguments(original.requireArguments())

        assertTrue(fragment.applyThreadingPreference(true))
        assertFalse(fragment.applyThreadingPreference(true))
        fragment.onDeleteConfirmed(messages, stage = stage)
        fragment.archiveAfterValidation(messages)

        assertTrue(fragment.applyThreadingPreference(false))
        fragment.onDeleteConfirmed(messages, stage = stage)
        fragment.archiveAfterValidation(messages)

        verify(stage).invoke(messages, true)
        verify(messagingController).archiveThreads(messages)
        verify(stage).invoke(messages, false)
        verify(messagingController).archiveMessages(messages)
    }

    @Test
    fun confirmedIndividualDeleteKeepsOriginalScopeAfterGroupingChanges() {
        val fragment = createFragment(allowThreading = true)
        assertTrue(fragment.applyThreadingPreference(true))

        fragment.onDeleteConfirmed(messages, threaded = false, stage = stage)

        verify(stage).invoke(messages, false)
        verify(stage, never()).invoke(messages, true)
    }

    @Test
    fun restoredOrdinaryFolderStartsWithCurrentPreferenceBeforeASettingsEmission() {
        val oldFlat = createFragment(allowThreading = true)
        val oldGrouped = createFragment(allowThreading = true, initiallyThreaded = true)

        threadedViewEnabled = true
        val restoredGrouped = recreateFromArguments(oldFlat.requireArguments())
        restoredGrouped.applyCurrentThreadingPreference()
        restoredGrouped.onDeleteConfirmed(messages, stage = stage)
        restoredGrouped.archiveAfterValidation(messages)

        threadedViewEnabled = false
        val restoredFlat = recreateFromArguments(oldGrouped.requireArguments())
        restoredFlat.applyCurrentThreadingPreference()
        restoredFlat.onDeleteConfirmed(messages, stage = stage)
        restoredFlat.archiveAfterValidation(messages)

        verify(stage).invoke(messages, true)
        verify(messagingController).archiveThreads(messages)
        verify(stage).invoke(messages, false)
        verify(messagingController).archiveMessages(messages)
    }

    @Test
    fun olderFlatBundleWithoutCapabilityCannotStartGrouping() {
        val fragment = createFragment(allowThreading = false)
        val olderArguments = Bundle(fragment.requireArguments()).apply { remove("allowThreading") }
        val restored = recreateFromArguments(olderArguments)

        assertFalse(restored.applyThreadingPreference(true))
        restored.onDeleteConfirmed(messages, stage = stage)
        restored.archiveAfterValidation(messages)

        verifyIndividualActions()
    }

    private fun createFragment(
        allowThreading: Boolean,
        isThreadDisplay: Boolean = false,
        initiallyThreaded: Boolean = false,
    ): LegacyMessageListFragment {
        val search = LocalMessageSearch().apply { addAccountId(accountId) }
        return LegacyMessageListFragment.newInstance(
            search = search,
            isThreadDisplay = isThreadDisplay,
            threadedList = initiallyThreaded,
            allowThreading = allowThreading,
        )
    }

    private fun recreateFromArguments(arguments: Bundle): LegacyMessageListFragment {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(arguments)
            parcel.setDataPosition(0)
            return LegacyMessageListFragment().apply {
                this.arguments = requireNotNull(parcel.readBundle(javaClass.classLoader))
            }
        } finally {
            parcel.recycle()
        }
    }

    private fun verifyIndividualActions(count: Int = 1) {
        verify(stage, times(count)).invoke(messages, false)
        verify(messagingController, times(count)).archiveMessages(messages)
        verify(stage, never()).invoke(messages, true)
        verify(messagingController, never()).archiveThreads(messages)
    }
}
