//! App-owned drafts live outside imported profiles and disposable mail mirrors.
mod queue;
pub(crate) use queue::{QueueAction, QueueState};
use super::{DraftFields, DraftId, DraftKey, Revision};
use crate::sync::sqlite::{Db, Stmt};
use mail_backend::draft::ReplyTarget;
use std::{ffi::CStr, fs, io, path::Path};

type Result<T> = std::result::Result<T, String>;
const UNKNOWN: &str = "Not a supported local draft database.";
const CONFLICT: &str = "This draft changed or is no longer available. Reopen it before editing.";
use super::DRAFT_RECEIPT as RECEIPT;
const TABLE: &CStr = c"CREATE TABLE drafts(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    profile BLOB NOT NULL CHECK(typeof(profile)='blob' AND length(profile)>0),
    revision INTEGER NOT NULL CHECK(typeof(revision)='integer' AND revision>0),
    changed INTEGER NOT NULL CHECK(typeof(changed)='integer' AND changed>0),
    autosaved INTEGER NOT NULL CHECK(autosaved IN(0,1)),
    recipients TEXT NOT NULL, cc TEXT NOT NULL, bcc TEXT NOT NULL, subject TEXT NOT NULL, body TEXT NOT NULL
)";
const ORDER: &CStr = c"CREATE UNIQUE INDEX drafts_changed ON drafts(profile,changed)";

// Only the first save with threading metadata upgrades a registered v1 file.
const THREADS: &CStr = c"CREATE TABLE thread_targets(
    draft_id INTEGER PRIMARY KEY, message_id TEXT NOT NULL CHECK(typeof(message_id)='text' AND length(message_id)>0)
)";

// V3 is additive: previous mailto targets keep their exact meaning. A row
// with empty ancestors represents References consisting only of the parent.
const ANCESTORS: &CStr = c"CREATE TABLE thread_ancestors(
    draft_id INTEGER PRIMARY KEY, ancestors TEXT NOT NULL CHECK(typeof(ancestors)='text' AND length(CAST(ancestors AS BLOB))<=985)
)";

// User-entered Reply-To is independent of the original message's threading headers.
const REPLY_TO: &CStr = c"CREATE TABLE user_reply_to(
    draft_id INTEGER PRIMARY KEY, value TEXT NOT NULL CHECK(typeof(value)='text' AND length(CAST(value AS BLOB))>0)
)";

const READ_RECEIPTS: &CStr = c"CREATE TABLE user_read_receipts(draft_id INTEGER PRIMARY KEY)";

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
enum Schema { Plain, Threaded, WithReferences, WithReplyTo, WithReadReceipts, WithOutbox }

pub(crate) struct DraftRecord {
    pub key: DraftKey,
    pub fields: DraftFields,
    pub autosaved: bool,
}

pub(crate) struct DraftSummary {
    pub key: DraftKey,
    pub subject: String,
    pub to: String,
    pub autosaved: bool,
    pub queue: QueueState,
}

pub(crate) struct DraftStore(Db, Option<super::Binding>);

fn scalar(db: &Db, sql: &CStr) -> Result<i64> {
    let q = db.prepare(sql)?;
    if !q.row()? {
        return Err(UNKNOWN.into());
    }
    Ok(q.integer(0))
}

fn verified(db: &Db) -> Result<Schema> {
    if scalar(db, c"PRAGMA application_id")? != 0x534d4452 { return Err(UNKNOWN.into()); }
    let schema = match scalar(db, c"PRAGMA user_version")? {
        1 => Schema::Plain,
        2 => Schema::Threaded,
        3 => Schema::WithReferences,
        4 => Schema::WithReplyTo,
        5 => Schema::WithReadReceipts,
        6 => Schema::WithOutbox,
        _ => return Err(UNKNOWN.into()),
    };
    // No unexpected triggers or views may participate in a draft operation.
    let q = db.prepare(c"SELECT sql FROM main.sqlite_master WHERE name NOT GLOB 'sqlite_*' ORDER BY name COLLATE BINARY")?;
    for sql in [TABLE, ORDER].into_iter()
        .chain((schema >= Schema::WithOutbox).then_some(queue::TABLE))
        .chain((schema >= Schema::WithReferences).then_some(ANCESTORS))
        .chain((schema != Schema::Plain).then_some(THREADS))
        .chain((schema >= Schema::WithReadReceipts).then_some(READ_RECEIPTS))
        .chain((schema >= Schema::WithReplyTo).then_some(REPLY_TO)) {
        if !q.row()? || !q.key_order(0, sql.to_bytes())?.is_eq() {
            return Err(UNKNOWN.into());
        }
    }
    if q.row()? {
        return Err(UNKNOWN.into());
    }
    Ok(schema)
}

// Version and sqlite_master must come from the same snapshot during an upgrade.
// These are fresh connections; dropping them also rolls back on a read error.
fn verify_open(db: &Db) -> Result<()> {
    db.exec(c"BEGIN")?;
    verified(db)?;
    db.exec(c"COMMIT")
}

fn string(q: &Stmt<'_>, col: i32) -> Result<String> {
    String::from_utf8(q.bytes(col)?).map_err(|_| "Unreadable text in this draft.".into())
}

