package app.smallthingz.bettermail

import android.content.Context
import android.content.pm.PackageManager
import com.smallthingz.mysync.client.Call
import com.smallthingz.mysync.client.Identity
import com.smallthingz.mysync.client.MailResource
import com.smallthingz.mysync.client.MailDeviceList
import com.smallthingz.mysync.client.MySyncClient
import com.smallthingz.mysync.client.ProviderTrust
import com.smallthingz.mysync.client.Result
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ExecutionException

internal fun preferenceBytes(value: String): JSONArray {
    val bytes = value.encodeToByteArray(throwOnInvalidSequence = true)
    centeralRequire(bytes.size in 1..32768)
    return JSONArray().apply { for (byte in bytes) put(byte.toInt() and 255) }
}

// Empty text is invalid JSON, distinct from a missing key. Skip only the damaged preference.
internal fun preferenceText(bytes: JSONArray): String {
    if (bytes.length() !in 1..32768) return ""
    val data = ByteArray(bytes.length())
    for (i in data.indices) {
        val octet = bytes.opt(i)
        if (octet !is Int || octet !in 0..255) return ""
        data[i] = octet.toByte()
    }
    return try {
        data.decodeToString(throwOnInvalidSequence = true)
    } catch (_: java.nio.charset.CharacterCodingException) { "" }
}

/** Actual shared installed-service client, no legacy ContentResolver.call
 * transport, caller app id, root or bundled native provider. */
