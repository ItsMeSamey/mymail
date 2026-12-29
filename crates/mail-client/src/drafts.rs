//! Local recovery is independent of IMAP. Mirror committed edits separately.
pub(crate) mod mirror;
pub(crate) mod copy;
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File, OpenOptions},
    io::{BufRead, BufReader, Read, Write},
    path::{Path, PathBuf},
    sync::atomic::{AtomicU64, Ordering},
    time::{SystemTime, UNIX_EPOCH},
};

const MAX_DRAFTS: usize = 64;
const MAX_TOTAL: u64 = 128 * 1024 * 1024;
const MAX_PAYLOAD: usize = 24 * 1024 * 1024;
const MAX_HEADER: usize = 16 * 1024;
const MAX_BODY: usize = 4 * 1024 * 1024;
const MAX_ATTACHMENTS: usize = 12 * 1024 * 1024;
const UNAVAILABLE: &str = "Local drafts unavailable";
const STALE: &str = "Draft changed. Reopen it before saving.";
const INVALID: &str = "Invalid local draft";
static NEXT: AtomicU64 = AtomicU64::new(0);

fn digest(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}
fn clock() -> u128 {
    SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_millis()
}
fn nonce() -> String {
    digest(format!("{}:{}:{}", std::process::id(), clock(), NEXT.fetch_add(1, Ordering::Relaxed)).as_bytes())
}
fn id(value: &Value) -> Result<&str, &'static str> {
    value.as_str().filter(|id| id.len() == 64 && id.bytes().all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())).ok_or(INVALID)
}
fn file_path(root: &Path, id: &str) -> PathBuf { root.join(format!("{id}.draft")) }

fn options() -> OpenOptions {
    let mut opts = OpenOptions::new();
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    opts
}
// Unix exposes durable directory-entry fsync. Rust's ordinary Windows
// File::open cannot open a directory handle; even a BACKUP_SEMANTICS handle
// is not a portable promise that FlushFileBuffers can persist the containing
// filesystem's namespace. Windows still flushes the file then atomically
// renames/replaces it on the same volume; report that power-loss durability
// is platform-limited rather than claim a directory fsync or falsely fail.
#[cfg(unix)]
const DURABILITY: &str = "synced";
#[cfg(not(unix))]
const DURABILITY: &str = "platform-limited";
#[cfg(unix)]
fn sync_directory(path:&Path)->std::io::Result<()>{
    File::open(path).and_then(|f|f.sync_all())
}
#[cfg(not(unix))]
fn sync_directory(_: &Path)->std::io::Result<()>{Ok(())}

