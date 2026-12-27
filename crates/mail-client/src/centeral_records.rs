//! Bounded, private, peer-only MIME cache. A Centeral own-device route is a
//! transport identity, not a grant to share a mailbox. The caller must supply
//! a locally admitted, directional pair grant and an independently established
//! app pair key. Never import provider flags, auth, commands, or paths.
use crate::centeral_peer_admission::{OwnDeviceRoute,Purpose};
use mail_backend::mail_file::{self,Letter};
use ring::{aead,rand::{SecureRandom,SystemRandom}};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{fs::{self,File,OpenOptions},io::{self,Read,Write,Seek,SeekFrom},os::unix::fs::{MetadataExt,OpenOptionsExt},path::{Path,PathBuf}};

// JSON Vec<u8> in the documented IPC encoding takes at most 4 bytes per
// element. Keep the entire sealed packet below the existing 256KiB frame.
const MAX_MIME:usize=48*1024;
const MAX_HEADER:usize=4096;
const MAX_PACKET:usize=MAX_MIME+MAX_HEADER+64;
const MAX_RECORDS:usize=32;
const DENIED:&str="Peer mailbox grant changed";
const INVALID:&str="Invalid peer mail record";
const STORAGE:&str="Peer cache unavailable";
const UNCERTAIN:&str="Peer cache durability uncertain";
const CONFLICT:&str="Conflicting immutable peer record";
const DOMAIN:&str="bettermail.peer-mime.v1";
const PEER_MIME_DIR:&str="peer-mime-v1";
const OWNED_JOURNAL_DIR:&str="peer-owned-record-v1";
mod owned_journal;
pub(crate) const OWNED_CONTROL_DIR:&str="peer-owned-control-v1";
mod owned_control_journal;

