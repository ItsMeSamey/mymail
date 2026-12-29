//! MyMail direct native MySync owner adapter. The installed shared client
//! owns endpoint discovery, socket generation, actual app identity and
//! framing; MyMail retains only typed application policy.
mod preferences;
mod direct;
mod receipt;
use direct::{Client, Resource, DeviceList};
use crate::mysync_pass_policy as policy;
use crate::credential_portability::sync::{self, Snapshot};
use crate::centeral_peer_admission::{admit_own_device,ProviderOwner,Device,Session,SessionPeer,Target,Purpose,APP_ID};
use serde_json::{json,Value};
use std::{env,fs::OpenOptions,os::{fd::AsRawFd,unix::fs::OpenOptionsExt},
    path::PathBuf,sync::atomic::{AtomicU8,AtomicU64,Ordering}};

static NEXT_GENERATION:AtomicU64=AtomicU64::new(1);
const BAD:&str="MySync returned an invalid connection receipt";
const UNAVAILABLE:&str="MySync is unavailable";
const CHANGED:&str="MySync account or provider changed. Review the connection again.";
const DENIED:&str="MySync did not authorize this operation";

fn account(value:&str)->bool{
    value.len()==64 && value.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b))
}
fn opaque(value:&str,max:usize)->bool{
    !value.is_empty()&&value.len()<=max&&!value.chars().any(char::is_control)
}
// Preserve existing same-user cross-window exclusion without accessing
// the old endpoint file or capability. The shared library owns transport.
fn sync_lock_path()->Option<PathBuf>{
    let base=[env::var_os("XDG_RUNTIME_DIR"),env::var_os("XDG_CONFIG_HOME")]
        .into_iter().flatten().map(PathBuf::from).find(|p|p.is_absolute())
        .or_else(||env::var_os("HOME").map(PathBuf::from).filter(|p|p.is_absolute()).map(|p|p.join(".config")))?;
    Some(base.join("centeral").join("bettermail-sync.lock"))
}
fn data<'a>(value:&'a Value,result:&str)->Result<&'a Value,&'static str>{
    if value["result"]!=result{return Err(BAD);}
    value.get("data").ok_or(BAD)
}
fn string<'a>(value:&'a Value,key:&str,max:usize)->Result<&'a str,&'static str>{
    value[key].as_str().filter(|s|opaque(s,max)).ok_or(BAD)
}
fn boolean(value:&Value,key:&str)->Result<bool,&'static str>{value[key].as_bool().ok_or(BAD)}
fn devices(response:&Value)->Result<(Vec<Device>,Value),&'static str>{
    let rows=data(response,"devices")?.as_array().filter(|v|v.len()<=256).ok_or(BAD)?;
    let mut list=Vec::new();let mut safe=Vec::new();
    for row in rows{
        let id=string(row,"id",1024)?;
        let name=string(row,"name",256)?;
        let platform=string(row,"platform",128)?;
        let current=boolean(row,"current")?;let revoked=boolean(row,"revoked")?;
        if list.iter().any(|d:&Device|d.id==id)||(current&&revoked){return Err(BAD);}
        list.push(Device{id:id.into(),current,revoked});
        safe.push(json!({"id":id,"name":name,"platform":platform,"current":current,"revoked":revoked}));
    }
    if list.iter().filter(|v|v.current).count()!=1{return Err(BAD);}
    Ok((list,Value::Array(safe)))
}
fn session(response:&Value)->Result<Session,&'static str>{
    let v=data(response,"session")?;
    let target=match v["target"]["type"].as_str(){
        Some("device")=>Target::OwnDevice(string(&v["target"],"device_id",1024)?.into()),
        Some("account")=>Target::Account,
        Some("account_device")=>Target::ExternalAccountDevice,
        Some("group")=>Target::Group,
        _=>return Err(BAD),
    };
    Ok(Session{id:string(v,"id",1024)?.into(),owner_app:string(v,"owner_app",1024)?.into(),target,
        protocol:string(v,"protocol",1024)?.into(),reliable_stream:v["transport"]=="reliable_stream",open:v["status"]=="open"})
}
fn peer(response:&Value)->Result<SessionPeer,&'static str>{
    let v=data(response,"session_peer")?;
    let owner=string(v,"account_public_key",64)?;
    if !account(owner){return Err(BAD);}
    Ok(SessionPeer{session_id:string(v,"session_id",1024)?.into(),account_public_key:owner.into(),
        device_id:string(v,"device_id",1024)?.into(),initiated_by_local:boolean(v,"initiated_by_local")?})
}

