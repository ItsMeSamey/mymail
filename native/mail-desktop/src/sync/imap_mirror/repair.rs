//! Bounded local rebuild of missing display projections. Historical wire bytes,
//! identities and mutable server state are never rewritten.
use super::{open_registered, owned, read, scalar, Db, SCHEMA};
use std::{ffi::CStr, path::Path};

const BODY_LIMIT: usize = 1 << 20;
const BATCH: usize = 4;
const UNOWNED: &str = "Unrecognized desktop IMAP mirror layout.";
const STALE: &str = "The local IMAP mirror changed during body repair.";
const OVERLAY: &CStr = c"CREATE TABLE imap_repaired_bodies(id INTEGER PRIMARY KEY,body BLOB NOT NULL,html INTEGER NOT NULL)";
const WINDOW: &CStr = c"CREATE TABLE imap_body_repair(id INTEGER PRIMARY KEY CHECK(id=1),after_id INTEGER NOT NULL,ceiling INTEGER NOT NULL)";
const CLEANUP: &CStr = c"CREATE TRIGGER imap_retire_repaired_body AFTER DELETE ON imap_messages
    BEGIN DELETE FROM imap_repaired_bodies WHERE id=old.id; END";
const VIEW:&CStr = c"CREATE VIEW message_parts AS SELECT m.id,m.id AS root,-1 AS parent,
    CASE (CASE WHEN m.text_start IS NOT NULL OR m.decoded IS NOT NULL THEN m.html ELSE r.html END)
        WHEN 1 THEN 'text/html' ELSE 'text/plain' END AS mime_type,
    NULL AS content_id,NULL AS header,NULL AS display_name,'8bit' AS encoding,'utf-8' AS charset,1 AS data_location,
    CASE WHEN m.text_start IS NOT NULL THEN substr(m.raw,m.text_start)
         WHEN m.decoded IS NOT NULL THEN m.decoded ELSE r.body END AS data,
    0 AS seq FROM imap_messages m LEFT JOIN imap_repaired_bodies r ON r.id=m.id
    WHERE m.text_start IS NOT NULL OR m.decoded IS NOT NULL OR r.id IS NOT NULL";

#[derive(Default, Debug, PartialEq, Eq)]
pub(in crate::sync) struct RepairReport {
    pub scanned: usize,
    pub repaired: usize,
    pub more: bool,
}

fn matches(db:&Db,name:&str,sql:&[u8])->Result<bool,String>{
    let q=db.prepare(c"SELECT sql FROM main.sqlite_master WHERE name=?")?;
    q.bind_text(1,name)?;
    Ok(q.row()? && q.key_order(0,sql)?.is_eq())
}

// Extract a canonical statement from the static SQL already used to create
// that store. The only multi-statement trigger in these inputs ends at END;.
pub(super) fn canonical(db:&Db,batch:&CStr,name:&str,prefix:&[u8])->Result<bool,String>{
    let source=batch.to_bytes();
    let start=source.windows(prefix.len()).position(|p| p==prefix).ok_or(UNOWNED)?;
    let sql=&source[start..];
    let end=if prefix.starts_with(b"CREATE TRIGGER ") {
        sql.windows(4).position(|p|p==b"END;").map(|n|n+3)
    }else{sql.iter().position(|b|*b==b';')}.ok_or(UNOWNED)?;
    matches(db,name,&sql[..end])
}

pub(super) fn preview_layout(db: &Db) -> Result<Option<bool>, String> {
    Ok(match scalar(db, c"PRAGMA user_version")? {
        3 if canonical(db, SCHEMA, "message_parts", b"CREATE VIEW message_parts AS ")? => Some(false),
        4 | 5 if matches(db, "message_parts", VIEW.to_bytes())?
            && matches(db, "imap_repaired_bodies", OVERLAY.to_bytes())?
            && matches(db, "imap_retire_repaired_body", CLEANUP.to_bytes())? => Some(true),
        _ => None,
    })
}