fn changed_one(db: &Db) -> Result<()> {
    if scalar(db, c"SELECT changes()")? == 1 {
        Ok(())
    } else {
        Err(CONFLICT.into())
    }
}

fn remove_ancestors(db: &Db, id: DraftId) -> Result<()> {
    let q = db.prepare(c"DELETE FROM thread_ancestors WHERE draft_id=?")?;
    q.bind_int(1,id.0)?;
    q.row()?;
    Ok(())
}

fn remove_thread(db: &Db, schema: Schema, id: DraftId) -> Result<()> {
    if schema >= Schema::WithReferences { remove_ancestors(db, id)?; }
    let q = db.prepare(c"DELETE FROM thread_targets WHERE draft_id=?")?;
    q.bind_int(1,id.0)?;
    q.row()?;
    Ok(())
}

fn set_read_receipt(db: &Db, id: DraftId, requested: bool) -> Result<()> {
    let q = db.prepare(if requested {
        c"INSERT INTO user_read_receipts(draft_id) VALUES(?) ON CONFLICT(draft_id) DO NOTHING"
    } else {
        c"DELETE FROM user_read_receipts WHERE draft_id=?"
    })?;
    q.bind_int(1,id.0)?;
    q.row()?;
    Ok(())
}

fn remove_reply_to(db: &Db, id: DraftId) -> Result<()> {
    let q = db.prepare(c"DELETE FROM user_reply_to WHERE draft_id=?")?;
    q.bind_int(1,id.0)?;
    q.row()?;
    Ok(())
}