// Validate only the immutable configured anchor and its descendants. An
// anchor can be traversable through platform-managed inaccessible ancestors
// (Android /data); those ancestors are never opened or synchronized.
pub(crate) fn validate_chain(anchor:&Path,path:&Path)->Result<(), &'static str>{
    if !anchor.is_absolute() || !anchor.symlink_metadata().is_ok_and(|m|m.is_dir()) {return Err(UNAVAILABLE);}
    let relative=path.strip_prefix(anchor).map_err(|_|UNAVAILABLE)?;
    if relative.components().any(|c|!matches!(c,std::path::Component::Normal(_))){return Err(UNAVAILABLE);}
    let mut current=anchor.to_owned();
    for component in relative.components(){
        let std::path::Component::Normal(name)=component else{return Err(UNAVAILABLE);};
        current.push(name);
        match current.symlink_metadata(){
            Ok(meta) if meta.is_dir()=>(),
            Err(e) if e.kind()==std::io::ErrorKind::NotFound=>return Ok(()),
            _=>return Err(UNAVAILABLE),
        }
    }
    Ok(())
}
// Create only missing children of the trusted existing anchor. Existing
// ancestors may be normal app-data paths; never chmod them. Sync each newly
// created directory's parent, outside-in, stopping at the anchor.
fn create_directory_chain(anchor:&Path,path:&Path)->Result<(), &'static str>{
    validate_chain(anchor,path)?;
    match path.symlink_metadata(){
        Ok(meta) if meta.is_dir()=>return Ok(()),
        Ok(_)=>return Err(UNAVAILABLE),
        Err(e) if e.kind()==std::io::ErrorKind::NotFound=>(),
        Err(_)=>return Err(UNAVAILABLE),
    }
    if path==anchor{return Err(UNAVAILABLE);}
    let parent=path.parent().filter(|p|p.starts_with(anchor)).ok_or(UNAVAILABLE)?;
    create_directory_chain(anchor,parent)?;
    let mut builder=fs::DirBuilder::new();
    #[cfg(unix)]
    {
        use std::os::unix::fs::DirBuilderExt;
        builder.mode(0o700);
    }
    let created=match builder.create(path){
        Ok(())=>true,
        Err(e) if e.kind()==std::io::ErrorKind::AlreadyExists &&
            path.symlink_metadata().is_ok_and(|meta|meta.is_dir())=>false,
        Err(_)=>return Err(UNAVAILABLE),
    };
    if sync_directory(parent).is_err(){
        if created {let _=fs::remove_dir(path);}
        return Err(UNAVAILABLE);
    }
    Ok(())
}
// Per-client initialization receipts are intentionally tiny: one configured
// root and the currently used account directory. A second process must
// independently establish them before acknowledging its first write, even
// when it observed directories made by another process before that process
// completed its mkdir-parent fsync.
#[derive(Default)]
pub(crate) struct Initializer {
    #[cfg(unix)]
    root: Option<Vec<(PathBuf,u64,u64)>>,
    #[cfg(unix)]
    account: Option<(PathBuf,u64,u64)>,
    #[cfg(all(unix,test))]
    passes: usize,
    #[cfg(all(unix,test))]
    synced_paths: Vec<PathBuf>,
}
#[cfg(unix)]
fn directory_identity(path:&Path)->Result<(PathBuf,u64,u64), &'static str>{
    use std::os::unix::fs::MetadataExt;
    let meta=path.symlink_metadata().map_err(|_|UNAVAILABLE)?;
    if !meta.is_dir() || meta.mode() & 0o777 != 0o700{return Err(UNAVAILABLE);}
    Ok((path.to_owned(),meta.dev(),meta.ino()))
}
#[cfg(unix)]
fn chain_identity(anchor:&Path,root:&Path)->Result<Vec<(PathBuf,u64,u64)>, &'static str>{
    use std::os::unix::fs::MetadataExt;
    validate_chain(anchor,root)?;
    directory_identity(root)?;
    let mut chain=Vec::new();
    for path in root.ancestors().take_while(|p|p.starts_with(anchor)){
        let meta=path.symlink_metadata().map_err(|_|UNAVAILABLE)?;
        if !meta.is_dir(){return Err(UNAVAILABLE);}
        chain.push((path.to_owned(),meta.dev(),meta.ino()));
    }
    if chain.last().map(|(path,_,_)|path.as_path())!=Some(anchor){return Err(UNAVAILABLE);}
    Ok(chain)
}
impl Initializer{
    #[cfg(unix)]
    fn sync(&mut self,path:&Path)->Result<(), &'static str>{
        sync_directory(path).map_err(|_|UNAVAILABLE)?;
        #[cfg(test)]
        self.synced_paths.push(path.to_owned());
        Ok(())
    }
    #[cfg(unix)]
    fn prepare(&mut self,anchor:&Path,root:&Path,account:&Path)->Result<(), &'static str>{
        let chain=chain_identity(anchor,root)?;
        let account_id=directory_identity(account)?;
        if self.root.as_ref()!=Some(&chain){
            // An observed-existing intermediate child may have been made
            // concurrently. Sync each entry's parent up through the trusted
            // existing anchor, never its platform-managed parent.
            for (path,_,_) in &chain {self.sync(path)?;}
            if chain_identity(anchor,root)?!=chain{return Err(UNAVAILABLE);}
            self.root=Some(chain);
            self.account=None;
            #[cfg(test)]
            {self.passes+=1;}
        }
        if self.account.as_ref()!=Some(&account_id){
            self.sync(root)?;
            self.sync(account)?;
            if directory_identity(account)?!=account_id || self.root.as_ref()!=Some(&chain_identity(anchor,root)?){return Err(UNAVAILABLE);}
            self.account=Some(account_id);
            #[cfg(test)]
            {self.passes+=1;}
        }
        Ok(())
    }
    #[cfg(not(unix))]
    fn prepare(&mut self,anchor:&Path,root:&Path,account:&Path)->Result<(), &'static str>{
        validate_chain(anchor,account)?;
        if !root.symlink_metadata().is_ok_and(|m|m.is_dir()) || !account.symlink_metadata().is_ok_and(|m|m.is_dir()){
            return Err(UNAVAILABLE);
        }
        Ok(())
    }
}
fn ensure_private(anchor:&Path,path:&Path)->Result<(), &'static str>{
    match path.symlink_metadata(){
        Ok(meta) if meta.is_dir()=>{
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                if meta.permissions().mode() & 0o777 != 0o700 {
                    super::cache::private_dir(path).map_err(|_|UNAVAILABLE)?;
                }
            }
            Ok(())
        }
        Ok(_)=>Err(UNAVAILABLE),
        Err(e) if e.kind()==std::io::ErrorKind::NotFound=>{
            create_directory_chain(anchor,path)?;
            if !path.symlink_metadata().is_ok_and(|meta|meta.is_dir()){return Err(UNAVAILABLE);}
            Ok(())
        }
        Err(_)=>Err(UNAVAILABLE)
    }
}
fn directory(anchor:&Path,root: &Path, owner: &Value, create: bool) -> Result<Option<PathBuf>, &'static str> {
    let path = root.join(digest(owner.to_string().as_bytes()));
    validate_chain(anchor,&path)?;
    if create {
        ensure_private(anchor,root)?;
        ensure_private(anchor,&path)?;
    } else {
        match root.symlink_metadata() {
            Ok(meta) if meta.is_dir() => (),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            _ => return Err(UNAVAILABLE),
        }
        match path.symlink_metadata() {
            Ok(meta) if meta.is_dir() => (),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            _ => return Err(UNAVAILABLE),
        }
    }
    Ok(Some(path))
}
fn lock(dir: &Path) -> Result<File, &'static str> {
    let path = dir.join(".lock");
    if path.symlink_metadata().is_ok_and(|meta| !meta.is_file()) { return Err(UNAVAILABLE); }
    let file = options().create(true).read(true).write(true).truncate(false).open(path).map_err(|_| UNAVAILABLE)?;
    // One nonblocking admission for save/read/list/delete. No stale
    // read-modify-write across independent Android/desktop processes.
    file.try_lock().map_err(|_| "Local drafts are busy. Try again.")?;
    Ok(file)
}

