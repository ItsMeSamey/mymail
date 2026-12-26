//! Bounded, private, peer-only MIME cache. A Centeral own-device route is a
//! transport identity, not a grant to share a mailbox. The caller must supply
//! a locally admitted, directional pair grant and an independently established
//! app pair key. Never import provider flags, auth, commands, or paths.
use crate::centeral_peer_admission::{OwnDeviceRoute,Purpose};
use mail_backend::mail_file::{self,Letter};
use ring::{aead,rand::{SecureRandom,SystemRandom}};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{fs::{self,File,OpenOptions},io::{self,Read,Write},os::unix::fs::{MetadataExt,OpenOptionsExt},path::{Path,PathBuf}};

// JSON Vec<u8> in the documented IPC encoding takes at most 4 bytes per
// element. Keep the entire sealed packet below the existing 256KiB frame.
const MAX_MIME:usize=48*1024;
const MAX_HEADER:usize=4096;
const MAX_PACKET:usize=MAX_MIME+MAX_HEADER+64;
const MAX_RECORDS:usize=32;
const DENIED:&str="Peer mailbox grant changed";
const INVALID:&str="Invalid peer mail record";
const STORAGE:&str="Peer cache unavailable";
const CONFLICT:&str="Conflicting immutable peer record";
const DOMAIN:&str="bettermail.peer-mime.v1";

fn opaque(s:&str,max:usize)->bool{!s.is_empty()&&s.len()<=max&&!s.chars().any(char::is_control)}
fn hash(bytes:&[u8])->String{format!("{:x}",Sha256::digest(bytes))}
fn digest(s:&str)->bool{s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b))}
fn encode(v:&Value)->Result<Vec<u8>,&'static str>{serde_json::to_vec(v).map_err(|_|INVALID)}

/// Locally established mailbox/pair grant. No public JSON constructor or
/// access to the key, no Debug. Actual persistence/pair UI is a separate
/// admission layer, not inferred from a remote packet or session metadata.
pub(crate) struct MailGrant{
    account:String,generation:String,local_device:String,remote_device:String,
    mailbox_host:String,mailbox_user:String,epoch:u64,send:bool,receive:bool,
    key:aead::LessSafeKey,
}
impl MailGrant{
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn established(account:&str,generation:&str,local:&str,remote:&str,host:&str,user:&str,
        epoch:u64,send:bool,receive:bool,key:&[u8;32])->Result<Self,&'static str>{
        if !digest(account)||!opaque(generation,128)||!opaque(local,1024)||!opaque(remote,1024)||local==remote||
            !opaque(host,512)||host!=host.trim().to_ascii_lowercase()||!opaque(user,512)||user!=user.trim()||epoch==0||(!send&&!receive){return Err(DENIED);}
        Ok(Self{account:account.into(),generation:generation.into(),local_device:local.into(),remote_device:remote.into(),
            mailbox_host:host.into(),mailbox_user:user.into(),epoch,send,receive,
            key:aead::LessSafeKey::new(aead::UnboundKey::new(&aead::CHACHA20_POLY1305,key).map_err(|_|DENIED)?)})
    }
    fn aad(&self,route:&OwnDeviceRoute,sending:bool)->Result<Vec<u8>,&'static str>{
        if route.purpose!=Purpose::Sync||route.account_public_key!=self.account||route.provider_generation!=self.generation||route.local_device!=self.local_device||
            route.remote_device!=self.remote_device||!opaque(&route.session_id,1024)||!(if sending{self.send}else{self.receive}){return Err(DENIED);}
        let (src,dst)=if sending{(&self.local_device,&self.remote_device)}else{(&self.remote_device,&self.local_device)};
        // Both local Provider generations are intentionally different; check
        // them independently above, not in the shared associated data.
        encode(&json!([DOMAIN,&self.account,src,dst,&route.session_id,self.epoch,&self.mailbox_host,&self.mailbox_user]))
    }
    pub(crate) fn admits_mailbox(&self,owner:&Value)->bool{
        owner.as_array().is_some_and(|parts|parts.len()==2&&parts[0].as_str()==Some(self.mailbox_host.as_str())&&parts[1].as_str()==Some(self.mailbox_user.as_str()))
    }
    pub(crate) fn admit_send(&self,route:&OwnDeviceRoute)->Result<(),&'static str>{self.aad(route,true).map(|_|())}
    fn own(&self)->MailboxOwner<'_>{MailboxOwner{account:&self.account,host:&self.mailbox_host,user:&self.mailbox_user}}
}
struct MailboxOwner<'a>{account:&'a str,host:&'a str,user:&'a str}
impl MailboxOwner<'_>{
    fn scope(&self)->Result<String,&'static str>{Ok(hash(&encode(&json!([DOMAIN,self.account,self.host,self.user]))?))}
}

