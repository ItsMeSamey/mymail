//! Durable local decision receipts for the typed enrollment control protocol.
//! Storage only: no grant, key, provider verification, IPC or production mint.
//! The future serialized account actor must authenticate local provider
//! consent and current typed owner, present an explicit review, then mint
//! ReviewedDecision. A persisted receipt is never a live key or data grant.
use super::*;
use serde::{Deserialize,Serialize};
use std::{collections::BTreeMap,time::Instant};

const LIMIT:usize=16*1024;
const CAP:usize=64;
const DOMAIN_CONTROL:&str="bettermail.owned-control.v1";
#[derive(Clone,Copy,Eq,PartialEq,Serialize,Deserialize)]
#[serde(rename_all="snake_case")]
enum Role{Initiator,Responder}
#[derive(Clone,Copy,Eq,PartialEq,Serialize,Deserialize)]
#[serde(rename_all="snake_case")]
enum Flow{InitiatorSends,InitiatorReceives}
#[derive(Clone,Copy,Eq,PartialEq,Serialize,Deserialize)]
enum Provider{Google,MicrosoftPublicCloud}
#[derive(Clone,Copy,Eq,PartialEq,Serialize,Deserialize)]
enum LocalDirection{Send,Receive}
#[derive(Clone,Eq,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
struct Scope{
    provider:Provider,account_ref:u64,mailbox_ref:u64,account:String,local_device:String,peer_device:String,direction:LocalDirection,
}
#[derive(Clone,Eq,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
struct Review{
    scope:Scope,uid_validity:u64,oauth_revision:u64,approval_revision:u64,principal_generation:u64,
}
#[derive(Clone,Eq,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
struct Admission{
    account:String,local_device:String,owner_epoch:String,provider_instance:String,app_id:String,registration_revision:String,
    peer_device:String,peer_transport_generation:u64,local_policy_revision:u64,role:Role,
}
#[derive(Clone,Eq,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
struct Operation{namespace:String,sequence:u64}
#[derive(Clone,Eq,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
struct Proposal{id:String,app_id:String,initiator_device:String,responder_device:String,operation:Operation,direction:Flow}
#[derive(Clone,Eq,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
enum Decision{
    Offer{admission:Admission,operation:Operation,direction:Flow},
    Accept{admission:Admission,proposal:Proposal},
}
#[derive(Clone,Copy,Eq,PartialEq,Serialize,Deserialize)]
#[serde(rename_all="snake_case")]
enum Phase{Offered,LocalAccepted}
#[derive(Clone,Eq,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
struct ProviderReceipt{
    admission:Admission,proposal:Proposal,local_review_revision:String,peer_review_revision:Option<String>,phase:Phase,
}
#[derive(Clone,Copy,Eq,PartialEq,Serialize,Deserialize)]
enum State{Pending,Confirmed,Revoked}
#[derive(Clone,Eq,PartialEq,Serialize,Deserialize)]
#[serde(deny_unknown_fields)]
struct Row{version:u8,revision:u64,review:Review,decision:Decision,state:State,receipt:Option<ProviderReceipt>}
const APP:&str="app.smallthingz.bettermail";
fn generation(s:&str)->bool{s.len()==32&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b))}
impl Scope{
    fn valid(&self)->bool{self.account_ref>0&&self.mailbox_ref>0&&digest(&self.account)&&digest(&self.local_device)&&
        digest(&self.peer_device)&&self.local_device!=self.peer_device}
    fn key(&self)->Result<String,&'static str>{
        if !self.valid(){return Err(INVALID);}
        Ok(hash(&encode(&json!([DOMAIN_CONTROL,self]))?))
    }
}
impl Review{
    fn valid(&self)->bool{self.scope.valid()&&self.uid_validity>0&&self.uid_validity<=u32::MAX as u64&&
        self.oauth_revision>0&&self.approval_revision>0&&self.principal_generation>0}
}
impl Admission{
    fn valid(&self)->bool{digest(&self.account)&&digest(&self.local_device)&&digest(&self.peer_device)&&
        self.local_device!=self.peer_device&&generation(&self.owner_epoch)&&generation(&self.provider_instance)&&
        self.app_id==APP&&opaque(&self.registration_revision,256)&&self.peer_transport_generation>0&&
        self.local_policy_revision>0&&self.local_policy_revision<=i64::MAX as u64}
}
impl Operation{fn valid(&self)->bool{generation(&self.namespace)&&self.sequence>0}}
impl Proposal{
    fn valid(&self,a:&Admission)->bool{
        let (i,r)=if a.role==Role::Initiator{(&a.local_device,&a.peer_device)}else{(&a.peer_device,&a.local_device)};
        generation(&self.id)&&self.app_id==APP&&&self.initiator_device==i&&&self.responder_device==r&&self.operation.valid()
    }
}
impl Decision{
    fn admission(&self)->&Admission{match self{Self::Offer{admission,..}|Self::Accept{admission,..}=>admission}}
    fn operation(&self)->&Operation{match self{Self::Offer{operation,..}=>operation,Self::Accept{proposal,..}=>&proposal.operation}}
    fn flow(&self)->Flow{match self{Self::Offer{direction,..}=>*direction,Self::Accept{proposal,..}=>proposal.direction}}
    fn direction(&self)->LocalDirection{
        match (self.admission().role,self.flow()){
            (Role::Initiator,Flow::InitiatorSends)|(Role::Responder,Flow::InitiatorReceives)=>LocalDirection::Send,
            _=>LocalDirection::Receive,
        }
    }
    fn valid(&self,review:&Review)->bool{
        let a=self.admission();let s=&review.scope;
        review.valid()&&a.valid()&&a.account==s.account&&a.local_device==s.local_device&&a.peer_device==s.peer_device&&
            self.direction()==s.direction&&match self{
                Self::Offer{operation,..}=>a.role==Role::Initiator&&operation.valid(),
                Self::Accept{proposal,..}=>a.role==Role::Responder&&proposal.valid(a),
            }
    }
    fn same_operation(&self,other:&Self)->bool{
        // Operation namespace is initiator-scoped; no graft to another
        // mailbox, direction, provider generation or local approval.
        let a=self.admission();let b=other.admission();
        fn initiator(a:&Admission)->&str{if a.role==Role::Initiator{a.local_device.as_str()}else{a.peer_device.as_str()}}
        a.account==b.account&&initiator(a)==initiator(b)&&self.operation()==other.operation()
    }
    fn matches_receipt(&self,r:&ProviderReceipt)->bool{
        &r.admission==self.admission()&&r.proposal.valid(&r.admission)&&generation(&r.local_review_revision)&&r.peer_review_revision.is_none()&&
            match self{
                Self::Offer{operation,direction,..}=>r.phase==Phase::Offered&&&r.proposal.operation==operation&&r.proposal.direction==*direction,
                Self::Accept{proposal,..}=>r.phase==Phase::LocalAccepted&&&r.proposal==proposal,
            }
    }
}
impl Row{
    fn valid(&self)->bool{
        self.version==1&&self.revision>0&&self.decision.valid(&self.review)&&match self.state{
            State::Pending=>self.receipt.is_none(),
            State::Confirmed=>self.receipt.as_ref().is_some_and(|r|self.decision.matches_receipt(r)),
            State::Revoked=>self.receipt.as_ref().is_none_or(|r|self.decision.matches_receipt(r)),
        }
    }
    fn bytes(&self)->Result<Vec<u8>,&'static str>{
        if !self.valid(){return Err(INVALID);}
        let b=serde_json::to_vec(self).map_err(|_|INVALID)?;
        if b.is_empty()||b.len()>LIMIT{return Err(INVALID);}Ok(b)
    }
    fn name(&self)->Result<String,&'static str>{Ok(format!("control-{}-{}",self.review.scope.key()?,self.revision))}
    fn follows(&self,old:Option<&Row>)->bool{
        if !self.valid(){return false;}
        let Some(old)=old else{return self.revision==1&&self.state==State::Pending;};
        if old.review.scope!=self.review.scope||old.revision.checked_add(1)!=Some(self.revision){return false;}
        match (old.state,self.state){
            (State::Revoked,State::Pending)=>self.review.approval_revision>old.review.approval_revision&&!old.decision.same_operation(&self.decision),
            (State::Pending,State::Confirmed)=>self.review==old.review&&self.decision==old.decision,
            (State::Pending|State::Confirmed,State::Revoked)=>self.review==old.review&&self.decision==old.decision&&self.receipt==old.receipt,
            _=>false,
        }
    }
}
#[derive(Clone,Eq,PartialEq)]
struct Cursor{row:Row,sha:String,dev:u64,ino:u64}
/// Only the trusted local review actor may construct this, after actual
/// provider consent and exact Central owner proof. No production mint yet.
pub(super) struct ReviewedDecision{review:Review,decision:Decision}
/// Volatile one-shot claim returned only after actual storage barrier.
/// Never reconstructed from a visible row after cancellation or restart.
pub(super) struct Reservation{cursor:Cursor,deadline:Instant}
// One serialized app account actor owns this store and its volatile last
// confirmed cursor. Separate store lifetimes must explicitly recover the
// exact durable row; no read or recovery reconstructs a Reservation.
pub(super) struct OwnedControlJournal{
    files:PeerCache,anchor_path:PathBuf,configured_anchor:File,root_anchor:File,confirmed:Option<Cursor>,
}
/// Open only the configured existing anchor and its exact descendants;
/// no creation, no followed symlink components below the platform anchor.
fn anchored_data_root(anchor:&Path,root:&Path)->Result<(File,File),&'static str>{
    if !anchor.is_absolute()||!root.is_absolute()||
        anchor.components().any(|p|matches!(p,std::path::Component::ParentDir)){return Err(STORAGE);}
    let relative=root.strip_prefix(anchor).map_err(|_|STORAGE)?;
    fn open_dir(path:&Path)->Result<File,&'static str>{
        let file=OpenOptions::new().read(true).custom_flags(libc::O_DIRECTORY|libc::O_NOFOLLOW|libc::O_CLOEXEC)
            .open(path).map_err(|_|STORAGE)?;
        let m=file.metadata().map_err(|_|STORAGE)?;
        if !m.is_dir()||m.uid()!=unsafe{libc::geteuid()}||m.mode()&0o022!=0||m.nlink()==0{return Err(STORAGE);}
        Ok(file)
    }
    let anchor_file=open_dir(anchor)?;
    let mut data=anchor_file.try_clone().map_err(|_|STORAGE)?;
    for part in relative.components(){
        let std::path::Component::Normal(name)=part else{return Err(STORAGE);};
        data=open_dir(&fd_path(&data).join(name))?;
    }
    private_directory_identity(&data).map_err(|_|STORAGE)?;
    Ok((anchor_file,data))
}
fn same_open_directory(a:&File,b:&File)->bool{
    let stamp=|f:&File|f.metadata().ok().filter(|m|m.is_dir()&&m.uid()==unsafe{libc::geteuid()}&&m.mode()&0o022==0&&m.nlink()>0)
        .map(|m|(m.dev(),m.ino()));
    stamp(a).zip(stamp(b)).is_some_and(|(a,b)|a==b)
}
impl OwnedControlJournal{
    // Durable, existing app-data directory, not an evictable cache root.
    // Pin both configured anchor and exact root for the actor lifetime.
    pub(super) fn new_anchored(anchor:&Path,root:&Path)->Result<Self,&'static str>{
        let (configured_anchor,root_anchor)=anchored_data_root(anchor,root)?;
        Ok(Self{files:PeerCache{dir:root.join(OWNED_CONTROL_DIR)},anchor_path:anchor.into(),configured_anchor,root_anchor,confirmed:None})
    }
    #[cfg(test)]
    fn new(root:&Path)->Result<Self,&'static str>{Self::new_anchored(root,root)}
    pub(super) fn root_current(&self)->bool{
        let Some(root)=self.files.dir.parent()else{return false;};
        anchored_data_root(&self.anchor_path,root).is_ok_and(|(a,r)|
            same_open_directory(&self.configured_anchor,&a)&&same_open_directory(&self.root_anchor,&r)&&
            private_directory_identity(&self.root_anchor).is_ok())
    }
    fn directory(&self,create:bool)->Result<(File,File),&'static str>{
        if !self.root_current(){return Err(STORAGE);}
        self.files.directory_pinned(create,Some(&self.root_anchor))
    }
    // Dedicated namespace only, bounded globally. Unknown/corrupt/legacy
    // rows and orphan names fail closed, not silently skipped or evicted.
    fn scan(&self,dir:&File)->Result<BTreeMap<String,Vec<Cursor>>,&'static str>{
        let mut all:BTreeMap<String,Vec<Cursor>>=BTreeMap::new();let mut count=0;
        for item in fs::read_dir(fd_path(dir)).map_err(|_|STORAGE)?{
            let item=item.map_err(|_|STORAGE)?;count+=1;if count>CAP{return Err(STORAGE);}
            let name=item.file_name();let name=name.to_str().ok_or(INVALID)?;
            let path=fd_path(dir).join(name);
            let (file,b,meta)=private_read_snapshot(&path,LIMIT).map_err(|_|UNCERTAIN)?;
            if !current_private_packet(&path,&file,&meta){return Err(UNCERTAIN);}
            let row:Row=serde_json::from_slice(&b).map_err(|_|INVALID)?;
            if row.name()?!=name||row.bytes()?!=b{return Err(INVALID);}
            all.entry(row.review.scope.key()?).or_default().push(Cursor{sha:hash(&b),dev:meta.dev(),ino:meta.ino(),row});
        }
        // Every historical pending operation is unique across the bounded
        // account namespace, not just the newest receipt.
        let mut pending:Vec<Decision>=Vec::new();
        for chain in all.values_mut(){
            chain.sort_by_key(|c|c.row.revision);let mut prior=None;
            for cursor in chain.iter(){
                if !cursor.row.follows(prior){return Err(CONFLICT);}
                if cursor.row.state==State::Pending{
                    if pending.iter().any(|d|d.same_operation(&cursor.row.decision)){return Err(CONFLICT);}
                    pending.push(cursor.row.decision.clone());
                }
                prior=Some(&cursor.row);
            }
        }
        Ok(all)
    }
    fn current<'a>(all:&'a BTreeMap<String,Vec<Cursor>>,scope:&Scope)->Result<Option<&'a Cursor>,&'static str>{
        Ok(all.get(&scope.key()?).and_then(|v|v.last()))
    }
    fn qualify_cursor(&self,parent:&File,dir:&File,c:&Cursor)->Result<(),&'static str>{
        let path=fd_path(dir).join(c.row.name()?);let (file,b,meta)=private_read_snapshot(&path,LIMIT).map_err(|_|UNCERTAIN)?;
        if hash(&b)!=c.sha||b!=c.row.bytes()?||meta.dev()!=c.dev||meta.ino()!=c.ino{return Err(UNCERTAIN);}
        self.files.qualify(parent,dir,&path,&file,&meta,CommitFault::None)?;
        if !self.root_current(){return Err(UNCERTAIN);}
        Ok(())
    }
    fn check(&self,parent:&File,dir:&File,expected:Option<&Cursor>,scope:&Scope,all:&BTreeMap<String,Vec<Cursor>>)->Result<(),&'static str>{
        if !self.root_current()||!self.files.current_directory(parent,dir){return Err(STORAGE);}
        if Self::current(all,scope)?!=expected{return Err(CONFLICT);}
        if let Some(c)=expected{
            if self.confirmed.as_ref()!=Some(c){return Err(UNCERTAIN);}
            self.qualify_cursor(parent,dir,c)?;
        }
        Ok(())
    }
    fn append(&mut self,parent:&File,dir:&File,row:Row,fault:CommitFault)->Result<Cursor,&'static str>{
        if !self.root_current(){return Err(STORAGE);}
        let name=row.name()?;let b=row.bytes()?;self.confirmed=None;
        let w=self.files.commit_immutable(parent,dir,&name,&b,LIMIT,CAP,fault)?;
        if w.outcome!=Receipt::Cached||!self.root_current(){return Err(UNCERTAIN);}
        let c=Cursor{row,sha:hash(&b),dev:w.metadata.dev(),ino:w.metadata.ino()};
        self.confirmed=Some(c.clone());Ok(c)
    }
    /// Explicit recovery only. A row observed from disk is not a live
    /// reservation: recovery confirms bytes, not user approval or remote state.
    fn observe(&self,scope:&Scope)->Result<Option<Cursor>,&'static str>{
        let (parent,dir)=self.directory(false)?;lock(&dir)?;
        if !self.root_current()||!self.files.current_directory(&parent,&dir){return Err(STORAGE);}
        let all=self.scan(&dir)?;
        if !self.root_current(){return Err(UNCERTAIN);}
        Ok(Self::current(&all,scope)?.cloned())
    }
    fn recover_exact(&mut self,scope:&Scope,expected:&Cursor)->Result<(),&'static str>{
        self.confirmed=None;let (parent,dir)=self.directory(false)?;lock(&dir)?;
        let all=self.scan(&dir)?;
        if !self.root_current(){return Err(STORAGE);}
        if Self::current(&all,scope)?!=Some(expected){return Err(CONFLICT);}
        self.qualify_cursor(&parent,&dir,expected)?;
        self.confirmed=Some(expected.clone());Ok(())
    }
    fn reserve(&mut self,expected:Option<&Cursor>,review:ReviewedDecision,deadline:Instant)->Result<Reservation,&'static str>{
        self.reserve_with_fault(expected,review,deadline,CommitFault::None)
    }
    fn reserve_with_fault(&mut self,expected:Option<&Cursor>,review:ReviewedDecision,deadline:Instant,fault:CommitFault)->Result<Reservation,&'static str>{
        let revision=match expected{Some(c)=>c.row.revision.checked_add(1).ok_or(CONFLICT)?,None=>1};
        let row=Row{version:1,revision,review:review.review,decision:review.decision,state:State::Pending,receipt:None};
        if Instant::now()>=deadline||!row.follows(expected.map(|c|&c.row)){return Err(DENIED);}
        // No storage created for invalid/expired request; an expected row
        // must exist already. Fresh absence is verified under the child lock.
        let (parent,dir)=self.directory(expected.is_none())?;lock(&dir)?;
        let all=self.scan(&dir)?;self.check(&parent,&dir,expected,&row.review.scope,&all)?;
        if all.values().flatten().any(|c|c.row.state==State::Pending&&c.row.decision.same_operation(&row.decision)){return Err(CONFLICT);}
        // Admission reserves room for both finish and irrevocable local
        // tombstone; another scope cannot consume their terminal slots.
        let used=all.values().map(Vec::len).sum::<usize>();
        let reserved=all.values().filter_map(|chain|chain.last()).map(|c|match c.row.state{
            State::Pending=>2,State::Confirmed=>1,State::Revoked=>0,
        }).sum::<usize>();
        if used+reserved+3>CAP{return Err(STORAGE);}
        if Instant::now()>=deadline{return Err(DENIED);}
        let cursor=self.append(&parent,&dir,row,fault)?;
        if Instant::now()>=deadline{return Err(UNCERTAIN);} // claim retained, no IPC
        Ok(Reservation{cursor,deadline})
    }
    fn finish(&mut self,claimed:Reservation,receipt:ProviderReceipt)->Result<Cursor,&'static str>{
        self.finish_with_clock(claimed,receipt,Instant::now)
    }
    fn finish_with_clock(&mut self,claimed:Reservation,receipt:ProviderReceipt,now:impl Fn()->Instant)->Result<Cursor,&'static str>{
        if now()>=claimed.deadline||!claimed.cursor.row.decision.matches_receipt(&receipt){return Err(UNCERTAIN);}
        let mut row=claimed.cursor.row.clone();row.revision=row.revision.checked_add(1).ok_or(CONFLICT)?;
        row.state=State::Confirmed;row.receipt=Some(receipt);
        let (parent,dir)=self.directory(false)?;lock(&dir)?;
        let all=self.scan(&dir)?;self.check(&parent,&dir,Some(&claimed.cursor),&row.review.scope,&all)?;
        if now()>=claimed.deadline||!row.follows(Some(&claimed.cursor.row)){return Err(UNCERTAIN);}
        let result=self.append(&parent,&dir,row,CommitFault::None)?;
        if now()>=claimed.deadline{
            // The confirmed row may be durable, but the review has expired.
            // Return uncertainty, keep the immutable receipt and require
            // explicit local reconciliation instead of declaring success.
            self.confirmed=None;
            return Err(UNCERTAIN);
        }
        Ok(result)
    }
    // Local tombstone always precedes any remote retirement. Unknown pending
    // result cannot fabricate a provider receipt or grant.
    fn revoke(&mut self,expected:&Cursor)->Result<Cursor,&'static str>{
        let mut row=expected.row.clone();row.revision=row.revision.checked_add(1).ok_or(CONFLICT)?;row.state=State::Revoked;
        if !row.follows(Some(&expected.row)){return Err(DENIED);}
        let (parent,dir)=self.directory(false)?;lock(&dir)?;
        let all=self.scan(&dir)?;self.check(&parent,&dir,Some(expected),&row.review.scope,&all)?;
        self.append(&parent,&dir,row,CommitFault::None)
    }
}
#[cfg(test)]
mod tests{
    use super::*;
    use std::{os::unix::fs::DirBuilderExt,time::Duration};
    struct Temp(PathBuf);
    impl Temp{
        fn new()->Self{
            let mut bytes=[0;16];SystemRandom::new().fill(&mut bytes).unwrap();
            let p=std::env::temp_dir().join(format!("bettermail-control-fixture-{}",hash(&bytes)));
            fs::DirBuilder::new().mode(0o700).create(&p).unwrap();Self(p)
        }
    }
    impl Drop for Temp{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
    fn offer(seq:u64,approval:u64)->ReviewedDecision{
        let s=Scope{provider:Provider::Google,account_ref:1,mailbox_ref:2,account:"a".repeat(64),
            local_device:"b".repeat(64),peer_device:"c".repeat(64),direction:LocalDirection::Send};
        let a=Admission{account:s.account.clone(),local_device:s.local_device.clone(),owner_epoch:"d".repeat(32),
            provider_instance:"e".repeat(32),app_id:APP.into(),registration_revision:"synthetic".into(),peer_device:s.peer_device.clone(),
            peer_transport_generation:7,local_policy_revision:8,role:Role::Initiator};
        ReviewedDecision{review:Review{scope:s,uid_validity:11,oauth_revision:3,approval_revision:approval,principal_generation:4},
            decision:Decision::Offer{admission:a,operation:Operation{namespace:"f".repeat(32),sequence:seq},direction:Flow::InitiatorSends}}
    }
    fn receipt(d:&Decision)->ProviderReceipt{
        let a=d.admission().clone();let p=Proposal{id:"1".repeat(32),app_id:APP.into(),
            initiator_device:a.local_device.clone(),responder_device:a.peer_device.clone(),operation:d.operation().clone(),direction:d.flow()};
        ProviderReceipt{admission:a,proposal:p,local_review_revision:"2".repeat(32),peer_review_revision:None,phase:Phase::Offered}
    }
    fn deadline()->Instant{Instant::now()+Duration::from_secs(30)}
    #[test]
    fn typed_control_exact_claim_finish_revoke_and_nonreused_operation(){
        let t=Temp::new();let mut j=OwnedControlJournal::new(&t.0).unwrap();
        let d=offer(1,1);let s=d.review.scope.clone();let reply=receipt(&d.decision);
        assert!(j.reserve(None,offer(1,1),Instant::now()).is_err());assert!(!j.files.dir.exists());
        let claim=j.reserve(None,d,deadline()).unwrap();
        let first=claim.cursor.clone();assert!(j.reserve(None,offer(2,2),deadline()).is_err());
        let mut wrong=reply.clone();wrong.proposal.operation.sequence=9;
        // Fabricate only a fixture duplicate claim to exercise rejection;
        // production cannot reconstruct Reservation from a read.
        let duplicate=Reservation{cursor:first.clone(),deadline:deadline()};
        assert!(j.finish(duplicate,wrong).is_err());
        let mut other=offer(1,2);other.review.scope.mailbox_ref=3;
        assert!(j.reserve(None,other,deadline()).is_err());
        let confirmed=j.finish(claim,reply).unwrap();
        assert!(j.revoke(&first).is_err());
        let revoked=j.revoke(&confirmed).unwrap();
        assert!(j.reserve(Some(&revoked),offer(1,2),deadline()).is_err());
        assert!(j.reserve(Some(&revoked),offer(2,1),deadline()).is_err());
        assert!(j.reserve(Some(&revoked),offer(2,2),deadline()).is_ok());
        assert_eq!(j.observe(&s).unwrap().unwrap().row.revision,4);
    }
    #[test]
    fn android_policy_must_be_present_and_live_and_finish_expiry_is_uncertain(){
        let t=Temp::new();let mut j=OwnedControlJournal::new(&t.0).unwrap();
        let d=offer(1,1);let s=d.review.scope.clone();
        let original=serde_json::to_value(&d.decision).unwrap();
        for invalid in [None,Some(json!(null)),Some(json!(0)),Some(json!(i64::MAX as u64+1))]{
            let mut v=original.clone();
            let admission=v["Offer"]["admission"].as_object_mut().unwrap();
            match invalid{Some(value)=>{admission.insert("local_policy_revision".into(),value);},
                None=>{admission.remove("local_policy_revision");}}
            match serde_json::from_value::<Decision>(v){
                Ok(candidate)=>assert!(!candidate.valid(&d.review)),Err(_)=>(),
            }
        }
        let reply=receipt(&d.decision);
        let claim=j.reserve(None,d,deadline()).unwrap();
        let until=claim.deadline;let before=Instant::now();let calls=std::cell::Cell::new(0);
        assert_eq!(j.finish_with_clock(claim,reply,||{
            let n=calls.get();calls.set(n+1);if n<2{before}else{until}
        }).err(),Some(UNCERTAIN));
        assert_eq!(calls.get(),3);
        let durable=j.observe(&s).unwrap().unwrap();
        assert!(durable.row.state==State::Confirmed);
        assert!(j.revoke(&durable).is_err());
        j.recover_exact(&s,&durable).unwrap();
        assert!(j.revoke(&durable).is_ok());
    }
    #[test]
    fn typed_control_uncertain_visible_requires_explicit_recovery_and_no_rearm(){
        let t=Temp::new();let mut j=OwnedControlJournal::new(&t.0).unwrap();
        let d=offer(1,1);let s=d.review.scope.clone();
        assert!(j.reserve_with_fault(None,d,deadline(),CommitFault::BeforeBarrier).is_err());
        let observed=j.observe(&s).unwrap().unwrap();
        assert!(j.revoke(&observed).is_err());
        let path=j.files.dir.join(observed.row.name().unwrap());let prior=fs::read(&path).unwrap();
        let mut fresh=OwnedControlJournal::new(&t.0).unwrap();
        assert!(fresh.revoke(&observed).is_err());
        assert!(fresh.reserve(None,offer(2,2),deadline()).is_err());
        fresh.recover_exact(&s,&observed).unwrap(); // confirms storage, not remote state
        let retired=fresh.revoke(&observed).unwrap();
        assert!(retired.row.receipt.is_none()); // no forged Provider receipt
        assert_eq!(fs::read(&path).unwrap(),prior);
        assert!(fresh.reserve(Some(&retired),offer(1,2),deadline()).is_err());
        assert!(fresh.reserve(Some(&retired),offer(2,2),deadline()).is_ok());
    }

