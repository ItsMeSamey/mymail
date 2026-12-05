//! Schema definitions also identify the exact v1 mirror we know how to upgrade.
use super::Db;
use std::ffi::CStr;

const MIRROR: &CStr = c"CREATE TABLE mirror(source BLOB NOT NULL)";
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
const MESSAGES_V2: &CStr = c"CREATE VIEW messages AS SELECT id,1 folder_id,subject,(modified*1000+nanos/1000000) date,(flags & 8)!=0 deleted,
    0 empty,id message_part_id,NULL encryption_type,(flags & 4)!=0 read,(flags & 32)!=0 flagged,sender AS sender_list
    FROM maildir_messages";
const BODIES_V2: &CStr = c"CREATE TABLE maildir_bodies(id INTEGER PRIMARY KEY,body BLOB NOT NULL, html INTEGER NOT NULL DEFAULT 0)";
const PARTS_V2: &CStr = c"CREATE VIEW message_parts AS SELECT id,id root,-1 parent,
    CASE html WHEN 1 THEN 'text/html' ELSE 'text/plain' END mime_type,NULL display_name,
    '8bit' encoding,'utf-8' charset,1 data_location,body data,0 seq,NULL header,NULL content_id
    FROM maildir_bodies";
const VERSION_2: &CStr = c"PRAGMA user_version=2";

/// The caller owns the transaction that creates and registers a fresh mirror.
pub(super) fn initialize(db: &Db) -> Result<(), String> {
    for sql in [
        c"PRAGMA application_id=0x534d444d",
        MIRROR,
        MAILDIR_MESSAGES,
        ADD_SENDER,
        BODIES_V2,
        MAILDIR_MESSAGES_DATE,
        FOLDERS,
        MESSAGES_V2,
        PARTS_V2,
        VERSION_2,
    ] {
        db.exec(sql)?;
    }
    Ok(())
}

/// The caller has checked the registration, application ID and version under
/// its write transaction. This migration never needs the original Maildir.
pub(super) fn upgrade_v1(db: &Db) -> Result<(), String> {
    const UNKNOWN: &str = "Unrecognized v1 Maildir schema; the profile was not upgraded.";
    {
        // SQLite owns sqlite_sequence, automatic indexes and optional ANALYZE
        // tables. All application tables, indexes, triggers and views must match.
        let schema = db.prepare(
            c"SELECT sql FROM main.sqlite_master
            WHERE name NOT GLOB 'sqlite_*' ORDER BY name COLLATE BINARY",
        )?;
        for expected in [
            FOLDERS,
            BODIES_V1,
            MAILDIR_MESSAGES,
            MAILDIR_MESSAGES_DATE,
            PARTS_V1,
            MESSAGES_V1,
            MIRROR,
        ] {
            if !schema.row()? || !schema.key_order(0, expected.to_bytes())?.is_eq() {
                return Err(UNKNOWN.into());
            }
        }
        if schema.row()? {
            return Err(UNKNOWN.into());
        }
    }
    db.exec(c"ALTER TABLE maildir_bodies ADD COLUMN html INTEGER NOT NULL DEFAULT 0")?;
    db.exec(ADD_SENDER)?;
    db.exec(c"DROP VIEW messages")?;
    db.exec(MESSAGES_V2)?;
    db.exec(c"DROP VIEW message_parts")?;
    db.exec(PARTS_V2)?;
    // v1 did not persist HTML. Invalidate only absent projections; the next
    // online sync will retry them. Existing readable bodies and IDs stay intact.
    db.exec(
        c"UPDATE maildir_messages SET nanos=-1
        WHERE NOT EXISTS (SELECT 1 FROM maildir_bodies b WHERE b.id=maildir_messages.id)",
    )?;
    db.exec(VERSION_2)
}
