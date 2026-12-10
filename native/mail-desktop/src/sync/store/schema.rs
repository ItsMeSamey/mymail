//! Exact schema definitions for the Maildir mirrors this worker owns.
use super::Db;
use std::ffi::CStr;

const MIRROR: &CStr = c"CREATE TABLE mirror(source BLOB NOT NULL)";
const MIRROR_V10: &CStr = c"CREATE TABLE mirror(source BLOB NOT NULL, first_scan_pending INTEGER NOT NULL DEFAULT 1 CHECK(first_scan_pending IN (0,1)))";
const MAILDIR_MESSAGES: &CStr = c"CREATE TABLE maildir_messages(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    source_key BLOB NOT NULL UNIQUE,
    flags INTEGER NOT NULL, modified INTEGER NOT NULL, nanos INTEGER NOT NULL,
    bytes INTEGER NOT NULL, subject TEXT NOT NULL
)";
const MAILDIR_MESSAGES_DATE: &CStr = c"CREATE INDEX maildir_messages_date ON maildir_messages((modified*1000+nanos/1000000) DESC,id DESC)";
const FOLDERS: &CStr =
    c"CREATE VIEW folders AS SELECT 1 id,'Inbox' name,'INBOX' server_id,'inbox' type,1 visible";
const MESSAGES_V1: &CStr = c"CREATE VIEW messages AS SELECT id,1 folder_id,subject,(modified*1000+nanos/1000000) date,(flags & 8)!=0 deleted,
    0 empty,id message_part_id,NULL encryption_type,(flags & 4)!=0 read,(flags & 32)!=0 flagged
    FROM maildir_messages";
const BODIES_V1: &CStr = c"CREATE TABLE maildir_bodies(id INTEGER PRIMARY KEY,body BLOB NOT NULL)";
const PARTS_V1: &CStr = c"CREATE VIEW message_parts AS SELECT id,id root,NULL parent,'text/plain' mime_type,NULL display_name,
    '8bit' encoding,'utf-8' charset,1 data_location,body data,0 seq
    FROM maildir_bodies";

const ADD_SENDER: &CStr = c"ALTER TABLE maildir_messages ADD COLUMN sender TEXT";
// SQL as stored by SQLite after ADD_SENDER on the original messages table.
const MAILDIR_MESSAGES_V2: &CStr = c"CREATE TABLE maildir_messages(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    source_key BLOB NOT NULL UNIQUE,
    flags INTEGER NOT NULL, modified INTEGER NOT NULL, nanos INTEGER NOT NULL,
    bytes INTEGER NOT NULL, subject TEXT NOT NULL
, sender TEXT)";
// SQLite's stored SQL after adding a nullable column to the published v2 table.
// No DEFAULT or CHECK: legacy rows remain unknown without a table scan or rewrite.
const ADD_ATTACHMENTS: &CStr = c"ALTER TABLE maildir_messages ADD COLUMN has_attachments INTEGER";
const MAILDIR_MESSAGES_V9: &CStr = c"CREATE TABLE maildir_messages(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    source_key BLOB NOT NULL UNIQUE,
    flags INTEGER NOT NULL, modified INTEGER NOT NULL, nanos INTEGER NOT NULL,
    bytes INTEGER NOT NULL, subject TEXT NOT NULL
, sender TEXT, has_attachments INTEGER)";
const MESSAGES_V2: &CStr = c"CREATE VIEW messages AS SELECT id,1 folder_id,subject,(modified*1000+nanos/1000000) date,(flags & 8)!=0 deleted,
    0 empty,id message_part_id,NULL encryption_type,(flags & 4)!=0 read,(flags & 32)!=0 flagged,sender AS sender_list
    FROM maildir_messages";