/// Immutable provider identity. UIDVALIDITY is required, and a raw UID on its
/// own is never a stable document identity. This initial slice accepts IMAP
/// immutable records only; peer cannot authorize local Maildir imports.
#[derive(Clone,Eq,PartialEq)]
pub(crate) struct RecordId{folder:String,uid_validity:u32,uid:u32}
impl RecordId{
    pub(crate) fn imap(folder:&str,uid_validity:u32,uid:u32)->Result<Self,&'static str>{
        if !opaque(folder,1024)||uid_validity==0||uid==0{return Err(INVALID);}
        Ok(Self{folder:folder.into(),uid_validity,uid})
    }
    fn key(&self,owner:&MailboxOwner<'_>)->Result<String,&'static str>{
        Ok(hash(&encode(&json!([DOMAIN,owner.account,owner.host,owner.user,&self.folder,self.uid_validity,self.uid]))?))
    }
}
fn header(owner:&MailboxOwner<'_>,id:&RecordId,raw:&[u8])->Result<Value,&'static str>{
    Ok(json!({"mailboxScope":owner.scope()?,"folder":&id.folder,"uidValidity":id.uid_validity,"uid":id.uid,"bytes":raw.len(),"sha256":hash(raw)}))
}
fn record(owner:&MailboxOwner<'_>,id:&RecordId,raw:&[u8])->Result<Vec<u8>,&'static str>{
    if raw.is_empty()||raw.len()>MAX_MIME||mail_file::headers_projection(raw).is_none(){return Err(INVALID);}
    let meta=encode(&header(owner,id,raw)?)?;
    if meta.len()>MAX_HEADER{return Err(INVALID);}
    let mut packet=Vec::with_capacity(4+meta.len()+raw.len());
    packet.extend_from_slice(&(meta.len() as u32).to_be_bytes());packet.extend_from_slice(&meta);packet.extend_from_slice(raw);
    Ok(packet)
}
fn parse_record<'a>(owner:&MailboxOwner<'_>,packet:&'a [u8])->Result<(RecordId,&'a [u8]),&'static str>{
    let length=u32::from_be_bytes(packet.get(..4).ok_or(INVALID)?.try_into().map_err(|_|INVALID)?) as usize;
    if length==0||length>MAX_HEADER{return Err(INVALID);}
    let v:Value=serde_json::from_slice(packet.get(4..4+length).ok_or(INVALID)?).map_err(|_|INVALID)?;
    let raw=packet.get(4+length..).ok_or(INVALID)?;
    let id=RecordId::imap(v["folder"].as_str().ok_or(INVALID)?,v["uidValidity"].as_u64().and_then(|n|u32::try_from(n).ok()).ok_or(INVALID)?,
        v["uid"].as_u64().and_then(|n|u32::try_from(n).ok()).ok_or(INVALID)?)?;
    if raw.is_empty()||raw.len()>MAX_MIME||mail_file::headers_projection(raw).is_none(){return Err(INVALID);}
    let canonical=header(owner,&id,raw)?;
    if v!=canonical{return Err(INVALID);}
    // Exact canonical bytes: no unknown/duplicate header keys or alternate
    // JSON forms which could make replay comparisons ambiguous.
    if packet[4..4+length]!=encode(&canonical)?{return Err(INVALID);}
    Ok((id,raw))
}

/// Actual documented Centeral SessionWrite request body. A recipient receives
/// only AEAD ciphertext; auth and account credentials are not accepted here.
/// The transport must perform owner-bound session mutation admission; this
/// constructor does not send or attempt a real Provider call.
pub(crate) fn session_write(grant:&MailGrant,route:&OwnDeviceRoute,id:&RecordId,raw:&[u8])->Result<Value,&'static str>{
    let aad=grant.aad(route,true)?;let mut body=record(&grant.own(),id,raw)?;
    let mut nonce=[0;12];SystemRandom::new().fill(&mut nonce).map_err(|_|INVALID)?;
    grant.key.seal_in_place_append_tag(aead::Nonce::assume_unique_for_key(nonce),aead::Aad::from(aad),&mut body).map_err(|_|INVALID)?;
    let mut payload=Vec::with_capacity(13+body.len());payload.push(1);payload.extend_from_slice(&nonce);payload.extend_from_slice(&body);
    if payload.len()>MAX_PACKET{return Err(INVALID);}
    Ok(json!({"operation":"session_write","session_id":&route.session_id,"payload":payload}))
}

