package app.smallthingz.bettermail

/** Pure host fixture: fake transport returns public synthetic identity only.
 * No Binder, Android, login, token, device, network or actual account. */
fun main(){
    val owner=CenteralOwner("aa".repeat(32),"fixture-provider-1")
    class Fixture:CenteralReadTransport{
        var identityValue=owner
        var generation=owner.generation
        var records=listOf(CenteralDevice("local","Fixture local","android",true,false),
            CenteralDevice("peer","Fixture peer","linux",false,false))
        var state=CenteralSession("session","app.smallthingz.bettermail","peer",
            CenteralPurpose.Credential.protocol,true,true)
        var route=CenteralSessionPeer("session",owner.account,"peer",true)
        var deny:CenteralFailureKind?=null
        var revokeOnSecondList=false
        var lists=0
        val calls=mutableListOf<String>()
        private fun <T> answer(name:String,expected:CenteralOwner,value:T):CenteralOwned<T>{
            check(expected==owner)
            calls.add(name);deny?.let{throw CenteralFailure(it)}
            return CenteralOwned(generation,value)
        }
        override fun identity():CenteralOwner{calls.add("identity");return identityValue}
        override fun devices(owner:CenteralOwner):CenteralOwned<List<CenteralDevice>>{
            lists++
            val snapshot=if(revokeOnSecondList&&lists==2)records.map{if(it.id=="peer")it.copy(revoked=true)else it}else records
            return answer("devices",owner,snapshot)
        }
        override fun session(owner:CenteralOwner,id:String):CenteralOwned<CenteralSession>{check(id=="session");return answer("session",owner,state)}
        override fun sessionPeer(owner:CenteralOwner,id:String):CenteralOwned<CenteralSessionPeer>{check(id=="session");return answer("peer",owner,route)}
    }
    fun fails(kind:CenteralFailureKind,body:()->Unit){
        try{body();error("accepted invalid Centeral receipt")}
        catch(failure:CenteralFailure){check(failure.kind==kind)}
    }
    fun valid(f:Fixture)=CenteralReadClient(f).bind(owner).verifyOwnSession("session","peer",CenteralPurpose.Credential)
    val yes=Fixture()
    val admitted=valid(yes)
    check(admitted.owner==owner&&admitted.localDevice=="local"&&admitted.remoteDevice=="peer"&&admitted.sessionId=="session")
    check(yes.calls==listOf("identity","devices","session","peer","devices"))
    val changed=Fixture().apply{identityValue=owner.copy(generation="different")}
    fails(CenteralFailureKind.OwnerChanged){valid(changed)}
    check(changed.calls==listOf("identity"))
    val wrongAccount=Fixture().apply{identityValue=owner.copy(account="bb".repeat(32))}
    fails(CenteralFailureKind.OwnerChanged){valid(wrongAccount)}
    check(wrongAccount.calls==listOf("identity"))
    val generation=Fixture().apply{this.generation="replacement"}
    fails(CenteralFailureKind.OwnerChanged){valid(generation)}
    check(generation.calls==listOf("identity","devices"))
    val malformed=Fixture().apply{records=records+records.last()}
    fails(CenteralFailureKind.InvalidResponse){valid(malformed)}
    val revoked=Fixture().apply{records=records.map{if(it.id=="peer")it.copy(revoked=true)else it}}
    fails(CenteralFailureKind.Rejected){valid(revoked)}
    val lateRevocation=Fixture().apply{revokeOnSecondList=true}
    fails(CenteralFailureKind.Rejected){valid(lateRevocation)}
    val localRevoked=Fixture().apply{records=records.map{if(it.current)it.copy(revoked=true)else it}}
    fails(CenteralFailureKind.InvalidResponse){valid(localRevoked)}
    val external=Fixture().apply{this.route=this.route.copy(account="cc".repeat(32))}
    fails(CenteralFailureKind.Rejected){valid(external)}
    val foreignApp=Fixture().apply{state=state.copy(ownerApp="different.app")}
    fails(CenteralFailureKind.Rejected){valid(foreignApp)}
    val wrongProtocol=Fixture().apply{state=state.copy(protocol=CenteralPurpose.Sync.protocol)}
    fails(CenteralFailureKind.Rejected){valid(wrongProtocol)}
    val noOwnTarget=Fixture().apply{state=state.copy(targetOwnDevice=null)}
    fails(CenteralFailureKind.Rejected){valid(noOwnTarget)}
    val wrongTarget=Fixture().apply{state=state.copy(targetOwnDevice="local")}
    fails(CenteralFailureKind.Rejected){valid(wrongTarget)}
    val incoming=Fixture().apply{state=state.copy(targetOwnDevice="local");this.route=this.route.copy(initiatedByLocal=false)}
    check(valid(incoming).remoteDevice=="peer")
    val closed=Fixture().apply{state=state.copy(open=false)}
    fails(CenteralFailureKind.Rejected){valid(closed)}
    val unreliable=Fixture().apply{state=state.copy(reliable=false)}
    fails(CenteralFailureKind.Rejected){valid(unreliable)}
    val wrongSession=Fixture().apply{this.route=this.route.copy(sessionId="another")}
    fails(CenteralFailureKind.Rejected){valid(wrongSession)}
    val missingPermission=Fixture().apply{deny=CenteralFailureKind.Permission}
    fails(CenteralFailureKind.Permission){valid(missingPermission)}
    check(missingPermission.calls==listOf("identity","devices"))
    check(CenteralReadClient(Fixture()).discover()==owner)
    println("BETTERMAIL_CENTERAL_OWNER_ADMISSION_SYNTHETIC_PASS")
}
