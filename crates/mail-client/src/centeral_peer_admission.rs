//! Independent BetterMail adapter admission for documented Centeral alpha
//! IPC schema44e6892. No GPL SDK linkage, endpoint token access or transport
//! implementation. Host must populate snapshots from exact owner-bound
//! Provider responses, not untrusted message payload/metadata.
pub(crate) const APP_ID:&str="app.smallthingz.bettermail";
pub(crate) const SYNC_PROTOCOL:&str="bettermail.sync.v1";
pub(crate) const AUTH_PROTOCOL:&str="bettermail.auth.v1";

#[derive(Clone,Eq,PartialEq)]
pub(crate) struct ProviderOwner{
    pub account_public_key:String,
    pub provider_generation:String,
}
#[derive(Clone,Eq,PartialEq)]
pub(crate) struct Device{
    pub id:String,
    pub current:bool,
    pub revoked:bool,
}
#[derive(Clone,Eq,PartialEq)]
pub(crate) enum Target{
    OwnDevice(String),
    Account,
    ExternalAccountDevice,
    Group,
}
#[derive(Clone,Eq,PartialEq)]
pub(crate) struct Session{
    pub id:String,
    pub owner_app:String,
    pub target:Target,
    pub protocol:String,
    pub reliable_stream:bool,
    pub open:bool,
}
/// Parsed from GetSessionPeer response, never Session.metadata or Event.Message.from.
#[derive(Clone,Eq,PartialEq)]
pub(crate) struct SessionPeer{
    pub session_id:String,
    pub account_public_key:String,
    pub device_id:String,
    pub initiated_by_local:bool,
}
#[derive(Clone,Copy,Eq,PartialEq)]
pub(crate) enum Purpose{Sync,Credential}
pub(crate) struct OwnDeviceRoute{
    pub purpose:Purpose,
    pub account_public_key:String,
    pub provider_generation:String,
    pub local_device:String,
    pub remote_device:String,
    pub session_id:String,
}
fn canonical_account(id:&str)->bool{
    id.len()==64&&id.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b))
}
fn opaque(id:&str)->bool{!id.is_empty()&&id.len()<=1024&&!id.chars().any(char::is_control)}
fn unique_device<'a>(devices:&'a[Device],id:&str)->Option<&'a Device>{
    let mut it=devices.iter().filter(|v|v.id==id);
    let device=it.next()?;
    it.next().is_none().then_some(device)
}
pub(crate) fn admit_own_device(
    pinned:&ProviderOwner,current:&ProviderOwner,devices:&[Device],session:&Session,
    peer:&SessionPeer,purpose:Purpose,expected_remote_device:&str,
)->Option<OwnDeviceRoute>{
    if pinned!=current||!canonical_account(&current.account_public_key)||
        !opaque(&current.provider_generation)||!opaque(&session.id)||!opaque(expected_remote_device)||
        session.owner_app!=APP_ID||!session.reliable_stream||!session.open||
        peer.session_id!=session.id||peer.account_public_key!=current.account_public_key||
        peer.device_id!=expected_remote_device {return None;}
    if session.protocol!=match purpose{Purpose::Sync=>SYNC_PROTOCOL,Purpose::Credential=>AUTH_PROTOCOL}{
        return None;
    }
    let mut own=devices.iter().filter(|v|v.current);
    let local=own.next()?;
    if own.next().is_some()||local.revoked||!opaque(&local.id)||unique_device(devices,&local.id).is_none(){return None;}
    let remote=unique_device(devices,&peer.device_id)?;
    if remote.current||remote.revoked||remote.id==local.id{return None;}
    // SessionRequest preserves the sender's destination. Check its shape too,
    // but the authenticated peer response above is the actual sender proof.
    let Target::OwnDevice(target)=&session.target else{return None;};
    if target!=if peer.initiated_by_local{&remote.id}else{&local.id}{return None;}
    Some(OwnDeviceRoute{purpose,account_public_key:current.account_public_key.clone(),
        provider_generation:current.provider_generation.clone(),local_device:local.id.clone(),
        remote_device:remote.id.clone(),session_id:session.id.clone()})
}

#[cfg(test)]
mod tests{
    use super::*;
    fn owner()->ProviderOwner{ProviderOwner{account_public_key:"aa".repeat(32),provider_generation:"fixture-generation-1".into()}}
    fn devices()->Vec<Device>{vec![Device{id:"local-fixture".into(),current:true,revoked:false},
        Device{id:"remote-fixture".into(),current:false,revoked:false}]}
    fn session()->Session{Session{id:"fixture-session".into(),owner_app:APP_ID.into(),
        target:Target::OwnDevice("remote-fixture".into()),protocol:AUTH_PROTOCOL.into(),reliable_stream:true,open:true}}
    fn peer()->SessionPeer{SessionPeer{session_id:"fixture-session".into(),account_public_key:"aa".repeat(32),
        device_id:"remote-fixture".into(),initiated_by_local:true}}
    #[test]
    fn exact_own_device_and_provider_generation_only(){
        let expected=owner();let mut now=owner();let mut ds=devices();let mut se=session();let mut pe=peer();
        let admitted=admit_own_device(&expected,&now,&ds,&se,&pe,Purpose::Credential,"remote-fixture").unwrap();
        assert!(admitted.local_device=="local-fixture"&&admitted.remote_device=="remote-fixture"&&
            admitted.session_id==se.id&&admitted.account_public_key==now.account_public_key&&
            admitted.provider_generation==now.provider_generation);
        let admits=|n:&ProviderOwner,d:&[Device],s:&Session,p:&SessionPeer,purpose|
            admit_own_device(&expected,n,d,s,p,purpose,"remote-fixture").is_some();
        now.provider_generation="replacement".into();assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));now=owner();
        pe.account_public_key="bb".repeat(32);assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));pe=peer();
        pe.device_id="different".into();assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));pe=peer();
        ds[1].revoked=true;assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));ds=devices();
        ds.push(ds[1].clone());assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));ds=devices();
        se.owner_app="unrelated.app".into();assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));se=session();
        se.target=Target::Group;assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));
        se.target=Target::Account;assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));
        se.target=Target::ExternalAccountDevice;assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));se=session();
        se.open=false;assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));se=session();
        se.reliable_stream=false;assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));se=session();
        assert!(!admits(&now,&ds,&se,&pe,Purpose::Sync));
        pe.initiated_by_local=false;
        assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));
        se.target=Target::OwnDevice("local-fixture".into());
        assert!(admits(&now,&ds,&se,&pe,Purpose::Credential));
        pe.session_id="unrelated-session".into();assert!(!admits(&now,&ds,&se,&pe,Purpose::Credential));
    }
}