    #[test]
    fn typed_control_root_replacement_and_symlink_fail_closed(){
        let t=Temp::new();let root=t.0.join("data");let retired=t.0.join("retired");
        fs::DirBuilder::new().mode(0o700).create(&root).unwrap();
        let mut j=OwnedControlJournal::new_anchored(&t.0,&root).unwrap();
        let d=offer(1,1);let scope=d.review.scope.clone();
        let claim=j.reserve(None,d,deadline()).unwrap();
        let name=claim.cursor.row.name().unwrap();
        let saved=fs::read(root.join(OWNED_CONTROL_DIR).join(&name)).unwrap();
        fs::rename(&root,&retired).unwrap();
        fs::DirBuilder::new().mode(0o700).create(&root).unwrap();
        assert!(!j.root_current());
        assert!(j.observe(&scope).is_err());
        assert!(j.reserve(None,offer(2,2),deadline()).is_err());
        assert!(j.revoke(&claim.cursor).is_err());
        assert_eq!(fs::read_dir(&root).unwrap().count(),0);
        assert_eq!(fs::read(retired.join(OWNED_CONTROL_DIR).join(&name)).unwrap(),saved);
        let alias=t.0.join("alias");
        std::os::unix::fs::symlink(&retired,&alias).unwrap();
        assert!(OwnedControlJournal::new_anchored(&t.0,&alias).is_err());
        assert!(!alias.join("unexpected").exists());
    }
}
