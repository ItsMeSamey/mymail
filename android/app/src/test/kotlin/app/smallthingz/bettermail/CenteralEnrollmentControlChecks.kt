package app.smallthingz.bettermail

/** Synthetic owner/actor boundary checks. No Android provider, account data,
 * permission request, keys, real enrollment, or record transport. */
internal object CenteralEnrollmentControlChecks {
    private val account="a".repeat(64);private val local="b".repeat(64);private val peer="c".repeat(64)
    private val owner=CenteralOwner(account,"d".repeat(64));private val operation=CenteralEnrollmentOperation("01".repeat(16),ULong.MAX_VALUE)
    private val offer=CenteralEnrollmentAdmission(account,local,"02".repeat(16),"03".repeat(16),"app.smallthingz.bettermail","registration",peer,ULong.MAX_VALUE,7uL,CenteralEnrollmentRole.Initiator)
    private val proposal=CenteralEnrollmentProposal("04".repeat(16),"app.smallthingz.bettermail",local,peer,operation,CenteralEnrollmentDirection.InitiatorReceives)
    private val offered=CenteralEnrollmentReceipt(offer,proposal,"05".repeat(16),null,CenteralEnrollmentPhase.Offered)
    private val responder=offer.copy(role=CenteralEnrollmentRole.Responder)
    private val incoming=proposal.copy(initiatorDevice=peer,responderDevice=local)
    private val accepted=CenteralEnrollmentReceipt(responder,incoming,"06".repeat(16),null,CenteralEnrollmentPhase.LocalAccepted)
    private class Journal:CenteralEnrollmentJournal{
        private object Claim:CenteralEnrollmentJournal.Reservation
        var claims=0;var completed=0;var revoked=0;var allow=true
        override fun authorizeOwnerPreparation(admission:CenteralEnrollmentAdmission){check(allow)}
        override fun reserve(decision:CenteralEnrollmentDecision,deadlineMillis:Long):CenteralEnrollmentJournal.Reservation{check(allow);claims++;return Claim}
        override fun finish(reservation:CenteralEnrollmentJournal.Reservation,receipt:CenteralEnrollmentReceipt):Boolean{check(reservation===Claim);completed++;return allow}
        override fun revoke(receipt:CenteralEnrollmentReceipt){revoked++}
        override fun revokeDormant(receipt:CenteralDormantEnrollment){revoked++}
    }
    private class Transport(val journal:Journal):CenteralEnrollmentTransport{
        var current=owner;var revoked=false;var calls=0;var lost=false;var wrong=false
        override fun identity()=current
        override fun devices(owner:CenteralOwner)=CenteralOwned(current.generation,listOf(CenteralDevice(local,"local","android",true,false),CenteralDevice(peer,"peer","linux",false,revoked)))
        override fun session(owner:CenteralOwner,id:String):CenteralOwned<CenteralSession> = error("generic session forbidden")
        override fun sessionPeer(owner:CenteralOwner,id:String):CenteralOwned<CenteralSessionPeer> = error("generic session forbidden")
        override fun enrollment(owner:CenteralOwner,command:CenteralEnrollmentCommand):CenteralOwned<CenteralEnrollmentReply>{
            calls++
            val reply=when(command){
                is CenteralEnrollmentCommand.Capture->CenteralEnrollmentReply.Admission(offer.copy(role=command.role))
                is CenteralEnrollmentCommand.Offer->{check(journal.claims>0&&journal.completed==0);check(command.operation==operation);if(lost)throw CenteralFailure(CenteralFailureKind.Unavailable);CenteralEnrollmentReply.Receipt(if(wrong)offered.copy(proposal=proposal.copy(operation=operation.copy(sequence=1uL)))else offered)}
                is CenteralEnrollmentCommand.Pending->CenteralEnrollmentReply.Pending(listOf(incoming))
                is CenteralEnrollmentCommand.Accept->{check(journal.claims==1&&command.proposal==incoming);CenteralEnrollmentReply.Receipt(accepted)}
                is CenteralEnrollmentCommand.LookupOperation->CenteralEnrollmentReply.Receipt(offered)
                is CenteralEnrollmentCommand.Retire->{check(journal.revoked>0);CenteralEnrollmentReply.Receipt(command.receipt.copy(phase=CenteralEnrollmentPhase.Retired))}
                else->error("not a synthetic case")
            }
            return CenteralOwned(current.generation,reply)
        }
    }
    private fun expectFailure(block:()->Unit){check(runCatching(block).isFailure)}
    @JvmStatic fun main(args:Array<String>){
        check(args.isEmpty())
        var now=10L
        val j=Journal();val tx=Transport(j);val bound=CenteralEnrollmentClient(tx){now}.bind(owner,peer)
        val admission=bound.capture(CenteralEnrollmentRole.Initiator)
        val review=bound.displayOffer(admission,operation,proposal.direction,100)
        check(bound.submit(review,j)==offered&&j.claims==1&&j.completed==1)
        val calls=tx.calls;expectFailure{bound.submit(review,j)};check(tx.calls==calls&&j.claims==1)
        tx.revoked=true;bound.retire(offered,j);check(j.revoked==1) // local revoke first; no live-route dependency
        val j2=Journal();val tx2=Transport(j2);val second=CenteralEnrollmentClient(tx2){now}.bind(owner,peer)
        val displayed=second.displayOffer(offer,operation,proposal.direction,100)
        tx2.lost=true;check(runCatching{second.submit(displayed,j2)}.exceptionOrNull() is CenteralEnrollmentUncertain)
        check(j2.claims==1&&j2.completed==0);val c2=tx2.calls;expectFailure{second.submit(displayed,j2)};check(tx2.calls==c2)
        // Only immutable original lookup; no automatic resend or grant.
        check(second.lookup(displayed.decision)==offered&&j2.completed==0)
        val j3=Journal();val tx3=Transport(j3);val third=CenteralEnrollmentClient(tx3){now}.bind(owner,peer)
        val wrong=third.displayOffer(offer,operation,proposal.direction,100);tx3.wrong=true
        check(runCatching{third.submit(wrong,j3)}.exceptionOrNull() is CenteralEnrollmentUncertain&&j3.completed==0)
        val j4=Journal();val tx4=Transport(j4);val fourth=CenteralEnrollmentClient(tx4){now}.bind(owner,peer)
        val expired=fourth.displayOffer(offer,operation,proposal.direction,11);now=11
        val staleCalls=tx4.calls;expectFailure{fourth.submit(expired,j4)};check(j4.claims==0&&tx4.calls==staleCalls)
        val fresh=fourth.displayOffer(offer,operation,proposal.direction,100);val ownerCalls=tx4.calls;tx4.current=owner.copy(generation="e".repeat(64))
        expectFailure{fourth.submit(fresh,j4)};check(j4.claims==0&&tx4.calls==ownerCalls)
        val j5=Journal();val tx5=Transport(j5);val fifth=CenteralEnrollmentClient(tx5){now}.bind(owner,peer)
        val pending=fifth.pending(responder).single();check(pending==incoming)
        expectFailure{fifth.displayAccept(responder,incoming.copy(id="07".repeat(16)),100)};check(j5.claims==0)
        val review5=fifth.displayAccept(responder,pending,100);check(fifth.submit(review5,j5)==accepted&&j5.claims==1&&j5.completed==1)
        println("BETTERMAIL_TYPED_ENROLLMENT_OWNER_JOURNAL_CONTROL_PASS")
    }
    /** Run only with actual Android JsonReader/JsonWriter in later platform
     * qualification, not a host stub. U64 lexical values and explicit null. */
    fun androidWireChecks(){
        val max="18446744073709551615"
        val body="""{"result":"enrollment_control_v1","provider_generation":"${owner.generation}","data":{"kind":"admission","value":{"account":"$account","local_device":"$local","owner_epoch":"${offer.ownerEpoch}","provider_instance":"${offer.providerInstance}","app_id":"app.smallthingz.bettermail","registration_revision":"registration","peer_device":"$peer","peer_transport_generation":$max,"local_policy_revision":7,"role":"initiator"}}}"""
        val response=CenteralEnrollmentWire.decode(body,owner)
        check((response.value as CenteralEnrollmentReply.Admission).value==offer)
        check(CenteralEnrollmentWire.encode(CenteralEnrollmentCommand.Offer(offer,operation,proposal.direction)).contains("\"sequence\":$max"))
        check(CenteralEnrollmentWire.encode(CenteralEnrollmentCommand.Retire(offered)).contains("\"peer_review_revision\":null"))
        expectFailure{CenteralEnrollmentWire.decode(body.replace(max,"18446744073709551616"),owner)}
        expectFailure{CenteralEnrollmentWire.decode(body.replace("\"local_policy_revision\":7,",""),owner)}
        expectFailure{CenteralEnrollmentWire.decode(body.replace("\"role\":\"initiator\"","\"role\":\"initiator\",\"role\":\"initiator\""),owner)}
    }
}