fn session_data(grant:&MailGrant,route:&OwnDeviceRoute,event:&Value)->Result<Vec<u8>,&'static str>{
    let aad=grant.aad(route,false)?;
    if event["type"]!="session_data"||event["session_id"].as_str()!=Some(route.session_id.as_str())||
        event.as_object().is_none_or(|v|v.len()!=3){return Err(DENIED);}
    let bytes=event["payload"].as_array().filter(|a|a.len()>29&&a.len()<=MAX_PACKET).ok_or(INVALID)?;
    let mut payload=Vec::with_capacity(bytes.len());
    for byte in bytes{payload.push(byte.as_u64().and_then(|n|u8::try_from(n).ok()).ok_or(INVALID)?);}
    if payload[0]!=1{return Err(INVALID);}
    let nonce:[u8;12]=payload[1..13].try_into().map_err(|_|INVALID)?;
    let body=grant.key.open_in_place(aead::Nonce::assume_unique_for_key(nonce),aead::Aad::from(aad),&mut payload[13..]).map_err(|_|INVALID)?;
    let length=body.len();payload.copy_within(13..13+length,0);payload.truncate(length);
    Ok(payload)
}

#[derive(PartialEq,Eq,Debug)]
pub(crate) enum Receipt{Cached,Unchanged}
/// Root is an app-controlled private Cache subtree, never a peer path. One
/// writer actor owns each cache in normal operation. The same-user directory
/// lock and no-clobber link also serialize independent local instances.
pub(crate) struct PeerCache{dir:PathBuf}
impl PeerCache{
    pub(crate) fn new(root:&Path)->Self{Self{dir:root.join("peer-mime-v1")}}
    fn directory(&self,create:bool)->Result<File,&'static str>{
        if create{crate::cache::private_dir(&self.dir).map_err(|_|STORAGE)?;}
        open_private_directory(&self.dir)
    }
    pub(crate) fn receive(&self,grant:&MailGrant,route:&OwnDeviceRoute,event:&Value)->Result<Receipt,&'static str>{
        let packet=session_data(grant,route,event)?;
        let (id,_)=parse_record(&grant.own(),&packet)?;let key=id.key(&grant.own())?;
        let dir=self.directory(true)?;
        lock(&dir)?;
        let path=fd_path(&dir).join(&key);
        match private_read(&path){
            Ok(old)=>return if old==packet{Ok(Receipt::Unchanged)}else{Err(CONFLICT)},
            Err(e) if e.kind()==io::ErrorKind::NotFound=>{},
            Err(_)=>return Err(STORAGE),
        }
        // Count only this dedicated cache's entries, not user files. Never
        // grow past its bounded admission budget or evict another record
        // implicitly. Private metadata-only scan happens on a new receipt.
        let mut count=0;
        for entry in fs::read_dir(fd_path(&dir)).map_err(|_|STORAGE)?{
            let _=entry.map_err(|_|STORAGE)?;count+=1;if count>=MAX_RECORDS{return Err(STORAGE);}
        }
        let mut random=[0;16];SystemRandom::new().fill(&mut random).map_err(|_|STORAGE)?;
        let tmp=fd_path(&dir).join(format!("tmp-{}",hash(&random)));
        let mut file=OpenOptions::new().write(true).create_new(true).mode(0o600).custom_flags(libc::O_NOFOLLOW|libc::O_CLOEXEC).open(&tmp).map_err(|_|STORAGE)?;
        let result=file.write_all(&packet).and_then(|_|{drop(file);fs::hard_link(&tmp,&path)});
        let cleanup=fs::remove_file(&tmp);
        result.and(cleanup).map_err(|_|STORAGE)?;
        Ok(Receipt::Cached)
    }
    /// Offline peer-only reader. No server fetch, flag change, live cache row
    /// or reply target is created. The exact local mailbox/account identity
    /// controls the filename; the peer never supplies a filesystem path.
    pub(crate) fn open_offline(&self,grant:&MailGrant,id:&RecordId)->Result<Letter,&'static str>{
        if !grant.receive{return Err(DENIED);}
        let dir=self.directory(false)?;let packet=private_read(&fd_path(&dir).join(id.key(&grant.own())?)).map_err(|_|STORAGE)?;
        let (stored,raw)=parse_record(&grant.own(),&packet)?;if &stored!=id{return Err(INVALID);}
        let mut letter=mail_file::read(raw).ok_or(INVALID)?;
        letter.reply_address=None;Ok(letter)
    }
}
fn open_private_directory(path:&Path)->Result<File,&'static str>{
    let file=OpenOptions::new().read(true).custom_flags(libc::O_DIRECTORY|libc::O_NOFOLLOW|libc::O_CLOEXEC).open(path).map_err(|_|STORAGE)?;
    let m=file.metadata().map_err(|_|STORAGE)?;
    if !m.is_dir()||m.uid()!=unsafe{libc::geteuid()}||m.mode()&0o7777!=0o700{return Err(STORAGE);}
    Ok(file)
}

