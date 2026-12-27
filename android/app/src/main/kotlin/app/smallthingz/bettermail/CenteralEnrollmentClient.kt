package app.smallthingz.bettermail

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.IOException
import java.io.StringReader
import java.io.StringWriter
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicBoolean

/** Independent typed IPC metadata. No native SDK link, OAuth payload,
 * generic session fallback, record send, or app key grant. */
internal enum class CenteralEnrollmentRole(val wire:String){ Initiator("initiator"),Responder("responder") }
internal enum class CenteralEnrollmentDirection(val wire:String){ InitiatorSends("initiator_sends"),InitiatorReceives("initiator_receives") }
internal enum class CenteralEnrollmentPhase(val wire:String){ Offered("offered"),LocalAccepted("local_accepted"),PeerAccepted("peer_accepted"),Retired("retired") }
private const val ENROLLMENT_APP="app.smallthingz.bettermail"
private fun generation(value:String)=value.length==32&&value.all{it in '0'..'9'||it in 'a'..'f'}
private fun requireWire(ok:Boolean)=centeralRequire(ok,CenteralFailureKind.InvalidResponse)

internal data class CenteralEnrollmentOperation(val namespace:String,val sequence:ULong){
    init{requireWire(generation(namespace)&&sequence>0uL)}
    override fun toString()="EnrollmentOperation(<redacted>)"
}
internal data class CenteralEnrollmentAdmission(val account:String,val localDevice:String,val ownerEpoch:String,
    val providerInstance:String,val appId:String,val registrationRevision:String,val peerDevice:String,
    val transportGeneration:ULong,val localPolicyRevision:ULong,val role:CenteralEnrollmentRole){
    init{requireWire(centeralAccount(account)&&centeralAccount(localDevice)&&centeralAccount(peerDevice)&&localDevice!=peerDevice&&
        (ownerEpoch.isEmpty()||generation(ownerEpoch))&&generation(providerInstance)&&appId==ENROLLMENT_APP&&
        registrationRevision.toByteArray(Charsets.UTF_8).size in 1..256&&transportGeneration>0uL&&
        localPolicyRevision in 1uL..Long.MAX_VALUE.toULong())}
    override fun toString()="EnrollmentAdmission(<redacted>)"
}
internal data class CenteralEnrollmentProposal(val id:String,val appId:String,val initiatorDevice:String,val responderDevice:String,
    val operation:CenteralEnrollmentOperation,val direction:CenteralEnrollmentDirection){
    init{requireWire(generation(id)&&appId==ENROLLMENT_APP&&centeralAccount(initiatorDevice)&&centeralAccount(responderDevice)&&initiatorDevice!=responderDevice)}
    fun matches(a:CenteralEnrollmentAdmission)=if(a.role==CenteralEnrollmentRole.Initiator)
        initiatorDevice==a.localDevice&&responderDevice==a.peerDevice else initiatorDevice==a.peerDevice&&responderDevice==a.localDevice
    override fun toString()="EnrollmentProposal(<redacted>)"
}
internal data class CenteralEnrollmentReceipt(val admission:CenteralEnrollmentAdmission,val proposal:CenteralEnrollmentProposal,
    val localReview:String,val peerReview:String?,val phase:CenteralEnrollmentPhase){
    init{
        requireWire(proposal.matches(admission)&&generation(admission.ownerEpoch)&&generation(localReview)&&(peerReview==null||generation(peerReview)))
        requireWire(if(admission.role==CenteralEnrollmentRole.Responder) peerReview==null&&phase in setOf(CenteralEnrollmentPhase.LocalAccepted,CenteralEnrollmentPhase.Retired)
            else when(phase){CenteralEnrollmentPhase.Offered->peerReview==null;CenteralEnrollmentPhase.PeerAccepted->peerReview!=null;CenteralEnrollmentPhase.Retired->true;else->false})
    }
    override fun toString()="EnrollmentReceipt(<redacted>)"
}
internal data class CenteralDormantEnrollment(val account:String,val ownerEpoch:String,val originalProvider:String,val registrationRevision:String,
    val originalPolicyRevision:ULong,val proposal:CenteralEnrollmentProposal,val localReview:String,val peerReview:String?,val phase:CenteralEnrollmentPhase){
    init{requireWire(centeralAccount(account)&&generation(ownerEpoch)&&generation(originalProvider)&&registrationRevision.toByteArray(Charsets.UTF_8).size in 1..256&&
        originalPolicyRevision in 1uL..Long.MAX_VALUE.toULong()&&generation(localReview)&&(peerReview==null||generation(peerReview))&&
        when(phase){CenteralEnrollmentPhase.Offered,CenteralEnrollmentPhase.LocalAccepted->peerReview==null;CenteralEnrollmentPhase.PeerAccepted->peerReview!=null;CenteralEnrollmentPhase.Retired->true})}
    fun matches(a:CenteralEnrollmentAdmission)=account==a.account&&ownerEpoch==a.ownerEpoch&&originalProvider==a.providerInstance&&
        registrationRevision==a.registrationRevision&&originalPolicyRevision==a.localPolicyRevision&&proposal.matches(a)&&
        (if(a.role==CenteralEnrollmentRole.Initiator)phase!=CenteralEnrollmentPhase.LocalAccepted else phase in setOf(CenteralEnrollmentPhase.LocalAccepted,CenteralEnrollmentPhase.Retired)&&peerReview==null)
    override fun toString()="DormantEnrollment(<redacted>)"
}

