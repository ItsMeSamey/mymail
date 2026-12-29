package app.smallthingz.bettermail

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.os.Bundle
import android.os.Process
import com.smallthingz.mysync.client.MailResource
import com.smallthingz.mysync.client.MySyncClient
import com.smallthingz.mysync.client.ProviderTrust
import com.smallthingz.mysync.client.Result
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest

/** Test APK only. The target's real Binder package/signer and worker are
 * used. Run in a separately provisioned, empty synthetic Android user;
 * refuse the primary user or an unexpected actual MySync identity. */
class MyMailMode11Instrumentation:Instrumentation(){
    private lateinit var arguments:Bundle
    override fun onCreate(args:Bundle?){
        super.onCreate(args)
        arguments=Bundle(args?:Bundle.EMPTY)
        start()
    }
    override fun onStart(){
        val result=Bundle()
        try{
            check(arguments.getString("fixture")=="owned-mymail-synthetic")
            check(Process.myUid()>=100000){"Fixture requires a separate Android user"}
            val expectedAccount=requireNotNull(arguments.getString("account"))
            val expectedLocal=requireNotNull(arguments.getString("local"))
            check(centeralAccount(expectedAccount)&&centeralAccount(expectedLocal))
            val context=targetContext.applicationContext as Application
            check(context.packageName=="app.smallthingz.bettermail")
            runBlocking(Dispatchers.Main){exercise(context,expectedAccount,expectedLocal)}
            result.putString("status","MYMAIL_ACTUAL_MODE11_SYNTHETIC_PASS")
            finish(Activity.RESULT_OK,result)
        }catch(failure:Throwable){
            // Fixture diagnostics contain no login rows or identity values.
            result.putString("status","MYMAIL_ACTUAL_MODE11_SYNTHETIC_FAIL")
            result.putString("failure",failure.javaClass.simpleName)
            finish(Activity.RESULT_CANCELED,result)
        }
    }

