package app.smallthings.email.feature.mcp.storage

import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.McpPolicyException
import app.smallthings.email.feature.mcp.policy.PolicyError
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrokerAccessStoreTest {
    @Test
    fun `active capacity rejects admission and certified revoked rows reclaim it`() {
        val fixture = Fixture()
        val rows = (0 until 64).map { fixture.approve(it) }
        val next = fixture.request(64)
        expect(PolicyError.LIMIT_REACHED) { fixture.store.approve(next.nonce) }
        val revoked = fixture.store.revoke(rows.first().id, rows.first().revision)
        expect(PolicyError.LIMIT_REACHED) { fixture.store.approve(next.nonce) }
        val granted = fixture.store.approve(next.nonce, mapOf(revoked.id to revoked.revision))
        assertTrue(fixture.store.allowed(granted.caller))
        assertFalse(fixture.store.allowed(revoked.caller))
        assertEquals(64, fixture.store.grantsForLocalUi().size)
    }

    @Test
    fun `pruning rejects active or stale snapshots without granting consent`() {
        val fixture = Fixture()
        val first = fixture.approve(1)
        val ticket = fixture.request(2)
        expect(PolicyError.CONFLICT) { fixture.store.approve(ticket.nonce, mapOf(first.id to first.revision)) }
        val revoked = fixture.store.revoke(first.id, first.revision)
        expect(PolicyError.CONFLICT) { fixture.store.approve(ticket.nonce, mapOf(revoked.id to first.revision)) }
        assertFalse(fixture.store.allowed(ticket.caller))
        assertTrue(fixture.store.consent(ticket.nonce) != null)
        fixture.store.approve(ticket.nonce, mapOf(revoked.id to revoked.revision))
        assertFalse(fixture.store.allowed(first.caller))
    }

    @Test
    fun `regrant after pruning and restart cannot reuse stale revision`() {
        val fixture = Fixture()
        val original = fixture.approve(1)
        val revoked = fixture.store.revoke(original.id, original.revision)
        fixture.store.approve(fixture.request(2).nonce, mapOf(revoked.id to revoked.revision))
        fixture.restart()
        val replacement = fixture.approve(1)
        assertEquals(original.id, replacement.id)
        assertTrue(replacement.revision > revoked.revision)
        expect(PolicyError.CONFLICT) { fixture.store.revoke(replacement.id, original.revision) }
        expect(PolicyError.CONFLICT) { fixture.store.revoke(replacement.id, revoked.revision) }
        assertTrue(fixture.store.allowed(original.caller))
    }

    @Test
    fun `revoke removes pending broker consent and expiry is typed`() {
        val fixture = Fixture()
        val grant = fixture.approve(1)
        val stale = fixture.request(1)
        fixture.store.revoke(grant.id, grant.revision)
        expect(PolicyError.EXPIRED) { fixture.store.approve(stale.nonce) }
        val expiring = fixture.request(1)
        fixture.now += 10 * 60_000L
        expect(PolicyError.EXPIRED) { fixture.store.approve(expiring.nonce) }
        assertFalse(fixture.store.allowed(grant.caller))
        expect(PolicyError.NOT_FOUND) { fixture.store.revoke("absent", 1) }
    }

    @Test
    fun `pending broker capacity is typed and existing request remains stable`() {
        val fixture = Fixture()
        val ticket = fixture.request(0)
        repeat(15) { fixture.request(it + 1) }
        assertEquals(ticket.nonce, fixture.request(0).nonce)
        expect(PolicyError.LIMIT_REACHED) { fixture.request(16) }
        fixture.store.deny(ticket.nonce)
        fixture.request(16)
        assertEquals(16, fixture.store.pendingForLocalUi().size)
    }

    @Test
    fun `failed durable grant latches unavailable and never publishes authorization`() {
        val fixture = Fixture()
        val first = fixture.approve(1)
        val revoked = fixture.store.revoke(first.id, first.revision)
        val ticket = fixture.request(2)
        fixture.persistence.failWrite = true
        expectStorage { fixture.store.approve(ticket.nonce, mapOf(revoked.id to revoked.revision)) }
        expectStorage { fixture.store.allowed(ticket.caller) }
        fixture.persistence.failWrite = false
        fixture.restart()
        assertFalse(fixture.store.allowed(ticket.caller))
        assertFalse(fixture.store.allowed(first.caller))
        assertEquals(listOf(revoked), fixture.store.grantsForLocalUi())
    }

    @Test
    fun `same caller regrant consumes chosen consent and advances generation`() {
        val fixture = Fixture()
        val first = fixture.approve(1)
        val revoked = fixture.store.revoke(first.id, first.revision)
        val ticket = fixture.request(1)
        val grant = fixture.store.approve(ticket.nonce, mapOf(revoked.id to revoked.revision))
        assertTrue(grant.revision > revoked.revision)
        assertTrue(fixture.store.allowed(first.caller))
        assertEquals(null, fixture.store.consent(ticket.nonce))
        expect(PolicyError.EXPIRED) { fixture.store.approve(ticket.nonce) }
    }

    @Test
    fun `persisted generation below existing row is corruption and fails closed`() {
        val fixture = Fixture()
        fixture.approve(1)
        fixture.persistence.value = fixture.persistence.value!! + ("revision" to 0L)
        fixture.restart()
        expectStorage { fixture.store.allowed(fixture.caller(1)) }
        expectStorage { fixture.request(2) }
    }

    private class Fixture {
        val persistence = MemoryPersistence()
        var now = 1_000_000L
        private var nonce = 0L
        var store = createStore()
        private fun createStore() = BrokerAccessStore(
            persistence, { now }, { (++nonce).toString(16).padStart(64, '0') },
        )
        fun restart() { store = createStore() }
        fun caller(index: Int) = CallerIdentity(10000 + index, "test.broker$index", 1, listOf("a".repeat(64)))
        fun request(index: Int) = store.request(caller(index), "Broker $index")
        fun approve(index: Int) = store.approve(request(index).nonce)
    }

    private class MemoryPersistence : BrokerGrantPersistence {
        var value: Map<String, Any?>? = null
        var failWrite = false
        override fun read(): Map<String, Any?>? = value
        override fun write(value: Map<String, Any?>) {
            if (failWrite) throw IOException("synthetic durable failure")
            this.value = value
        }
    }

    private fun expect(code: PolicyError, action: () -> Unit) {
        try {
            action()
        } catch (failure: McpPolicyException) {
            assertEquals(code, failure.code)
            return
        }
        throw AssertionError("Expected policy error")
    }

    private fun expectStorage(action: () -> Unit) {
        try {
            action()
        } catch (_: McpStorageException) {
            return
        }
        throw AssertionError("Expected unavailable storage")
    }
}