internal sealed class CenteralEnrollmentCommand{
    data class Capture(val peer:String,val role:CenteralEnrollmentRole):CenteralEnrollmentCommand(){init{requireWire(centeralAccount(peer))}}
    data class PrepareOwner(val expected:CenteralEnrollmentAdmission):CenteralEnrollmentCommand(){init{requireWire(expected.ownerEpoch.isEmpty())}}
    data class Pending(val expected:CenteralEnrollmentAdmission):CenteralEnrollmentCommand(){init{requireWire(expected.role==CenteralEnrollmentRole.Responder)}}
    data class Offer(val expected:CenteralEnrollmentAdmission,val operation:CenteralEnrollmentOperation,val direction:CenteralEnrollmentDirection):CenteralEnrollmentCommand(){init{requireWire(expected.role==CenteralEnrollmentRole.Initiator)}}
    data class Accept(val expected:CenteralEnrollmentAdmission,val proposal:CenteralEnrollmentProposal):CenteralEnrollmentCommand(){init{requireWire(expected.role==CenteralEnrollmentRole.Responder&&proposal.matches(expected))}}
    data class Status(val expected:CenteralEnrollmentAdmission,val id:String):CenteralEnrollmentCommand(){init{requireWire(generation(id))}}
    data class Retire(val receipt:CenteralEnrollmentReceipt):CenteralEnrollmentCommand()
    data class LookupOperation(val original:CenteralEnrollmentAdmission,val operation:CenteralEnrollmentOperation,val direction:CenteralEnrollmentDirection):CenteralEnrollmentCommand(){init{requireWire(original.role==CenteralEnrollmentRole.Initiator)}}
    data class LookupReview(val original:CenteralEnrollmentAdmission,val proposal:CenteralEnrollmentProposal):CenteralEnrollmentCommand(){init{requireWire(original.role==CenteralEnrollmentRole.Responder&&proposal.matches(original))}}
    data class RecoverOperation(val original:CenteralEnrollmentAdmission,val operation:CenteralEnrollmentOperation):CenteralEnrollmentCommand(){init{requireWire(original.role==CenteralEnrollmentRole.Initiator)}}
    data class RecoverReview(val original:CenteralEnrollmentAdmission,val proposal:CenteralEnrollmentProposal):CenteralEnrollmentCommand(){init{requireWire(original.role==CenteralEnrollmentRole.Responder&&proposal.matches(original))}}
    data class RetireRecovered(val receipt:CenteralDormantEnrollment):CenteralEnrollmentCommand()
    final override fun toString()="EnrollmentCommand(<redacted>)"
}
internal sealed class CenteralEnrollmentReply{
    data class Admission(val value:CenteralEnrollmentAdmission):CenteralEnrollmentReply()
    data class Pending(val value:List<CenteralEnrollmentProposal>):CenteralEnrollmentReply()
    data class Receipt(val value:CenteralEnrollmentReceipt):CenteralEnrollmentReply()
    data class Dormant(val value:CenteralDormantEnrollment):CenteralEnrollmentReply()
    final override fun toString()="EnrollmentReply(<redacted>)"
}
/** Exact typed port, not consent. The app actor must use the bound client
 * below for explicit durable operations; no arbitrary request is accepted. */
