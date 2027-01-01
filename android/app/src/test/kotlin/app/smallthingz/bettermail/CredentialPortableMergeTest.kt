package app.smallthingz.bettermail

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [36], application = android.app.Application::class)
class CredentialPortableMergeTest {
    private fun item(user: String, password: String) = JSONObject().put("host", "example.test")
        .put("user", user).put("password", password)
    @Test fun existingOwnerNeverReplacedAndRepeatIsIdempotent() {
        val existing = item("a", "current")
        val document = JSONObject().put("format", "bettermail-credentials").put("version", 1)
            .put("accounts", JSONArray(listOf(item("a", "old"), item("b", "other")))).toString().toByteArray()
        val outcome = CredentialSnapshot.importAbsent(document, listOf(existing))
        val recovered = outcome.accounts
        assertEquals(1, outcome.added)
        assertEquals(1, outcome.conflicts)
        assertEquals(2, recovered.size)
        assertSame(existing, recovered[0])
        assertEquals("current", recovered[0].getString("password"))
        assertEquals("other", recovered[1].getString("password"))
        val repeated = CredentialSnapshot.importAbsent(document, recovered)
        assertEquals(recovered, repeated.accounts)
        assertEquals(1, repeated.same)
        assertEquals(1, repeated.conflicts)
        assertEquals(0, repeated.added)
        val spelling = item("a", "other").put("host", "EXAMPLE.TEST")
        val aliased = JSONObject().put("format", "bettermail-credentials").put("version", 1)
            .put("accounts", JSONArray(listOf(spelling, item("c", "new")))).toString().toByteArray()
        val safe = CredentialSnapshot.importAbsent(aliased, listOf(existing))
        assertSame(existing, safe.accounts.first())
        assertEquals("c", safe.accounts[1].getString("user"))
        assertEquals(1, safe.conflicts)
        assertEquals(1, safe.added)
    }
}
