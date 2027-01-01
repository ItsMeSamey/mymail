package app.smallthingz.bettermail

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Exact synthetic credentials only; alias refusal happens before any vault,
 * Centeral request, account adoption or external effect. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],manifest=Config.NONE,application=Application::class)
class CredentialSnapshotCollisionTest {
    private fun row(host:String="mail.invalid",user:String="alice",value:String="fixture",revision:Int=0)=
        JSONObject().put("host",host).put("user",user).put("password",value).also{
            if(revision>0)it.put("_bmRevision",revision)
        }
    private fun removed(host:String,user:String,revision:Int)=JSONObject()
        .put("host",host).put("user",user).put("_bmRevision",revision)
    private fun file(vararg rows:JSONObject, removed:List<JSONObject> = emptyList())=
        JSONObject().put("format","bettermail-credentials").put("version",1)
            .put("accounts",JSONArray(rows.toList())).put("removed",JSONArray(removed)).toString().toByteArray()
    private fun denied(block:()->Unit){assertThrows(IllegalArgumentException::class.java){block()}}
    @Test fun exactLocalDuplicateCannotSilentlyWin(){
        val a=row(value="fixture-a"); val b=row(value="fixture-b")
        denied{CredentialSnapshot.saved(listOf(a,b))}
        denied{CredentialSnapshot.changed(listOf(a,b),listOf(a))}
    }
    @Test fun nativeCaseAndWhitespaceAliasCannotCoexistWithinOneSnapshot(){
        denied{CredentialSnapshot(listOf(file(row(),row(" MAIL.INVALID "," alice ","fixture-b"))))}
    }
    @Test fun nativeAliasAcrossDistinctWritersRefusedInEitherRevisionOrder(){
        val a=file(row(revision=1)); val b=file(row("MAIL.INVALID","alice","fixture-b",9))
        denied{CredentialSnapshot(listOf(a,b))}
        denied{CredentialSnapshot(listOf(b,a))}
    }
    @Test fun tombstoneAliasCannotSuppressOrResurrectOtherRawIdentity(){
        val a=file(row(revision=1)); val b=file(removed=listOf(removed("MAIL.INVALID","alice",2)))
        denied{CredentialSnapshot(listOf(a,b))}
        denied{CredentialSnapshot(listOf(b,a))}
        denied{CredentialSnapshot(listOf(file(row(),removed=listOf(removed("MAIL.INVALID","alice",2)))))}
    }
    @Test fun localImportPreservesAliasAndSyncStillRejectsAmbiguousOwner(){
        val local=listOf(row("MAIL.INVALID","alice","fixture-local"))
        val saved=local.single().toString()
        val remote=file(row(value="fixture-remote"))
        val result=CredentialSnapshot.importAbsent(remote,local)
        assertEquals(0,result.added);assertEquals(1,result.conflicts)
        assertEquals(local,result.accounts)
        denied{CredentialSnapshot(listOf(remote)).merge(local)}
        denied{CredentialSnapshot(listOf(remote)).missing(local)}
        assertEquals(saved,local.single().toString())
    }
    @Test fun dirtyAliasRefusedBeforeAnyRevisionMutation(){
        val original=file(row(revision=3));val actual=CredentialSnapshot(listOf(original))
        val local=listOf(row())
        val expected=CredentialSnapshot(listOf(original)).publish(local,emptySet())
        denied{actual.publish(local,setOf("MAIL.INVALID" to "alice"))}
        assertArrayEquals(expected,actual.publish(local,emptySet()))
        denied{CredentialSnapshot.changed(local,listOf(row("MAIL.INVALID","alice")))}
    }
    @Test fun exactRustUnicodeTrimButOnlyAsciiHostCase(){
        denied{CredentialSnapshot(listOf(file(row(),row("\u2003MAIL.INVALID\u202f","\u00a0alice\u3000"))))}
        // Rust to_ascii_lowercase does NOT equate non-ASCII dotted I.
        val distinct=CredentialSnapshot(listOf(file(row("İ.invalid"),row("i.invalid")))).merge(emptyList())
        assertEquals(2,distinct.size)
        // Zero width space is not Rust White_Space and must not be stripped.
        assertEquals(2,CredentialSnapshot(listOf(file(row(),row("\u200bmail.invalid")))).merge(emptyList()).size)
    }
    @Test fun uniqueLegacyRawIdsAndExactWireTombstoneRemainUnchanged(){
        val raw=row(" MAIL.INVALID "," alice ","fixture")
        val key=CredentialSnapshot.id(raw)
        assertEquals(" MAIL.INVALID " to " alice ",key)
        val snapshot=CredentialSnapshot(listOf(file(raw)))
        assertEquals(key,CredentialSnapshot.id(snapshot.merge(emptyList()).single()))
        val tombstone=snapshot.publish(emptyList(),setOf(key))
        val removed=JSONObject(tombstone.decodeToString()).getJSONArray("removed").getJSONObject(0)
        assertEquals(key,CredentialSnapshot.id(removed))
        assertTrue(CredentialSnapshot(listOf(tombstone)).merge(listOf(raw)).isEmpty())
    }
}