internal interface CenteralEnrollmentTransport:CenteralReadTransport{
    fun enrollment(owner:CenteralOwner,command:CenteralEnrollmentCommand):CenteralOwned<CenteralEnrollmentReply>
}

/** Standard Android streaming JSON avoids Android JSONObject's lossy Double
 * representation of u64 values above signed Long. Do not reconstruct numeric
 * wire identities from approximate values. Only bounded metadata is decoded. */
internal object CenteralEnrollmentWire{
    private data class NumberLiteral(val text:String)
    private fun op(v:CenteralEnrollmentOperation)=mapOf("namespace" to v.namespace,"sequence" to v.sequence)
    private fun admission(v:CenteralEnrollmentAdmission)=mapOf("account" to v.account,"local_device" to v.localDevice,"owner_epoch" to v.ownerEpoch,
        "provider_instance" to v.providerInstance,"app_id" to v.appId,"registration_revision" to v.registrationRevision,"peer_device" to v.peerDevice,
        "peer_transport_generation" to v.transportGeneration,"local_policy_revision" to v.localPolicyRevision,"role" to v.role.wire)
    private fun proposal(v:CenteralEnrollmentProposal)=mapOf("id" to v.id,"app_id" to v.appId,"initiator_device" to v.initiatorDevice,"responder_device" to v.responderDevice,
        "operation" to op(v.operation),"direction" to v.direction.wire)
    private fun receipt(v:CenteralEnrollmentReceipt)=mapOf("admission" to admission(v.admission),"proposal" to proposal(v.proposal),"local_review_revision" to v.localReview,"peer_review_revision" to v.peerReview,"phase" to v.phase.wire)
    private fun dormant(v:CenteralDormantEnrollment)=mapOf("account" to v.account,"owner_epoch" to v.ownerEpoch,"original_provider_instance" to v.originalProvider,
        "registration_revision" to v.registrationRevision,"original_local_policy_revision" to v.originalPolicyRevision,"proposal" to proposal(v.proposal),
        "local_review_revision" to v.localReview,"peer_review_revision" to v.peerReview,"observed_phase" to v.phase.wire)
    private fun fields(c:CenteralEnrollmentCommand):Map<String,Any?> = when(c){
        is CenteralEnrollmentCommand.Capture->mapOf("command" to "capture","peer_device" to c.peer,"role" to c.role.wire)
        is CenteralEnrollmentCommand.PrepareOwner->mapOf("command" to "prepare_owner","expected" to admission(c.expected))
        is CenteralEnrollmentCommand.Pending->mapOf("command" to "pending","expected" to admission(c.expected))
        is CenteralEnrollmentCommand.Offer->mapOf("command" to "offer","expected" to admission(c.expected),"operation" to op(c.operation),"direction" to c.direction.wire)
        is CenteralEnrollmentCommand.Accept->mapOf("command" to "accept","expected" to admission(c.expected),"proposal" to proposal(c.proposal))
        is CenteralEnrollmentCommand.Status->mapOf("command" to "status","expected" to admission(c.expected),"id" to c.id)
        is CenteralEnrollmentCommand.Retire->mapOf("command" to "retire","receipt" to receipt(c.receipt))
        is CenteralEnrollmentCommand.LookupOperation->mapOf("command" to "lookup_operation","original" to admission(c.original),"operation" to op(c.operation),"direction" to c.direction.wire)
        is CenteralEnrollmentCommand.LookupReview->mapOf("command" to "lookup_review","original" to admission(c.original),"proposal" to proposal(c.proposal))
        is CenteralEnrollmentCommand.RecoverOperation->mapOf("command" to "recover_operation","original" to admission(c.original),"operation" to op(c.operation))
        is CenteralEnrollmentCommand.RecoverReview->mapOf("command" to "recover_review","original" to admission(c.original),"proposal" to proposal(c.proposal))
        is CenteralEnrollmentCommand.RetireRecovered->mapOf("command" to "retire_recovered","receipt" to dormant(c.receipt))
    }
    private fun write(w:JsonWriter,value:Any?){when(value){
        null->w.nullValue()
        is String->w.value(value)
        is ULong->w.value(BigInteger(value.toString()))
        is Map<*,*>->{w.beginObject();for((k,v) in value){w.name(k as String);write(w,v)};w.endObject()}
        else->throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    }}
    fun encode(c:CenteralEnrollmentCommand):String{
        val text=StringWriter();JsonWriter(text).use{write(it,mapOf("operation" to "enrollment_control_v1","control" to fields(c)))}
        return text.toString().also{requireWire(it.length<=32768)}
    }
    private class Budget(var remaining:Int=4096)
    private fun read(r:JsonReader,b:Budget,depth:Int=0):Any?{
        requireWire(depth<=12&&b.remaining-- > 0)
        return when(r.peek()){
            JsonToken.BEGIN_OBJECT->{val out=linkedMapOf<String,Any?>();r.beginObject();while(r.hasNext()){val key=r.nextName();requireWire(key !in out);out[key]=read(r,b,depth+1)};r.endObject();out}
            JsonToken.BEGIN_ARRAY->{val out=mutableListOf<Any?>();r.beginArray();while(r.hasNext()){requireWire(out.size<128);out.add(read(r,b,depth+1))};r.endArray();out}
            JsonToken.STRING->r.nextString()
            JsonToken.NUMBER->NumberLiteral(r.nextString())
            JsonToken.BOOLEAN->r.nextBoolean()
            JsonToken.NULL->{r.nextNull();null}
            else->throw CenteralFailure(CenteralFailureKind.InvalidResponse)
        }
    }
    @Suppress("UNCHECKED_CAST") private fun obj(v:Any?):Map<String,Any?> =v as? Map<String,Any?>?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    private fun Map<String,Any?>.exact(vararg keys:String):Map<String,Any?>{requireWire(this.keys==keys.toSet());return this}
    private fun Map<String,Any?>.str(k:String)=get(k) as? String?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    private fun Map<String,Any?>.nullable(k:String):String?{requireWire(containsKey(k));return if(get(k)==null)null else str(k)}
    private fun Map<String,Any?>.u64(k:String):ULong{
        val text=(get(k) as? NumberLiteral)?.text?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
        requireWire(text.isNotEmpty()&&text.length<=20&&text.all{it in '0'..'9'}&&(text=="0"||text[0]!='0'))
        return text.toULongOrNull()?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    }
    private inline fun <reified E:Enum<E>> wireEnum(value:String,wire:(E)->String):E=enumValues<E>().singleOrNull{wire(it)==value}?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
    private fun decodeOp(v:Any?):CenteralEnrollmentOperation{val r=obj(v).exact("namespace","sequence");return CenteralEnrollmentOperation(r.str("namespace"),r.u64("sequence"))}
    private fun decodeAdmission(v:Any?):CenteralEnrollmentAdmission{
        val r=obj(v).exact("account","local_device","owner_epoch","provider_instance","app_id","registration_revision","peer_device","peer_transport_generation","local_policy_revision","role")
        return CenteralEnrollmentAdmission(r.str("account"),r.str("local_device"),r.str("owner_epoch"),r.str("provider_instance"),r.str("app_id"),r.str("registration_revision"),r.str("peer_device"),r.u64("peer_transport_generation"),r.u64("local_policy_revision"),wireEnum<CenteralEnrollmentRole>(r.str("role")){it.wire})
    }
    private fun decodeProposal(v:Any?):CenteralEnrollmentProposal{
        val r=obj(v).exact("id","app_id","initiator_device","responder_device","operation","direction")
        return CenteralEnrollmentProposal(r.str("id"),r.str("app_id"),r.str("initiator_device"),r.str("responder_device"),decodeOp(r["operation"]),wireEnum<CenteralEnrollmentDirection>(r.str("direction")){it.wire})
    }
    private fun decodeReceipt(v:Any?):CenteralEnrollmentReceipt{
        val r=obj(v).exact("admission","proposal","local_review_revision","peer_review_revision","phase")
        return CenteralEnrollmentReceipt(decodeAdmission(r["admission"]),decodeProposal(r["proposal"]),r.str("local_review_revision"),r.nullable("peer_review_revision"),wireEnum<CenteralEnrollmentPhase>(r.str("phase")){it.wire})
    }
    private fun decodeDormant(v:Any?):CenteralDormantEnrollment{
        val r=obj(v).exact("account","owner_epoch","original_provider_instance","registration_revision","original_local_policy_revision","proposal","local_review_revision","peer_review_revision","observed_phase")
        return CenteralDormantEnrollment(r.str("account"),r.str("owner_epoch"),r.str("original_provider_instance"),r.str("registration_revision"),r.u64("original_local_policy_revision"),decodeProposal(r["proposal"]),r.str("local_review_revision"),r.nullable("peer_review_revision"),wireEnum<CenteralEnrollmentPhase>(r.str("observed_phase")){it.wire})
    }
    fun decode(raw:String,owner:CenteralOwner):CenteralOwned<CenteralEnrollmentReply>{
        requireWire(raw.length<=262144)
        val r=try{JsonReader(StringReader(raw)).use{reader->val value=obj(read(reader,Budget()));requireWire(reader.peek()==JsonToken.END_DOCUMENT);value}}
            catch(failure:CenteralFailure){throw failure}
            catch(_:IOException){throw CenteralFailure(CenteralFailureKind.InvalidResponse)}
            catch(_:IllegalStateException){throw CenteralFailure(CenteralFailureKind.InvalidResponse)}
        if(r.str("result")=="error"){
            val code=(r["data"] as? Map<*,*>)?.get("code") as? String
            throw CenteralFailure(when(code){"account_changed","provider_changed"->CenteralFailureKind.OwnerChanged;"permission_denied"->CenteralFailureKind.Permission;"not_found"->CenteralFailureKind.Unavailable;else->CenteralFailureKind.Rejected})
        }
        requireWire(r.str("result")=="enrollment_control_v1")
        val gen=r.str("provider_generation");centeralRequire(gen==owner.generation,CenteralFailureKind.OwnerChanged)
        val data=obj(r["data"]).exact("kind","value")
        val value=when(data.str("kind")){
            "admission"->CenteralEnrollmentReply.Admission(decodeAdmission(data["value"]))
            "pending"->{val rows=data["value"] as? List<*>?:throw CenteralFailure(CenteralFailureKind.InvalidResponse);CenteralEnrollmentReply.Pending(rows.map(::decodeProposal))}
            "receipt"->CenteralEnrollmentReply.Receipt(decodeReceipt(data["value"]))
            "dormant_retirement"->CenteralEnrollmentReply.Dormant(decodeDormant(data["value"]))
            else->throw CenteralFailure(CenteralFailureKind.InvalidResponse)
        }
        return CenteralOwned(gen,value)
    }
}

