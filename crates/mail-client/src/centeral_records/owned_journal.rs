//! The app-owned receive journal is a local storage primitive, NOT an
//! enrollment, key or provider admission. The only future caller is the
//! serialized BetterMail actor after authenticating the complete typed
//! Central channel and matched record sequence with an independently
//! established app key. No current dispatch or public JSON constructor.
use super::*;
use std::{collections::BTreeSet,num::NonZeroU64};

// Keep the existing directory and reject any legacy receipt without an
// authenticated wire identity. Never migrate it by guessing or delete it.
const JOURNAL_DOMAIN:&str="bettermail.owned-receive-journal.v2";
const WIRE_LIMIT:usize=65536;
const RECEIPT_LIMIT:usize=1024;
const MAX_ENTRIES:usize=MAX_RECORDS*2;

/// Locally derived channel digest, not a remotely supplied capability or
/// mailbox identifier. The actor must derive channel_review from the exact
/// bilateral proposal, reviews, data operation and current independent grant.
fn local_scope(grant:&MailGrant,channel_review:&str)->Result<String,&'static str>{
    if !grant.receive||!digest(channel_review){return Err(DENIED);}
    Ok(hash(&encode(&json!([JOURNAL_DOMAIN,grant.own().scope()?,&grant.generation,
        &grant.local_device,&grant.remote_device,grant.epoch,channel_review]))?))
}
#[derive(Clone,Eq,PartialEq)]
struct WireIdentity{digest:String,bytes:usize}
impl WireIdentity{
    fn exact(sealed:&[u8])->Result<Self,&'static str>{
        if sealed.is_empty()||sealed.len()>WIRE_LIMIT{return Err(INVALID);}
        Ok(Self{digest:hash(sealed),bytes:sealed.len()})
    }
}
/// No public constructor, serde or production mint. A future independently
/// reviewed typed owned-channel codec must authenticate exact sealed bytes,
/// scope and sequence before constructing this borrowed record here. Storage
/// never accepts a caller-supplied digest or authenticates transport itself.
pub(super) struct AuthenticatedRecord<'a>{
    scope:String,sequence:NonZeroU64,sealed:&'a [u8],packet:&'a [u8],
}
#[derive(Clone,Eq,PartialEq)]
struct Entry{scope:String,seq:NonZeroU64,key:String,digest:String,bytes:usize,wire:WireIdentity}
impl Entry{
    fn new(grant:&MailGrant,scope:&str,seq:NonZeroU64,packet:&[u8],wire:WireIdentity)->Result<Self,&'static str>{
        let (id,_)=parse_record(&grant.own(),packet)?;
        Ok(Self{scope:scope.into(),seq,key:id.key(&grant.own())?,digest:hash(packet),bytes:packet.len(),wire})
    }
    fn value(&self)->Value{
        json!({"version":2,"scope":&self.scope,"seq":self.seq.get(),"record":&self.key,"sha256":&self.digest,
            "bytes":self.bytes,"wireSha256":&self.wire.digest,"wireBytes":self.wire.bytes})
    }
    fn bytes(&self)->Result<Vec<u8>,&'static str>{encode(&self.value())}
    fn decode(scope:&str,seq:NonZeroU64,bytes:&[u8])->Result<Self,&'static str>{
        if bytes.is_empty()||bytes.len()>RECEIPT_LIMIT{return Err(INVALID);}
        let v:Value=serde_json::from_slice(bytes).map_err(|_|INVALID)?;
        let size=v["bytes"].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|n|*n>0&&*n<=MAX_PACKET).ok_or(INVALID)?;
        let key=v["record"].as_str().filter(|k|digest(k)).ok_or(INVALID)?;
        let sha=v["sha256"].as_str().filter(|k|digest(k)).ok_or(INVALID)?;
        let wire_size=v["wireBytes"].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|n|*n>0&&*n<=WIRE_LIMIT).ok_or(INVALID)?;
        let wire_sha=v["wireSha256"].as_str().filter(|k|digest(k)).ok_or(INVALID)?;
        let e=Self{scope:scope.into(),seq,key:key.into(),digest:sha.into(),bytes:size,
            wire:WireIdentity{digest:wire_sha.into(),bytes:wire_size}};
        if v!=e.value()||bytes!=e.bytes()?.as_slice(){return Err(INVALID);}
        Ok(e)
    }
    fn receipt_name(&self)->String{receipt_name(&self.scope,self.seq)}
    fn blob_name(&self)->String{format!("blob-{}-{}",self.key,self.digest)}
}
fn receipt_name(scope:&str,seq:NonZeroU64)->String{format!("receipt-{scope}-{}",seq.get())}

