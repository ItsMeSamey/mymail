package app.smallthingz.bettermail

import android.app.Application
import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36], application=Application::class)
class CredentialSyncStatusTest {
    @Test fun unchangedSuccessAndFailureDoNotCreateEditorsAndEachTransitionIsDurable() {
        val prefs=RuntimeEnvironment.getApplication().getSharedPreferences("fixture-sync-status",0)
        val writer=CredentialSyncStatusWriter();var edits=0
        val counted=object : SharedPreferences by prefs {
            override fun edit(): SharedPreferences.Editor { ++edits; return prefs.edit() }
        }
        repeat(20){assertNull(writer.record(counted,null,null))};assertEquals(0,edits)
        assertNull(writer.record(counted,"Unavailable","read"))
        repeat(20){assertNull(writer.record(counted,"Unavailable","read"))}
        assertEquals(1,edits);assertEquals("Unavailable",prefs.getString("failure",null))
        assertNull(writer.record(counted,"Unavailable","write"))
        assertEquals(2,edits);assertEquals("write",prefs.getString("step",null))
        assertNull(writer.record(counted,null,null))
        repeat(20){assertNull(writer.record(counted,null,null))}
        assertEquals(3,edits);assertTrue(prefs.all.isEmpty())
    }
    @Test fun uncertainCommitCannotBeMistakenForDurableNoopAndBadTypeIsExact() {
        val prefs=RuntimeEnvironment.getApplication().getSharedPreferences("fixture-sync-status-uncertain",0)
        val writer=CredentialSyncStatusWriter();var edits=0;var fail=true
        val uncertain=object : SharedPreferences by prefs {
            override fun edit(): SharedPreferences.Editor {
                ++edits;val original=prefs.edit()
                return object : SharedPreferences.Editor by original {
                    override fun putString(key:String,value:String?):SharedPreferences.Editor {original.putString(key,value);return this}
                    override fun clear():SharedPreferences.Editor {original.clear();return this}
                    override fun commit():Boolean { val result=original.commit();return result && !fail }
                }
            }
        }
        assertEquals(CredentialSyncStatusFault.COMMIT,writer.record(uncertain,"Unavailable","read"))
        assertEquals("Unavailable",prefs.getString("failure",null));assertEquals(1,edits)
        fail=false;assertNull(writer.record(uncertain,"Unavailable","read"));assertEquals(2,edits)
        assertNull(writer.record(uncertain,"Unavailable","read"));assertEquals(2,edits)
        fail=true;assertEquals(CredentialSyncStatusFault.COMMIT,writer.record(uncertain,null,null));assertTrue(prefs.all.isEmpty())
        fail=false;assertNull(writer.record(uncertain,null,null));assertEquals(4,edits)
        assertNull(writer.record(uncertain,null,null));assertEquals(4,edits)
        assertTrue(prefs.edit().putInt("failure",1).commit())
        assertEquals(CredentialSyncStatusFault.INVALID,writer.record(uncertain,"Unavailable","read"));assertEquals(4,edits)
    }
}