/** Local durable account actor contract. The port cannot implement consent,
 * key establishment or an app-owned journal. Reserve and revoke must be
 * real transactions; never mint claims from remote proposals or retries.
 * A thrown/ambiguous reserve must leave any durable claim fenced; no IPC or
 * automatic retry is permitted on that path. Use the original review only. */
internal interface CenteralEnrollmentJournal{
    interface Reservation
    fun authorizeOwnerPreparation(admission:CenteralEnrollmentAdmission)
    fun reserve(decision:CenteralEnrollmentDecision,deadlineMillis:Long):Reservation
    fun finish(reservation:Reservation,receipt:CenteralEnrollmentReceipt):Boolean
    fun revoke(receipt:CenteralEnrollmentReceipt)
    fun revokeDormant(receipt:CenteralDormantEnrollment)
}
internal sealed class CenteralEnrollmentDecision{
    data class Offer(val admission:CenteralEnrollmentAdmission,val operation:CenteralEnrollmentOperation,val direction:CenteralEnrollmentDirection):CenteralEnrollmentDecision()
    data class Accept(val admission:CenteralEnrollmentAdmission,val proposal:CenteralEnrollmentProposal):CenteralEnrollmentDecision()
    final override fun toString()="EnrollmentDecision(<redacted>)"
}
internal class CenteralEnrollmentUncertain:IllegalStateException("Enrollment outcome uncertain. Reconcile the original local decision; do not retry automatically.")