    private suspend fun exercise(app:Application,account:String,local:String){
        val model=MailModel(app)
        val vault=Credentials(app)
        val reviewed=model.discoverMySyncReview()
        check(reviewed.account==account&&reviewed.local==local)
        // Only now read the dedicated synthetic app's empty local store.
        withContext(MailEngine.worker){
            check(vault.accounts().isEmpty()&&vault.syncSettings()==null)
            vault.save(listOf(JSONObject().put("host","imap.fixture.invalid")
                .put("user","owned-fixture@example.invalid").put("password","android-fixture-only"),
                JSONObject().put("host","imap.fixture.invalid").put("user","second@example.invalid").put("password","second-test-only")))
        }
        val invalid=reviewed.copy(epoch=if(reviewed.epoch=="f".repeat(64))"e".repeat(64) else "f".repeat(64))
        check(runCatching {model.confirmMySyncReview(invalid)}.isFailure)
        withContext(MailEngine.worker){check(vault.syncSettings()==null)}
        model.confirmMySyncReview(reviewed)
        // The actual synthetic provider starts with empty credential
        // history. Automatic foreground cannot use the explicit review.
        check(runCatching{model.synchronizeCredentials()}.isFailure)
        withContext(MailEngine.worker){
            val provider=AndroidCenteralProvider(app,reviewed.signer)
            check(provider.readCredentialCipher(provider.identity(),AndroidCenteralProvider.deviceKey(local))==null)
        }
        model.publishCredentialsToCenteral(reviewed.signer)
        check(runCatching{model.publishCredentialsToCenteral(reviewed.signer)}.isFailure)
        val initial=withContext(MailEngine.worker){
            val settings=requireNotNull(vault.syncSettings())
            check(settings.account==account&&settings.local==local&&!settings.uncertain&&settings.pending.isEmpty())
            val provider=AndroidCenteralProvider(app,reviewed.signer)
            val admitted=provider.identity()
            val bytes=requireNotNull(provider.readCredentials(admitted,AndroidCenteralProvider.deviceKey(local)))
            val records=CredentialSnapshot(listOf(bytes)).merge(emptyList())
            check(records.any{it.optString("user")=="owned-fixture@example.invalid"&&it.optString("password")=="android-fixture-only"})
            bytes
        }
        check(app.getSharedPreferences("appearance",0).edit().putInt("theme",2).commit())
        model.synchronizePreferences()
        suspend fun preference():ByteArray = withContext(MailEngine.worker){
            val trust=ProviderTrust("com.smallthingz.centeral",reviewed.signer)
            val inspected=MySyncClient.inspect(app,trust).completion.toCompletableFuture().get()
            val current=(inspected as Result.Ok).value
            check(current.account==account&&current.local==local)
            (MySyncClient(app,current,trust).mailGet(MailResource.Settings,"theme")
                .completion.toCompletableFuture().get() as Result.Ok).value
        }
        check(preference().contentEquals("2".toByteArray()))
        withContext(MailEngine.worker){
            val settings=requireNotNull(vault.syncSettings())
            settings.uncertain=true
            vault.saveSyncSettings(settings)
        }
        check(runCatching {model.synchronizeCredentials()}.isFailure)
        withContext(MailEngine.worker){
            val provider=AndroidCenteralProvider(app,reviewed.signer)
            check(requireNotNull(provider.readCredentials(provider.identity(),AndroidCenteralProvider.deviceKey(local))).contentEquals(initial))
            val settings=requireNotNull(vault.syncSettings())
            check(settings.uncertain)
            // Explicit fixture-only reset of the deliberately simulated
            // uncertainty, not a production reconciliation/clear path.
            settings.uncertain=false;settings.preferenceKey="theme"
            settings.preferenceDigest=digest("1".toByteArray());vault.saveSyncSettings(settings)
        }
        model.synchronizePreferences()
        check(preference().contentEquals("2".toByteArray()))
        withContext(MailEngine.worker){
            val settings=requireNotNull(vault.syncSettings())
            check(settings.preferenceKey=="theme"&&settings.preferenceDigest==digest("1".toByteArray()))
            // Replace the negative synthetic receipt with the exact known
            // applied value, exercising the real read-only reconciliation.
            settings.preferenceDigest=digest("2".toByteArray());vault.saveSyncSettings(settings)
        }
        model.synchronizePreferences()
        withContext(MailEngine.worker){
            val settings=requireNotNull(vault.syncSettings())
            check(settings.preferenceKey.isEmpty()&&settings.preferenceDigest.isEmpty())
        }
        check(preference().contentEquals("2".toByteArray()))
        val oldCipher=withContext(MailEngine.worker){
            val provider=AndroidCenteralProvider(app,reviewed.signer);val owner=provider.identity()
            val cipher=requireNotNull(provider.readCredentialCipher(owner,AndroidCenteralProvider.deviceKey(local)))
            val settings=requireNotNull(vault.syncSettings())
            settings.uncertain=true;settings.credentialKey=AndroidCenteralProvider.deviceKey(local)
            settings.credentialCipherDigest=digest(cipher)
            val records=vault.accounts()
            settings.credentialPending.addAll(CredentialSnapshot.saved(records).keys)
            settings.pending.addAll(settings.credentialPending)
            val changed=records.map{row->if(row.optString("user")=="owned-fixture@example.invalid")
                JSONObject(row.toString()).put("password","newer-test-only") else row}
            vault.save(changed,settings)
            cipher
        }
        // Actual model performs a read-only exact ciphertext reconciliation.
        model.synchronizeCredentials()
        withContext(MailEngine.worker){
            val settings=requireNotNull(vault.syncSettings())
            check(!settings.uncertain&&settings.credentialKey.isEmpty()&&settings.credentialPending.isEmpty())
            check(settings.pending==setOf("imap.fixture.invalid" to "owned-fixture@example.invalid"))
            val provider=AndroidCenteralProvider(app,reviewed.signer)
            check(requireNotNull(provider.readCredentialCipher(provider.identity(),AndroidCenteralProvider.deviceKey(local))).contentEquals(oldCipher))
            check(vault.accounts().any{it.optString("password")=="newer-test-only"})
        }
        // The later normal pass is a genuine new dirty local edit.
        model.synchronizeCredentials()
        withContext(MailEngine.worker){
            val settings=requireNotNull(vault.syncSettings());check(settings.pending.isEmpty())
            val provider=AndroidCenteralProvider(app,reviewed.signer);val owner=provider.identity()
            val current=requireNotNull(provider.readCredentials(owner,AndroidCenteralProvider.deviceKey(local)))
            check(CredentialSnapshot(listOf(current)).merge(emptyList()).any{it.optString("password")=="newer-test-only"})
        }
    }
    private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
}
