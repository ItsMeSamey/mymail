package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.legacy.UiFakeLegacyAccount
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class ReaderContactImageGateTest {
    @Test
    fun replacementDuringAuthorizationCannotPublishTheEarlierImageGrant() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        var previous = 0
        var next = 0
        gate.defer(
            lookup = { true },
            isCurrent = { true },
            canAllow = {
                gate.defer({ true }, { true }) { next++ }
                true
            },
            allow = { previous++ },
        )
        gate.resolve(this)
        runCurrent()
        assertEquals(0, previous)
        gate.resolve(this)
        runCurrent()
        assertEquals(1, next)
    }

    @Test
    fun nameLookupLostBeforeStartIsNotDispatchedAndCanRetry() = runTest {
        val gate = ReaderContactGate<String>(StandardTestDispatcher(testScheduler))
        var owner = true
        var attempts = 0
        var shown: String? = null
        gate.bind({ attempts++; "name" }, { owner }, { true }) { shown = it }
        gate.resolve({ this })
        owner = false
        runCurrent()
        assertEquals(0, attempts)
        owner = true
        gate.resolve({ this })
        runCurrent()
        assertEquals(1, attempts)
        assertEquals("name", shown)
    }

    @Test
    fun `images stay blocked until a known contact has been resolved`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        val isKnownContact = CompletableDeferred<Boolean>()
        var allowCount = 0
        gate.defer(lookup = { isKnownContact.await() }, isCurrent = { true }, allow = { allowCount++ })

        gate.resolve(this)
        runCurrent()
        assertEquals(0, allowCount)

        isKnownContact.complete(true)
        runCurrent()
        gate.resolve(this)
        runCurrent()
        assertEquals(1, allowCount)
    }

    @Test
    fun `inactive readers do no contact work and reject results received after losing selection`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        val isKnownContact = CompletableDeferred<Boolean>()
        var selected = false
        var queryCount = 0
        var allowCount = 0
        gate.defer(
            lookup = { queryCount++; isKnownContact.await() },
            isCurrent = { selected },
            allow = { allowCount++ },
        )

        gate.resolve(this)
        runCurrent()
        assertEquals(0, queryCount)

        selected = true
        gate.resolve(this)
        runCurrent()
        selected = false
        isKnownContact.complete(true)
        runCurrent()
        assertEquals(1, queryCount)
        assertEquals(0, allowCount)

        selected = true
        gate.resolve(this)
        runCurrent()
        assertEquals(2, queryCount)
        assertEquals(1, allowCount)
    }

    @Test
    fun `replacing a document leaves the new document blocked even when the old sender was known`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        val oldSender = CompletableDeferred<Boolean>()
        var allowCount = 0
        gate.defer(lookup = { oldSender.await() }, isCurrent = { true }, allow = { allowCount++ })
        gate.resolve(this)
        runCurrent()

        gate.defer(lookup = { false }, isCurrent = { true }, allow = { allowCount++ })
        oldSender.complete(true)
        gate.resolve(this)
        runCurrent()
        assertEquals(0, allowCount)
    }

    @Test
    fun `clearing a lookup on manual choice or teardown discards a delayed result`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        val result = CompletableDeferred<Boolean>()
        var allowCount = 0
        gate.defer(lookup = { result.await() }, isCurrent = { true }, allow = { allowCount++ })
        gate.resolve(this)
        runCurrent()

        gate.clear()
        result.complete(true)
        gate.resolve(this)
        runCurrent()
        assertEquals(0, allowCount)
    }

    @Test
    fun `contacts provider failures leave remote images blocked`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        var allowCount = 0
        gate.defer(
            lookup = { throw IllegalStateException("Provider unavailable") },
            isCurrent = { true },
            allow = { allowCount++ },
        )

        gate.resolve(this)
        runCurrent()
        assertEquals(0, allowCount)
    }

    @Test
    fun `a current reader cannot allow a known sender after the account policy is revoked`() = runTest {
        val gate = ReaderContactImageGate(StandardTestDispatcher(testScheduler))
        val mainTasks = ArrayDeque<Runnable>()
        val pausedMain = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                mainTasks.addLast(block)
            }
        }
        var accountAllowsContactImages = true
        var allowCount = 0
        gate.defer(
            lookup = { true },
            isCurrent = { true },
            canAllow = { accountAllowsContactImages },
            allow = { allowCount++ },
        )
        gate.resolve(CoroutineScope(pausedMain))
        mainTasks.removeFirst().run()
        runCurrent()
        assertEquals(1, mainTasks.size)

        accountAllowsContactImages = false
        mainTasks.removeFirst().run()

        assertEquals(0, allowCount)
    }

    @Test
    fun `reusing an account ID for a different incoming account does not allow images`() {
        val bound = UiFakeLegacyAccount.create(id = ACCOUNT_ID).copy(showPictures = ShowPictures.ONLY_FROM_CONTACTS)
        val incoming = bound.incomingServerSettings
        val withDifferentIncoming = bound.copy(incomingServerSettings = incoming.copy(username = "other@example.test"))
        val withChangedPassword = bound.copy(incomingServerSettings = incoming.copy(password = "replacement"))

        assertFalse(allowsAutomaticContactImages(bound, null))
        assertFalse(allowsAutomaticContactImages(bound, withDifferentIncoming))
        assertFalse(allowsAutomaticContactImages(bound, bound.copy(showPictures = ShowPictures.NEVER)))
        assertTrue(allowsAutomaticContactImages(bound, bound))
        assertTrue(allowsAutomaticContactImages(bound, withChangedPassword))
    }

    @Test
    fun `reader names require the selected page, current preference, and same account`() {
        val bound = UiFakeLegacyAccount.create(id = ACCOUNT_ID)
        val replacement = bound.copy(
            incomingServerSettings = bound.incomingServerSettings.copy(username = "other@example.test"),
        )

        assertTrue(allowsReaderContactNames(bound, bound, isSelectedReader = true, contactNamesEnabled = true))
        assertFalse(allowsReaderContactNames(bound, bound, isSelectedReader = false, contactNamesEnabled = true))
        assertFalse(allowsReaderContactNames(bound, bound, isSelectedReader = true, contactNamesEnabled = false))
        assertFalse(allowsReaderContactNames(bound, null, isSelectedReader = true, contactNamesEnabled = true))
        assertFalse(allowsReaderContactNames(bound, replacement, isSelectedReader = true, contactNamesEnabled = true))
    }
}