const BODIES_V2: &CStr = c"CREATE TABLE maildir_bodies(id INTEGER PRIMARY KEY,body BLOB NOT NULL, html INTEGER NOT NULL DEFAULT 0)";
const BODIES_V12: &CStr = c"CREATE TABLE maildir_bodies(id INTEGER PRIMARY KEY,body BLOB NOT NULL, html INTEGER NOT NULL DEFAULT 0, recipient_headers BLOB)";
const BODIES_V13: &CStr = c"CREATE TABLE maildir_bodies(id INTEGER PRIMARY KEY,body BLOB NOT NULL, html INTEGER NOT NULL DEFAULT 0, recipient_headers BLOB, forward_headers BLOB)";
const FORWARD_PARENT_DELETE: &CStr = c"CREATE TRIGGER maildir_forward_parent_delete AFTER DELETE ON maildir_messages
    BEGIN UPDATE maildir_bodies SET forward_headers=NULL WHERE id=old.id AND forward_headers IS NOT NULL; END";
const FORWARD_PARENT_INSERT: &CStr = c"CREATE TRIGGER maildir_forward_parent_insert AFTER INSERT ON maildir_messages
    BEGIN UPDATE maildir_bodies SET forward_headers=NULL WHERE id=new.id AND forward_headers IS NOT NULL; END";
const FORWARD_PARENT_UPDATE: &CStr = c"CREATE TRIGGER maildir_forward_parent_update AFTER UPDATE ON maildir_messages
    WHEN old.id IS NOT new.id OR old.source_key IS NOT new.source_key OR old.modified IS NOT new.modified OR old.nanos IS NOT new.nanos OR old.bytes IS NOT new.bytes BEGIN UPDATE maildir_bodies SET forward_headers=NULL WHERE id IN (old.id,new.id) AND forward_headers IS NOT NULL; END";
const FORWARD_REGISTRATION_DELETE: &CStr = c"CREATE TRIGGER maildir_forward_registration_delete AFTER DELETE ON mirror
    BEGIN UPDATE maildir_bodies SET forward_headers=NULL WHERE forward_headers IS NOT NULL; END";
const FORWARD_REGISTRATION_INSERT: &CStr = c"CREATE TRIGGER maildir_forward_registration_insert AFTER INSERT ON mirror
    BEGIN UPDATE maildir_bodies SET forward_headers=NULL WHERE forward_headers IS NOT NULL; END";
const FORWARD_REGISTRATION_UPDATE: &CStr = c"CREATE TRIGGER maildir_forward_registration_update AFTER UPDATE OF source ON mirror
    WHEN old.source IS NOT new.source BEGIN UPDATE maildir_bodies SET forward_headers=NULL WHERE forward_headers IS NOT NULL; END";
const FORWARD_REVOKE: &CStr = c"CREATE TRIGGER maildir_forward_revoke AFTER UPDATE ON maildir_bodies
    WHEN new.forward_headers IS NOT NULL AND (old.id IS NOT new.id OR old.body IS NOT new.body OR old.html IS NOT new.html) BEGIN UPDATE maildir_bodies SET forward_headers=NULL WHERE id=new.id; END";
const PARTS_V2: &CStr = c"CREATE VIEW message_parts AS SELECT id,id root,-1 parent,
    CASE html WHEN 1 THEN 'text/html' ELSE 'text/plain' END mime_type,NULL display_name,
    '8bit' encoding,'utf-8' charset,1 data_location,body data,0 seq,NULL header,NULL content_id
    FROM maildir_bodies";
