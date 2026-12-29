package app.smallthingz.bettermail

/** Read-only narrow Centeral alpha boundary. No network, Android, JSON, or
 * credential data in this pure policy; the actual transport is injected. */
internal enum class CenteralFailureKind(val explanation:String){
    Permission("MySync access is not granted."),
    Unavailable("MySync is unavailable."),
    OwnerChanged("MySync account or provider changed. Review the connection again."),
    InvalidResponse("MySync could not verify the device connection."),
    Rejected("MySync rejected this operation."),
    Uncertain("MySync operation status unknown. Reconcile the original change before retrying."),
    Cancelled("MySync operation cancelled."),
    EmptyUnconfirmed("MySync has no confirmed credential data yet. Review the original connection before initializing.")
}

internal class CenteralFailure(val kind:CenteralFailureKind):IllegalStateException(kind.explanation)

internal fun centeralRequire(ok:Boolean,kind:CenteralFailureKind=CenteralFailureKind.InvalidResponse){
    if(!ok)throw CenteralFailure(kind)
}

internal fun centeralOpaque(value:String,limit:Int=1024):Boolean =
    value.isNotEmpty() && value.length<=limit && value.none{it.isISOControl()}

internal fun centeralAccount(value:String):Boolean =
    value.length==64 && value.all{it in '0'..'9' || it in 'a'..'f'}

internal data class CenteralOwner(val account:String,val generation:String,val local:String?=null){
    fun validated():CenteralOwner{
        centeralRequire(centeralAccount(account) && centeralOpaque(generation) && (local==null||centeralAccount(local)))
        return this
    }
    override fun toString()="CenteralOwner(<redacted>)"
}
internal data class CenteralDevice(val id:String,val name:String,val platform:String,val current:Boolean,val revoked:Boolean){
    override fun toString()="CenteralDevice(<redacted>)"
}
internal data class CenteralOwned<T>(val generation:String,val value:T)

internal data class CenteralSession(
    val id:String,val ownerApp:String,val targetOwnDevice:String?,val protocol:String,
    val reliable:Boolean,val open:Boolean,
){
    override fun toString()="CenteralSession(<redacted>)"
}
internal data class CenteralSessionPeer(
    val sessionId:String,val account:String,val deviceId:String,val initiatedByLocal:Boolean,
){
    override fun toString()="CenteralSessionPeer(<redacted>)"
}
internal enum class CenteralPurpose(val protocol:String){
    Sync("bettermail.sync.v1"),Credential("bettermail.auth.v1")
}
internal data class CenteralOwnRoute(
    val owner:CenteralOwner,val sessionId:String,val localDevice:String,val remoteDevice:String,
){
    override fun toString()="CenteralOwnRoute(<redacted>)"
}

/** Only these four reads exist; there is no arbitrary Provider operation,
 * pairing action, vault export, route activation, peer send, or write method. */
internal interface CenteralReadTransport {
    fun identity():CenteralOwner
    fun devices(owner:CenteralOwner):CenteralOwned<List<CenteralDevice>>
    fun session(owner:CenteralOwner,id:String):CenteralOwned<CenteralSession>
    fun sessionPeer(owner:CenteralOwner,id:String):CenteralOwned<CenteralSessionPeer>
}

internal class CenteralReadClient(private val transport:CenteralReadTransport){
    fun discover():CenteralOwner=transport.identity().validated()

    /** Expected owner must come from explicit user-reviewed discovery.
     * Recheck rather than silently substituting a replacement Provider. */
    fun bind(expected:CenteralOwner):Bound{
        expected.validated()
        centeralRequire(discover()==expected,CenteralFailureKind.OwnerChanged)
        return Bound(transport,expected)
    }

    internal class Bound internal constructor(
        private val transport:CenteralReadTransport,private val owner:CenteralOwner,
    ){
        private fun <T> checked(response:CenteralOwned<T>):T{
            centeralRequire(response.generation==owner.generation,CenteralFailureKind.OwnerChanged)
            return response.value
        }

        fun devices():List<CenteralDevice>{
            val devices=checked(transport.devices(owner))
            centeralRequire(devices.size<=256 && devices.map{it.id}.toSet().size==devices.size &&
                devices.all{centeralOpaque(it.id) && centeralOpaque(it.name,256) && centeralOpaque(it.platform,128)} &&
                devices.count{it.current}==1 && devices.none{it.current&&it.revoked})
            return devices.toList()
        }

        /** This is a read-only identity receipt, NOT permission to move mail or auth.
         * Any later data operation must separately authorize the exact user
         * scope and revalidate Provider/peer/device revocation at admission. */
        fun verifyOwnSession(id:String,remoteId:String,purpose:CenteralPurpose):CenteralOwnRoute{
            centeralRequire(centeralOpaque(id)&&centeralOpaque(remoteId))
            fun peers(records:List<CenteralDevice>):Pair<CenteralDevice,CenteralDevice>{
                val local=records.single{it.current}
                val remote=records.singleOrNull{it.id==remoteId}
                    ?:throw CenteralFailure(CenteralFailureKind.Rejected)
                centeralRequire(!remote.current&&!remote.revoked&&remote.id!=local.id,CenteralFailureKind.Rejected)
                return local to remote
            }
            val (local,remote)=peers(devices())
            val state=checked(transport.session(owner,id))
            centeralRequire(state.id==id && state.ownerApp=="app.smallthingz.bettermail" &&
                state.protocol==purpose.protocol && state.reliable && state.open &&
                state.targetOwnDevice!=null,CenteralFailureKind.Rejected)
            val peer=checked(transport.sessionPeer(owner,id))
            centeralRequire(peer.sessionId==id && peer.account==owner.account && peer.deviceId==remote.id &&
                state.targetOwnDevice==(if(peer.initiatedByLocal)remote.id else local.id),CenteralFailureKind.Rejected)
            // Device revocation/owner changes can happen between reads. The
            // final same-generation device snapshot must still admit this pair.
            val (verifiedLocal,verifiedRemote)=peers(devices())
            centeralRequire(verifiedLocal.id==local.id&&verifiedRemote.id==remote.id,CenteralFailureKind.OwnerChanged)
            return CenteralOwnRoute(owner,id,local.id,remote.id)
        }
    }
}
