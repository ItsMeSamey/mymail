package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.preference.DefaultPreferenceChangeBroker
import app.smallthings.email.core.preference.display.inboxSettings.DefaultDisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettings
import app.smallthings.email.core.preference.update
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingPreferenceImportTest : LegacyMailRobolectricTest() {
    @Test
    fun sameKeyImportSupersedesOlderEditAndKeepsDisjointEditInSameSection() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.inbox.getConfig()
        fixture.inbox.update {
            it.copy(isShowUnifiedInbox = !it.isShowUnifiedInbox, isThreadedViewEnabled = !it.isThreadedViewEnabled)
        }

        assertTrue(fixture.importer().write(mapOf("showUnifiedInbox" to initial.isShowUnifiedInbox)))
        val expected = initial.copy(isThreadedViewEnabled = !initial.isThreadedViewEnabled)
        assertEquals(expected, fixture.inbox.getConfig())

        testScheduler.runCurrent()
        assertEquals(expected, fixture.persistedInbox())
        assertEquals(initial.isShowUnifiedInbox.toString(), fixture.storage.values["showUnifiedInbox"])
    }

    @Test
    fun admissionDuringBlockedImportKeepsItsNewerValueWithoutWaitingForDisk() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.inbox.getConfig()
        val commitStarted = CountDownLatch(1)
        val allowCommit = CountDownLatch(1)
        fixture.storage.beforeCommit = {
            commitStarted.countDown()
            check(allowCommit.await(10, TimeUnit.SECONDS)) { "Import commit was never released" }
        }
        val importResult = async(Dispatchers.Default) {
            fixture.importer().write(mapOf("threadedView" to initial.isThreadedViewEnabled))
        }

        val expected = initial.copy(isThreadedViewEnabled = !initial.isThreadedViewEnabled)
        try {
            assertTrue(commitStarted.await(10, TimeUnit.SECONDS))
            fixture.inbox.update { it.copy(isThreadedViewEnabled = expected.isThreadedViewEnabled) }
            assertEquals(expected, fixture.inbox.getConfig())
            assertEquals(1L, allowCommit.count)
        } finally {
            allowCommit.countDown()
        }
        assertTrue(importResult.await())
        fixture.storage.beforeCommit = null
        // Awaiting the import can also let the queued test-dispatcher flush run.
        assertEquals(
            initial.isThreadedViewEnabled.toString(),
            fixture.storage.committedBatches.first()["isThreadedViewEnabled"],
        )
        assertEquals(expected, fixture.inbox.getConfig())

        testScheduler.runCurrent()
        assertEquals(expected, fixture.persistedInbox())
    }

    @Test
    fun aggregateUpdaterPreservesImportAfterItsSnapshot() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.inbox.getConfig()

        fixture.manager.update { snapshot ->
            assertTrue(fixture.importer().write(mapOf("threadedView" to !initial.isThreadedViewEnabled)))
            snapshot.copy(display = snapshot.display.copy(inboxSettings = snapshot.display.inboxSettings.copy(
                isShowUnifiedInbox = !initial.isShowUnifiedInbox,
            )))
        }

        val expected = initial.copy(
            isShowUnifiedInbox = !initial.isShowUnifiedInbox,
            isThreadedViewEnabled = !initial.isThreadedViewEnabled,
        )
        assertEquals(expected, fixture.manager.getConfig().display.inboxSettings)
        testScheduler.runCurrent()
        assertEquals(expected, fixture.persistedInbox())
    }

    @Test
    fun subgroupUpdateExtensionPreservesImportAfterItsSnapshot() = runTest {
        val fixture = admissionFixture()
        val initial = fixture.inbox.getConfig()

        fixture.inbox.update { snapshot ->
            assertTrue(fixture.importer().write(mapOf("threadedView" to !initial.isThreadedViewEnabled)))
            snapshot.copy(isShowUnifiedInbox = !snapshot.isShowUnifiedInbox)
        }

        val expected = initial.copy(
            isShowUnifiedInbox = !initial.isShowUnifiedInbox,
            isThreadedViewEnabled = !initial.isThreadedViewEnabled,
        )
        assertEquals(expected, fixture.inbox.getConfig())
        testScheduler.runCurrent()
        assertEquals(expected, fixture.persistedInbox())
    }

    @Test
    fun repeatingTheSameAggregateEditRetriesAfterAFailedCommit() = runTest {
        val fixture = admissionFixture()
        val desired = !fixture.inbox.getConfig().isShowUnifiedInbox

        fixture.storage.commitSucceeds = false
        fixture.manager.update { snapshot ->
            snapshot.copy(display = snapshot.display.copy(inboxSettings = snapshot.display.inboxSettings.copy(
                isShowUnifiedInbox = desired,
            )))
        }
        testScheduler.runCurrent()
        assertEquals(desired, fixture.inbox.getConfig().isShowUnifiedInbox)
        assertEquals(null, fixture.storage.values["showUnifiedInbox"])

        fixture.storage.commitSucceeds = true
        fixture.manager.update { snapshot ->
            snapshot.copy(display = snapshot.display.copy(inboxSettings = snapshot.display.inboxSettings.copy(
                isShowUnifiedInbox = desired,
            )))
        }
        assertEquals(null, fixture.storage.values["showUnifiedInbox"])
        testScheduler.runCurrent()
        assertEquals(desired, fixture.persistedInbox().isShowUnifiedInbox)
        assertEquals(desired.toString(), fixture.storage.values["showUnifiedInbox"])
    }

    private fun AdmissionFixture.importer(): GeneralSettingsWriter = GeneralSettingsWriter(storage, manager, broker, journal)

    private fun AdmissionFixture.persistedInbox(): DisplayInboxSettings =
        DefaultDisplayInboxSettingsPreferenceManager(
            logger = TestLogger(),
            storageProvider = storage,
            preferenceChangeBroker = DefaultPreferenceChangeBroker(),
        ).getConfig()
}