/// Source export uses the same descriptor-anchored private read as the
/// receiving cache, not a Path metadata check followed by a reopening read.
/// Only the already recomputed canonical app cache filename is admitted.
pub(crate) fn read_cached_original(root:&Path,name:&str,bytes:u64,mid:&Option<String>)->Result<Vec<u8>,&'static str>{
    if name.len()!=16||!name.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b))||
        bytes==0||bytes>MAX_MIME as u64{return Err(INVALID);}
    let dir=open_private_directory(root)?;
    let raw=private_read(&fd_path(&dir).join(name)).map_err(|_|STORAGE)?;
    if raw.len() as u64!=bytes{return Err(INVALID);}
    let letter=mail_file::read(&raw).ok_or(INVALID)?;
    if mid.as_ref().is_some_and(|id|id!=&letter.message_id){return Err(INVALID);}
    Ok(raw)
}
fn lock(dir:&File)->Result<(),&'static str>{use std::os::fd::AsRawFd;
    // Do not block a UI worker on another process holding the cache lock.
    if unsafe{libc::flock(dir.as_raw_fd(),libc::LOCK_EX|libc::LOCK_NB)}!=0{return Err(STORAGE);}Ok(())
}
fn fd_path(dir:&File)->PathBuf{use std::os::fd::AsRawFd;PathBuf::from(format!("/proc/self/fd/{}",dir.as_raw_fd()))}
fn private_read(path:&Path)->io::Result<Vec<u8>>{
    let file=OpenOptions::new().read(true).custom_flags(libc::O_NOFOLLOW|libc::O_NONBLOCK|libc::O_CLOEXEC).open(path)?;
    let before=file.metadata()?;
    if !before.is_file()||before.uid()!=unsafe{libc::geteuid()}||before.mode()&0o7777!=0o600||before.nlink()!=1||before.len()>MAX_PACKET as u64{
        return Err(io::ErrorKind::InvalidData.into());
    }
    let mut bytes=Vec::with_capacity(before.len() as usize);
    (&file).take(MAX_PACKET as u64+1).read_to_end(&mut bytes)?;
    let after=file.metadata()?;
    if bytes.len() as u64!=before.len()||after.len()!=before.len()||after.mtime()!=before.mtime()||after.mtime_nsec()!=before.mtime_nsec()||
        after.ctime()!=before.ctime()||after.ctime_nsec()!=before.ctime_nsec()||after.nlink()!=1||after.mode()&0o7777!=0o600{return Err(io::ErrorKind::InvalidData.into());}
    Ok(bytes)
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::centeral_peer_admission::{admit_own_device,ProviderOwner,Device,Session,SessionPeer,Target,Purpose,APP_ID,SYNC_PROTOCOL};
    fn route(sending:bool)->OwnDeviceRoute{
        let (local,remote)=if sending{("desktop","android")}else{("android","desktop")};
        let owner=ProviderOwner{account_public_key:"aa".repeat(32),provider_generation:format!("gen-{local}")};
        let devices=[Device{id:local.into(),current:true,revoked:false},Device{id:remote.into(),current:false,revoked:false}];
        let session=Session{id:"fixture-session".into(),owner_app:APP_ID.into(),target:Target::OwnDevice("android".into()),protocol:SYNC_PROTOCOL.into(),reliable_stream:true,open:true};
        let peer=SessionPeer{session_id:session.id.clone(),account_public_key:owner.account_public_key.clone(),device_id:remote.into(),initiated_by_local:sending};
        admit_own_device(&owner,&owner,&devices,&session,&peer,Purpose::Sync,remote).unwrap()
    }
    fn grant(route:&OwnDeviceRoute,send:bool,receive:bool,user:&str,epoch:u64,key:[u8;32])->MailGrant{
        MailGrant::established(&route.account_public_key,&route.provider_generation,&route.local_device,&route.remote_device,"mail.example.invalid",user,epoch,send,receive,&key).unwrap()
    }
    fn event(write:&Value)->Value{assert_eq!(write["operation"],"session_write");json!({"type":"session_data","session_id":write["session_id"],"payload":write["payload"]})}
    #[test]
    fn two_device_encrypted_mime_cache_replay_and_offline_open(){
        let source=route(true);let dest=route(false);
        let a=grant(&source,true,false,"synthetic@example.invalid",7,[19;32]);
        let b=grant(&dest,false,true,"synthetic@example.invalid",7,[19;32]);
        let id=RecordId::imap("INBOX",11,123).unwrap();
        let raw=b"From: fixture@example.invalid\r\nTo: synthetic@example.invalid\r\nSubject: Synthetic peer mail\r\nMessage-ID: <fixture-1@example.invalid>\r\n\r\nOpaque fixture only.";
        let write=session_write(&a,&source,&id,raw).unwrap();
        let wire=encode(&write).unwrap();assert!(wire.len()<256*1024);
        let ciphertext=write["payload"].as_array().unwrap().iter().map(|n|n.as_u64().unwrap() as u8).collect::<Vec<_>>();
        assert!(!ciphertext.windows(raw.len()).any(|v|v==raw));
        let data=event(&serde_json::from_slice(&wire).unwrap());
        let root=std::env::temp_dir().join(format!("bettermail-peer-synthetic-{}",std::process::id()));
        fs::DirBuilder::new().create(&root).unwrap();struct Cleanup(PathBuf);impl Drop for Cleanup{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
        let _cleanup=Cleanup(root.clone());let cache=PeerCache::new(&root);
        let wrong=grant(&dest,false,true,"other@example.invalid",7,[19;32]);assert!(cache.receive(&wrong,&dest,&data).is_err());assert!(!cache.dir.exists());
        let wrong=grant(&dest,false,true,"synthetic@example.invalid",8,[19;32]);assert!(cache.receive(&wrong,&dest,&data).is_err());
        let wrong=grant(&dest,false,true,"synthetic@example.invalid",7,[20;32]);assert!(cache.receive(&wrong,&dest,&data).is_err());
        let mut auth_route=route(false);auth_route.purpose=Purpose::Credential;assert!(cache.receive(&b,&auth_route,&data).is_err());
        let mut replacement=route(false);replacement.provider_generation="stale-generation".into();assert!(cache.receive(&b,&replacement,&data).is_err());
        let mut damaged=data.clone();damaged["payload"][20]=json!((damaged["payload"][20].as_u64().unwrap()+1)%256);assert!(cache.receive(&b,&dest,&damaged).is_err());
        let mut mismatched=data.clone();mismatched["session_id"]=json!("wrong");assert!(cache.receive(&b,&dest,&mismatched).is_err());
        assert_eq!(cache.receive(&b,&dest,&data).unwrap(),Receipt::Cached);
        let file=cache.dir.join(id.key(&b.own()).unwrap());let old=file.metadata().unwrap();
        assert_eq!(cache.receive(&b,&dest,&data).unwrap(),Receipt::Unchanged);
        let resealed=event(&session_write(&a,&source,&id,raw).unwrap());assert_eq!(cache.receive(&b,&dest,&resealed).unwrap(),Receipt::Unchanged);
        let changed=b"From: fixture@example.invalid\r\nSubject: Different body\r\n\r\nSame UID conflict";
        assert_eq!(cache.receive(&b,&dest,&event(&session_write(&a,&source,&id,changed).unwrap())).unwrap_err(),CONFLICT);
        let restarted=PeerCache::new(&root);let letter=restarted.open_offline(&b,&id).unwrap();assert_eq!(letter.subject,"Synthetic peer mail");assert!(letter.reply_address.is_none());
        let now=file.metadata().unwrap();assert_eq!((old.ino(),old.mtime(),old.mtime_nsec(),old.ctime(),old.ctime_nsec()),(now.ino(),now.mtime(),now.mtime_nsec(),now.ctime(),now.ctime_nsec()));
        assert!(restarted.open_offline(&b,&RecordId::imap("INBOX",12,123).unwrap()).is_err());
        assert_eq!(fs::read_dir(&cache.dir).unwrap().count(),1);
        // A valid private record physically misplaced under another mailbox
        // filename cannot become that mailbox's offline message.
        let other=grant(&dest,false,true,"other@example.invalid",7,[19;32]);
        let misplaced=cache.dir.join(id.key(&other.own()).unwrap());
        fs::copy(&file,misplaced).unwrap();assert!(restarted.open_offline(&other,&id).is_err());
    }
}