/// A synchronous, worker-owned local review anchor, not a data grant.
/// The receipt and folder are borrowed from the actual current Client;
/// account/provider replacement cannot mutate that Client while held.
/// The store pins the separate durable app-data root, without writes.
/// No app-local numeric registry/approval, ReviewedDecision mint, key,
/// network, Provider operation, or public request is exposed here.
pub(crate) struct ControlReviewOwner<'a>{
    receipt:&'a crate::provider_identity::Receipt,
    folder:&'a str,uid_validity:u32,
    _journal:owned_control_journal::OwnedControlJournal,
}
impl<'a> ControlReviewOwner<'a>{
    pub(crate) fn new(receipt:&'a crate::provider_identity::Receipt,folder:&'a str,uid_validity:u32,
        data_anchor:&Path,data_root:&Path)->Result<Self,&'static str>{
        if uid_validity==0||!opaque(folder,512){return Err(DENIED);}
        Ok(Self{receipt,folder,uid_validity,_journal:owned_control_journal::OwnedControlJournal::new_anchored(data_anchor,data_root)?})
    }
    // Future actor must retain exact ownership, not compare email or
    // provider principal alone across distinct Client/receipt instances.
    pub(crate) fn matches(&self,receipt:&crate::provider_identity::Receipt,folder:&str,uid_validity:u32)->bool{
        std::ptr::eq(self.receipt,receipt)&&self.folder==folder&&self.uid_validity==uid_validity&&self._journal.root_current()
    }
}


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
struct ImmutableWrite{
    outcome:Receipt,
    file:File,
    metadata:fs::Metadata,
}
#[derive(Clone,Copy,PartialEq,Eq)]
enum CommitFault{
    None,
    #[cfg(test)] BeforeLink,
    #[cfg(test)] BeforeBarrier,
    #[cfg(test)] CorruptBeforeQualify,
}
impl CommitFault{
    fn before_link(self)->bool{
        #[cfg(test)] {self==Self::BeforeLink}
        #[cfg(not(test))] {false}
    }
    fn before_barrier(self)->bool{
        #[cfg(test)] {self==Self::BeforeBarrier}
        #[cfg(not(test))] {false}
    }
}
impl PeerCache{
    pub(crate) fn new(root:&Path)->Self{Self{dir:root.join(PEER_MIME_DIR)}}
    fn child_name(&self)->Option<&str>{
        self.dir.file_name()?.to_str().filter(|name|matches!(*name,PEER_MIME_DIR|OWNED_JOURNAL_DIR|OWNED_CONTROL_DIR))
    }
    // The account cache root already exists and was admitted by Cache. Pin
    // it before touching its dedicated child; never create through a caller
    // path, follow a child symlink, or repair an unexpected child mode.
    fn directory(&self,create:bool)->Result<(File,File),&'static str>{
        self.directory_pinned(create,None)
    }
    // For the durable control actor, prevent even first-child creation
    // under a replacement root. Existing cache/read paths remain unchanged.
    fn directory_pinned(&self,create:bool,expected_parent:Option<&File>)->Result<(File,File),&'static str>{
        use std::os::unix::fs::DirBuilderExt;
        let parent=open_private_directory(self.dir.parent().ok_or(STORAGE)?)?;
        if let Some(expected)=expected_parent{
            if private_directory_identity(expected).ok().zip(private_directory_identity(&parent).ok())
                .is_none_or(|(a,b)|a!=b)||!expected.metadata().is_ok_and(|m|m.nlink()>0){return Err(STORAGE);}
        }
        let path=fd_path(&parent).join(self.child_name().ok_or(STORAGE)?);
        if create{
            match fs::DirBuilder::new().mode(0o700).create(&path){
                Ok(())=>{},
                Err(e) if e.kind()==io::ErrorKind::AlreadyExists=>{},
                Err(_)=>return Err(STORAGE),
            }
        }
        let dir=open_private_directory(&path)?;
        if !self.current_directory(&parent,&dir){return Err(STORAGE);}
        Ok((parent,dir))
    }
    fn current_directory(&self,parent:&File,dir:&File)->bool{
        let Some(root)=self.dir.parent()else{return false;};
        let Ok(current_parent)=open_private_directory(root)else{return false;};
        let Some(name)=self.child_name()else{return false;};
        let Ok(current_dir)=open_private_directory(&fd_path(&current_parent).join(name))else{return false;};
        let same=|a:&File,b:&File|private_directory_identity(a).ok().zip(private_directory_identity(b).ok())
            .is_some_and(|(a,b)|a==b);
        same(parent,&current_parent)&&same(dir,&current_dir)&&parent.metadata().is_ok_and(|m|m.nlink()>0)&&dir.metadata().is_ok_and(|m|m.nlink()>0)
    }
    // A visible exact file is not a durable receipt. Requalify existing
    // bytes on the SAME admitted FD, then sync the child and its parent.
    // The latter also qualifies first creation of the dedicated child.
    // The application-owned account root is the storage anchor; this is not
    // a cursor/ACK transaction, and never authorizes deleting local mail.
    fn qualify(&self,parent:&File,dir:&File,path:&Path,file:&File,expected:&fs::Metadata,
        fault:CommitFault)->Result<(),&'static str>{
        if !self.current_directory(parent,dir)||!current_private_packet(path,file,expected){return Err(UNCERTAIN);}
        if fault.before_barrier()||file.sync_all().is_err()
            ||dir.sync_all().is_err()||parent.sync_all().is_err(){return Err(UNCERTAIN);}
        if !self.current_directory(parent,dir)||!current_private_packet(path,file,expected){return Err(UNCERTAIN);}
        Ok(())
    }
    pub(crate) fn receive(&self,grant:&MailGrant,route:&OwnDeviceRoute,event:&Value)->Result<Receipt,&'static str>{
        self.store_packet(grant,session_data(grant,route,event)?)
    }
    fn store_packet(&self,grant:&MailGrant,packet:Vec<u8>)->Result<Receipt,&'static str>{
        self.store_packet_with_fault(grant,packet,CommitFault::None)
    }
    fn store_packet_with_fault(&self,grant:&MailGrant,packet:Vec<u8>,fault:CommitFault)->Result<Receipt,&'static str>{
        let (id,_)=parse_record(&grant.own(),&packet)?;let key=id.key(&grant.own())?;
        let (parent,dir)=self.directory(true)?;
        lock(&dir)?;
        Ok(self.commit_immutable(&parent,&dir,&key,&packet,MAX_PACKET,MAX_RECORDS,fault)?.outcome)
    }
    // Caller holds the exact dedicated directory flock. Both legacy cache
    // and owned journal use the same immutable publication/durability path.
    // Retain the exact qualified FD for any dependent visibility receipt.
    fn commit_immutable(&self,parent:&File,dir:&File,name:&str,packet:&[u8],limit:usize,max_entries:usize,
        fault:CommitFault)->Result<ImmutableWrite,&'static str>{
        if !self.current_directory(parent,dir)||packet.is_empty()||packet.len()>limit||limit>MAX_PACKET||
            !local_file_name(name){return Err(STORAGE);}
        let path=fd_path(dir).join(name);
        match private_read_snapshot(&path,limit){
            Ok((file,old,observed))=>{
                if old.as_slice()!=packet{return Err(CONFLICT);}
                self.qualify(parent,dir,&path,&file,&observed,fault)?;
                return Ok(ImmutableWrite{outcome:Receipt::Unchanged,file,metadata:observed});
            }
            Err(e) if e.kind()==io::ErrorKind::NotFound=>{},
            Err(_)=>return Err(STORAGE),
        }
        // Count only this dedicated cache's entries, not user files. Never
        // grow past its bounded admission budget or evict another record
        // implicitly. Private metadata-only scan happens on a new receipt.
        let mut count=0;
        for entry in fs::read_dir(fd_path(dir)).map_err(|_|STORAGE)?{
            let _=entry.map_err(|_|STORAGE)?;count+=1;if count>=max_entries{return Err(STORAGE);}
        }
        let mut random=[0;16];SystemRandom::new().fill(&mut random).map_err(|_|STORAGE)?;
        let tmp=fd_path(dir).join(format!("tmp-{}",hash(&random)));
        let mut file=OpenOptions::new().read(true).write(true).create_new(true).mode(0o600).custom_flags(libc::O_NOFOLLOW|libc::O_CLOEXEC).open(&tmp).map_err(|_|STORAGE)?;
        if file.write_all(packet).and_then(|_|file.sync_all()).is_err()||fault.before_link(){
            let _=fs::remove_file(&tmp);
            return Err(STORAGE);
        }
        // Never publish through a retired directory, and never clobber an
        // immutable name. Once the link exists, do not pretend a later
        // barrier/cleanup error rolled it back or return a successful receipt.
        if !self.current_directory(parent,dir)||fs::hard_link(&tmp,&path).is_err(){
            let _=fs::remove_file(&tmp);
            return Err(STORAGE);
        }
        if fs::remove_file(&tmp).is_err(){return Err(UNCERTAIN);}
        // Capture the exact post-link inode, read back the bounded bytes
        // through this SAME admitted file descriptor, then sync that exact
        // snapshot again (the link count has changed). A length-only check
        // cannot prove the bytes survived a same-UID external mutation.
        #[cfg(test)]
        if fault==CommitFault::CorruptBeforeQualify{
            file.seek(SeekFrom::Start(0)).and_then(|_|file.write_all(&[packet[0]^1])).map_err(|_|UNCERTAIN)?;
        }
        let observed=verify_written_packet(&mut file,&path,packet,limit)?;
        self.qualify(parent,dir,&path,&file,&observed,fault)?;
        Ok(ImmutableWrite{outcome:Receipt::Cached,file,metadata:observed})
    }
    /// Offline peer-only reader. No server fetch, flag change, live cache row
    /// or reply target is created. The exact local mailbox/account identity
    /// controls the filename; the peer never supplies a filesystem path.
    pub(crate) fn open_offline(&self,grant:&MailGrant,id:&RecordId)->Result<Letter,&'static str>{
        if !grant.receive{return Err(DENIED);}
        let (parent,dir)=self.directory(false)?;
        let packet=private_read(&fd_path(&dir).join(id.key(&grant.own())?)).map_err(|_|STORAGE)?;
        if !self.current_directory(&parent,&dir){return Err(STORAGE);}
        let (stored,raw)=parse_record(&grant.own(),&packet)?;if &stored!=id{return Err(INVALID);}
        let mut letter=mail_file::read(raw).ok_or(INVALID)?;
        letter.reply_address=None;Ok(letter)
    }
}
fn open_private_directory(path:&Path)->Result<File,&'static str>{
    open_private_directory_io(path).map_err(|_|STORAGE)
}
fn private_directory_identity(file:&File)->io::Result<(u64,u64)>{
    let m=file.metadata()?;
    if !m.is_dir()||m.uid()!=unsafe{libc::geteuid()}||m.mode()&0o7777!=0o700{
        return Err(io::ErrorKind::InvalidData.into());
    }
    Ok((m.dev(),m.ino()))
}
fn open_private_directory_io(path:&Path)->io::Result<File>{
    let file=OpenOptions::new().read(true).custom_flags(libc::O_DIRECTORY|libc::O_NOFOLLOW|libc::O_CLOEXEC).open(path)?;
    private_directory_identity(&file)?;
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
    private_read_snapshot(path,MAX_PACKET).map(|(_,bytes,_)|bytes)
}
fn current_private_packet(path:&Path,file:&File,expected:&fs::Metadata)->bool{
    let exact=|m:&fs::Metadata|m.is_file()&&m.uid()==unsafe{libc::geteuid()}&&m.mode()&0o7777==0o600&&m.nlink()==1
        &&m.dev()==expected.dev()&&m.ino()==expected.ino()&&m.len()==expected.len()
        &&m.mtime()==expected.mtime()&&m.mtime_nsec()==expected.mtime_nsec()
        &&m.ctime()==expected.ctime()&&m.ctime_nsec()==expected.ctime_nsec();
    file.metadata().is_ok_and(|m|exact(&m))&&path.symlink_metadata().is_ok_and(|m|exact(&m))
}
fn private_read_snapshot(path:&Path,limit:usize)->io::Result<(File,Vec<u8>,fs::Metadata)>{
    let file=OpenOptions::new().read(true).custom_flags(libc::O_NOFOLLOW|libc::O_NONBLOCK|libc::O_CLOEXEC).open(path)?;
    let before=file.metadata()?;
    if !before.is_file()||before.uid()!=unsafe{libc::geteuid()}||before.mode()&0o7777!=0o600||before.nlink()!=1||before.len()>limit as u64{
        return Err(io::ErrorKind::InvalidData.into());
    }
    let mut bytes=Vec::with_capacity(before.len() as usize);
    (&file).take(limit as u64+1).read_to_end(&mut bytes)?;
    let after=file.metadata()?;
    if bytes.len() as u64!=before.len()||after.len()!=before.len()||after.mtime()!=before.mtime()||after.mtime_nsec()!=before.mtime_nsec()||
        after.ctime()!=before.ctime()||after.ctime_nsec()!=before.ctime_nsec()||after.nlink()!=1||after.mode()&0o7777!=0o600{return Err(io::ErrorKind::InvalidData.into());}
    Ok((file,bytes,after))
}
fn local_file_name(name:&str)->bool{
    !name.is_empty()&&name.len()<=144&&name.bytes().all(|v|v.is_ascii_digit()||(b'a'..=b'z').contains(&v)||v==b'-')
}
fn verify_written_packet(file:&mut File,path:&Path,packet:&[u8],limit:usize)->Result<fs::Metadata,&'static str>{
    if packet.is_empty()||packet.len()>limit||limit>MAX_PACKET{return Err(UNCERTAIN);}
    let observed=file.metadata().map_err(|_|UNCERTAIN)?;
    if observed.len()!=packet.len() as u64||!current_private_packet(path,file,&observed){return Err(UNCERTAIN);}
    file.seek(SeekFrom::Start(0)).map_err(|_|UNCERTAIN)?;
    let mut scratch=[0u8;8192];
    for chunk in packet.chunks(scratch.len()){
        file.read_exact(&mut scratch[..chunk.len()]).map_err(|_|UNCERTAIN)?;
        if &scratch[..chunk.len()]!=chunk{return Err(UNCERTAIN);}
    }
    if file.read(&mut scratch[..1]).map_err(|_|UNCERTAIN)?!=0||!current_private_packet(path,file,&observed){return Err(UNCERTAIN);}
    Ok(observed)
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
    fn immutable_peer_cache_requires_exact_durability_barrier(){
        use std::os::unix::fs::DirBuilderExt;
        let dest=route(false);
        let b=grant(&dest,false,true,"synthetic@example.invalid",7,[19;32]);
        let id=RecordId::imap("INBOX",11,123).unwrap();
        let raw=b"From: fixture@example.invalid\r\nSubject: Durability fixture\r\n\r\nSynthetic only.";
        let packet=record(&b.own(),&id,raw).unwrap();
        let mut random=[0;16];SystemRandom::new().fill(&mut random).unwrap();
        let root=std::env::temp_dir().join(format!("bettermail-peer-durability-{}",hash(&random)));
        fs::DirBuilder::new().mode(0o700).create(&root).unwrap();
        struct Cleanup(PathBuf);impl Drop for Cleanup{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
        let _cleanup=Cleanup(root.clone());let cache=PeerCache::new(&root);
        let file=cache.dir.join(id.key(&b.own()).unwrap());
        assert_eq!(cache.store_packet_with_fault(&b,packet.clone(),CommitFault::BeforeLink).unwrap_err(),STORAGE);
        assert!(!file.exists());assert_eq!(fs::read_dir(&cache.dir).unwrap().count(),0);
        // The simulated post-link uncertainty intentionally leaves the exact
        // immutable content visible, but never returns Cached.
        assert_eq!(cache.store_packet_with_fault(&b,packet.clone(),CommitFault::BeforeBarrier).unwrap_err(),UNCERTAIN);
        let old=file.metadata().unwrap();
        assert_eq!(fs::read(&file).unwrap(),packet);
        assert_eq!(fs::read_dir(&cache.dir).unwrap().count(),1);
        let fresh=PeerCache::new(&root);
        assert_eq!(fresh.store_packet_with_fault(&b,packet.clone(),CommitFault::BeforeBarrier).unwrap_err(),UNCERTAIN);
        assert_eq!(fresh.store_packet(&b,packet.clone()).unwrap(),Receipt::Unchanged);
        let now=file.metadata().unwrap();
        assert_eq!((old.dev(),old.ino(),old.mtime(),old.mtime_nsec(),old.ctime(),old.ctime_nsec()),
            (now.dev(),now.ino(),now.mtime(),now.mtime_nsec(),now.ctime(),now.ctime_nsec()));
        let changed=record(&b.own(),&id,b"From: fixture@example.invalid\r\nSubject: Conflict\r\n\r\nDifferent.").unwrap();
        assert_eq!(fresh.store_packet(&b,changed).unwrap_err(),CONFLICT);
        assert_eq!(fs::read(&file).unwrap(),packet);
        // A same-length changed byte after publish must not qualify the
        // original packet. The existing file is retained and never clobbered.
        let other=RecordId::imap("INBOX",11,124).unwrap();
        let other_packet=record(&b.own(),&other,raw).unwrap();
        let other_file=cache.dir.join(other.key(&b.own()).unwrap());
        assert_eq!(fresh.store_packet_with_fault(&b,other_packet.clone(),CommitFault::CorruptBeforeQualify).unwrap_err(),UNCERTAIN);
        assert_eq!(fs::metadata(&other_file).unwrap().len(),other_packet.len() as u64);
        assert_ne!(fs::read(&other_file).unwrap(),other_packet);
        assert_eq!(fresh.store_packet(&b,other_packet).unwrap_err(),CONFLICT);
        // An old pinned directory is not a receipt for a replaced child.
        let (parent,retired)=fresh.directory(false).unwrap();
        fs::rename(&fresh.dir,root.join("retired")).unwrap();
        fs::DirBuilder::new().mode(0o700).create(&fresh.dir).unwrap();
        assert!(!fresh.current_directory(&parent,&retired));
        assert!(fresh.open_offline(&b,&id).is_err());
    }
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
        use std::os::unix::fs::DirBuilderExt;
        fs::DirBuilder::new().mode(0o700).create(&root).unwrap();struct Cleanup(PathBuf);impl Drop for Cleanup{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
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

#[cfg(test)]
mod control_review_owner_tests{
    use super::*;
    use crate::provider_identity::{Mailbox,Profile,Provider,Slot,VerifiedFields};
    use std::{num::NonZeroU64,os::unix::fs::DirBuilderExt};
    #[test]
    fn review_owner_requires_exact_verified_receipt_folder_and_uidvalidity(){
        let mut random=[0;16];SystemRandom::new().fill(&mut random).unwrap();
        let root=std::env::temp_dir().join(format!("bettermail-review-owner-{}",hash(&random)));
        fs::DirBuilder::new().mode(0o700).create(&root).unwrap();
        struct Cleanup(PathBuf);impl Drop for Cleanup{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
        let _cleanup=Cleanup(root.clone());
        let mailbox=Mailbox::new("mail.example.invalid","fixture@example.invalid").unwrap();
        let consent=NonZeroU64::new(4).unwrap();let profile=Profile::new(Provider::Google,"fixture",consent).unwrap();
        let verified=||VerifiedFields::Google{issuer:"https://accounts.google.com".into(),subject:"fixture".into(),
            mailbox:mailbox.clone(),profile:profile.clone(),consent};
        let mut first=Slot::default();let mut second=Slot::default();
        let ticket=first.capture(mailbox.clone(),profile.clone()).unwrap();
        first.admit(ticket,&mailbox,&profile,verified()).unwrap();
        let ticket=second.capture(mailbox.clone(),profile.clone()).unwrap();
        second.admit(ticket,&mailbox,&profile,verified()).unwrap();
        let receipt=first.current(&mailbox,&profile,consent).unwrap();
        let other=second.current(&mailbox,&profile,consent).unwrap();
        let owner=ControlReviewOwner::new(receipt,"INBOX",11,&root,&root).unwrap();
        assert!(owner.matches(receipt,"INBOX",11));
        assert!(!owner.matches(receipt,"INBOX",12));assert!(!owner.matches(receipt,"Other",11));
        assert!(!owner.matches(other,"INBOX",11)); // same synthetic principal, different receipt
        assert!(ControlReviewOwner::new(receipt,"INBOX",0,&root,&root).is_err());
        assert_eq!(fs::read_dir(&root).unwrap().count(),0);
        drop(owner);first.retire();
        assert!(first.current(&mailbox,&profile,consent).is_none());
    }
}