#[derive(PartialEq,Eq,Debug)]
pub(super) enum Applied{Committed,AlreadyCommitted}
/// A receipt means the immutable blob and this one cursor/visibility record
/// both passed the local barriers. It is NOT remote ACK; the caller must
/// recheck current local grant and exact provider channel before ACK.
pub(super) struct Committed{pub(super) applied:Applied,pub(super) sequence:NonZeroU64}
/// Durable compare-and-commit receipt. Only this journal can create it;
/// it contains no key, plaintext or ciphertext and is not data authority.
#[derive(Clone,Eq,PartialEq)]
pub(super) struct Cursor(Entry);
impl Cursor{
    pub(super) fn sequence(&self)->NonZeroU64{self.0.seq}
    pub(super) fn wire_identity(&self)->(&str,usize){(&self.0.wire.digest,self.0.wire.bytes)}
    pub(super) fn canonical_identity(&self)->(&str,&str,usize){(&self.0.key,&self.0.digest,self.0.bytes)}
}
#[derive(Clone,Copy,PartialEq,Eq)]
enum JournalFault{None,#[cfg(test)] AfterBlob,#[cfg(test)] BeforeReceiptBarrier}
impl JournalFault{
    fn after_blob(self)->bool{
        #[cfg(test)] {self==Self::AfterBlob}
        #[cfg(not(test))] {false}
    }
    fn receipt_fault(self)->CommitFault{
        #[cfg(test)] if self==Self::BeforeReceiptBarrier{return CommitFault::BeforeBarrier;}
        CommitFault::None
    }
}

const GAP:&str="Peer journal sequence changed";
/// A dedicated child of the existing admitted account cache directory, not
/// the legacy peer-mime namespace. One receipt filename is the only
/// visibility and sequence commit point. A pre-receipt blob is invisible;
/// exact retries may reuse it. Never auto-evict receipts or local mail.
/// A fresh channel/epoch is mandatory after transport retirement; this local
/// journal alone is not an independent anti-rollback anchor.
pub(super) struct OwnedJournal{files:PeerCache}
impl OwnedJournal{
    pub(super) fn new(root:&Path)->Self{Self{files:PeerCache{dir:root.join(OWNED_JOURNAL_DIR)}}}
    // Bounded scan of only this dedicated journal, not the mailbox. An
    // unexpected missing/hole/noncanonical receipt cannot advance a cursor.
    fn latest(&self,dir:&File,scope:&str,expected:Option<&Entry>)->Result<(Option<NonZeroU64>,usize),&'static str>{
        let mut sequences=BTreeSet::new();let mut count=0;
        for result in fs::read_dir(fd_path(dir)).map_err(|_|STORAGE)?{
            let item=result.map_err(|_|STORAGE)?;count+=1;if count>MAX_ENTRIES{return Err(STORAGE);}
            let name=item.file_name();let name=name.to_str().ok_or(INVALID)?;
            if let Some(tail)=name.strip_prefix("receipt-"){
                let (saved_scope,tail)=tail.split_once('-').ok_or(INVALID)?;
                if !digest(saved_scope){return Err(INVALID);}
                let seq=tail.parse::<u64>().ok().and_then(NonZeroU64::new).ok_or(GAP)?;
                if tail!=seq.get().to_string(){return Err(GAP);}
                let path=fd_path(dir).join(name);
                let (file,bytes,meta)=private_read_snapshot(&path,RECEIPT_LIMIT).map_err(|_|UNCERTAIN)?;
                if !current_private_packet(&path,&file,&meta){return Err(UNCERTAIN);}
                let entry=Entry::decode(saved_scope,seq,&bytes)?;
                // Different channels share identical immutable data but
                // cannot give the same provider record a different body.
                if expected.is_some_and(|e|e.key==entry.key&&e.digest!=entry.digest){return Err(CONFLICT);}
                if saved_scope==scope&&!sequences.insert(seq){return Err(GAP);}
                if saved_scope==scope||expected.is_some_and(|e|e.key==entry.key){
                    // A missing older committed blob is not silently
                    // treated as an unrelated cache miss. Verify cheap
                    // private metadata now; exact digest/barrier when opened
                    // or qualifying the most recent cursor.
                    let m=fd_path(dir).join(entry.blob_name()).symlink_metadata().map_err(|_|UNCERTAIN)?;
                    if !m.is_file()||m.uid()!=unsafe{libc::geteuid()}||m.mode()&0o7777!=0o600||m.nlink()!=1||
                        m.len()!=entry.bytes as u64{return Err(UNCERTAIN);}
                }
            }else if let Some(e)=expected{
                // Orphan blobs are invisible but keep immutable identity.
                // Never silently replace a different content address.
                let prefix=format!("blob-{}-",e.key);
                if name.starts_with(&prefix)&&name!=e.blob_name(){return Err(CONFLICT);}
            }
        }
        for (index,seq) in sequences.iter().enumerate(){
            if seq.get()!=index as u64+1{return Err(GAP);}
        }
        Ok((sequences.last().copied(),count))
    }
    /// Recovery must not recreate a missing blob or receipt from caller data.
    /// Requalify both exact same-FD records, then return the stored packet.
    fn recover(&self,parent:&File,dir:&File,grant:&MailGrant,scope:&str,seq:NonZeroU64,
        expected:Option<&Entry>)->Result<(Entry,Vec<u8>),&'static str>{
        let receipt_path=fd_path(dir).join(receipt_name(scope,seq));
        let (receipt,bytes,meta)=private_read_snapshot(&receipt_path,RECEIPT_LIMIT).map_err(|_|UNCERTAIN)?;
        let entry=Entry::decode(scope,seq,&bytes)?;
        if expected.is_some_and(|e|e!=&entry){return Err(CONFLICT);}
        let blob_path=fd_path(dir).join(entry.blob_name());
        let (blob,packet,blob_meta)=private_read_snapshot(&blob_path,MAX_PACKET).map_err(|_|UNCERTAIN)?;
        // The wire digest is retained metadata; ciphertext is deliberately
        // not recreated or read from disk. A duplicate must present an
        // independently authenticated exact wire identity for comparison.
        if Entry::new(grant,scope,seq,&packet,entry.wire.clone())?!=entry{return Err(CONFLICT);}
        self.files.qualify(parent,dir,&blob_path,&blob,&blob_meta,CommitFault::None)?;
        self.files.qualify(parent,dir,&receipt_path,&receipt,&meta,CommitFault::None)?;
        if !current_private_packet(&blob_path,&blob,&blob_meta){return Err(UNCERTAIN);}
        Ok((entry,packet))
    }
    /// Requalify the most recent immutable local cursor under the same
    /// descriptor lock. A missing directory is unavailable; actor must
    /// have an independently established fresh channel claim for first use.
    pub(super) fn cursor(&self,grant:&MailGrant,channel_review:&str)->Result<Option<Cursor>,&'static str>{
        let scope=local_scope(grant,channel_review)?;
        let (parent,dir)=self.files.directory(false)?;lock(&dir)?;
        if !self.files.current_directory(&parent,&dir){return Err(STORAGE);}
        self.latest(&dir,&scope,None)?.0.map(|n|self.recover(&parent,&dir,grant,&scope,n,None)
            .map(|(entry,_)|Cursor(entry))).transpose()
    }
    /// Storage-only. The opaque record has no production mint today.
    /// The expected cursor is independently observed; compare and publish
    /// in one locked transaction. Neither success nor Cursor authorizes ACK.
    pub(super) fn commit_authenticated(&self,grant:&MailGrant,channel_review:&str,
        current:Option<&Cursor>,record:&AuthenticatedRecord<'_>)->Result<Committed,&'static str>{
        self.commit(grant,channel_review,current,record,JournalFault::None)
    }
    fn commit(&self,grant:&MailGrant,channel_review:&str,current:Option<&Cursor>,
        record:&AuthenticatedRecord<'_>,fault:JournalFault)->Result<Committed,&'static str>{
        let scope=local_scope(grant,channel_review)?;
        if record.scope!=scope{return Err(DENIED);}
        let seq=record.sequence;let packet=record.packet;
        let expected=Entry::new(grant,&scope,seq,packet,WireIdentity::exact(record.sealed)?)?;
        let (parent,dir)=self.files.directory(true)?;lock(&dir)?;
        if !self.files.current_directory(&parent,&dir){return Err(STORAGE);}
        let (last,count)=self.latest(&dir,&scope,Some(&expected))?;
        let observed=last.map(|n|self.recover(&parent,&dir,grant,&scope,n,None)
            .map(|(entry,_)|Cursor(entry))).transpose()?;
        if observed.as_ref()!=current{return Err(GAP);}
        if last==Some(seq){
            if observed.as_ref().is_none_or(|c|c.0!=expected){return Err(CONFLICT);}
            return Ok(Committed{applied:Applied::AlreadyCommitted,sequence:seq});
        }
        if last.map(|n|n.get()).unwrap_or(0).checked_add(1)!=Some(seq.get()){return Err(GAP);}
        let blob_path=fd_path(&dir).join(expected.blob_name());
        let needed=match blob_path.symlink_metadata(){
            Ok(_)=>1,
            Err(e) if e.kind()==io::ErrorKind::NotFound=>2,
            Err(_)=>return Err(STORAGE),
        };
        if count.checked_add(needed).filter(|n|*n<=MAX_ENTRIES).is_none(){return Err(STORAGE);}
        // The blob never authorizes a record alone. Only this exact durable
        // receipt publishes the cursor and visibility. Keep the exact
        // qualified blob FD through the dependent receipt commit.
        let blob=self.files.commit_immutable(&parent,&dir,&expected.blob_name(),packet,MAX_PACKET,MAX_ENTRIES,CommitFault::None)?;
        if fault.after_blob()||!current_private_packet(&blob_path,&blob.file,&blob.metadata){return Err(UNCERTAIN);}
        let receipt=expected.bytes()?;
        let visible=self.files.commit_immutable(&parent,&dir,&expected.receipt_name(),&receipt,RECEIPT_LIMIT,
            MAX_ENTRIES,fault.receipt_fault())?;
        if visible.outcome!=Receipt::Cached||!current_private_packet(&blob_path,&blob.file,&blob.metadata){
            return Err(UNCERTAIN);
        }
        Ok(Committed{applied:Applied::Committed,sequence:seq})
    }
    /// No blob-only lookup. No remote state, live flags or reply address is
    /// introduced. A confirmed receipt must reference the exact stored blob.
    pub(super) fn open_committed(&self,grant:&MailGrant,channel_review:&str,seq:NonZeroU64)->Result<Letter,&'static str>{
        let scope=local_scope(grant,channel_review)?;
        let (parent,dir)=self.files.directory(false)?;lock(&dir)?;
        let last=self.latest(&dir,&scope,None)?.0.ok_or(GAP)?;
        if seq>last{return Err(GAP);}
        let (_,packet)=self.recover(&parent,&dir,grant,&scope,seq,None)?;
        let (_,raw)=parse_record(&grant.own(),&packet)?;
        let mut letter=mail_file::read(raw).ok_or(INVALID)?;
        letter.reply_address=None;Ok(letter)
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::os::unix::fs::DirBuilderExt;
    struct Fixture(PathBuf);
    impl Fixture{
        fn new()->Self{
            let mut random=[0;16];SystemRandom::new().fill(&mut random).unwrap();
            let p=std::env::temp_dir().join(format!("bettermail-owned-journal-test-{}",hash(&random)));
            fs::DirBuilder::new().mode(0o700).create(&p).unwrap();Self(p)
        }
    }
    impl Drop for Fixture{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
    fn grant(account:&str,epoch:u64,receive:bool)->MailGrant{
        MailGrant::established(account,"synthetic-generation","local","peer","mail.example.invalid",
            "owner@example.invalid",epoch,!receive,receive,&[19;32]).unwrap()
    }
    fn seq(n:u64)->NonZeroU64{NonZeroU64::new(n).unwrap()}
    fn mime(grant:&MailGrant,uid:u32,body:&str)->Vec<u8>{
        let raw=format!("From: fixture@example.invalid\r\nSubject: Synthetic owned journal\r\n\r\n{body}");
        record(&grant.own(),&RecordId::imap("INBOX",11,uid).unwrap(),raw.as_bytes()).unwrap()
    }
    fn stamp(path:&Path)->(u64,u64,i64,i64,i64,i64){
        let m=path.metadata().unwrap();(m.dev(),m.ino(),m.mtime(),m.mtime_nsec(),m.ctime(),m.ctime_nsec())
    }
    // Synthetic fixture only: these bytes are NOT a real key or AEAD
    // verification. The production record has no constructor or dispatch.
    fn admitted<'a>(grant:&MailGrant,channel:&str,n:u64,packet:&'a[u8],sealed:&'a[u8])
        ->AuthenticatedRecord<'a>{
        AuthenticatedRecord{scope:local_scope(grant,channel).unwrap(),sequence:seq(n),sealed,packet}
    }
    #[test]
    fn owned_journal_orphan_is_invisible_and_exact_retry_atomic(){
        let f=Fixture::new();let a=grant(&"a".repeat(64),1,true);let j=OwnedJournal::new(&f.0);
        let channel="b".repeat(64);let packet=mime(&a,1,"One.");
        let r=admitted(&a,&channel,1,&packet,b"sealed-one");
        let expected=Entry::new(&a,&r.scope,seq(1),&packet,WireIdentity::exact(r.sealed).unwrap()).unwrap();
        assert!(j.commit(&a,&channel,None,&r,JournalFault::AfterBlob).is_err());
        let blob=j.files.dir.join(expected.blob_name());let receipt=j.files.dir.join(expected.receipt_name());
        assert!(blob.is_file()&&!receipt.exists());
        assert!(j.open_committed(&a,&channel,seq(1)).is_err());
        assert!(j.cursor(&a,&channel).unwrap().is_none());
        let before=stamp(&blob);let fresh=OwnedJournal::new(&f.0);
        let committed=fresh.commit_authenticated(&a,&channel,None,&r).unwrap();
        assert_eq!(committed.applied,Applied::Committed);assert_eq!(committed.sequence,seq(1));
        let first=fresh.cursor(&a,&channel).unwrap().unwrap();
        assert_eq!(first.sequence(),seq(1));
        assert_eq!(first.wire_identity(),(expected.wire.digest.as_str(),r.sealed.len()));
        assert_eq!(first.canonical_identity(),(expected.key.as_str(),expected.digest.as_str(),packet.len()));
        let receipt_stamp=stamp(&receipt);
        assert_eq!(before,stamp(&blob));
        assert!(fresh.commit_authenticated(&a,&channel,None,&r).is_err()); // stale absence
        assert_eq!(fresh.commit_authenticated(&a,&channel,Some(&first),&r).unwrap().applied,Applied::AlreadyCommitted);
        // Same canonical plaintext is not an exact same-wire replay.
        let changed_wire=admitted(&a,&channel,1,&packet,b"sealed-two");
        let longer_wire=admitted(&a,&channel,1,&packet,b"sealed-one-more");
        assert!(fresh.commit_authenticated(&a,&channel,Some(&first),&changed_wire).is_err());
        assert!(fresh.commit_authenticated(&a,&channel,Some(&first),&longer_wire).is_err());
        assert_eq!(receipt_stamp,stamp(&receipt));assert_eq!(before,stamp(&blob));
        let another="d".repeat(64);let other_channel=admitted(&a,&another,1,&packet,b"other-channel");
        assert_eq!(fresh.commit_authenticated(&a,&another,None,&other_channel).unwrap().applied,Applied::Committed);
        assert_eq!(before,stamp(&blob));
        let conflict=mime(&a,1,"Conflict.");
        assert!(fresh.commit_authenticated(&a,&"e".repeat(64),None,&admitted(&a,&"e".repeat(64),1,&conflict,b"x")).is_err());
        assert_eq!(fresh.open_committed(&a,&channel,seq(1)).unwrap().subject,"Synthetic owned journal");
        let gap=mime(&a,3,"Gap.");assert!(fresh.commit_authenticated(&a,&channel,Some(&first),&admitted(&a,&channel,3,&gap,b"x")).is_err());
        assert!(fresh.commit_authenticated(&a,&channel,Some(&first),&admitted(&a,&channel,1,&conflict,r.sealed)).is_err());
        let second=mime(&a,2,"Two.");let r2=admitted(&a,&channel,2,&second,b"sealed-second");
        assert!(fresh.commit(&a,&channel,Some(&first),&r2,JournalFault::BeforeReceiptBarrier).is_err());
        let reopened=OwnedJournal::new(&f.0);
        assert!(reopened.commit_authenticated(&a,&channel,Some(&first),&r2).is_err()); // uncertain visible cursor must reconcile
        let second_cursor=reopened.cursor(&a,&channel).unwrap().unwrap();
        assert_eq!(second_cursor.sequence(),seq(2));
        assert_eq!(reopened.commit_authenticated(&a,&channel,Some(&second_cursor),&r2).unwrap().applied,Applied::AlreadyCommitted);
        assert!(reopened.commit_authenticated(&a,&channel,Some(&second_cursor),&r).is_err());
        assert!(reopened.open_committed(&a,&channel,seq(1)).unwrap().reply_address.is_none());
        let other=grant(&"c".repeat(64),1,true);
        assert!(reopened.commit_authenticated(&other,&channel,None,&r).is_err());
        let changed=grant(&"a".repeat(64),2,true);
        assert!(reopened.open_committed(&changed,&channel,seq(1)).is_err());
        assert!(reopened.commit_authenticated(&changed,&channel,None,&r).is_err());
        let sending=grant(&"a".repeat(64),1,false);
        assert!(reopened.commit_authenticated(&sending,&channel,None,&r).is_err());
        assert!(WireIdentity::exact(&[]).is_err());
        assert!(WireIdentity::exact(&vec![0;WIRE_LIMIT+1]).is_err());
    }
    #[test]
    fn owned_journal_missing_committed_blob_never_recreated(){
        let f=Fixture::new();let a=grant(&"a".repeat(64),1,true);let j=OwnedJournal::new(&f.0);
        let channel="b".repeat(64);let packet=mime(&a,1,"One.");let r=admitted(&a,&channel,1,&packet,b"wire");
        let expected=Entry::new(&a,&r.scope,seq(1),&packet,WireIdentity::exact(r.sealed).unwrap()).unwrap();
        j.commit_authenticated(&a,&channel,None,&r).unwrap();
        let cursor=j.cursor(&a,&channel).unwrap().unwrap();
        let blob=j.files.dir.join(expected.blob_name());
        fs::remove_file(&blob).unwrap(); // synthetic external loss only
        assert!(j.cursor(&a,&channel).is_err());
        assert!(j.commit_authenticated(&a,&channel,Some(&cursor),&r).is_err());
        let second=mime(&a,2,"Two.");
        assert!(j.commit_authenticated(&a,&channel,Some(&cursor),&admitted(&a,&channel,2,&second,b"wire2")).is_err());
        let conflict=mime(&a,1,"Changed.");let other="d".repeat(64);
        assert!(j.commit_authenticated(&a,&other,None,&admitted(&a,&other,1,&conflict,b"x")).is_err());
        assert!(j.commit_authenticated(&a,&other,None,&admitted(&a,&other,1,&packet,b"x")).is_err());
        assert!(!blob.exists());assert!(j.files.dir.join(expected.receipt_name()).exists());
    }
    #[test]
    fn owned_journal_legacy_receipt_is_not_adopted_or_rewritten(){
        let f=Fixture::new();let a=grant(&"a".repeat(64),1,true);let j=OwnedJournal::new(&f.0);
        let channel="b".repeat(64);let packet=mime(&a,1,"One.");let r=admitted(&a,&channel,1,&packet,b"wire");
        let scope="e".repeat(64);let (parent,dir)=j.files.directory(true).unwrap();lock(&dir).unwrap();
        let old=Entry::new(&a,&scope,seq(1),&packet,WireIdentity::exact(r.sealed).unwrap()).unwrap();
        // Actual prior receipt schema, no new fingerprint fields.
        let legacy=encode(&json!({"scope":scope,"seq":1,"record":&old.key,"sha256":&old.digest,"bytes":old.bytes})).unwrap();
        let name=old.receipt_name();
        j.files.commit_immutable(&parent,&dir,&name,&legacy,RECEIPT_LIMIT,MAX_ENTRIES,CommitFault::None).unwrap();
        drop(dir);drop(parent);
        let path=j.files.dir.join(&name);let before=stamp(&path);
        assert!(j.cursor(&a,&channel).is_err());
        assert!(j.commit_authenticated(&a,&channel,None,&r).is_err());
        assert_eq!(fs::read(&path).unwrap(),legacy);
        assert_eq!(stamp(&path),before);
        assert_eq!(fs::read_dir(&j.files.dir).unwrap().count(),1);
    }
}