const VERSION_2: &CStr = c"PRAGMA user_version=2";
const VERSION_3: &CStr = c"PRAGMA user_version=3";
const VERSION_4: &CStr = c"PRAGMA user_version=4";
const VERSION_5: &CStr = c"PRAGMA user_version=5";
const VERSION_6: &CStr = c"PRAGMA user_version=6";
const VERSION_7: &CStr = c"PRAGMA user_version=7";
const REPAIR_V4: &CStr = c"CREATE TABLE maildir_repair(slot INTEGER PRIMARY KEY CHECK(slot=1),cursor INTEGER NOT NULL CHECK(cursor>=0),ceiling INTEGER NOT NULL CHECK(ceiling>=cursor))";
const REPAIR_V5: &CStr = c"CREATE TABLE maildir_repair(slot INTEGER PRIMARY KEY CHECK(slot IN (1,2)),cursor INTEGER NOT NULL CHECK(cursor>=0),ceiling INTEGER NOT NULL CHECK(ceiling>=cursor))";
const REPAIR_V7: &CStr = c"CREATE TABLE maildir_repair(slot INTEGER PRIMARY KEY CHECK(slot IN (1,2,3)),cursor INTEGER NOT NULL CHECK(cursor>=0),ceiling INTEGER NOT NULL CHECK(ceiling>=cursor))";
const REPLY: &CStr = c"CREATE TABLE maildir_reply(id INTEGER PRIMARY KEY,address TEXT)";
const ADD_THREAD: &CStr = c"ALTER TABLE maildir_reply ADD COLUMN thread TEXT";
const REPLY_V8: &CStr = c"CREATE TABLE maildir_reply(id INTEGER PRIMARY KEY,address TEXT, thread TEXT)";
const REPLY_V11: &CStr = c"CREATE TABLE maildir_reply(id INTEGER PRIMARY KEY,address TEXT, thread TEXT, sent_ms INTEGER)";
const REPLY_V14: &CStr = c"CREATE TABLE maildir_reply(id INTEGER PRIMARY KEY,address TEXT, thread TEXT, sent_ms INTEGER, recipient_count INTEGER)";
const VERSION_8: &CStr = c"PRAGMA user_version=8";
const VERSION_9: &CStr = c"PRAGMA user_version=9";
const CIDS: &CStr = c"CREATE TABLE maildir_cids(message_id INTEGER NOT NULL,cid TEXT NOT NULL,encoding TEXT NOT NULL,wire BLOB NOT NULL,PRIMARY KEY(message_id,cid)) WITHOUT ROWID";
const CID_USAGE: &CStr = c"CREATE TABLE maildir_cid_usage(slot INTEGER PRIMARY KEY CHECK(slot=1),wire_bytes INTEGER NOT NULL CHECK(wire_bytes BETWEEN 0 AND 33554432),records INTEGER NOT NULL CHECK(records BETWEEN 0 AND 2048))";
// Independent Inbox projection. Absence means no complete source was admitted;
// an empty TEXT value records that the complete source had no display excerpt.
// 2048 bytes covers the producer's 512 UTF-16 unit bound in either SQLite encoding.
const INBOX_PREVIEWS: &CStr = c"CREATE TABLE maildir_inbox_previews(id INTEGER PRIMARY KEY,excerpt TEXT NOT NULL CHECK(typeof(excerpt)='text' AND length(CAST(excerpt AS BLOB))<=2048))";
// Names in binary collation order; selection must exhaust every application object.
const V1: [&CStr; 7] = [FOLDERS, BODIES_V1, MAILDIR_MESSAGES, MAILDIR_MESSAGES_DATE, PARTS_V1, MESSAGES_V1, MIRROR];
const V2: [&CStr; 7] = [FOLDERS, BODIES_V2, MAILDIR_MESSAGES_V2, MAILDIR_MESSAGES_DATE, PARTS_V2, MESSAGES_V2, MIRROR];
const V4: [&CStr; 8] = [FOLDERS, BODIES_V2, MAILDIR_MESSAGES_V2, MAILDIR_MESSAGES_DATE, REPAIR_V4, PARTS_V2, MESSAGES_V2, MIRROR];
const V5: [&CStr; 9] = [FOLDERS, BODIES_V2, MAILDIR_MESSAGES_V2, MAILDIR_MESSAGES_DATE, REPAIR_V5, REPLY, PARTS_V2, MESSAGES_V2, MIRROR];
const V6: [&CStr; 11] = [FOLDERS, BODIES_V2, CID_USAGE, CIDS, MAILDIR_MESSAGES_V2, MAILDIR_MESSAGES_DATE, REPAIR_V5, REPLY, PARTS_V2, MESSAGES_V2, MIRROR];
const V7: [&CStr; 11] = [FOLDERS, BODIES_V2, CID_USAGE, CIDS, MAILDIR_MESSAGES_V2, MAILDIR_MESSAGES_DATE, REPAIR_V7, REPLY, PARTS_V2, MESSAGES_V2, MIRROR];
const V8: [&CStr; 11] = [FOLDERS, BODIES_V2, CID_USAGE, CIDS, MAILDIR_MESSAGES_V2, MAILDIR_MESSAGES_DATE, REPAIR_V7, REPLY_V8, PARTS_V2, MESSAGES_V2, MIRROR];
const V9: [&CStr; 11] = [FOLDERS, BODIES_V2, CID_USAGE, CIDS, MAILDIR_MESSAGES_V9, MAILDIR_MESSAGES_DATE, REPAIR_V7, REPLY_V8, PARTS_V2, MESSAGES_V2, MIRROR];

