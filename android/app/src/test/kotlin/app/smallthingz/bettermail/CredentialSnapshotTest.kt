package app.smallthingz.bettermail

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class CredentialSnapshotTest {
    private fun row(user: String, value: String, rev: Int = 0) = JSONObject()
        .put("host", "mail.invalid").put("user", user).put("password", value)
        .also { if (rev > 0) it.put("_bmRevision", rev) }
    private fun file(vararg items: JSONObject) = JSONObject().put("format", "bettermail-credentials")
        .put("version", 1).put("accounts", JSONArray(items.toList())).toString().toByteArray()

    @Test fun offlineEditAndDesktopChangeConvergeInEitherOrder() {
        val old = listOf(row("a","old"), row("b","old"))
        val local = listOf(row("b","old"), row("a","phone"))
        val dirty = CredentialSnapshot.changed(old, local)
        val base = file(*old.toTypedArray())
        val desktop = file(row("b","desktop",1), row("c","new",1))
        for (visible in listOf(null, desktop)) {
            val written = CredentialSnapshot(listOfNotNull(base, visible)).publish(local, dirty)
            val synced = CredentialSnapshot(listOfNotNull(written, desktop)).merge(local)
            assertEquals(listOf("desktop", "phone", "new"), synced.map { it.getString("password") })
            assertFalse(synced.any { it.has("_bmRevision") })
            val retry = CredentialSnapshot(listOfNotNull(written, desktop)).publish(local, dirty)
            val again = CredentialSnapshot(listOfNotNull(retry, desktop)).publish(local, dirty)
            assertArrayEquals(retry, again)
        }
    }

    @Test fun equalRevisionUsesAndroidAndForgetSupersedesOlderCopy() {
        val desktop = file(row("a","desktop",1))
        val snapshot = CredentialSnapshot(listOf(file(row("a","phone",1)), desktop))
        val local = snapshot.merge(emptyList())
        assertEquals("phone", local.single().getString("password"))
        val forgotten = snapshot.publish(emptyList(), CredentialSnapshot.changed(local, emptyList()))
        assertTrue(CredentialSnapshot(listOf(forgotten, desktop)).merge(local).isEmpty())
    }

    @Test fun malformedImportCannotReplaceExistingAccount() {
        val local = listOf(row("a","saved"))
        for (bad in listOf(file(row("a","new").put("password", JSONObject.NULL)),
            file(row("a","one"), row("a","two")), file(row("a","x").put("pending","invalid")))) {
            assertThrows(IllegalArgumentException::class.java) { CredentialSnapshot.importAbsent(bad, local) }
        }
        assertEquals("saved", local.single().getString("password"))
    }
    @Test fun exactLostReplyAcknowledgesOnlyOriginalUnchangedDirtyOwners() {
        val original=listOf(row("a","one"), row("b","two"), row("c","removed"))
        val first=listOf(row("a","one"),row("b","two"))
        val originalPending=CredentialSnapshot.saved(original).keys
        val exact=CredentialSnapshot(listOf(file(*original.toTypedArray()))).publish(first,originalPending)
        val after=listOf(row("a","newer"),row("b","two"),row("d","new local"))
        val acknowledged=CredentialSnapshot(listOf(exact)).acknowledged(after,originalPending)
        assertEquals(setOf("mail.invalid" to "b","mail.invalid" to "c"),acknowledged)
        val allPending=originalPending+("mail.invalid" to "d")
        assertEquals(setOf("mail.invalid" to "a","mail.invalid" to "d"),allPending-acknowledged)
        // A later local recreation of a previously deleted credential must
        // not be acknowledged by that original tombstone.
        assertEquals(setOf("mail.invalid" to "b"),CredentialSnapshot(listOf(exact))
            .acknowledged(after+row("c","recreated"),originalPending))
    }

}