/** Explicitly bound to a previously reviewed Provider owner and remote linked
 * device. No network/key API, no UI-driven auto activation, no generic IPC.
 * A future serialized app actor must own every call and the journal. */
internal class CenteralEnrollmentClient(private val transport:CenteralEnrollmentTransport,private val monotonicMillis:()->Long){
    fun bind(expected:CenteralOwner,remoteId:String):Bound{
        requireWire(centeralAccount(expected.generation)&&centeralAccount(remoteId))
        val read=CenteralReadClient(transport);val bound=read.bind(expected)
        val roster=bound.devices();val local=roster.single{it.current}.id
        centeralRequire(centeralAccount(local)&&roster.any{it.id==remoteId&&!it.current&&!it.revoked}&&local!=remoteId,CenteralFailureKind.Rejected)
        return Bound(transport,read,bound,expected,local,remoteId,monotonicMillis)
    }
    internal class Displayed internal constructor(internal val owner:Bound, val decision:CenteralEnrollmentDecision,val deadlineMillis:Long){
        private val used=AtomicBoolean(false)
        internal fun take()=used.compareAndSet(false,true)
    }
    internal class Bound internal constructor(private val transport:CenteralEnrollmentTransport,private val read:CenteralReadClient,
        private val bound:CenteralReadClient.Bound,private val owner:CenteralOwner,private val local:String,private val remote:String,private val now:()->Long){
        private fun current(live:Boolean){
            if(!live){centeralRequire(read.discover()==owner,CenteralFailureKind.OwnerChanged);return}
            val devices=bound.devices();centeralRequire(devices.single{it.current}.id==local&&devices.any{it.id==remote&&!it.current&&!it.revoked},CenteralFailureKind.OwnerChanged)
        }
        private fun call(c:CenteralEnrollmentCommand,live:Boolean=true):CenteralEnrollmentReply{
            current(live);val response=transport.enrollment(owner,c)
            centeralRequire(response.generation==owner.generation,CenteralFailureKind.OwnerChanged);current(live);return response.value
        }
        private fun admission(a:CenteralEnrollmentAdmission,allowEmpty:Boolean=false){
            centeralRequire(a.account==owner.account&&a.localDevice==local&&a.peerDevice==remote&&(allowEmpty||generation(a.ownerEpoch)),CenteralFailureKind.OwnerChanged)
        }
        private fun checkProposal(p:CenteralEnrollmentProposal,a:CenteralEnrollmentAdmission){admission(a);centeralRequire(p.matches(a),CenteralFailureKind.Rejected)}
        private fun replyReceipt(v:CenteralEnrollmentReply):CenteralEnrollmentReceipt=(v as? CenteralEnrollmentReply.Receipt)?.value?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
        private fun replyDormant(v:CenteralEnrollmentReply):CenteralDormantEnrollment=(v as? CenteralEnrollmentReply.Dormant)?.value?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
        fun capture(role:CenteralEnrollmentRole):CenteralEnrollmentAdmission{
            val a=(call(CenteralEnrollmentCommand.Capture(remote,role)) as? CenteralEnrollmentReply.Admission)?.value?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
            admission(a,true);requireWire(a.role==role);return a
        }
        fun prepareOwner(a:CenteralEnrollmentAdmission,journal:CenteralEnrollmentJournal):CenteralEnrollmentAdmission{
            admission(a,true);requireWire(a.ownerEpoch.isEmpty());journal.authorizeOwnerPreparation(a)
            try{
                val result=(call(CenteralEnrollmentCommand.PrepareOwner(a)) as? CenteralEnrollmentReply.Admission)?.value?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
                admission(result);requireWire(result.copy(ownerEpoch="")==a);return result
            }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}catch(_:Exception){throw CenteralEnrollmentUncertain()}
        }
        fun pending(a:CenteralEnrollmentAdmission):List<CenteralEnrollmentProposal>{
            admission(a);requireWire(a.role==CenteralEnrollmentRole.Responder)
            val rows=(call(CenteralEnrollmentCommand.Pending(a)) as? CenteralEnrollmentReply.Pending)?.value?:throw CenteralFailure(CenteralFailureKind.InvalidResponse)
            requireWire(rows.size<=128&&rows.map{it.id}.distinct().size==rows.size&&rows.map{it.operation}.distinct().size==rows.size);rows.forEach{checkProposal(it,a)};return rows.toList()
        }
        private fun reviewDeadline(deadline:Long){val start=now();requireWire(start>=0&&deadline>start&&deadline-start<=300_000)}
        fun displayOffer(a:CenteralEnrollmentAdmission,operation:CenteralEnrollmentOperation,direction:CenteralEnrollmentDirection,deadline:Long):Displayed{
            admission(a);requireWire(a.role==CenteralEnrollmentRole.Initiator);reviewDeadline(deadline)
            requireWire(capture(CenteralEnrollmentRole.Initiator)==a)
            reviewDeadline(deadline);return Displayed(this,CenteralEnrollmentDecision.Offer(a,operation,direction),deadline)
        }
        fun displayAccept(a:CenteralEnrollmentAdmission,p:CenteralEnrollmentProposal,deadline:Long):Displayed{
            checkProposal(p,a);requireWire(a.role==CenteralEnrollmentRole.Responder);reviewDeadline(deadline)
            requireWire(capture(CenteralEnrollmentRole.Responder)==a&&pending(a).contains(p))
            reviewDeadline(deadline);return Displayed(this,CenteralEnrollmentDecision.Accept(a,p),deadline)
        }
        private fun validateDecision(decision:CenteralEnrollmentDecision){when(decision){
            is CenteralEnrollmentDecision.Offer->{admission(decision.admission);requireWire(decision.admission.role==CenteralEnrollmentRole.Initiator)}
            is CenteralEnrollmentDecision.Accept->{checkProposal(decision.proposal,decision.admission);requireWire(decision.admission.role==CenteralEnrollmentRole.Responder)}
        }}
        fun submit(review:Displayed,journal:CenteralEnrollmentJournal):CenteralEnrollmentReceipt{
            requireWire(review.owner===this&&review.deadlineMillis>now()&&review.take());validateDecision(review.decision)
            // Recheck only the exact presented decision before claiming. No
            // new admission or replaced proposal is silently substituted.
            when(val d=review.decision){
                is CenteralEnrollmentDecision.Offer->requireWire(capture(CenteralEnrollmentRole.Initiator)==d.admission)
                is CenteralEnrollmentDecision.Accept->requireWire(capture(CenteralEnrollmentRole.Responder)==d.admission&&pending(d.admission).contains(d.proposal))
            }
            requireWire(review.deadlineMillis>now())
            val claim=try{journal.reserve(review.decision,review.deadlineMillis)}
                catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}catch(_:Exception){throw CenteralEnrollmentUncertain()}
            try{
                requireWire(review.deadlineMillis>now())
                val result=when(val decision=review.decision){
                    is CenteralEnrollmentDecision.Offer->replyReceipt(call(CenteralEnrollmentCommand.Offer(decision.admission,decision.operation,decision.direction))).also{
                        requireWire(it.admission==decision.admission&&it.proposal.operation==decision.operation&&it.proposal.direction==decision.direction&&it.phase==CenteralEnrollmentPhase.Offered)}
                    is CenteralEnrollmentDecision.Accept->replyReceipt(call(CenteralEnrollmentCommand.Accept(decision.admission,decision.proposal))).also{
                        requireWire(it.admission==decision.admission&&it.proposal==decision.proposal&&it.phase==CenteralEnrollmentPhase.LocalAccepted)}
                }
                requireWire(review.deadlineMillis>now()&&journal.finish(claim,result));return result
            }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(_:Exception){throw CenteralEnrollmentUncertain()}
        }
        fun status(old:CenteralEnrollmentReceipt):CenteralEnrollmentReceipt{
            admission(old.admission);val result=replyReceipt(call(CenteralEnrollmentCommand.Status(old.admission,old.proposal.id)))
            requireWire(result.admission==old.admission&&result.proposal==old.proposal&&result.localReview==old.localReview&&(old.peerReview==null||old.peerReview==result.peerReview))
            requireWire(result==old||result.phase==CenteralEnrollmentPhase.Retired||old.phase==CenteralEnrollmentPhase.Offered&&result.phase==CenteralEnrollmentPhase.PeerAccepted)
            return result
        }
        fun lookup(decision:CenteralEnrollmentDecision):CenteralEnrollmentReceipt{validateDecision(decision);return when(decision){
            is CenteralEnrollmentDecision.Offer->{admission(decision.admission);replyReceipt(call(CenteralEnrollmentCommand.LookupOperation(decision.admission,decision.operation,decision.direction))).also{
                requireWire(it.admission==decision.admission&&it.proposal.operation==decision.operation&&it.proposal.direction==decision.direction&&it.phase in setOf(CenteralEnrollmentPhase.Offered,CenteralEnrollmentPhase.PeerAccepted))}}
            is CenteralEnrollmentDecision.Accept->{checkProposal(decision.proposal,decision.admission);replyReceipt(call(CenteralEnrollmentCommand.LookupReview(decision.admission,decision.proposal))).also{
                requireWire(it.admission==decision.admission&&it.proposal==decision.proposal&&it.phase==CenteralEnrollmentPhase.LocalAccepted)}}
        }}
        fun recover(decision:CenteralEnrollmentDecision):CenteralDormantEnrollment{validateDecision(decision);return when(decision){
            is CenteralEnrollmentDecision.Offer->{admission(decision.admission);replyDormant(call(CenteralEnrollmentCommand.RecoverOperation(decision.admission,decision.operation),false)).also{
                requireWire(it.matches(decision.admission)&&it.proposal.operation==decision.operation&&it.proposal.direction==decision.direction)}}
            is CenteralEnrollmentDecision.Accept->{checkProposal(decision.proposal,decision.admission);replyDormant(call(CenteralEnrollmentCommand.RecoverReview(decision.admission,decision.proposal),false)).also{
                requireWire(it.matches(decision.admission)&&it.proposal==decision.proposal)}}
        }}
        fun retire(old:CenteralEnrollmentReceipt,journal:CenteralEnrollmentJournal){
            admission(old.admission);journal.revoke(old)
            try{requireWire(replyReceipt(call(CenteralEnrollmentCommand.Retire(old),false))==old.copy(phase=CenteralEnrollmentPhase.Retired))}
            catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}catch(_:Exception){throw CenteralEnrollmentUncertain()}
        }
        fun retireRecovered(old:CenteralDormantEnrollment,journal:CenteralEnrollmentJournal){
            requireWire(old.account==owner.account&&setOf(old.proposal.initiatorDevice,old.proposal.responderDevice)==setOf(local,remote));journal.revokeDormant(old)
            try{requireWire(replyDormant(call(CenteralEnrollmentCommand.RetireRecovered(old),false))==old.copy(phase=CenteralEnrollmentPhase.Retired))}
            catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}catch(_:Exception){throw CenteralEnrollmentUncertain()}
        }
    }
}