pub(super) fn version(db: &Db) -> Result<i64, String> {
    let q = db.prepare(c"PRAGMA user_version")?;
    if !q.row()? { return Err("Missing Maildir schema version.".into()); }
    Ok(q.integer(0))
}

fn matches_base(db: &Db, expected: &[&CStr], shared_authors: bool) -> Result<bool, String> {
    let schema = db.prepare(c"SELECT sql FROM main.sqlite_master
        WHERE name NOT GLOB 'sqlite_*' AND NOT (?1 AND type='table' AND name='mail_authors')
        AND NOT (type='table' AND name='maildir_inbox_previews' AND sql IS ?2 COLLATE BINARY)
        ORDER BY name COLLATE BINARY")?;
    schema.bind_int(1, i64::from(shared_authors))?;
    schema.bind_text(2, INBOX_PREVIEWS.to_str().expect("static UTF-8 schema"))?;
    for object in expected {
        if !schema.row()? || !schema.key_order(0, object.to_bytes())?.is_eq() {
            return Ok(false);
        }
    }
    Ok(!schema.row()?)
}

pub(super) fn has_inbox_previews(db: &Db) -> Result<bool, String> {
    let q = db.prepare(c"SELECT sql FROM main.sqlite_master
        WHERE type='table' AND name='maildir_inbox_previews'")?;
    Ok(q.row()? && q.key_order(0, INBOX_PREVIEWS.to_bytes())?.is_eq())
}

/// Ordinary sync may add the projection without touching any existing rows.
pub(super) fn initialize_inbox_previews(db: &Db) -> Result<(), String> {
    db.exec(INBOX_PREVIEWS)
}

/// Folder labels depend only on the original folder view and registration.
pub(super) fn owns_folder_registration(db: &Db, version: i64) -> Result<bool, String> {
    let mirror = match version { 1..=9 => MIRROR, 10..=14 => MIRROR_V10, _ => return Ok(false) };
    let q = db.prepare(c"SELECT sql FROM main.sqlite_master WHERE
        (type='view' AND name='folders') OR (type='table' AND name='mirror') ORDER BY name")?;
    Ok(q.row()? && q.key_order(0, FOLDERS.to_bytes())?.is_eq()
        && q.row()? && q.key_order(0, mirror.to_bytes())?.is_eq())
}

pub(super) fn owns_foreground_schema(db: &Db, version: i64) -> Result<bool, String> {
    match version {
        1 => matches_base(db, &V1, false),
        2 => matches_base(db, &V2, false),
        _ => owns_current_schema(db, version),
    }
}

/// Verify every Maildir-owned object. The caller separately verifies the
/// shared mail_authors table through the canonical author-store validator.
pub(super) fn owns_current_schema(db: &Db, version: i64) -> Result<bool, String> {
    match version {
        3 => matches_base(db, &V2, true),
        4 => matches_base(db, &V4, true),
        5 => matches_base(db, &V5, true),
        6 => matches_base(db, &V6, true),
        7 => matches_base(db, &V7, true),
        8 => matches_base(db, &V8, true),
        9 => matches_base(db, &V9, true),
        13 | 14 => matches_base(db, &[FOLDERS, BODIES_V13, CID_USAGE, CIDS,
            FORWARD_PARENT_DELETE, FORWARD_PARENT_INSERT, FORWARD_PARENT_UPDATE,
            FORWARD_REGISTRATION_DELETE, FORWARD_REGISTRATION_INSERT, FORWARD_REGISTRATION_UPDATE, FORWARD_REVOKE,
            MAILDIR_MESSAGES_V9, MAILDIR_MESSAGES_DATE, REPAIR_V7, if version == 14 { REPLY_V14 } else { REPLY_V11 }, PARTS_V2, MESSAGES_V2, MIRROR_V10], true),
        10..=12 => {
            let mut objects = V9;
            objects[10] = MIRROR_V10;
            if version >= 11 { objects[7] = REPLY_V11; }
            if version == 12 { objects[1] = BODIES_V12; }
            matches_base(db, &objects, true)
        }
        _ => Ok(false),
    }
}

/// The caller owns the transaction that creates and registers a fresh mirror.
pub(super) fn initialize(db: &Db) -> Result<(), String> {
    for sql in [
        c"PRAGMA application_id=0x534d444d",
        MIRROR_V10,
        MAILDIR_MESSAGES_V9,
        BODIES_V13,
        MAILDIR_MESSAGES_DATE,
        FOLDERS,
        MESSAGES_V2,
        PARTS_V2,
        REPAIR_V7,
        REPLY_V14,
    ] {
        db.exec(sql)?;
    }
    crate::sync::author_store::initialize(db)?;
    add_cids(db)?;
    initialize_forward_proofs(db)?;
    db.exec(c"PRAGMA user_version=14")
}

/// The caller has checked the registration, application ID and version under
/// its write transaction. This migration never needs the original Maildir.
pub(super) fn upgrade_v1(db: &Db) -> Result<(), String> {
    if !matches_base(db, &V1, false)? {
        return Err("Unrecognized v1 Maildir schema; the profile was not upgraded.".into());
    }
    db.exec(c"ALTER TABLE maildir_bodies ADD COLUMN html INTEGER NOT NULL DEFAULT 0")?;
    db.exec(ADD_SENDER)?;
    db.exec(c"DROP VIEW messages")?;
    db.exec(MESSAGES_V2)?;
    db.exec(c"DROP VIEW message_parts")?;
    db.exec(PARTS_V2)?;
    db.exec(VERSION_2)
}

/// The caller verified the v2 version and owner inside its write transaction.
/// Previously synced display strings are not authoritative structured addresses.
pub(super) fn upgrade_v2(db: &Db) -> Result<(), String> {
    if !matches_base(db, &V2, false)? {
        return Err("Unrecognized v2 Maildir schema; the profile was not upgraded.".into());
    }
    crate::sync::author_store::initialize(db)?;
    db.exec(VERSION_3)
}

/// Record a bounded repair range using only the indexed upper endpoint. New
/// messages already carry current projections; an empty mirror needs no repair.
pub(super) fn upgrade_v3(db: &Db) -> Result<(), String> {
    if !owns_current_schema(db, 3)? || !crate::sync::author_store::matches_table(db)? {
        return Err("Unrecognized v3 Maildir schema; the profile was not upgraded.".into());
    }
    db.exec(REPAIR_V4)?;
    db.exec(c"INSERT INTO maildir_repair(slot,cursor,ceiling)
        SELECT 1,0,id FROM maildir_messages WHERE id>0 ORDER BY id DESC LIMIT 1")?;
    db.exec(VERSION_4)
}

/// Keep the existing body-repair checkpoint, including its original ceiling.
/// Only the new route pass starts at zero; it cannot include post-upgrade mail.
pub(super) fn upgrade_v4(db: &Db) -> Result<(), String> {
    if !owns_current_schema(db, 4)? || !crate::sync::author_store::matches_table(db)? {
        return Err("Unrecognized v4 Maildir schema; the profile was not upgraded.".into());
    }
    db.exec(c"ALTER TABLE maildir_repair RENAME TO maildir_repair_v4")?;
    db.exec(REPAIR_V5)?;
    db.exec(c"INSERT INTO maildir_repair(slot,cursor,ceiling)
        SELECT slot,cursor,ceiling FROM maildir_repair_v4")?;
    db.exec(c"DROP TABLE maildir_repair_v4")?;
    db.exec(REPLY)?;
    db.exec(c"INSERT INTO maildir_repair(slot,cursor,ceiling)
        SELECT 2,0,id FROM maildir_messages WHERE id>0 ORDER BY id DESC LIMIT 1")?;
    db.exec(VERSION_5)
}

fn add_cids(db: &Db) -> Result<(), String> {
    db.exec(CIDS)?;
    db.exec(CID_USAGE)?;
    db.exec(c"INSERT INTO maildir_cid_usage(slot,wire_bytes,records) VALUES(1,0,0)")
}

/// Older profiles remain readable; only an explicit write transaction upgrades.
pub(super) fn upgrade_v5(db: &Db) -> Result<(), String> {
    if !owns_current_schema(db, 5)? || !crate::sync::author_store::matches_table(db)? {
        return Err("Unrecognized v5 Maildir schema; the profile was not upgraded.".into());
    }
    add_cids(db)?;
    db.exec(VERSION_6)
}

/// Preserve in-flight work and take an indexed upper bound on previously examined
/// routes. Only an explicit sync opens original files, within the usual repair budget.
pub(super) fn upgrade_v6(db: &Db) -> Result<(), String> {
    if !owns_current_schema(db, 6)? || !crate::sync::author_store::matches_table(db)? {
        return Err("Unrecognized v6 Maildir schema; the profile was not upgraded.".into());
    }
    db.exec(c"ALTER TABLE maildir_repair RENAME TO maildir_repair_v6")?;
    db.exec(REPAIR_V7)?;
    db.exec(c"INSERT INTO maildir_repair SELECT slot,cursor,ceiling FROM maildir_repair_v6")?;
    db.exec(c"DROP TABLE maildir_repair_v6")?;
    db.exec(c"INSERT INTO maildir_repair(slot,cursor,ceiling)
        SELECT 3,0,id FROM maildir_reply WHERE id>0 ORDER BY id DESC LIMIT 1")?;
    db.exec(VERSION_7)
}

/// An older row has no original thread evidence. Leave it NULL until normal
/// ingestion observes new content; do not read or guess from the source on Reply.
pub(super) fn upgrade_v7(db: &Db) -> Result<(), String> {
    if !owns_current_schema(db, 7)? || !crate::sync::author_store::matches_table(db)? {
        return Err("Unrecognized v7 Maildir schema; the profile was not upgraded.".into());
    }
    db.exec(ADD_THREAD)?;
    db.exec(VERSION_8)
}

/// Historical bodies are a selected display projection, not original MIME.
/// Only subsequently admitted complete source establishes attachment presence.
pub(super) fn upgrade_v8(db: &Db) -> Result<(), String> {
    if !owns_current_schema(db, 8)? || !crate::sync::author_store::matches_table(db)? {
        return Err("Unrecognized v8 Maildir schema; the profile was not upgraded.".into());
    }
    db.exec(ADD_ATTACHMENTS)?;
    db.exec(VERSION_9)
}

/// The explicit writer already verified the v11 schema and registration under
/// its transaction. Unchanged old bodies have no retained recipient evidence.
pub(super) fn upgrade_v11(db: &Db) -> Result<(), String> {
    db.exec(c"ALTER TABLE maildir_bodies ADD COLUMN recipient_headers BLOB")?;
    db.exec(c"PRAGMA user_version=12")
}

pub(super) fn upgrade_v12(db: &Db) -> Result<(), String> {
    db.exec(c"ALTER TABLE maildir_bodies ADD COLUMN forward_headers BLOB")?;
    initialize_forward_proofs(db)?;
    db.exec(c"PRAGMA user_version=13")
}

// NULL preserves the exact single-address contract of every unchanged old row.
pub(super) fn upgrade_v13(db: &Db) -> Result<(), String> {
    db.exec(c"ALTER TABLE maildir_reply ADD COLUMN recipient_count INTEGER")?;
    db.exec(c"PRAGMA user_version=14")
}

fn initialize_forward_proofs(db: &Db) -> Result<(), String> {
    for trigger in [FORWARD_REVOKE, FORWARD_PARENT_DELETE, FORWARD_PARENT_INSERT, FORWARD_PARENT_UPDATE,
        FORWARD_REGISTRATION_DELETE, FORWARD_REGISTRATION_INSERT, FORWARD_REGISTRATION_UPDATE] {
        db.exec(trigger)?;
    }
    Ok(())
}