pub(super) fn verify(db:&Db,version:i64)->Result<(),String>{
    if !(2..=5).contains(&version) || !owned(db)? || scalar(db,c"PRAGMA user_version")?!=version
        || !super::payload_matches(db, version)? {
        return Err(UNOWNED.into());
    }
    read(db)?;
    let (v2,feed)=super::reconcile::v2_catalog();
    for (batch,name,start) in [
        (SCHEMA,"remote",b"CREATE TABLE remote(".as_slice()),
        (SCHEMA,"imap_epoch_list",b"CREATE INDEX imap_epoch_list ".as_slice()),
        (v2,"imap_sweep",b"CREATE TABLE imap_sweep(".as_slice()),
        (v2,"imap_flag_overrides",b"CREATE TABLE imap_flag_overrides(".as_slice()),
        (v2,"imap_dates",b"CREATE TABLE imap_dates(".as_slice()),
        (v2,"imap_by_date",b"CREATE INDEX imap_by_date ".as_slice()),
        (v2,"imap_clear_metadata",b"CREATE TRIGGER imap_clear_metadata ".as_slice()),
        (feed,"imap_feed_upgrade",b"CREATE TABLE imap_feed_upgrade(".as_slice()),
    ]{
        if !canonical(db,batch,name,start)? {return Err(UNOWNED.into());}
    }
    if !super::reconcile::owns_author_views(db)?
        || (version>=3 && (!crate::sync::author_store::matches_table(db)?
            || !matches(db,"imap_remove_mail_authors",super::reconcile::RETIRE_AUTHORS.to_bytes())?)) {
        return Err(UNOWNED.into());
    }
    if version<4 {
        if !canonical(db,SCHEMA,"message_parts",b"CREATE VIEW message_parts AS ")? {return Err(UNOWNED.into());}
    }else{
        for (name,sql) in [("imap_repaired_bodies",OVERLAY),("imap_body_repair",WINDOW),
            ("imap_retire_repaired_body",CLEANUP),("message_parts",VIEW)]{
            if !matches(db,name,sql.to_bytes())? {return Err(UNOWNED.into());}
        }
    }
    Ok(())
}