impl DraftStore {
    /// Caller supplies the fixed application data path, never the open account path.
    pub(crate) fn open(path: &Path) -> Result<Self> {
        let receipt = path.with_file_name(RECEIPT);
        let registered = match fs::symlink_metadata(&receipt) {
            Ok(meta) if meta.is_file() => true,
            Err(e) if e.kind() == io::ErrorKind::NotFound => false,
            _ => return Err("Cannot identify the local draft database.".into()),
        };
        if !registered {
            Db::publish_new(path, |db| {
                db.exec(c"BEGIN IMMEDIATE")?;
                db.exec(TABLE)?;
                db.exec(ORDER)?;
                db.exec(c"PRAGMA application_id=0x534d4452; PRAGMA user_version=1; COMMIT")
            })?;
        }
        let meta =
            fs::symlink_metadata(path).map_err(|_| "Could not inspect local draft database.")?;
        if !meta.is_file() {
            return Err(UNKNOWN.into());
        }
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            if meta.permissions().mode() & 0o077 != 0 {
                return Err("Local draft database is not private.".into());
            }
        }
        if !registered {
            // Never adopt or recover a database we cannot first verify read-only.
            verify_open(&Db::open_readonly(path)?)?;
            match fs::hard_link(path, &receipt) {
                Ok(()) => {
                    #[cfg(unix)]
                    fs::File::open(receipt.parent().unwrap_or(Path::new(".")))
                        .and_then(|dir| dir.sync_all())
                        .map_err(|_| "Could not persist draft database registration.")?;
                }
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => {}
                Err(_) => return Err("Could not register the local draft database.".into()),
            }
        }
        // The receipt is only an inode/FileId witness. Never open SQLite via
        // that other name: journal files belong to the original path.
        if !fs::symlink_metadata(&receipt).is_ok_and(|m| m.is_file())
            || !super::file_identity::is_same_file(path, &receipt)
                .map_err(|_| "Could not verify draft database registration.")?
        {
            return Err("The local draft database no longer matches its registration.".into());
        }
        // Only this registered file may undergo SQLite's normal hot-journal
        // rollback. Failure is reported; unknown schemas are not repaired/reset.
        let db = Db::open(path)?;
        db.exec(c"PRAGMA trusted_schema=OFF")?;
        verify_open(&db)?;
        Ok(Self(db, None))
    }

    pub(super) fn with_source(mut self, source: Option<super::Binding>) -> Self {
        self.1 = source;
        self
    }

    fn transaction<T>(
        &self,
        write: bool,
        profile: &[u8],
        operation: impl FnOnce(&Db, Schema) -> Result<T>,
    ) -> Result<T> {
        if profile.is_empty() {
            return Err("Missing draft profile.".into());
        }
        let db = &self.0;
        db.exec(if write { c"BEGIN IMMEDIATE" } else { c"BEGIN" })?;
        // Fence both the draft CAS and publication after any lock wait. The
        // source is strictly read-only and never attached to this database.
        let check = || self.1.as_ref().map_or(Ok(()), super::Binding::check);
        let result = check().and_then(|()| verified(db)).and_then(|schema| operation(db, schema)).and_then(|value| {
            check()?;
            db.exec(c"COMMIT")?;
            Ok(value)
        });
        if result.is_err() {
            let _ = db.exec(c"ROLLBACK");
        }
        result
    }

    pub(crate) fn save(
        &self,
        profile: &[u8],
        prior: Option<DraftKey>,
        fields: &DraftFields,
        autosaved: bool,
    ) -> Result<DraftKey> {
        self.transaction(true, profile, |db, schema| {
            if let Some(key) = prior { queue::editable(db, schema, key, true)?; }
            // Monotonic within this profile without trusting wall clock order. The index
            // serves both the maximum lookup and a newest-first list without a sort.
            let q = db.prepare(if prior.is_some() {
                c"UPDATE drafts SET recipients=?2,cc=?3,bcc=?4,subject=?5,body=?6,autosaved=?7,revision=revision+1,
                changed=(SELECT coalesce(max(changed),0)+1 FROM drafts WHERE profile=?1)
                WHERE profile=?1 AND id=?8 AND revision=?9"
            } else {
                c"INSERT INTO drafts(profile,recipients,cc,bcc,subject,body,autosaved,revision,changed)
                VALUES(?1,?2,?3,?4,?5,?6,?7,1,(SELECT coalesce(max(changed),0)+1 FROM drafts WHERE profile=?1))"
            })?;
            q.bind_blob(1,profile)?;
            for (n,value) in [&fields.to,&fields.cc,&fields.bcc,&fields.subject,&fields.body].into_iter().enumerate() {
                q.bind_text(n as i32+2,value)?;
            }
            q.bind_int(7,i64::from(autosaved))?;
            if let Some(key) = prior {
                q.bind_int(8,key.id.0)?;
                q.bind_int(9,key.revision.0)?;
            }
            q.row()?;
            changed_one(db)?;
            let key = if let Some(key) = prior {
                DraftKey { id:key.id,revision:Revision(key.revision.0.checked_add(1).ok_or("Draft revision exhausted.")?) }
            } else {
                DraftKey { id:DraftId(scalar(db,c"SELECT last_insert_rowid()")?),revision:Revision(1) }
            };
            drop(q);
            let mut schema = schema;
            let receipt = fields.request_read_receipt;
            if schema < Schema::WithReplyTo && (receipt || !fields.reply_to.is_empty()) {
                if schema == Schema::Plain { db.exec(THREADS)?; }
                if schema < Schema::WithReferences { db.exec(ANCESTORS)?; }
                db.exec(REPLY_TO)?;
                db.exec(c"PRAGMA user_version=4")?;
                schema = Schema::WithReplyTo;
            }
            if receipt && schema < Schema::WithReadReceipts {
                db.exec(READ_RECEIPTS)?;
                db.exec(c"PRAGMA user_version=5")?;
                schema = Schema::WithReadReceipts;
            }
            if schema >= Schema::WithReadReceipts && (receipt || prior.is_some()) {
                set_read_receipt(db, key.id, receipt)?;
            }
            if !fields.reply_to.is_empty() {
                let set = db.prepare(c"INSERT INTO user_reply_to(draft_id,value) VALUES(?1,?2)
                    ON CONFLICT(draft_id) DO UPDATE SET value=excluded.value WHERE value<>excluded.value")?;
                set.bind_int(1,key.id.0)?;
                set.bind_text(2,&fields.reply_to)?;
                set.row()?;
            } else if prior.is_some() && schema >= Schema::WithReplyTo {
                remove_reply_to(db,key.id)?;
            }
            if let Some(target) = &fields.in_reply_to {
                if schema == Schema::Plain {
                    db.exec(THREADS)?;
                    if target.ancestors().is_none() { db.exec(c"PRAGMA user_version=2")?; }
                }
                let set = db.prepare(c"INSERT INTO thread_targets(draft_id,message_id) VALUES(?1,?2)
                    ON CONFLICT(draft_id) DO UPDATE SET message_id=excluded.message_id WHERE message_id<>excluded.message_id")?;
                set.bind_int(1,key.id.0)?;
                set.bind_text(2,target.message_id())?;
                set.row()?;
                drop(set);
                if let Some(prior_ids) = target.ancestors() {
                    if schema < Schema::WithReferences {
                        db.exec(ANCESTORS)?;
                        db.exec(c"PRAGMA user_version=3")?;
                    }
                    let set = db.prepare(c"INSERT INTO thread_ancestors(draft_id,ancestors) VALUES(?1,?2)
                        ON CONFLICT(draft_id) DO UPDATE SET ancestors=excluded.ancestors WHERE ancestors<>excluded.ancestors")?;
                    set.bind_int(1,key.id.0)?;
                    set.bind_text(2,prior_ids)?;
                    set.row()?;
                } else if prior.is_some() && schema >= Schema::WithReferences {
                    remove_ancestors(db,key.id)?;
                }
            } else if prior.is_some() && schema != Schema::Plain {
                remove_thread(db,schema,key.id)?;
            }
            Ok(key)
        })
    }

    pub(crate) fn load(&self, profile: &[u8], id: DraftId) -> Result<DraftRecord> {
        self.transaction(false, profile, |db, schema| {
            let q = db.prepare(c"SELECT revision,recipients,cc,bcc,subject,body,autosaved FROM drafts WHERE profile=? AND id=?")?;
            q.bind_blob(1,profile)?;
            q.bind_int(2,id.0)?;
            if !q.row()? { return Err(CONFLICT.into()); }
            let key = DraftKey { id, revision:Revision(q.integer(0)) };
            queue::editable(db, schema, key, false)?;
            let in_reply_to = if schema != Schema::Plain {
                let target = db.prepare(if schema >= Schema::WithReferences {
                    c"SELECT t.message_id,a.draft_id IS NOT NULL,a.ancestors FROM thread_targets t
                        LEFT JOIN thread_ancestors a USING(draft_id) WHERE t.draft_id=?"
                } else { c"SELECT message_id FROM thread_targets WHERE draft_id=?" })?;
                target.bind_int(1,id.0)?;
                if target.row()? {
                    let ancestors = if schema >= Schema::WithReferences && target.integer(1) != 0 {
                        Some(string(&target,2)?)
                    } else { None };
                    Some(ReplyTarget::from_stored(string(&target,0)?, ancestors)
                        .ok_or("Unreadable reply target in this draft.")?)
                } else { None }
            } else { None };
            let reply_to = if schema >= Schema::WithReplyTo {
                let address = db.prepare(c"SELECT value FROM user_reply_to WHERE draft_id=?")?;
                address.bind_int(1,id.0)?;
                if address.row()? { string(&address,0)? } else { String::new() }
            } else { String::new() };
            let request_read_receipt = if schema >= Schema::WithReadReceipts {
                let receipt = db.prepare(c"SELECT 1 FROM user_read_receipts WHERE draft_id=?")?;
                receipt.bind_int(1,id.0)?;
                receipt.row()?
            } else { false };
            Ok(DraftRecord { key, autosaved:q.integer(6)!=0, fields:DraftFields {
                to:string(&q,1)?,cc:string(&q,2)?,bcc:string(&q,3)?,subject:string(&q,4)?,body:string(&q,5)?,in_reply_to,reply_to,request_read_receipt,
            } })
        })
    }

    pub(crate) fn list(&self, profile: &[u8]) -> Result<Vec<DraftSummary>> {
        self.transaction(false, profile, |db, schema| {
            let source = self.1.as_ref().and_then(|b| b.queue_source().ok());
            // Project the state in one indexed pass; no body, Cc, Bcc or
            // registration bytes are returned to the native picker.
            let q = db.prepare(if schema >= Schema::WithOutbox {
                c"SELECT d.id,d.revision,d.subject,d.recipients,d.autosaved,
                    CASE WHEN o.draft_id IS NULL THEN 0
                        WHEN o.revision<>d.revision OR d.autosaved<>0 THEN -1
                        WHEN o.held=1 THEN 1 WHEN o.held<>0 THEN -1
                        WHEN o.source=?2 THEN 2 ELSE 3 END
                   FROM drafts d LEFT JOIN offline_outbox o ON o.draft_id=d.id
                   WHERE d.profile=?1 ORDER BY d.changed DESC"
            } else {
                c"SELECT id,revision,subject,recipients,autosaved,0 FROM drafts WHERE profile=? ORDER BY changed DESC"
            })?;
            if schema >= Schema::WithOutbox {
                if let Some(bytes) = &source { q.bind_blob(2, bytes)?; } else { q.bind_null(2)?; }
            }
            q.bind_blob(1,profile)?;
            let mut rows = Vec::new();
            while q.row()? {
                let autosaved = q.integer(4) != 0;
                let queue = match q.integer(5) {
                    0 if !autosaved && source.is_some() => QueueState::Ready,
                    0 => QueueState::Unavailable,
                    1 if source.is_some() => QueueState::Held,
                    1 => QueueState::Locked,
                    2 => QueueState::Cancelled,
                    3 => QueueState::Detached,
                    _ => return Err(UNKNOWN.into()),
                };
                rows.push(DraftSummary { key:DraftKey { id:DraftId(q.integer(0)), revision:Revision(q.integer(1)) },
                    subject:string(&q,2)?, to:string(&q,3)?, autosaved, queue });
            }
            Ok(rows)
        })
    }

    pub(crate) fn discard(&self, profile: &[u8], key: DraftKey, confirmed: bool) -> Result<()> {
        if !confirmed {
            return Err("Discard was not confirmed.".into());
        }
        self.transaction(true, profile, |db, schema| {
            queue::editable(db, schema, key, true)?;
            let q = db.prepare(c"DELETE FROM drafts WHERE profile=? AND id=? AND revision=?")?;
            q.bind_blob(1, profile)?;
            q.bind_int(2, key.id.0)?;
            q.bind_int(3, key.revision.0)?;
            q.row()?;
            changed_one(db)?;
            if schema != Schema::Plain { remove_thread(db,schema,key.id)?; }
            if schema >= Schema::WithReplyTo { remove_reply_to(db,key.id)?; }
            if schema >= Schema::WithReadReceipts { set_read_receipt(db,key.id,false)?; }
            Ok(())
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;

    #[test]
    fn threaded_launch_survives_save_reopen_and_conflict_without_rewriting_plain_drafts() {
        let fixture = Fixture::new();
        let path = fixture.path();
        let profile = b"one";
        let store = DraftStore::open(&path).unwrap();
        let plain = DraftFields { subject: "plain".into(), ..Default::default() };
        let original = store.save(profile, None, &plain, false).unwrap();
        let mut reply = mail_backend::draft::mailto::parse(
            "mailto:a@example.invalid?in-reply-to=(ignore)%3Ca.b.c%40domain%3E%3Csecond%40id%3E&subject=Re%3A%20note"
        ).unwrap();
        assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),1);
        assert!(store.save(b"other",Some(original),&reply,false).is_err());
        assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),1);
        let first = store.save(profile,None,&reply,true).unwrap();
        assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),2);
        drop(store);
        let store = DraftStore::open(&path).unwrap();
        assert_eq!(store.load(profile,original.id).unwrap().fields,plain);
        assert!(store.load(b"other",first.id).is_err());
        let restored = store.load(profile,first.id).unwrap();
        assert!(restored.autosaved);
        assert_eq!(restored.fields,reply);
        assert_eq!(restored.fields.in_reply_to.as_ref().unwrap().message_id(),"<a.b.c@domain>");
        reply.body = "edited".into();
        let next = store.save(profile,Some(first),&reply,false).unwrap();
        assert!(store.save(profile,Some(first),&plain,false).is_err());
        assert!(store.discard(profile,first,true).is_err());
        assert_eq!(store.load(profile,next.id).unwrap().fields,reply);
        let copy = store.save(profile,None,&reply,false).unwrap();
        store.discard(profile,next,true).unwrap();
        assert_eq!(scalar(&store.0,c"SELECT count(*) FROM thread_targets").unwrap(),1);
        assert_eq!(store.load(profile,copy.id).unwrap().fields,reply);
    }

    fn direct(ancestry: &str) -> DraftFields {
        let parent = mail_backend::draft::ReplyId::from_message_id("<p@id>").unwrap();
        DraftFields { in_reply_to: Some(ReplyTarget::direct(parent,ancestry)), ..Default::default() }
    }

    #[test]
    fn reply_to_round_trips_partial_input_without_changing_threads_or_other_profiles() {
        for version in 1..=3 {
            let fixture = Fixture::new();
            let path = fixture.path();
            let store = DraftStore::open(&path).unwrap();
            let original = match version {
                1 => DraftFields::default(),
                2 => mail_backend::draft::mailto::parse("mailto:?in-reply-to=%3Cp%40id%3E").unwrap(),
                _ => direct("<root@id>"),
            };
            let old = store.save(b"one",None,&original,false).unwrap();
            let other = store.save(b"other",None,&original,false).unwrap();
            assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),version);
            let mut fields = store.load(b"one",old.id).unwrap().fields;
            assert!(fields.reply_to.is_empty());
            fields.reply_to = " 名字 <unfinished+☃@".into();
            assert!(store.save(b"other",Some(old),&fields,true).is_err());
            assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),version);
            let saved = store.save(b"one",Some(old),&fields,true).unwrap();
            drop(store);
            let store = DraftStore::open(&path).unwrap();
            assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),4);
            assert_eq!(store.load(b"one",saved.id).unwrap().fields,fields);
            assert_eq!(store.load(b"other",other.id).unwrap().fields,original);
            assert!(store.save(b"one",Some(old),&original,false).is_err());
            let copy = store.save(b"one",None,&fields,false).unwrap();
            store.save(b"one",Some(saved),&original,false).unwrap();
            assert_eq!(store.load(b"one",saved.id).unwrap().fields,original);
            assert_eq!(store.load(b"one",copy.id).unwrap().fields,fields);
            store.discard(b"one",copy,true).unwrap();
            assert_eq!(scalar(&store.0,c"SELECT count(*) FROM user_reply_to").unwrap(),0);
        }
    }

    #[test]
    fn checked_receipt_upgrades_each_old_format_only_after_a_valid_content_save() {
        for version in 1..=4 {
            let fixture = Fixture::new();
            let path = fixture.path();
            let store = DraftStore::open(&path).unwrap();
            let mut original = match version {
                1 => DraftFields::default(),
                2 => mail_backend::draft::mailto::parse("mailto:?in-reply-to=%3Cp%40id%3E").unwrap(),
                _ => direct("<root@id>"),
            };
            original.subject = "Receipt ☃".into();
            if version == 4 { original.reply_to = "unfinished@".into(); }
            let key = store.save(b"one",None,&original,false).unwrap();
            let foreign = store.save(b"two",None,&original,false).unwrap();
            let newer = store.save(b"one",Some(key),&original,false).unwrap();
            let mut checked = original.clone();
            checked.request_read_receipt = true;
            assert!(store.save(b"one",Some(key),&checked,true).is_err());
            assert!(store.save(b"two",Some(newer),&checked,true).is_err());
            assert_eq!(store.load(b"one",newer.id).unwrap().fields,original);
            assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),version);
            let saved = store.save(b"one",Some(newer),&checked,true).unwrap();
            let copy = store.save(b"one",None,&checked,false).unwrap();
            drop(store);
            let store = DraftStore::open(&path).unwrap();
            assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),5);
            assert_eq!(store.load(b"one",saved.id).unwrap().fields,checked);
            assert_eq!(store.load(b"two",foreign.id).unwrap().fields,original);
            assert!(store.save(b"one",Some(newer),&original,false).is_err());
            assert!(store.discard(b"two",copy,true).is_err());
            store.save(b"one",Some(saved),&original,false).unwrap();
            assert_eq!(store.load(b"one",saved.id).unwrap().fields,original);
            assert_eq!(store.load(b"one",copy.id).unwrap().fields,checked);
            store.discard(b"one",copy,true).unwrap();
            assert_eq!(scalar(&store.0,c"SELECT count(*) FROM user_read_receipts").unwrap(),0);
        }
    }

    #[test]
    fn receipt_survives_clearing_all_content_of_an_existing_draft_and_copying_it() {
        let fixture = Fixture::new();
        let path = fixture.path();
        let store = DraftStore::open(&path).unwrap();
        let empty = DraftFields { request_read_receipt:true, ..Default::default() };
        let fields = DraftFields { body:"old text".into(), ..Default::default() };
        let key = store.save(b"one",None,&fields,false).unwrap();
        let cleared = store.save(b"one",Some(key),&empty,true).unwrap();
        drop(store);
        let store = DraftStore::open(&path).unwrap();
        let restored = store.load(b"one",cleared.id).unwrap();
        assert_eq!(restored.key,cleared);
        assert_eq!(restored.fields,empty);
        assert!(restored.autosaved);
        let copy = store.save(b"one",None,&restored.fields,false).unwrap();
        assert_eq!(store.load(b"one",copy.id).unwrap().fields,empty);
    }

    #[test]
    fn failed_receipt_upgrade_restores_v4_draft_and_revision() {
        let fixture = Fixture::new();
        let store = DraftStore::open(&fixture.path()).unwrap();
        let mut original = direct("<first@id>");
        original.reply_to = "reply@".into();
        let key = store.save(b"one",None,&original,false).unwrap();
        let pages = scalar(&store.0,c"PRAGMA page_count").unwrap();
        let limit = std::ffi::CString::new(format!("PRAGMA max_page_count={pages}")).unwrap();
        assert_eq!(scalar(&store.0,&limit).unwrap(),pages);
        let mut changed = original.clone();
        changed.request_read_receipt = true;
        assert!(store.save(b"one",Some(key),&changed,true).is_err());
        assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),4);
        let restored = store.load(b"one",key.id).unwrap();
        assert_eq!(restored.key,key);
        assert_eq!(restored.fields,original);
    }

    #[test]
    fn failed_reply_to_upgrade_preserves_previous_revision_and_schema() {
        let f = Fixture::new();
        let store = DraftStore::open(&f.path()).unwrap();
        let old = direct("<root@id>");
        let key = store.save(b"one",None,&old,false).unwrap();
        let pages = scalar(&store.0,c"PRAGMA page_count").unwrap();
        let limit = std::ffi::CString::new(format!("PRAGMA max_page_count={pages}")).unwrap();
        assert_eq!(scalar(&store.0,&limit).unwrap(),pages);
        let mut changed = old.clone();
        changed.reply_to = "partial@".into();
        assert!(store.save(b"one",Some(key),&changed,true).is_err());
        assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),3);
        let restored = store.load(b"one",key.id).unwrap();
        assert_eq!(restored.key,key);
        assert_eq!(restored.fields,old);
        assert!(!restored.autosaved);
    }

    #[test]
    fn direct_reply_upgrade_preserves_old_drafts_and_separates_copy_and_discard() {
        let fixture = Fixture::new();
        let path = fixture.path();
        let db = DraftStore::open(&path).unwrap();
        let profile = b"local";
        let plain = DraftFields::default();
        let link = mail_backend::draft::mailto::parse("mailto:?in-reply-to=%3Cp%40id%3E").unwrap();
        let plain_key = db.save(profile,None,&plain,false).unwrap();
        let link_key = db.save(profile,None,&link,false).unwrap();
        let chain = direct("<root@id> <leaf@id>");
        assert!(db.save(b"different",Some(link_key),&chain,true).is_err());
        assert_eq!(scalar(&db.0,c"PRAGMA user_version").unwrap(),2);
        let first = db.save(profile,None,&chain,true).unwrap();
        assert_eq!(scalar(&db.0,c"PRAGMA user_version").unwrap(),3);
        drop(db);
        let db = DraftStore::open(&path).unwrap();
        assert_eq!(db.load(profile,plain_key.id).unwrap().fields,plain);
        assert_eq!(db.load(profile,link_key.id).unwrap().fields,link);
        let restored = db.load(profile,first.id).unwrap();
        assert!(restored.autosaved);
        assert_eq!(restored.fields,chain);
        let copy = db.save(profile,None,&restored.fields,false).unwrap();
        let direct_only = direct("");
        let second = db.save(profile,Some(first),&direct_only,false).unwrap();
        assert_eq!(db.load(profile,first.id).unwrap().fields,direct_only);
        assert!(db.save(profile,Some(first),&link,true).is_err());
        assert!(db.discard(profile,first,true).is_err());
        let third = db.save(profile,Some(second),&link,false).unwrap();
        assert_eq!(db.load(profile,first.id).unwrap().fields,link);
        db.save(profile,Some(third),&plain,false).unwrap();
        assert_eq!(db.load(profile,copy.id).unwrap().fields,chain);
        assert_eq!(scalar(&db.0,c"SELECT count(*) FROM thread_ancestors").unwrap(),1);
        db.discard(profile,copy,true).unwrap();
        assert_eq!(scalar(&db.0,c"SELECT count(*) FROM thread_ancestors").unwrap(),0);
        assert_eq!(scalar(&db.0,c"SELECT count(*) FROM thread_targets").unwrap(),1);
    }

    #[test]
    fn refused_v3_migration_does_not_advance_a_v2_revision_or_drop_its_target() {
        let fixture = Fixture::new();
        let db = DraftStore::open(&fixture.path()).unwrap();
        let link = mail_backend::draft::mailto::parse("mailto:?in-reply-to=%3Cprevious%40id%3E").unwrap();
        let old = db.save(b"one",None,&link,false).unwrap();
        let pages = scalar(&db.0,c"PRAGMA page_count").unwrap();
        let limit = std::ffi::CString::new(format!("PRAGMA max_page_count={pages}")).unwrap();
        assert_eq!(scalar(&db.0,&limit).unwrap(),pages);
        assert!(db.save(b"one",Some(old),&direct("<ancestor@old>"),true).is_err());
        assert_eq!(scalar(&db.0,c"PRAGMA user_version").unwrap(),2);
        let saved = db.load(b"one",old.id).unwrap();
        assert_eq!(saved.key,old);
        assert_eq!(saved.fields,link);
        assert!(!saved.autosaved);
    }

    #[test]
    fn first_thread_save_rolls_back_the_new_draft_and_schema_on_full_storage() {
        let fixture = Fixture::new();
        let path = fixture.path();
        let store = DraftStore::open(&path).unwrap();
        let legacy = DraftFields { subject: "still here".into(), ..Default::default() };
        let old = store.save(b"profile",None,&legacy,false).unwrap();
        let count = scalar(&store.0,c"PRAGMA page_count").unwrap();
        assert_eq!(scalar(&store.0,c"PRAGMA freelist_count").unwrap(),0);
        let limit = std::ffi::CString::new(format!("PRAGMA max_page_count={count}")).unwrap();
        assert_eq!(scalar(&store.0,&limit).unwrap(),count);
        let reply = mail_backend::draft::mailto::parse("mailto:?in-reply-to=%3Ctarget%40id%3E").unwrap();
        assert!(!reply.is_empty());
        assert!(store.save(b"profile",None,&reply,false).is_err());
        assert_eq!(scalar(&store.0,c"PRAGMA user_version").unwrap(),1);
        assert_eq!(store.list(b"profile").unwrap().len(),1);
        assert_eq!(store.load(b"profile",old.id).unwrap().fields,legacy);
    }

    #[test]
    fn reopen_recovers_raw_fields_and_stale_editors_cannot_write_or_discard() {
        let fixture = Fixture::new();
        let path = fixture.path();
        let a = b"profile-a";
        let b = b"profile-b";
        let mut fields = DraftFields {
            to: "unfinished recipient, ".into(),
            cc: "cc@fixture.invalid".into(),
            bcc: "hidden".into(),
            subject: "notes\0☃".into(),
            body: "one\r\ntwo\n".into(),
            ..DraftFields::default()
        };
        let initial = DraftStore::open(&path)
            .unwrap()
            .save(a, None, &fields, true)
            .unwrap();
        let writer = DraftStore::open(&path).unwrap();
        let other = DraftStore::open(&path).unwrap();
        let restored = other.load(a, initial.id).unwrap();
        assert_eq!(restored.key, initial);
        assert_eq!(restored.fields, fields);
        let rows = other.list(a).unwrap();
        assert_eq!(rows.len(), 1);
        assert!(rows[0].autosaved);
        assert_eq!(
            (&rows[0].subject, &rows[0].to),
            (&fields.subject, &fields.to)
        );
        assert!(other.list(b).unwrap().is_empty());
        assert!(other.load(b, initial.id).is_err());
        assert!(other.save(b, Some(initial), &fields, false).is_err());
        assert!(other.discard(b, initial, true).is_err());

        let second = writer.save(a, None, &fields, true).unwrap();
        fields.subject = "latest".into();
        let updated = writer.save(a, Some(initial), &fields, false).unwrap();
        assert_eq!(
            updated,
            DraftKey {
                id: initial.id,
                revision: Revision(2)
            }
        );
        assert!(other
            .save(a, Some(initial), &DraftFields::default(), true)
            .is_err());
        assert!(other.discard(a, initial, true).is_err());
        assert!(other.discard(a, updated, false).is_err());
        let rows = other.list(a).unwrap();
        assert_eq!((rows[0].key, rows[1].key), (updated, second));
        assert!(!rows[0].autosaved);
        assert_eq!(other.load(a, initial.id).unwrap().fields, fields);
        other.discard(a, updated, true).unwrap();
        other.discard(a, second, true).unwrap();
        assert!(writer.list(a).unwrap().is_empty());
        let third = writer.save(a, None, &fields, true).unwrap();
        assert!(third.id.0 > second.id.0);
        assert!(other.discard(a, second, true).is_err());
    }

    #[test]
    fn recover_interrupted_sqlite_draft_write() {
        use std::{env, process};
        const CHILD: &str = "MAIL_TEST_INTERRUPT_DRAFT_WRITE";
        const DIR: &str = "crash-fixture";
        const SIZE: usize = 256 * 1024;
        if env::var_os(CHILD).is_some() {
            // Operate only on a new fixture, never an existing database.
            fs::create_dir(DIR).unwrap();
            let store = DraftStore::open(&Path::new(DIR).join("private.db")).unwrap();
            store
                .save(
                    b"test",
                    None,
                    &DraftFields {
                        body: "a".repeat(SIZE),
                        ..DraftFields::default()
                    },
                    true,
                )
                .unwrap();
            // Spill dirty pages before terminating without Drop. Recovery must
            // replay a real SQLite journal, not just remove an empty one.
            store
                .0
                .exec(
                    c"PRAGMA journal_mode=DELETE; PRAGMA synchronous=FULL;
                PRAGMA cache_size=4; BEGIN IMMEDIATE; UPDATE drafts SET body=replace(body,'a','b')",
                )
                .unwrap();
            process::exit(73);
        }
        let fixture = Fixture::new();
        let root = fixture.path();
        let root = root.parent().unwrap();
        let child = process::Command::new(env::current_exe().unwrap())
            .arg("recover_interrupted_sqlite_draft_write")
            .env(CHILD, "1")
            .current_dir(root)
            .status()
            .unwrap();
        assert_eq!(child.code(), Some(73));
        let path = root.join(DIR).join("private.db");
        let journal = path.with_file_name("private.db-journal");
        assert!(fs::metadata(&journal).unwrap().len() > 512);
        assert!(verified(&Db::open_readonly(&path).unwrap()).is_err());
        // An unregistered copy with the very same hot journal is not ours to recover.
        let unknown = Fixture::new();
        let copy = unknown.path();
        let copy_journal = copy.with_file_name("mail.db-journal");
        fs::copy(&path, &copy).unwrap();
        fs::copy(&journal, &copy_journal).unwrap();
        let before = (fs::read(&copy).unwrap(), fs::read(&copy_journal).unwrap());
        assert!(DraftStore::open(&copy).is_err());
        assert_eq!(
            before,
            (fs::read(&copy).unwrap(), fs::read(&copy_journal).unwrap())
        );
        assert!(!copy.with_file_name(RECEIPT).exists());

        let store = DraftStore::open(&path).expect("reopen after an interrupted draft update");
        let record = store.load(b"test", DraftId(1)).unwrap();
        assert!(record.autosaved);
        assert_eq!(record.fields.body.as_bytes(), vec![b'a'; SIZE]);
        assert!(!journal.exists());
    }

    #[test]
    fn missing_or_replaced_database_does_not_replace_its_registration() {
        let fixture = Fixture::new();
        let path = fixture.path();
        let moved = path.with_file_name("original.db");
        let receipt = path.with_file_name(RECEIPT);
        let key = DraftStore::open(&path)
            .unwrap()
            .save(b"p", None, &DraftFields::default(), true)
            .unwrap();

        fs::rename(&path, &moved).unwrap();
        assert!(DraftStore::open(&path).is_err());
        assert!(!path.exists());
        // Even a valid but different database cannot claim an existing receipt.
        fs::copy(&moved, &path).unwrap();
        let before = fs::read(&path).unwrap();
        assert!(DraftStore::open(&path).is_err());
        assert_eq!(fs::read(&path).unwrap(), before);
        assert!(super::super::file_identity::is_same_file(&moved, &receipt).unwrap());

        fs::remove_file(&path).unwrap();
        fs::rename(moved, &path).unwrap();
        assert_eq!(
            DraftStore::open(&path)
                .unwrap()
                .load(b"p", key.id)
                .unwrap()
                .key,
            key
        );
    }

    #[test]
    fn rejects_foreign_files_and_rechecks_ownership_before_mutation() {
        let foreign = Fixture::new();
        foreign.populate();
        let bytes = fs::read(foreign.path()).unwrap();
        assert!(DraftStore::open(&foreign.path()).is_err());
        assert_eq!(fs::read(foreign.path()).unwrap(), bytes);

        let fixture = Fixture::new();
        let store = DraftStore::open(&fixture.path()).unwrap();
        let key = store
            .save(b"p", None, &DraftFields::default(), true)
            .unwrap();
        fixture.exec(c"CREATE TRIGGER erase AFTER UPDATE ON drafts BEGIN DELETE FROM drafts; END");
        assert!(store
            .save(b"p", Some(key), &DraftFields::default(), true)
            .is_err());
        fixture.exec(c"DROP TRIGGER erase; PRAGMA user_version=2");
        assert!(store.discard(b"p", key, true).is_err());
        assert!(DraftStore::open(&fixture.path()).is_err());
        fixture.exec(c"PRAGMA user_version=1");
        assert_eq!(store.load(b"p", key.id).unwrap().key, key);
    }
}