fn string(fields: &Value, key: &str, max: usize) -> Result<String, &'static str> {
    match fields.get(key) {
        None => Ok(String::new()),
        Some(Value::String(value)) if value.len() <= max => Ok(value.clone()),
        _ => Err(INVALID),
    }
}
fn boolean(fields: &Value, key: &str) -> Result<bool, &'static str> {
    match fields.get(key) {
        None => Ok(false),
        Some(Value::Bool(value)) => Ok(*value),
        _ => Err(INVALID),
    }
}
fn canonical(fields: &Value) -> Result<Value, &'static str> {
    if !fields.is_object() { return Err(INVALID); }
    let mut draft = json!({});
    // Allowlist only compose fields. Never persist a login/refresh token,
    // transport state, arbitrary object or a path referring to a live file.
    for key in ["to", "cc", "bcc", "replyTo", "subject", "parent"] {
        draft[key] = json!(string(fields,key,32767)?);
    }
    draft["body"] = json!(string(fields,"body",MAX_BODY)?);
    for key in ["receipt","expanded","returnUnified","warnedSubject","uncertain"] {
        draft[key] = json!(boolean(fields,key)?);
    }
    let parts = match fields.get("attachments") {
        None => &[][..],
        Some(Value::Array(parts)) if parts.len() <= 16 => parts.as_slice(),
        _ => return Err(INVALID),
    };
    let mut attachments = Vec::with_capacity(parts.len());
    let mut remaining = MAX_ATTACHMENTS;
    for part in parts {
        let name=string(part,"name",255)?;
        if name.trim().is_empty() || matches!(name.as_str(),"."|"..") || name.contains(['/','\\']) ||
            name.chars().any(char::is_control) { return Err(INVALID); }
        let mime=string(part,"type",127)?;
        if mime.chars().any(char::is_control) { return Err(INVALID); }
        let encoded=part["data"].as_str().ok_or(INVALID)?;
        if encoded.len()>remaining.div_ceil(3)*4 { return Err(INVALID); }
        let bytes=STANDARD.decode(encoded).map_err(|_| INVALID)?;
        remaining=remaining.checked_sub(bytes.len()).ok_or(INVALID)?;
        if part["size"].as_u64()!=Some(bytes.len() as u64) { return Err(INVALID); }
        let mut entry=json!({"name":name,"type":mime,"size":bytes.len(),"data":encoded});
        if let Some(kind)=part.get("kind"){
            if kind!="rfc822" || mime!="message/rfc822" {return Err(INVALID);}
            super::engine::submission::embedded_encoding(&bytes)?;
            entry["kind"]=json!("rfc822");
        }
        attachments.push(entry);
    }
    draft["attachments"]=json!(attachments);
    Ok(draft)
}
fn preview(fields:&Value,key:&str)->String {
    fields[key].as_str().unwrap_or_default().chars().filter(|c| !c.is_control()).take(256).collect()
}