/// The caller has already acquired its transaction. No body bytes are read.
pub(super) fn initialize(db:&Db)->Result<(),String>{
    let version=scalar(db,c"PRAGMA user_version")?;
    if matches!(version, 4 | 5) { return Ok(()); }
    verify(db,version)?;
    if version==2 {super::reconcile::upgrade_v3(db)?;}
    for ddl in [OVERLAY,WINDOW,CLEANUP,c"DROP VIEW message_parts",VIEW] {db.exec(ddl)?;}
    // MAX(INTEGER PRIMARY KEY) is one index endpoint; do not enumerate a full inbox.
    db.exec(c"INSERT INTO imap_body_repair SELECT 1,0,max(id) FROM imap_messages HAVING max(id)>0;
        PRAGMA user_version=4")
}

#[derive(Clone, Copy, PartialEq, Eq)]
struct Range { after:i64, ceiling:i64 }

fn range(db:&Db,version:i64)->Result<Option<Range>,String>{
    let q=db.prepare(if version<4 {
        c"SELECT 0,id FROM imap_messages ORDER BY id DESC LIMIT 1"
    } else {
        c"SELECT after_id,ceiling FROM imap_body_repair WHERE id=1"
    })?;
    if !q.row()? {return Ok(None);}
    let r=Range {after:q.integer(0),ceiling:q.integer(1)};
    if r.after<0 || r.after>r.ceiling || r.ceiling<=0 {return Err("Invalid cached body repair progress.".into());}
    Ok(Some(r))
}

struct Slice {
    seen:usize,
    last:i64,
    more:bool,
    projections:Vec<(i64,bool,String)>,
}

fn project(db:&Db,r:Range,version:i64)->Result<Slice,String>{
    let mut slice=Slice {seen:0,last:r.after,more:false,projections:Vec::new()};
    // The first four keys count against the budget even if already projected
    // or unavailable. The fifth key is only a lookahead for more work.
    let q=db.prepare(c"SELECT id,CASE WHEN complete=1 AND text_start IS NULL AND decoded IS NULL
        AND typeof(raw)='blob' THEN length(raw) ELSE 0 END FROM imap_messages
        WHERE id>? AND id<=? ORDER BY id LIMIT ?")?;
    q.bind_int(1,r.after)?; q.bind_int(2,r.ceiling)?; q.bind_int(3,(BATCH+1) as i64)?;
    let prior=if version>=4{Some(db.prepare(c"SELECT 1 FROM imap_repaired_bodies WHERE id=?")?)}else{None};
    while q.row()? {
        if slice.seen==BATCH {slice.more=true;break;}
        slice.seen+=1;
        let id=q.integer(0);
        slice.last=id;
        let size=q.integer(1);
        if !(1..=BODY_LIMIT as i64).contains(&size) {continue;}
        if let Some(ref prior)=prior {
            prior.bind_int(1,id)?;let exists=prior.row()?;prior.reset()?;
            if exists{continue;}
        }
        let raw=db.blob_prefix(c"imap_messages",c"raw",id,size as usize)?;
        if raw.len()!=size as usize {return Err(STALE.into());}
        if let Some((html,body))=crate::sync::message::project(&raw) {
            if body.len()<=BODY_LIMIT && !body.trim().is_empty(){slice.projections.push((id,html,body));}
        }
    }
    Ok(slice)
}

#[cfg(test)]
fn repair_cached(profile:&Path,mailbox:&super::Mailbox)->Result<RepairReport,String>{
    repair_bound(profile, &super::Registration::matching(profile, mailbox)?)
}

pub(in crate::sync) fn repair_bound(profile: &Path, target: &super::Registration) -> Result<RepairReport, String> {
    // Never obtain a writable connection just to discover a foreign file or
    // an idle profile. Legacy v1 profiles keep their original admission path.
    let db=open_registered(profile)?.ok_or(UNOWNED)?;
    db.exec(c"BEGIN")?;
    target.check(&db, profile)?;
    let (source,initial)=read(&db)?;
    let version=scalar(&db,c"PRAGMA user_version")?;
    if version<2 {return Ok(RepairReport::default());}
    let Some(window)=range(&db,version)? else{return Ok(RepairReport::default());};
    verify(&db,version)?;
    db.exec(c"COMMIT")?;
    drop(db);

    // data_version is comparable only on the same open connection, so both
    // snapshots below use this handle. No write lock spans MIME decoding.
    let db=Db::open(profile)?;
    target.check_file(&db, profile)?;
    db.exec(c"BEGIN")?;
    if !owned(&db)? || read(&db)?!=(source.clone(),initial)
        || scalar(&db,c"PRAGMA user_version")?!=version || range(&db,version)?!=Some(window){
        return Err(STALE.into());
    }
    verify(&db,version)?;
    let revision=scalar(&db,c"PRAGMA data_version")?;
    let slice=project(&db,window,version)?;
    db.exec(c"COMMIT")?;
    db.exec(c"BEGIN IMMEDIATE")?;
    target.check_file(&db, profile)?;
    if scalar(&db,c"PRAGMA data_version")?!=revision || !owned(&db)?
        || read(&db)?!=(source,initial) || scalar(&db,c"PRAGMA user_version")?!=version
        || range(&db,version)?!=Some(window) {return Err(STALE.into());}
    if version<4 {initialize(&db)?;}
    let repaired=slice.projections.len();
    let write=db.prepare(c"INSERT INTO imap_repaired_bodies(id,body,html) VALUES(?,?,?)")?;
    for (id,html,body) in slice.projections{
        write.bind_int(1,id)?; write.bind_blob(2,body.as_bytes())?; write.bind_int(3,i64::from(html))?;
        write.row()?; write.reset()?;
    }
    if slice.more {
        let advance=db.prepare(c"UPDATE imap_body_repair SET after_id=? WHERE id=1")?;
        advance.bind_int(1,slice.last)?;advance.row()?;
    }else{db.exec(c"DELETE FROM imap_body_repair WHERE id=1")?;}
    target.check(&db, profile)?;
    db.exec(c"COMMIT")?;
    Ok(RepairReport{scanned:slice.seen,repaired,more:slice.more})
}

#[cfg(test)]
#[path="repair_tests.rs"]
mod tests;
#[cfg(test)]
#[path="repair_ownership_tests.rs"]
mod ownership_tests;