fn requested_session(id:&str,state:&Session,peer:&SessionPeer)->bool{
    state.id==id&&peer.session_id==id
}
fn same_session_snapshot(first:&Session,first_peer:&SessionPeer,next:&Session,next_peer:&SessionPeer)->bool{
    first==next&&first_peer==next_peer
}

/// Owns the original opaque DSO client. The local generation identifies
/// this open in MyMail only; the DSO verifies original provider generation
/// and account/device on every typed operation.
pub(crate) struct DesktopCenteral{client:Client,owner:ProviderOwner,pass_token:u64,reviewed_seed:AtomicU8}
impl DesktopCenteral{
    fn register_credentials(&self)->Result<(),&'static str>{
        self.client.register_app()?;
        self.client.register_resource(Resource::Credentials)
    }
    fn credential_receipt_path()->Result<PathBuf,&'static str>{receipt::receipt_path(receipt::Kind::Credential)}
    fn lock_sync()->Result<std::fs::File,&'static str>{
        let lock_path=sync_lock_path().ok_or(UNAVAILABLE)?;
        let lock=OpenOptions::new().write(true).create(true).truncate(false).mode(0o600)
            .custom_flags(libc::O_NOFOLLOW|libc::O_NONBLOCK).open(lock_path).map_err(|_|UNAVAILABLE)?;
        if unsafe{libc::flock(lock.as_raw_fd(),libc::LOCK_EX|libc::LOCK_NB)}!=0{return Err(UNAVAILABLE);}
        Ok(lock)
    }
    fn verify_credential_owner(&self)->Result<(),&'static str>{
        let (devices,_)=devices(&self.client.devices(DeviceList::Own).map_err(|_|direct::UNKNOWN)?)
            .map_err(|_|direct::UNKNOWN)?;
        if devices.iter().any(|d|d.current&&!d.revoked&&d.id==self.client.local){Ok(())}else{Err(direct::UNKNOWN)}
    }
    // Read-only reconciliation of the exact ciphertext that crossed the
    // effect boundary. Never reconstruct the original password or replay PUT.
    fn reconcile_credential_locked(&self)->Result<Option<Snapshot>,&'static str>{
        let path=Self::credential_receipt_path()?;
        let Some(r)=receipt::load_receipt(&path,receipt::Kind::Credential)? else{return Ok(None);};
        if r.account!=self.client.account||r.local!=self.client.local{return Err(direct::UNKNOWN);}
        let actual=self.client.get(Resource::Credentials,&r.key).map_err(|_|direct::UNKNOWN)?.ok_or(direct::UNKNOWN)?;
        if receipt::digest(&actual)!=r.digest{return Err(direct::UNKNOWN);}
        let opened=self.client.open_sealed(&actual).map_err(|_|direct::UNKNOWN)?;
        let snapshot=Snapshot::read(&[opened]).map_err(|_|direct::UNKNOWN)?;
        self.verify_credential_owner()?;
        receipt::clear_receipt(&path)?;
        Ok(Some(snapshot))
    }
    pub(crate) fn reconcile_credential_receipt(&self)->Result<Option<Snapshot>,&'static str>{
        let path=Self::credential_receipt_path()?;
        if receipt::load_receipt(&path,receipt::Kind::Credential)?.is_none(){return Ok(None);}
        let _lock=Self::lock_sync()?;
        self.reconcile_credential_locked()
    }
    fn publish_credentials(&self,key:&str,file:&[u8],initial_seed:bool)->Result<(),&'static str>{
        if key.strip_prefix(sync::DEVICE_PREFIX)!=Some(self.client.local.as_str())||file.is_empty()||file.len()>32768{return Err(BAD);}
        let sealed=self.client.seal(file)?;
        if sealed.len()<46||sealed.len()>32814||!sealed.starts_with(b"CTRAP1"){return Err(BAD);}
        let path=Self::credential_receipt_path()?;
        let record=receipt::Receipt{account:self.client.account.clone(),local:self.client.local.clone(),key:key.into(),digest:receipt::digest(&sealed)};
        // No plaintext digest and no write for identical snapshots.
        receipt::save_receipt(&path,&record)?;
        let applied=if initial_seed{self.client.seed_credentials(key,&sealed)}
            else{self.client.put(Resource::Credentials,key,&sealed)};
        if let Err(error)=applied{
            if matches!(error,UNAVAILABLE|DENIED|"MySync operation cancelled"){receipt::clear_receipt(&path)?;}
            return Err(error);
        }
        self.verify_credential_owner()?;
        receipt::clear_receipt(&path)
    }
    fn credential_file(&self,key:&str)->Result<Option<Vec<u8>>,&'static str>{
        if key!=sync::ANDROID&&key!=sync::DESKTOP&&
            (!key.starts_with(sync::DEVICE_PREFIX)||!opaque(&key[sync::DEVICE_PREFIX.len()..],1024)){return Err(BAD);}
        let Some(sealed)=self.client.get(Resource::Credentials,key)? else{return Ok(None);};
        if sealed.len()<46||sealed.len()>32814||!sealed.starts_with(b"CTRAP1"){return Err(BAD);}
        let bytes=self.client.open_sealed(&sealed)?;
        if bytes.is_empty()||bytes.len()>32768{return Err(BAD);}
        Ok(Some(bytes))
    }
    pub(crate) fn credential_snapshot(&self)->Result<(Snapshot,String,bool),&'static str>{
        self.register_credentials()?;
        let (mut listed,_)=devices(&self.client.devices(DeviceList::AppData)?)?;
        listed.retain(|device|!device.revoked);
        listed.sort_by(|left,right|left.id.cmp(&right.id));
        let current=listed.iter().find(|device|device.current).filter(|d|d.id==self.client.local).ok_or(CHANGED)?;
        let own=format!("{}{}",sync::DEVICE_PREFIX,current.id);
        let mut files=Vec::new();
        for key in [sync::ANDROID.to_string(),sync::DESKTOP.to_string()].into_iter()
            .chain(listed.iter().map(|device|format!("{}{}",sync::DEVICE_PREFIX,device.id))){
            if let Some(file)=self.credential_file(&key)?{files.push(file);}
        }
        let (latest,_)=devices(&self.client.devices(DeviceList::AppData)?)?;
        if !latest.iter().any(|d|d.current&&!d.revoked&&d.id==self.client.local){return Err(CHANGED);}
        // This is only a client preflight. A reviewed first seed uses the
        // distinct provider operation which atomically verifies the actual
        // entire credential resource history empty before the local append,
        // including paired/revoked historical keys. Never ordinary Put.
        let fresh=files.is_empty();
        Ok((Snapshot::read(&files)?,own,fresh))
    }
    pub(crate) fn import_credentials_snapshot(&self)->Result<(Snapshot,bool),&'static str>{
        let _lock=Self::lock_sync()?;
        if let Some(snapshot)=self.reconcile_credential_locked()?{return Ok((snapshot,true));}
        self.credential_snapshot().map(|(snapshot,_,_)|(snapshot,false))
    }
    /// Some is a successful read-only original receipt, never a replay.
    pub(crate) fn update_credentials(&self,record:Value,automatic:bool,origin:Option<&Value>)->Result<Option<Snapshot>,&'static str>{
        let _lock=Self::lock_sync()?;
        if let Some(snapshot)=self.reconcile_credential_locked()?{return Ok(Some(snapshot));}
        let (snapshot,key,_)=self.credential_snapshot()?;
        if automatic {snapshot.check_origin(&record,origin)?;}
        if let Some(file)=snapshot.update(record)?{self.publish_credentials(&key,&file,false)?;}
        Ok(None)
    }
    /// One explicit reviewed original owner may seed a current authenticated
    /// local login only through the actual provider's atomic empty-history
    /// seed operation. Never an automatic foreground path.
    pub(crate) fn seed_reviewed_credentials(&self,record:Value)->Result<bool,&'static str>{
        if self.reviewed_seed.compare_exchange(1,2,Ordering::AcqRel,Ordering::Acquire).is_err(){return Err(CHANGED);}
        let _lock=Self::lock_sync()?;
        let path=Self::credential_receipt_path()?;
        if receipt::load_receipt(&path,receipt::Kind::Credential)?.is_some(){return Ok(false);}
        let (snapshot,key,fresh)=self.credential_snapshot()?;
        if !fresh{return Ok(false);}
        if let Some(file)=snapshot.update(record)?{
            self.publish_credentials(&key,&file,true)?;
            return Ok(true);
        }
        Ok(false)
    }
    pub(crate) fn discard_reviewed_seed(&self){
        let _=self.reviewed_seed.compare_exchange(1,2,Ordering::AcqRel,Ordering::Acquire);
    }
    pub(crate) fn discover()->Result<Self,&'static str>{
        let client=Client::open()?;
        let owner=client.account.clone();
        let generation=NEXT_GENERATION.fetch_update(Ordering::Relaxed,Ordering::Relaxed,|v|v.checked_add(1))
            .map_err(|_|UNAVAILABLE)?;
        Ok(Self{client,owner:ProviderOwner{account_public_key:owner,provider_generation:format!("local-pinned-{generation}")},pass_token:generation,reviewed_seed:AtomicU8::new(0)})
    }
    pub(crate) fn owner(&self)->Value{
        json!({"account":self.owner.account_public_key,"local":self.client.local,"generation":self.owner.provider_generation})
    }
    fn policy_identity(&self)->policy::Identity<'_>{
        policy::Identity{account:&self.client.account,local:&self.client.local,pass_token:self.pass_token}
    }
    pub(crate) fn admitted_saved(&self,request:&Value)->bool{
        let saved=policy::SavedBinding{
            account:request["account"].as_str().filter(|v|!v.is_empty()),
            local:request[if request["action"]=="centeral-settings"{"localDevice"}else{"local"}].as_str().filter(|v|!v.is_empty()),
        };
        policy::admit(saved,self.policy_identity())==policy::Admission::Ready
    }
    pub(crate) fn confirm_review(&self,request:&Value)->Result<Value,&'static str>{
        self.check_owner(request)?;
        if request["local"].as_str()!=Some(self.client.local.as_str()){return Err(CHANGED);}
        // A real typed provider request rechecks the original DSO open.
        let (devices,_)=devices(&self.client.devices(DeviceList::Own)?)?;
        if !devices.iter().any(|d|d.current&&d.id==self.client.local){return Err(CHANGED);}
        receipt::ensure_receipt_owner(&self.client.account,&self.client.local)?;
        let reviewed=self.policy_identity();
        if policy::confirm_review(reviewed,self.policy_identity()).is_none(){return Err(CHANGED);}
        let _=self.reviewed_seed.compare_exchange(0,1,Ordering::AcqRel,Ordering::Acquire);
        Ok(json!({"bound":true,"account":self.client.account,"local":self.client.local}))
    }
    pub(crate) fn uncertain(error:&str)->bool{error==direct::UNKNOWN}
    pub(crate) fn owner_changed(error:&str)->bool{error==CHANGED}
    fn check_owner(&self,request:&Value)->Result<(),&'static str>{
        if request["account"].as_str()!=Some(self.owner.account_public_key.as_str())||
            request["generation"].as_str()!=Some(self.owner.provider_generation.as_str()){return Err(CHANGED);}
        Ok(())
    }
    pub(crate) fn own_devices(&self,request:&Value)->Result<Value,&'static str>{
        self.check_owner(request)?;
        let (listed,rows)=devices(&self.client.devices(DeviceList::Own)?)?;
        if !listed.iter().any(|d|d.current&&d.id==self.client.local){return Err(CHANGED);}
        self.check_owner(request)?;
        Ok(json!({"owner":self.owner(),"devices":rows}))
    }
    pub(crate) fn own_session(&self,request:&Value)->Result<Value,&'static str>{
        self.check_owner(request)?;
        let id=string(request,"session",1024)?;
        let remote=string(request,"device",1024)?;
        let purpose=match request["purpose"].as_str(){Some("sync")=>Purpose::Sync,Some("credential")=>Purpose::Credential,_=>return Err(BAD)};
        let (initial,_)=devices(&self.client.devices(DeviceList::Own)?)?;
        if !initial.iter().any(|d|d.current&&d.id==self.client.local){return Err(CHANGED);}
        let state=session(&self.client.session(id)?)?;
        let who=peer(&self.client.session_peer(id)?)?;
        if !requested_session(id,&state,&who){return Err(CHANGED);}
        let first=admit_own_device(&self.owner,&self.owner,&initial,&state,&who,purpose,remote).ok_or(DENIED)?;
        // Requery the exact session and Provider-authenticated peer too,
        // not just device membership. Terminal peer history alone is not a
        // current open session. This remains a read-only snapshot, not a lease.
        let current_state=session(&self.client.session(id)?)?;
        let current_peer=peer(&self.client.session_peer(id)?)?;
        let (latest,_)=devices(&self.client.devices(DeviceList::Own)?)?;
        if !latest.iter().any(|d|d.current&&d.id==self.client.local){return Err(CHANGED);}
        self.check_owner(request)?;
        if !requested_session(id,&current_state,&current_peer)||
            !same_session_snapshot(&state,&who,&current_state,&current_peer){return Err(CHANGED);}
        let route=admit_own_device(&self.owner,&self.owner,&latest,&current_state,&current_peer,purpose,remote).ok_or(DENIED)?;
        if route.local_device!=first.local_device||route.remote_device!=first.remote_device||
            route.session_id!=first.session_id{return Err(CHANGED);}
        Ok(json!({"owner":self.owner(),"session":route.session_id,"localDevice":route.local_device,"remoteDevice":route.remote_device}))
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn final_session_snapshot_must_be_identical_not_terminal_history_or_rebind(){
        let state=Session{id:"one".into(),owner_app:APP_ID.into(),target:Target::OwnDevice("peer".into()),
            protocol:"bettermail.sync.v1".into(),reliable_stream:true,open:true};
        let who=SessionPeer{session_id:"one".into(),account_public_key:"ab".repeat(32),device_id:"peer".into(),initiated_by_local:true};
        assert!(same_session_snapshot(&state,&who,&state,&who));
        assert!(requested_session("one",&state,&who));
        assert!(!requested_session("different",&state,&who));
        let mut wrong=state.clone();wrong.id="different".into();
        let mut wrong_peer=who.clone();wrong_peer.session_id="different".into();
        // A consistent but unrelated same-peer session is not the request.
        assert!(same_session_snapshot(&wrong,&wrong_peer,&wrong,&wrong_peer));
        assert!(!requested_session("one",&wrong,&wrong_peer));
        let mut next=state.clone();next.open=false;
        assert!(!same_session_snapshot(&state,&who,&next,&who));
        next=state.clone();next.target=Target::OwnDevice("different".into());
        assert!(!same_session_snapshot(&state,&who,&next,&who));
        next=state.clone();next.protocol="bettermail.auth.v1".into();
        assert!(!same_session_snapshot(&state,&who,&next,&who));
        let mut other=who.clone();other.device_id="different".into();
        assert!(!same_session_snapshot(&state,&who,&state,&other));
        other=who.clone();other.initiated_by_local=false;
        assert!(!same_session_snapshot(&state,&who,&state,&other));
    }
    #[test]
    fn parses_only_exact_public_owner_and_unique_devices(){
        let good="ab".repeat(32);
        let local=json!({"id":"self","name":"Fixture local","platform":"linux","current":true,"revoked":false});
        let remote=json!({"id":"peer","name":"Fixture peer","platform":"android","current":false,"revoked":false});
        let (list,_)=devices(&json!({"result":"devices","data":[local,remote]})).unwrap();
        assert_eq!(list.len(),2);
        assert!(devices(&json!({"result":"devices","data":[local,remote,remote]})).is_err());
        assert!(devices(&json!({"result":"devices","data":[remote]})).is_err());
        assert!(peer(&json!({"result":"session_peer","data":{"session_id":"s","account_public_key":good,"device_id":"peer","initiated_by_local":"true"}})).is_err());
    }
}
