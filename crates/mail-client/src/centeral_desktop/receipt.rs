use super::*;
#[derive(Clone,Copy)]
pub(super) enum Kind{Preference,Credential}
impl Kind{
    fn valid_key(self,r:&Receipt)->bool{
        match self{
            Self::Preference=>super::preferences::valid_key(&r.key),
            Self::Credential=>r.key.strip_prefix(sync::DEVICE_PREFIX)==Some(r.local.as_str()),
        }
    }
}
use sha2::{Digest,Sha256};
use std::{fs::{self,File,DirBuilder},io::{Read,Write,ErrorKind},os::unix::fs::{DirBuilderExt,MetadataExt},path::Path};

#[derive(serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Receipt{pub(super) account:String,pub(super) local:String,pub(super) key:String,pub(super) digest:String}
pub(super) fn digest(bytes:&[u8])->String{format!("{:x}",Sha256::digest(bytes))}
pub(super) fn receipt_path(kind:Kind)->Result<PathBuf,&'static str>{
    let base=env::var_os("XDG_STATE_HOME").map(PathBuf::from).filter(|p|p.is_absolute())
        .or_else(||env::var_os("HOME").map(PathBuf::from).filter(|p|p.is_absolute()).map(|p|p.join(".local/state")))
        .ok_or(UNAVAILABLE)?;
    Ok(base.join("mymail").join(match kind{Kind::Preference=>"pending-sync-preference.json",Kind::Credential=>"pending-sync-credential.json"}))
}
pub(super) fn load_receipt(path:&Path,kind:Kind)->Result<Option<Receipt>,&'static str>{
    let mut file=match OpenOptions::new().read(true).custom_flags(libc::O_NOFOLLOW|libc::O_NONBLOCK).open(path){
        Ok(file)=>file,Err(e) if e.kind()==ErrorKind::NotFound=>return Ok(None),Err(_)=>return Err(direct::UNKNOWN)
    };
    let m=file.metadata().map_err(|_|direct::UNKNOWN)?;
    if !m.is_file()||m.len()>2048||m.uid()!=unsafe{libc::geteuid()}||m.mode()&0o077!=0||m.nlink()!=1{return Err(direct::UNKNOWN);}
    let mut bytes=Vec::new();Read::by_ref(&mut file).take(2049).read_to_end(&mut bytes).map_err(|_|direct::UNKNOWN)?;
    let r:Receipt=serde_json::from_slice(&bytes).map_err(|_|direct::UNKNOWN)?;
    if !account(&r.account)||!account(&r.local)||!account(&r.digest)||!kind.valid_key(&r){return Err(direct::UNKNOWN);}
    Ok(Some(r))
}
fn sync_parent(path:&Path)->Result<(),&'static str>{
    File::open(path.parent().ok_or(direct::UNKNOWN)?).and_then(|f|f.sync_all()).map_err(|_|direct::UNKNOWN)
}
fn create_durable_dirs(dir:&Path)->Result<(),&'static str>{
    if dir.is_dir(){return Ok(());}
    let parent=dir.parent().ok_or(direct::UNKNOWN)?;
    create_durable_dirs(parent)?;
    match DirBuilder::new().mode(0o700).create(dir){
        Ok(())=>sync_parent(dir),
        Err(error) if error.kind()==ErrorKind::AlreadyExists&&dir.is_dir()=>Ok(()),
        Err(_)=>Err(direct::UNKNOWN),
    }
}
pub(super) fn save_receipt(path:&Path,r:&Receipt)->Result<(),&'static str>{
    let dir=path.parent().ok_or(direct::UNKNOWN)?;
    create_durable_dirs(dir)?;
    let bytes=serde_json::to_vec(r).map_err(|_|direct::UNKNOWN)?;
    let mut f=OpenOptions::new().write(true).create_new(true).mode(0o600).custom_flags(libc::O_NOFOLLOW).open(path)
        .map_err(|_|direct::UNKNOWN)?;
    f.write_all(&bytes).and_then(|_|f.sync_all()).map_err(|_|direct::UNKNOWN)?;
    sync_parent(path)
}
pub(super) fn clear_receipt(path:&Path)->Result<(),&'static str>{
    fs::remove_file(path).map_err(|_|direct::UNKNOWN)?;
    sync_parent(path)
}
pub(super) fn ensure_receipt_owner(owner:&str,local:&str)->Result<(),&'static str>{
    for kind in [Kind::Preference,Kind::Credential]{
        if let Some(r)=load_receipt(&receipt_path(kind)?,kind)?{
            if r.account!=owner||r.local!=local{return Err(direct::UNKNOWN);}
        }
    }
    Ok(())
}
