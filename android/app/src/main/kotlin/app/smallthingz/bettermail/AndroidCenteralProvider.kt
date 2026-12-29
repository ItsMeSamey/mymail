package app.smallthingz.bettermail

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest

// Centeral transports a JSON value as an array of unsigned UTF-8 bytes.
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

/** Independent implementation of documented Centeral Binder request contract.
 * Owner-pinned requests, including encrypted snapshots for the account-only resource. */
internal class AndroidCenteralProvider(
    context:Context,private val approvedSignerSha256:String,
):CenteralEnrollmentTransport{
    private fun command(owner:CenteralOwner,request:JSONObject,expected:String){
            providerCall(request.toString(),owner){response->
                val reply=JSONObject(response)
                centeralRequire(reply.optString("provider_generation")==owner.generation,CenteralFailureKind.OwnerChanged)
                centeralRequire(reply.optString("result")==expected,CenteralFailureKind.Rejected)
            }
        }
    fun syncPreferences(context: Context, owner: CenteralOwner, owners: List<Pair<String, String>>): Boolean {
        command(owner, JSONObject().put("operation","register_resource").put("id",SETTINGS_RESOURCE)
            .put("display_name","BetterMail settings").put("kind","key_value")
            .put("metadata",JSONObject().put("centeral.access_scope","account_only_v1")), "resource")
        return syncMailPreferences(context, owner.account, owners, read = { key ->
            val request = JSONObject().put("operation","kv_get").put("resource_id",SETTINGS_RESOURCE).put("key",key)
            providerCall(request.toString(),owner) { response ->
                val reply = JSONObject(response)
                centeralRequire(reply.optString("provider_generation") == owner.generation, CenteralFailureKind.OwnerChanged)
                centeralRequire(reply.optString("result") == "value", CenteralFailureKind.Rejected)
                if (reply.opt("data") === JSONObject.NULL) return@providerCall null
                reply.optJSONArray("data")?.let(::preferenceText) ?: ""
            }
        }, write = { key, value ->
            command(owner, JSONObject().put("operation","kv_put").put("resource_id",SETTINGS_RESOURCE)
                .put("key",key).put("value",preferenceBytes(value)), "applied")
        })
    }

    fun registerCredentials(owner: CenteralOwner) {
        // MySync includes the original display name in its registration check.
        command(owner,JSONObject().put("operation","register_app").put("display_name","BetterMail")
            .put("protocols",JSONArray().put("bettermail.sync.v1").put("bettermail.auth.v1")),"app")
        command(owner,JSONObject().put("operation","register_resource")
            .put("id","account-only-v1:bettermail-credentials")
            .put("display_name","BetterMail credentials")
            .put("kind","key_value")
            .put("metadata",JSONObject().put("centeral.access_scope","account_only_v1")),"resource")
    }

    private fun transform(owner:CenteralOwner, operation:String, input:ByteArray):ByteArray = providerCall(
        JSONObject().put("operation",operation).put("resource_id","account-only-v1:bettermail-credentials")
            .put("value",JSONArray().also { bytes -> input.forEach { bytes.put(it.toInt() and 255) } }).toString(),owner){response->
        val reply=JSONObject(response)
        centeralRequire(reply.optString("provider_generation")==owner.generation,CenteralFailureKind.OwnerChanged)
        centeralRequire(reply.optString("result")=="value",CenteralFailureKind.Rejected)
        val values=reply.optJSONArray("data") ?:throw CenteralFailure(CenteralFailureKind.Unavailable)
        centeralRequire(values.length() in 1..(32768+46))
        ByteArray(values.length()){index->
            val number=values.getInt(index)
            centeralRequire(number in 0..255)
            number.toByte()
        }
    }

    fun publishCredentials(owner:CenteralOwner, key:String, plain:ByteArray){
        centeralRequire(credentialKey(key))
        centeralRequire(plain.size in 1..32768)
        val encrypted=transform(owner,"seal_app_data",plain)
        centeralRequire(encrypted.size in 46..32814 && encrypted.copyOfRange(0,6).contentEquals("CTRAP1".toByteArray()))
        val bytes=JSONArray()
        encrypted.forEach{bytes.put(it.toInt() and 255)}
        command(owner,JSONObject().put("operation","kv_put")
            .put("resource_id","account-only-v1:bettermail-credentials")
            .put("key",key).put("value",bytes),"applied")
    }
    fun readCredentials(owner:CenteralOwner, key:String):ByteArray? {
        centeralRequire(credentialKey(key))
        return providerCall(
        JSONObject().put("operation","kv_get")
            .put("resource_id","account-only-v1:bettermail-credentials")
            .put("key",key).toString(),owner){response->
        val reply=JSONObject(response)
        centeralRequire(reply.optString("provider_generation")==owner.generation,CenteralFailureKind.OwnerChanged)
        centeralRequire(reply.optString("result")=="value",CenteralFailureKind.Rejected)
        if (reply.opt("data") === JSONObject.NULL) return@providerCall null
        val values=reply.optJSONArray("data") ?:throw CenteralFailure(CenteralFailureKind.Unavailable)
        centeralRequire(values.length() in 46..32814)
        val encrypted=ByteArray(values.length()){index->
            val number=values.getInt(index)
            centeralRequire(number in 0..255)
            number.toByte()
        }.also { centeralRequire(it.copyOfRange(0,6).contentEquals("CTRAP1".toByteArray())) }
        transform(owner,"open_app_data",encrypted).also { centeralRequire(it.size in 1..32768) }
    } }
    private val app=context.applicationContext
    init{
        centeralRequire(app.packageName==APP_ID,CenteralFailureKind.Permission)
        centeralRequire(centeralAccount(approvedSignerSha256),CenteralFailureKind.Permission)
    }

    private fun verifyProvider(){
        centeralRequire(app.checkSelfPermission(PERMISSION)==PackageManager.PERMISSION_GRANTED,CenteralFailureKind.Permission)
        val info=app.packageManager.resolveContentProvider(AUTHORITY,0)
            ?:throw CenteralFailure(CenteralFailureKind.Unavailable)
        centeralRequire(info.packageName==PROVIDER_PACKAGE&&info.exported&&info.enabled&&info.applicationInfo.enabled&&
            info.readPermission==PERMISSION&&info.writePermission==PERMISSION,CenteralFailureKind.Permission)
        centeralRequire(currentSigner(app)==approvedSignerSha256,CenteralFailureKind.OwnerChanged)
    }

    private fun call(operation:String,owner:CenteralOwner?=null,sessionId:String?=null):JSONObject{
        // No arbitrary JSON/operation forwarding: only fixed harmless reads.
        centeralRequire(operation in READS)
        centeralRequire((owner==null)==(operation=="get_identity"))
        centeralRequire((sessionId!=null)==(operation in SESSION_READS))
        sessionId?.let{centeralRequire(centeralOpaque(it))}
        val request=JSONObject().put("operation",operation)
        if(sessionId!=null)request.put("session_id",sessionId)
        return providerCall(request.toString(),owner){ response ->
            val value=JSONObject(response)
            if(value.opt("result")=="error"){
                val code=value.optJSONObject("data")?.opt("code") as? String
                throw CenteralFailure(when(code){
                    "account_changed","provider_changed"->CenteralFailureKind.OwnerChanged
                    "permission_denied"->CenteralFailureKind.Permission
                    "not_found"->CenteralFailureKind.Unavailable
                    else->CenteralFailureKind.Rejected
                })
            }
            val generation=string(value,"provider_generation")
            centeralRequire(centeralOpaque(generation))
            if(owner!=null)centeralRequire(generation==owner.generation,CenteralFailureKind.OwnerChanged)
            value
        }
    }

    /** The one existing signer/permission-verified Binder channel. The raw
     * method is private; callers can issue fixed reads, enrollment controls,
     * and encrypted credential sync commands. */
    private fun <T> providerCall(request:String,owner:CenteralOwner?,decode:(String)->T):T{
        val method=if(owner==null) "request" else "request_for_owner"
        val extras=Bundle().apply{
            putString("app_id",APP_ID)
            putString("request",request)
            if(owner!=null){
                putString("expected_account",owner.account)
                putString("expected_provider_generation",owner.generation)
            }
        }
        try{
            verifyProvider()
            val response=app.contentResolver.call(URI,method,null,extras)?.getString("response")
                ?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
            centeralRequire(response.length<=MAX_RESPONSE)
            // Both decoders check the actual response generation. Never
            // infer it from the request or retry against a new owner.
            val value=decode(response)
            // Recheck exact package/signer after the Binder transaction too.
            verifyProvider()
            return value
        }catch(cancelled:CancellationException){throw cancelled}
        catch(failure:CenteralFailure){throw failure}
        catch(_:SecurityException){throw CenteralFailure(CenteralFailureKind.Permission)}
        catch(_:JSONException){throw CenteralFailure(CenteralFailureKind.InvalidResponse)}
        catch(_:Exception){throw CenteralFailure(CenteralFailureKind.Unavailable)}
    }

    override fun enrollment(owner:CenteralOwner,command:CenteralEnrollmentCommand):CenteralOwned<CenteralEnrollmentReply>{
        owner.validated()
        centeralRequire(centeralAccount(owner.generation),CenteralFailureKind.OwnerChanged)
        return providerCall(CenteralEnrollmentWire.encode(command),owner){ CenteralEnrollmentWire.decode(it,owner) }
    }

    private fun data(result:JSONObject,type:String):Any{
        centeralRequire(result.opt("result")==type)
        return result.opt("data") ?: throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    }
    private fun objectData(result:JSONObject,type:String):JSONObject=
        data(result,type) as? JSONObject ?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    private fun string(objectValue:JSONObject,key:String):String=
        objectValue.opt(key) as? String ?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    private fun bool(objectValue:JSONObject,key:String):Boolean=
        objectValue.opt(key) as? Boolean ?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    private fun <T> owned(result:JSONObject,value:T)=CenteralOwned(string(result,"provider_generation"),value)

    override fun identity():CenteralOwner{
        val response=call("get_identity")
        return CenteralOwner(string(objectData(response,"identity"),"public_key"),
            string(response,"provider_generation")).validated()
    }
    private fun decodedDevices(response:JSONObject):CenteralOwned<List<CenteralDevice>>{
        val rows=data(response,"devices") as? JSONArray ?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
        centeralRequire(rows.length()<=256)
        val devices=List(rows.length()){index->
            val row=rows.optJSONObject(index) ?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
            CenteralDevice(string(row,"id"),string(row,"name"),string(row,"platform"),bool(row,"current"),bool(row,"revoked"))
        }
        return owned(response,devices)
    }
    override fun devices(owner:CenteralOwner)=decodedDevices(call("list_devices",owner))
    fun credentialDevices(owner:CenteralOwner)=decodedDevices(call("list_app_data_devices",owner))
    override fun session(owner:CenteralOwner,id:String):CenteralOwned<CenteralSession>{
        val response=call("get_session",owner,id)
        val state=objectData(response,"session")
        val target=state.optJSONObject("target") ?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
        val own=if(target.opt("type")=="device")string(target,"device_id") else null
        return owned(response,CenteralSession(string(state,"id"),string(state,"owner_app"),own,
            string(state,"protocol"),string(state,"transport")=="reliable_stream",string(state,"status")=="open"))
    }
    override fun sessionPeer(owner:CenteralOwner,id:String):CenteralOwned<CenteralSessionPeer>{
        val response=call("get_session_peer",owner,id)
        val peer=objectData(response,"session_peer")
        return owned(response,CenteralSessionPeer(string(peer,"session_id"),string(peer,"account_public_key"),
            string(peer,"device_id"),bool(peer,"initiated_by_local")))
    }

    companion object{
        private const val APP_ID="app.smallthingz.bettermail"
        private const val PROVIDER_PACKAGE="com.smallthingz.centeral"
        private const val AUTHORITY=PROVIDER_PACKAGE+".ipc"
        internal const val PERMISSION=PROVIDER_PACKAGE+".permission.USE_PROVIDER"
        private val URI=Uri.parse("content://"+AUTHORITY)
        private val READS=setOf("get_identity","list_devices","list_app_data_devices","get_session","get_session_peer")
        private val SESSION_READS=setOf("get_session","get_session_peer")
        private const val MAX_RESPONSE=262144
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