internal class AndroidCenteralProvider(
    context:Context, private val approvedSignerSha256:String,
):CenteralReadTransport {
    private val app=context.applicationContext
    private val trust=ProviderTrust(PROVIDER_PACKAGE,approvedSignerSha256)
    private var live:MySyncClient?=null
    init{centeralRequire(app.packageName==APP_ID,CenteralFailureKind.Permission)}

    private fun <T> finish(call:Call<T>):Result<T> = try {call.completion.toCompletableFuture().get()}
        catch(interrupted:InterruptedException){call.cancel();Thread.currentThread().interrupt();throw CenteralFailure(CenteralFailureKind.Uncertain)}
        catch(cancelled:CancellationException){call.cancel();throw cancelled}
        catch(_:ExecutionException){throw CenteralFailure(CenteralFailureKind.Uncertain)}

    private fun fail(result:Result<*>):Nothing=throw CenteralFailure(when(result){
        Result.AccountChanged,Result.OwnerChanged->CenteralFailureKind.OwnerChanged
        Result.Unavailable,Result.TimedOut->CenteralFailureKind.Unavailable
        Result.Cancelled->CenteralFailureKind.Cancelled
        Result.Unknown->CenteralFailureKind.Uncertain
        Result.Rejected->CenteralFailureKind.Rejected
        Result.Absent->CenteralFailureKind.InvalidResponse
        else->CenteralFailureKind.InvalidResponse
    })
    private fun <T> required(call:Call<T>):T=when(val result=finish(call)){
        is Result.Ok->result.value
        else->fail(result)
    }
    private fun <T> absent(call:Call<T>):T?=when(val result=finish(call)){
        is Result.Ok->result.value
        Result.Absent->null
        else->fail(result)
    }
    private fun owner(id:Identity)=CenteralOwner(id.account,id.epoch,id.local).validated()
    fun passIdentity():MySyncPassPolicy.Identity{
        val who=identity()
        return MySyncPassPolicy.Identity(approvedSignerSha256,who.account,requireNotNull(who.local),who.generation)
    }
    override fun identity():CenteralOwner{
        val actual=required(MySyncClient.inspect(app,trust))
        val original=live
        if(original!=null)centeralRequire(original.identity==actual,CenteralFailureKind.OwnerChanged)
        else live=MySyncClient(app,actual,trust)
        return owner(actual)
    }
    private fun bound(expected:CenteralOwner):MySyncClient{
        val client=live ?: run{identity();requireNotNull(live)}
        centeralRequire(owner(client.identity)==expected,CenteralFailureKind.OwnerChanged)
        return client
    }
    private fun strictText(bytes:ByteArray):String=Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        .decode(java.nio.ByteBuffer.wrap(bytes)).toString()

    private fun digest(bytes:ByteArray):String=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}

    fun syncPreferences(context:Context,owner:CenteralOwner,owners:List<Pair<String,String>>,
                        settings:Credentials.SyncSettings,persist:()->Unit):Boolean{
        val client=bound(owner)
        centeralRequire(settings.account==owner.account&&settings.local==owner.local,CenteralFailureKind.OwnerChanged)
        fun clearReceipt(){settings.preferenceKey="";settings.preferenceDigest="";persist()}
        if(settings.preferenceKey.isNotEmpty()||settings.preferenceDigest.isNotEmpty()){
            // Reconcile the exact original admitted key/value only. A missing
            // or different value is not proof that an uncertain write failed.
            centeralRequire(settings.preferenceKey.isNotEmpty()&&centeralAccount(settings.preferenceDigest),CenteralFailureKind.Uncertain)
            val found=absent(client.mailGet(MailResource.Settings,settings.preferenceKey))
            val live=passIdentity()
            val saved=MySyncPassPolicy.SavedBinding(settings.signer,settings.account,settings.local)
            centeralRequire(live.epoch==owner.generation&&MySyncPassPolicy.reconcilesPreference(saved,live,
                settings.preferenceDigest,found?.let(::digest)),CenteralFailureKind.Uncertain)
            clearReceipt()
            return false // This pass reconciled only the original receipt.
        }
        required(client.mailRegisterResource(MailResource.Settings))
        return syncMailPreferences(context,owner.account,owners,read={key->
            absent(client.mailGet(MailResource.Settings,key))?.let(::strictText)
        },write={key,value->
            val bytes=value.toByteArray(Charsets.UTF_8)
            centeralRequire(identity()==owner,CenteralFailureKind.OwnerChanged)
            settings.preferenceKey=key;settings.preferenceDigest=digest(bytes);persist()
            try { required(client.mailPut(MailResource.Settings,key,bytes)) }
            catch(failure:CenteralFailure){
                if(failure.kind in listOf(CenteralFailureKind.Unavailable,CenteralFailureKind.Cancelled,CenteralFailureKind.Rejected)) clearReceipt()
                throw failure
            }
            try{centeralRequire(identity()==owner,CenteralFailureKind.Uncertain)}
            catch(_:Exception){throw CenteralFailure(CenteralFailureKind.Uncertain)}
            clearReceipt()
        })
    }
    fun registerCredentials(owner:CenteralOwner){
        val client=bound(owner)
        required(client.mailRegisterApp())
        required(client.mailRegisterResource(MailResource.Credentials))
    }
    fun publishCredentials(owner:CenteralOwner,key:String,plain:ByteArray,initialSeed:Boolean,beforePut:(String)->Unit){
        val client=bound(owner)
        centeralRequire(key==deviceKey(client.identity.local)&&plain.size in 1..32768)
        val encrypted=required(client.mailSeal(plain))
        centeralRequire(encrypted.size in 46..32814 && encrypted.copyOfRange(0,6).contentEquals("CTRAP1".toByteArray()))
        // Only the sealed ciphertext digest is retained. Not an offline
        // password verifier or an additional encryption layer.
        beforePut(digest(encrypted))
        if(initialSeed)required(client.mailSeedCredentials(key,encrypted))
        else required(client.mailPut(MailResource.Credentials,key,encrypted))
    }
    fun readCredentialCipher(owner:CenteralOwner,key:String):ByteArray?{
        centeralRequire(credentialKey(key))
        val encrypted=absent(bound(owner).mailGet(MailResource.Credentials,key))?:return null
        centeralRequire(encrypted.size in 46..32814&&encrypted.copyOfRange(0,6).contentEquals("CTRAP1".toByteArray()))
        return encrypted
    }
    fun credentialCipherDigest(encrypted:ByteArray):String=digest(encrypted)
    fun openCredentialCipher(owner:CenteralOwner,encrypted:ByteArray):ByteArray{
        centeralRequire(encrypted.size in 46..32814&&encrypted.copyOfRange(0,6).contentEquals("CTRAP1".toByteArray()))
        return required(bound(owner).mailOpen(encrypted)).also{centeralRequire(it.size in 1..32768)}
    }
    fun readCredentials(owner:CenteralOwner,key:String):ByteArray?=
        readCredentialCipher(owner,key)?.let{openCredentialCipher(owner,it)}
    private fun metadata(call:Call<ByteArray>,owner:CenteralOwner):JSONObject{
        val value=JSONObject(strictText(required(call)))
        centeralRequire(value.optString("provider_generation")==owner.generation,CenteralFailureKind.OwnerChanged)
        return value
    }
    private fun data(result:JSONObject,type:String):Any{
        centeralRequire(result.opt("result")==type)
        return result.opt("data")?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    }
    private fun objectData(result:JSONObject,type:String):JSONObject=
        data(result,type) as? JSONObject?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    private fun string(o:JSONObject,key:String):String=
        o.opt(key) as? String?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    private fun bool(o:JSONObject,key:String):Boolean=
        o.opt(key) as? Boolean?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    private fun <T> owned(result:JSONObject,value:T)=CenteralOwned(string(result,"provider_generation"),value)

    private fun decodedDevices(response:JSONObject,owner:CenteralOwner):CenteralOwned<List<CenteralDevice>>{
        val rows=data(response,"devices") as? JSONArray?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
        centeralRequire(rows.length()<=256)
        val devices=List(rows.length()){index->
            val row=rows.optJSONObject(index)?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
            CenteralDevice(string(row,"id"),string(row,"name"),string(row,"platform"),bool(row,"current"),bool(row,"revoked"))
        }
        centeralRequire(devices.filter{it.current&&!it.revoked}.singleOrNull()?.id==owner.local,CenteralFailureKind.OwnerChanged)
        return owned(response,devices)
    }
    override fun devices(owner:CenteralOwner)=decodedDevices(metadata(bound(owner).mailDevices(MailDeviceList.Own),owner),owner)
    fun credentialDevices(owner:CenteralOwner)=decodedDevices(metadata(bound(owner).mailDevices(MailDeviceList.AppData),owner),owner)
    override fun session(owner:CenteralOwner,id:String):CenteralOwned<CenteralSession>{
        val response=metadata(bound(owner).mailSession(id),owner)
        val state=objectData(response,"session")
        val target=state.optJSONObject("target")?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
        val own=if(target.opt("type")=="device")string(target,"device_id") else null
        return owned(response,CenteralSession(string(state,"id"),string(state,"owner_app"),own,
            string(state,"protocol"),string(state,"transport")=="reliable_stream",string(state,"status")=="open"))
    }
    override fun sessionPeer(owner:CenteralOwner,id:String):CenteralOwned<CenteralSessionPeer>{
        val response=metadata(bound(owner).mailSessionPeer(id),owner)
        val peer=objectData(response,"session_peer")
        return owned(response,CenteralSessionPeer(string(peer,"session_id"),string(peer,"account_public_key"),
            string(peer,"device_id"),bool(peer,"initiated_by_local")))
    }
    companion object{
        private const val APP_ID="app.smallthingz.bettermail"
        private const val PROVIDER_PACKAGE="com.smallthingz.centeral"
        internal const val PERMISSION=MySyncClient.OWN_DATA_PERMISSION
        internal const val DEVICE_PREFIX="vault-device-v2:"
        internal fun deviceKey(id:String):String{
            centeralRequire(centeralOpaque(id))
            return DEVICE_PREFIX+id
        }
        private fun credentialKey(key:String)=key=="vault-v1"||key=="vault-desktop-v1"||
            (key.startsWith(DEVICE_PREFIX)&&centeralOpaque(key.removePrefix(DEVICE_PREFIX)))
        /** UI may present this public certificate digest for explicit review.
         * It neither grants the dangerous permission nor calls the Provider.
         * Only a single currently installed signer is accepted; no automatic
         * trust-on-first-use or silent signer replacement. */
        fun currentSigner(context:Context):String{
            val info=try{context.packageManager.getPackageInfo(PROVIDER_PACKAGE,PackageManager.GET_SIGNING_CERTIFICATES)}
                catch(_:PackageManager.NameNotFoundException){throw CenteralFailure(CenteralFailureKind.Unavailable)}
            val signers=info.signingInfo?.apkContentsSigners
            centeralRequire(signers!=null&&signers.size==1,CenteralFailureKind.Permission)
            val digest=MessageDigest.getInstance("SHA-256").digest(requireNotNull(signers)[0].toByteArray())
            return digest.joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
        }
    }
}