struct Record {
    meta: Value,
    reader: BufReader<File>,
    len: u64,
}
fn record(path: &Path, owner: &Value, expected: &str) -> Result<Record, &'static str> {
    let meta=path.symlink_metadata().map_err(|_| STALE)?;
    if !meta.is_file() || meta.len() > (MAX_HEADER+MAX_PAYLOAD) as u64 { return Err(INVALID); }
    let mut reader=BufReader::new(File::open(path).map_err(|_| UNAVAILABLE)?);
    let mut line=Vec::new();
    let n=(&mut reader).take(MAX_HEADER as u64).read_until(b'\n',&mut line).map_err(|_| INVALID)?;
    if n==0 || line.last()!=Some(&b'\n') {return Err(INVALID);}
    let header:Value=serde_json::from_slice(&line).map_err(|_| INVALID)?;
    let bytes=header["payloadBytes"].as_u64().ok_or(INVALID)?;
    if header["owner"]!=*owner || header["id"]!=expected || header["revision"].as_u64().filter(|v|*v>0).is_none() ||
        bytes>MAX_PAYLOAD as u64 || n as u64+bytes!=meta.len() ||
        header["sha256"].as_str().filter(|s|s.len()==64).is_none() {return Err(INVALID);}
    Ok(Record{meta:header,reader,len:meta.len()})
}
fn payload(rec:&mut Record)->Result<Vec<u8>, &'static str>{
    let bytes=rec.meta["payloadBytes"].as_u64().ok_or(INVALID)? as usize;
    let mut data=Vec::new();
    data.try_reserve_exact(bytes).map_err(|_| UNAVAILABLE)?;
    (&mut rec.reader).take(bytes as u64+1).read_to_end(&mut data).map_err(|_| INVALID)?;
    if data.len()!=bytes || digest(&data)!=rec.meta["sha256"] { return Err(INVALID); }
    Ok(data)
}
fn receipt(meta:&Value)->Value {
    json!({"id":meta["id"],"revision":meta["revision"],"updated":meta["updated"],
        "subject":meta["subject"],"to":meta["to"],"uncertain":meta["uncertain"]})
}
fn inventory(dir:&Path,owner:&Value,listing:bool)->Result<(Vec<Value>,u64), &'static str>{
    let mut rows=Vec::new();
    let mut bytes=0u64;
    for entry in fs::read_dir(dir).map_err(|_| UNAVAILABLE)? {
        let path=entry.map_err(|_| UNAVAILABLE)?.path();
        if path.extension().and_then(|v|v.to_str())!=Some("draft"){continue;}
        let key=path.file_stem().and_then(|v|v.to_str()).ok_or(INVALID)?;
        if id(&json!(key)).is_err() || rows.len()>=MAX_DRAFTS {return Err(INVALID);}
        let rec=record(&path,owner,key)?;
        bytes=bytes.checked_add(rec.len).ok_or(INVALID)?;
        if bytes>MAX_TOTAL{return Err(INVALID);}
        let mut item=receipt(&rec.meta);
        if listing { mirror::describe(dir,owner,key,&rec.meta,&mut item); }
        rows.push(item);
    }
    rows.sort_unstable_by(|a,b|b["updated"].as_u64().cmp(&a["updated"].as_u64()).then_with(||a["id"].as_str().cmp(&b["id"].as_str())));
    Ok((rows,bytes))
}
// Reap only our exact abandoned temporary-file namespace while holding the
// exclusive account lock. A crash cannot accumulate large unreachable drafts.
fn reap_pending(dir:&Path)->Result<(), &'static str>{
    for entry in fs::read_dir(dir).map_err(|_|UNAVAILABLE)?{
        let entry=entry.map_err(|_|UNAVAILABLE)?;
        let name=entry.file_name();
        let Some(s)=name.to_str().and_then(|v|v.strip_prefix(".pending-")) else{continue;};
        if id(&json!(s)).is_ok() && entry.file_type().map_err(|_|UNAVAILABLE)?.is_file(){
            fs::remove_file(entry.path()).map_err(|_|UNAVAILABLE)?;
        }
    }
    Ok(())
}
fn write(dir:&Path,path:&Path,meta:&Value,data:&[u8])->Result<(), &'static str>{
    let mut head=serde_json::to_vec(meta).map_err(|_| INVALID)?;
    head.push(b'\n');
    if head.len()>MAX_HEADER {return Err(INVALID);}
    let tmp=dir.join(format!(".pending-{}",nonce()));
    let mut f=options().create_new(true).write(true).open(&tmp).map_err(|_| UNAVAILABLE)?;
    let result=f.write_all(&head).and_then(|_|f.write_all(data)).and_then(|_|f.sync_all()).and_then(|_|{drop(f);fs::rename(&tmp,path)});
    if result.is_err(){let _=fs::remove_file(&tmp);return Err(UNAVAILABLE);}
    // The rename is already committed. On directory fsync error report
    // uncertainty; never pretend old revision can be retried blindly.
    sync_directory(dir).map_err(|_|"Draft saved, durability uncertain. Reopen it.")
}
fn revision(request:&Value)->Result<u64, &'static str>{request["revision"].as_u64().filter(|r|*r>0).ok_or(STALE)}
pub(crate) fn route(init:&mut Initializer,anchor:&Path,root:&Path,owner:&Value,req:&Value)->Result<Value,&'static str>{
    let action=req["action"].as_str().ok_or(INVALID)?;
    let fields=if action=="draft-save"{Some(canonical(&req["changes"])?) }else{None};
    let Some(dir)=directory(anchor,root,owner,action=="draft-save")? else {
        return if action=="draft-list"{Ok(json!({"drafts":[]}))}else{Err(STALE)};
    };
    let _lock=lock(&dir)?;
    match action{
        "draft-list"=>Ok(json!({"drafts":inventory(&dir,owner,true)?.0})),
        "draft-read"=>{
            let key=id(&req["id"])?;
            let mut rec=record(&file_path(&dir,key),owner,key)?;
            let fields:Value=serde_json::from_slice(&payload(&mut rec)?).map_err(|_|INVALID)?;
            Ok(json!({"draft":receipt(&rec.meta),"editor":fields}))
        }
        "draft-save"=>{
            let mut fields=fields.ok_or(INVALID)?;
            let acknowledge=boolean(req,"acknowledgeUncertain")?;
            reap_pending(&dir)?;
            let creating=req["id"].is_null();
            let (key,rev,old_size,mut previous)=if creating{
                if !req["revision"].is_null() || acknowledge{return Err(STALE);}
                // The composer retains this exact random token until it has
                // a receipt. A lost response or post-rename fsync error may
                // be replayed only against the same account, ID and payload.
                let token=id(&req["createToken"])?;
                let key=digest(format!("draft-create-v1:{owner}:{token}").as_bytes());
                let path=file_path(&dir,&key);
                match path.symlink_metadata(){
                    Ok(_)=>{
                        let old=record(&path,owner,&key)?;
                        if old.meta["revision"]!=1{return Err(STALE);}
                        (key,1,old.len,Some(old))
                    }
                    Err(e) if e.kind()==std::io::ErrorKind::NotFound=>(key,1,0,None),
                    Err(_)=>return Err(UNAVAILABLE),
                }
            }else{
                if req.get("createToken").is_some(){return Err(INVALID);}
                let key=id(&req["id"])?;
                let old=record(&file_path(&dir,key),owner,key)?;
                let rev=revision(req)?;
                if old.meta["revision"]!=rev{return Err(STALE);}
                let was_uncertain=old.meta["uncertain"]==true;
                // Ordinary editing/saving must not clear the warning that a
                // previous send may have succeeded. Clearing requires both
                // deliberate acknowledgement and explicit false, exact CAS.
                if acknowledge {
                    if !was_uncertain || req["changes"]["uncertain"]!=false{return Err(INVALID);}
                }else if was_uncertain {
                    fields["uncertain"]=json!(true);
                }
                (key.to_owned(),rev.checked_add(1).ok_or(STALE)?,old.len,Some(old))
            };
            let data=serde_json::to_vec(&fields).map_err(|_|INVALID)?;
            if data.len()>MAX_PAYLOAD{return Err(INVALID);}
            let checksum=digest(&data);
            if let Some(old)=previous.as_mut(){
                if old.meta["sha256"]==checksum && payload(old)?==data{
                    init.prepare(anchor,root,&dir)?;
                    if creating {
                        // The first acknowledgement may have been lost
                        // after rename but before directory fsync returned.
                        sync_directory(&dir).map_err(|_|"Draft saved, durability uncertain. Reopen it.")?;
                    }
                    return Ok(json!({"draft":receipt(&old.meta),"unchanged":true,"durability":DURABILITY}));
                }
                if creating{return Err(STALE);}
            }
            // Close the old record before replacing it, including Windows.
            drop(previous);
            let (rows,total)=inventory(&dir,owner,false)?;
            if old_size==0 && rows.len()>=MAX_DRAFTS{return Err("Local draft limit reached");}
            if total.checked_sub(old_size).and_then(|n|n.checked_add(data.len() as u64+MAX_HEADER as u64)).is_none_or(|n|n>MAX_TOTAL){
                return Err("Local draft storage limit reached");
            }
            let meta=json!({"id":key,"revision":rev,"owner":owner,"mirror":true,"updated":clock().min(u64::MAX as u128) as u64,
                "payloadBytes":data.len(),"sha256":checksum,"subject":preview(&fields,"subject"),"to":preview(&fields,"to"),"uncertain":fields["uncertain"]});
            init.prepare(anchor,root,&dir)?;
            write(&dir,&file_path(&dir,&key),&meta,&data)?;
            Ok(json!({"draft":receipt(&meta),"unchanged":false,"durability":DURABILITY}))
        }
        "draft-delete"=>{
            let key=id(&req["id"])?;
            let path=file_path(&dir,key);
            let rec=record(&path,owner,key)?;
            if rec.meta["revision"]!=revision(req)?{return Err(STALE);}
            drop(rec);
            init.prepare(anchor,root,&dir)?;
            mirror::mark_deleted(&dir,owner,key)?;
            fs::remove_file(path).map_err(|_|UNAVAILABLE)?;
            sync_directory(&dir).map_err(|_|"Draft removed, durability uncertain. Refresh local drafts.")?;
            Ok(json!({"deleted":true,"durability":DURABILITY}))
        }
        _=>Err(INVALID)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    struct Cleanup(PathBuf);
    impl Drop for Cleanup {fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
    #[test]
    fn explicit_local_draft_revision_owned_payload_and_account_fence(){
        let root=std::env::temp_dir().join(format!("bettermail-draft-{}",nonce()));
        super::super::cache::private_dir(&root).unwrap();
        let _cleanup=Cleanup(root.clone());
        let mut init=Initializer::default();
        let a=json!(["mail.example.org","one@example.org"]);
        let b=json!(["mail.example.org","two@example.org"]);
        let fields=json!({"to":"friend@example.org","subject":"Draft",
            "body":"one\n\ntwo","uncertain":true,"password":"must not persist",
            "attachments":[{"name":"note.txt","type":"text/plain","size":3,"data":"YWJj","path":"/ignored"}]});
        let save=json!({"action":"draft-save","createToken":nonce(),"changes":fields});
        let first=route(&mut init,&root,&root,&a,&save).unwrap();
        let replay=route(&mut init,&root,&root,&a,&save).unwrap();
        assert_eq!(replay["draft"],first["draft"]);
        assert_eq!(replay["unchanged"],true);
        let mut different=save.clone();
        different["changes"]["body"]=json!("changed before receipt");
        assert!(route(&mut init,&root,&root,&a,&different).is_err());
        assert_eq!(route(&mut init,&root,&root,&a,&json!({"action":"draft-list"})).unwrap()["drafts"].as_array().unwrap().len(),1);
        #[cfg(unix)]
        assert_eq!(first["durability"],"synced");
        #[cfg(windows)]
        assert_eq!(first["durability"],"platform-limited");
        let key=first["draft"]["id"].clone();
        let read=json!({"action":"draft-read","id":key});
        let value=route(&mut init,&root,&root,&a,&read).unwrap();
        assert_eq!(value["editor"]["body"],"one\n\ntwo");
        assert!(value["editor"].get("password").is_none());
        assert!(value["editor"]["attachments"][0].get("path").is_none());
        assert_eq!(value["editor"]["attachments"][0]["data"],"YWJj");
        assert_eq!(value["editor"]["uncertain"],true);
        assert!(route(&mut init,&root,&root,&b,&read).is_err());
        let mut edit=json!({"action":"draft-save","id":key,"revision":1,"changes":fields});
        let path=file_path(&directory(&root,&root,&a,false).unwrap().unwrap(),key.as_str().unwrap());
        let before=fs::metadata(&path).unwrap().modified().unwrap();
        let directory=directory(&root,&root,&a,false).unwrap().unwrap();
        let held=lock(&directory).unwrap();
        assert!(route(&mut init,&root,&root,&a,&edit).is_err());
        drop(held);
        let pending=directory.join(format!(".pending-{}",nonce()));
        fs::write(&pending,b"abandoned").unwrap();
        assert_eq!(route(&mut init,&root,&root,&a,&edit).unwrap()["unchanged"],true);
        // Omitted and routine false both preserve the possibly-delivered
        // warning. Neither may trigger a new revision or disk rewrite.
        edit["changes"].as_object_mut().unwrap().remove("uncertain");
        assert_eq!(route(&mut init,&root,&root,&a,&edit).unwrap()["draft"]["uncertain"],true);
        edit["changes"]["uncertain"]=json!(false);
        assert_eq!(route(&mut init,&root,&root,&a,&edit).unwrap()["unchanged"],true);
        assert_eq!(fs::metadata(&path).unwrap().modified().unwrap(),before);
        assert!(!pending.exists());
        edit["changes"]["subject"]=json!("Updated");
        assert_eq!(route(&mut init,&root,&root,&a,&edit).unwrap()["draft"]["revision"],2);
        assert!(route(&mut init,&root,&root,&a,&edit).is_err());
        assert!(route(&mut init,&root,&root,&a,&json!({"action":"draft-delete","id":key,"revision":1})).is_err());
        assert_eq!(route(&mut init,&root,&root,&a,&json!({"action":"draft-list"})).unwrap()["drafts"][0]["subject"],"Updated");
        edit["acknowledgeUncertain"]=json!(true);
        assert!(route(&mut init,&root,&root,&a,&edit).is_err()); // stale acknowledgement
        edit["revision"]=json!(2);
        edit["changes"].as_object_mut().unwrap().remove("uncertain");
        assert!(route(&mut init,&root,&root,&a,&edit).is_err()); // not an explicit clear
        edit["changes"]["uncertain"]=json!(false);
        let confirmed=route(&mut init,&root,&root,&a,&edit).unwrap();
        assert_eq!(confirmed["draft"]["revision"],3);
        assert_eq!(confirmed["draft"]["uncertain"],false);
        assert_eq!(route(&mut init,&root,&root,&a,&read).unwrap()["editor"]["uncertain"],false);
        assert!(route(&mut init,&root,&root,&a,&json!({"action":"draft-delete","id":key,"revision":3})).is_ok());
        assert!(route(&mut init,&root,&root,&a,&read).is_err());
    }

    #[cfg(unix)]
    #[test]
    fn observed_directory_requires_independent_first_write_init_receipt(){
        let scratch=std::env::temp_dir().join(format!("bettermail-draft-init-{}",nonce()));
        fs::create_dir(&scratch).unwrap();
        let _cleanup=Cleanup(scratch.clone());
        let root=scratch.join("observed/parents/drafts");
        let owner=json!(["mail.example.org","one@example.org"]);
        // Deterministically model another process's mkdir visible to us.
        // No initializer receipt exists; create_dir_all deliberately does
        // not establish the durability proof for this new client.
        let account=root.join(digest(owner.to_string().as_bytes()));
        super::super::cache::private_dir(&account).unwrap();
        // private_dir only changes the last directory. Set the root's exact
        // private bit as another app process would have done on creation.
        super::super::cache::private_dir(&root).unwrap();
        let mut init=Initializer::default();
        let first=route(&mut init,&scratch,&root,&owner,&json!({"action":"draft-save","createToken":nonce(),"changes":{"body":"one"}})).unwrap();
        assert_eq!(first["durability"],"synced");
        assert_eq!(init.passes,2);
        assert!(init.synced_paths.iter().all(|p|p.starts_with(&scratch)));
        assert!(init.synced_paths.contains(&scratch));
        assert!(!init.synced_paths.contains(&scratch.parent().unwrap().to_path_buf()));
        let same=json!({"action":"draft-save","id":first["draft"]["id"],"revision":1,"changes":{"body":"one"}});
        assert_eq!(route(&mut init,&scratch,&root,&owner,&same).unwrap()["unchanged"],true);
        assert_eq!(init.passes,2);
        let mut other_process=Initializer::default();
        assert_eq!(route(&mut other_process,&scratch,&root,&owner,&same).unwrap()["unchanged"],true);
        assert_eq!(other_process.passes,2);
        assert_eq!(route(&mut other_process,&scratch,&root,&owner,&same).unwrap()["unchanged"],true);
        assert_eq!(other_process.passes,2);
        assert!(other_process.synced_paths.iter().all(|p|p.starts_with(&scratch)));
        // A symlink child under the trusted anchor must never redirect drafts.
        let outside=scratch.join("outside");
        fs::create_dir(&outside).unwrap();
        let alias=scratch.join("alias");
        std::os::unix::fs::symlink(&outside,&alias).unwrap();
        assert!(route(&mut init,&scratch,&alias.join("drafts"),&owner,&same).is_err());
        assert!(!outside.join("drafts").exists());
    }

    #[test]
    fn local_draft_preserves_true_rfc822_kind_and_exact_bytes(){
        let root=std::env::temp_dir().join(format!("bettermail-draft-rfc822-{}",nonce()));
        super::super::cache::private_dir(&root).unwrap();
        let _cleanup=Cleanup(root.clone());
        let mut init=Initializer::default();
        let owner=json!(["mail.example.org","one@example.org"]);
        let raw=b"From: original@example.org\r\nSubject: Attached\r\n\r\nbody\r\n";
        let part=json!({"name":"message.eml","type":"message/rfc822","kind":"rfc822","size":raw.len(),"data":STANDARD.encode(raw)});
        let save=json!({"action":"draft-save","createToken":nonce(),"changes":{"attachments":[part]}});
        let saved=route(&mut init,&root,&root,&owner,&save).unwrap();
        let read=route(&mut init,&root,&root,&owner,&json!({"action":"draft-read","id":saved["draft"]["id"]})).unwrap();
        assert_eq!(read["editor"]["attachments"][0],part);
        let mut invalid=save.clone();
        invalid["createToken"]=json!(nonce());
        invalid["changes"]["attachments"][0]["type"]=json!("application/octet-stream");
        assert!(route(&mut init,&root,&root,&owner,&invalid).is_err());
        assert_eq!(route(&mut init,&root,&root,&owner,&json!({"action":"draft-list"})).unwrap()["drafts"].as_array().unwrap().len(),1);
    }

    #[test]
    fn invalid_draft_attachment_does_not_write_or_overwrite(){
        let root=std::env::temp_dir().join(format!("bettermail-draft-{}",nonce()));
        super::super::cache::private_dir(&root).unwrap();
        let _cleanup=Cleanup(root.clone());
        let mut init=Initializer::default();
        let a=json!(["mail.example.org","one@example.org"]);
        assert!(route(&mut init,&root,&root,&a,&json!({"action":"draft-save","createToken":nonce(),"changes":{"attachments":[{"name":"x","size":4,"data":"YWJj"}]}})).is_err());
        assert_eq!(route(&mut init,&root,&root,&a,&json!({"action":"draft-list"})).unwrap()["drafts"],json!([]));
    }
}
