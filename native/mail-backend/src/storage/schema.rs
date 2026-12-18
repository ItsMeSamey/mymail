//! Mail database format, independent of the application version. Statements
//! retain their original bytes (including trigger bodies) and creation order.
//! The host executes each item on its existing managed transaction.
use core::ffi::CStr;

pub const VERSION: i32 = 92;
pub const NONEMPTY: &CStr = c"SELECT 1 FROM sqlite_master WHERE name NOT GLOB 'sqlite_*' AND name != 'android_metadata' LIMIT 1";
pub const INDEX: &CStr = c"CREATE INDEX IF NOT EXISTS message_parts_child_parent ON message_parts(parent) WHERE parent > 0";
pub const CAN_CHECK_PARENTS: &CStr = c"EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'message_parts_child_parent') OR NOT EXISTS \
    (SELECT 1 FROM message_parts INDEXED BY message_parts_root LIMIT 1 OFFSET 256)";
const INDEX_NEEDED: &CStr = c"SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM sqlite_master WHERE type = 'index' AND name = 'message_parts_child_parent') \
    AND NOT EXISTS (SELECT 1 FROM message_parts LIMIT 1)";
const HAS_RECEIPTS: &CStr = c"SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'outbox_submission'";

const FRESH: &[&CStr] = &[
    c"CREATE TABLE account_extra_values (name TEXT NOT NULL PRIMARY KEY, value_text TEXT, value_integer INTEGER )",
    c"CREATE TABLE folders (id INTEGER PRIMARY KEY,name TEXT, last_updated INTEGER, unread_count INTEGER, \
       visible_limit INTEGER, status TEXT, flagged_count INTEGER default 0, top_group INTEGER, sync_enabled INTEGER \
       DEFAULT 0, push_enabled INTEGER DEFAULT 0, visible INTEGER DEFAULT 1, notifications_enabled INTEGER DEFAULT 0, \
       more_messages TEXT default \"unknown\", server_id TEXT, local_only INTEGER, type TEXT DEFAULT \"regular\", \
       account_id TEXT)",
    c"CREATE INDEX folder_server_id ON folders (server_id)",
    c"CREATE INDEX IF NOT EXISTS folders_account_id ON folders(account_id)",
    c"CREATE TABLE folder_extra_values (folder_id INTEGER NOT NULL, name TEXT NOT NULL, value_text TEXT, \
       value_integer INTEGER, PRIMARY KEY (folder_id, name))",
    c"CREATE TABLE messages (id INTEGER PRIMARY KEY, deleted INTEGER default 0, folder_id INTEGER, uid TEXT, subject \
       TEXT, date INTEGER, flags TEXT, sender_list TEXT, to_list TEXT, cc_list TEXT, bcc_list TEXT, reply_to_list \
       TEXT, attachment_count INTEGER, internal_date INTEGER, message_id TEXT, preview_type TEXT default \"none\", \
       preview TEXT, mime_type TEXT, normalized_subject_hash INTEGER, empty INTEGER default 0, read INTEGER default \
       0, flagged INTEGER default 0, answered INTEGER default 0, forwarded INTEGER default 0, message_part_id \
       INTEGER,encryption_type TEXT,new_message INTEGER DEFAULT 0,account_id TEXT)",
    c"CREATE INDEX IF NOT EXISTS new_messages ON messages(new_message)",
    c"CREATE INDEX IF NOT EXISTS messages_account_id ON messages(account_id)",
    c"CREATE TRIGGER new_message_reset AFTER UPDATE OF read ON messages FOR EACH ROW WHEN NEW.read = 1 AND \
       NEW.new_message = 1 BEGIN UPDATE messages SET new_message = 0 WHERE ROWID = NEW.ROWID; END",
    c"CREATE TABLE message_parts (id INTEGER PRIMARY KEY, type INTEGER NOT NULL, root INTEGER, parent INTEGER NOT \
       NULL, seq INTEGER NOT NULL, mime_type TEXT, decoded_body_size INTEGER, display_name TEXT, header TEXT, \
       encoding TEXT, charset TEXT, data_location INTEGER NOT NULL, data BLOB, preamble TEXT, epilogue TEXT, boundary \
       TEXT, content_id TEXT, server_extra TEXT)",
    c"CREATE TRIGGER set_message_part_root AFTER INSERT ON message_parts BEGIN UPDATE message_parts SET root=id \
       WHERE root IS NULL AND ROWID = NEW.ROWID; END",
    c"CREATE INDEX IF NOT EXISTS msg_uid ON messages (uid, folder_id)",
    c"CREATE INDEX IF NOT EXISTS msg_folder_id_deleted_date ON messages (folder_id,deleted,internal_date)",
    c"CREATE INDEX IF NOT EXISTS msg_empty ON messages (empty)",
    c"CREATE INDEX IF NOT EXISTS msg_read ON messages (read)",
    c"CREATE INDEX IF NOT EXISTS msg_flagged ON messages (flagged)",
    c"CREATE INDEX IF NOT EXISTS msg_composite ON messages (deleted, empty,folder_id,flagged,read)",
    c"CREATE INDEX IF NOT EXISTS message_parts_root ON message_parts (root)",
    c"CREATE TABLE threads (id INTEGER PRIMARY KEY, message_id INTEGER, root INTEGER, parent INTEGER)",
    c"CREATE INDEX IF NOT EXISTS threads_message_id ON threads (message_id)",
    c"CREATE INDEX IF NOT EXISTS threads_root ON threads (root)",
    c"CREATE INDEX IF NOT EXISTS threads_parent ON threads (parent)",
    c"CREATE TRIGGER set_thread_root AFTER INSERT ON threads BEGIN UPDATE threads SET root=id WHERE root IS NULL AND \
       ROWID = NEW.ROWID; END",
    c"CREATE TABLE outbox_state (message_id INTEGER PRIMARY KEY NOT NULL REFERENCES messages(id) ON DELETE \
       CASCADE,send_state TEXT,number_of_send_attempts INTEGER DEFAULT 0,error_timestamp INTEGER DEFAULT 0,error TEXT)",
    c"CREATE TABLE pending_commands (id INTEGER PRIMARY KEY, command TEXT, data TEXT)",
    c"CREATE TRIGGER delete_folder BEFORE DELETE ON folders BEGIN DELETE FROM messages WHERE old.id = folder_id; END;",
    c"CREATE TRIGGER delete_folder_extra_values BEFORE DELETE ON folders BEGIN DELETE FROM folder_extra_values WHERE \
       old.id = folder_id; END;",
    c"CREATE TRIGGER delete_message BEFORE DELETE ON messages BEGIN DELETE FROM message_parts WHERE root = \
       OLD.message_part_id; DELETE FROM messages_fulltext WHERE docid = OLD.id; DELETE FROM threads WHERE message_id \
       = OLD.id; END",
    c"CREATE VIRTUAL TABLE messages_fulltext USING fts4 (fulltext)",
    c"CREATE TABLE notifications (message_id INTEGER PRIMARY KEY NOT NULL REFERENCES messages(id) ON DELETE \
       CASCADE,notification_id INTEGER UNIQUE,timestamp INTEGER NOT NULL)",
    c"CREATE INDEX IF NOT EXISTS notifications_timestamp ON notifications(timestamp)",
];

// Compose receipts survive queued-message deletion. Source authority is
// invalidated before SQLite can reuse a message or MIME-part identifier.
const COMPOSE: &[&CStr] = &[
    c"CREATE TABLE IF NOT EXISTS compose_actions (action_id TEXT PRIMARY KEY NOT NULL, session_id TEXT NOT NULL, \
       draft_id INTEGER,draft_part INTEGER, draft_folder INTEGER, draft_revision TEXT, state TEXT NOT NULL CHECK \
       (state IN ('prepared','queued','done','released','retired')), queued_message_id INTEGER)",
    c"CREATE UNIQUE INDEX IF NOT EXISTS compose_active_draft ON compose_actions(draft_id) WHERE state IN \
       ('prepared','queued') AND draft_id IS NOT NULL",
    c"CREATE UNIQUE INDEX IF NOT EXISTS compose_active_session ON compose_actions(session_id) WHERE state IN \
       ('prepared','queued')",
    c"CREATE INDEX IF NOT EXISTS compose_recovery_session ON compose_actions(session_id,state)",
    c"CREATE INDEX IF NOT EXISTS compose_recovery_draft ON compose_actions(draft_id,state)",
    c"CREATE TABLE IF NOT EXISTS compose_draft_revision (draft_id INTEGER PRIMARY KEY, root INTEGER NOT NULL, \
       revision TEXT NOT NULL)",
    c"CREATE TRIGGER IF NOT EXISTS compose_draft_removed AFTER DELETE ON messages BEGIN DELETE FROM \
       compose_draft_revision WHERE draft_id = OLD.id; END",
    c"CREATE TRIGGER IF NOT EXISTS compose_draft_changed AFTER UPDATE OF message_part_id,folder_id,deleted,empty ON \
       messages BEGIN DELETE FROM compose_draft_revision WHERE draft_id = OLD.id; END",
    c"CREATE INDEX IF NOT EXISTS compose_draft_root ON compose_draft_revision(root)",
    c"CREATE TRIGGER IF NOT EXISTS compose_mime_changed AFTER UPDATE ON message_parts BEGIN DELETE FROM \
       compose_draft_revision WHERE root IN (OLD.root,NEW.root); END",
    c"CREATE TRIGGER IF NOT EXISTS compose_mime_removed AFTER DELETE ON message_parts BEGIN DELETE FROM \
       compose_draft_revision WHERE root = OLD.root; END",
    c"CREATE TRIGGER IF NOT EXISTS compose_mime_added AFTER INSERT ON message_parts BEGIN DELETE FROM \
       compose_draft_revision WHERE root = NEW.root; END",
    c"CREATE TRIGGER IF NOT EXISTS compose_source_removed AFTER DELETE ON messages BEGIN UPDATE compose_actions SET \
       draft_part = NULL WHERE draft_id = OLD.id AND draft_part IS NOT NULL AND state IN ('prepared','queued'); END",
    c"CREATE TRIGGER IF NOT EXISTS compose_source_revised AFTER UPDATE OF message_part_id,folder_id,deleted,empty ON \
       messages WHEN NEW.message_part_id IS NOT OLD.message_part_id OR NEW.folder_id IS NOT OLD.folder_id OR \
       NEW.deleted != 0 OR NEW.empty != 0 BEGIN UPDATE compose_actions SET draft_part = NULL WHERE draft_id = OLD.id \
       AND draft_part IS NOT NULL AND state IN ('prepared','queued'); END",
];

const OUTBOX: &[&CStr] = &[
    c"CREATE TABLE IF NOT EXISTS outbox_submission (message_id INTEGER PRIMARY KEY NOT NULL REFERENCES \
       outbox_state(message_id) ON DELETE CASCADE,attempt_id TEXT NOT NULL,disposition TEXT NOT NULL CHECK \
       (disposition IN ('submitting', 'accepted')),discard_requested INTEGER NOT NULL DEFAULT 0 CHECK \
       (discard_requested = 0 OR (discard_requested = 1 AND disposition = 'accepted')))",
];

// Even an identical folder recreated with a reused ID gets a new revision.
const FOLDERS: &[&CStr] = &[
    c"CREATE TABLE IF NOT EXISTS folder_setting_revisions (folder_id INTEGER PRIMARY KEY, revision TEXT NOT NULL)",
    c"CREATE TRIGGER IF NOT EXISTS folder_setting_created AFTER INSERT ON folders BEGIN INSERT OR REPLACE INTO \
       folder_setting_revisions VALUES (NEW.id, lower(hex(randomblob(32)))); END",
    c"CREATE TRIGGER IF NOT EXISTS folder_setting_deleted AFTER DELETE ON folders BEGIN DELETE FROM \
       folder_setting_revisions WHERE folder_id=OLD.id; END",
    c"CREATE TRIGGER IF NOT EXISTS folder_setting_changed AFTER UPDATE OF \
       server_id,local_only,type,name,visible,top_group,sync_enabled,push_enabled,notifications_enabled ON folders \
       WHEN NEW.server_id IS NOT OLD.server_id OR NEW.local_only IS NOT OLD.local_only OR NEW.type IS NOT OLD.type OR \
       NEW.name IS NOT OLD.name OR NEW.visible IS NOT OLD.visible OR NEW.top_group IS NOT OLD.top_group OR \
       NEW.sync_enabled IS NOT OLD.sync_enabled OR NEW.push_enabled IS NOT OLD.push_enabled OR \
       NEW.notifications_enabled IS NOT OLD.notifications_enabled BEGIN INSERT OR REPLACE INTO \
       folder_setting_revisions VALUES (NEW.id, lower(hex(randomblob(32)))); END",
    c"INSERT INTO folder_setting_revisions SELECT id, lower(hex(randomblob(32))) FROM folders WHERE NOT EXISTS \
       (SELECT 1 FROM folder_setting_revisions r WHERE r.folder_id=folders.id)",
];

const PARTS: &[&CStr] = &[
    // Existing roots need no backfill. Either insert-trigger order works.
    c"CREATE TABLE IF NOT EXISTS reader_body_revisions (root INTEGER PRIMARY KEY, revision BLOB NOT NULL)",
    c"CREATE TRIGGER IF NOT EXISTS reader_body_part_inserted AFTER INSERT ON message_parts BEGIN INSERT OR REPLACE \
       INTO reader_body_revisions SELECT coalesce(NEW.root, NEW.id), randomblob(16) WHERE EXISTS (SELECT 1 FROM \
       message_parts WHERE id = coalesce(NEW.root, NEW.id)); END",
    c"CREATE TRIGGER IF NOT EXISTS reader_body_part_updated AFTER UPDATE ON message_parts BEGIN DELETE FROM \
       reader_body_revisions WHERE root = OLD.id AND coalesce(OLD.root, OLD.id) = OLD.id AND NOT EXISTS (SELECT 1 \
       FROM message_parts WHERE id = OLD.id AND root = OLD.id); INSERT OR REPLACE INTO reader_body_revisions SELECT \
       coalesce(OLD.root, OLD.id), randomblob(16) WHERE coalesce(OLD.root, OLD.id) != coalesce(NEW.root, NEW.id) AND \
       EXISTS (SELECT 1 FROM message_parts WHERE id = coalesce(OLD.root, OLD.id) AND root = id); INSERT OR REPLACE \
       INTO reader_body_revisions SELECT coalesce(NEW.root, NEW.id), randomblob(16) WHERE EXISTS (SELECT 1 FROM \
       message_parts WHERE id = coalesce(NEW.root, NEW.id)); END",
    c"CREATE TRIGGER IF NOT EXISTS reader_body_part_deleted AFTER DELETE ON message_parts BEGIN DELETE FROM \
       reader_body_revisions WHERE root = OLD.id AND coalesce(OLD.root, OLD.id) = OLD.id; INSERT OR REPLACE INTO \
       reader_body_revisions SELECT OLD.root, randomblob(16) WHERE OLD.root != OLD.id AND EXISTS (SELECT 1 FROM \
       message_parts WHERE id = OLD.root); END",
    // Replacing a reviewed part invalidates only its review token.
    c"CREATE INDEX IF NOT EXISTS storage_messages_root ON messages (message_part_id)",
    c"CREATE TABLE IF NOT EXISTS storage_part_reviews (part_id INTEGER PRIMARY KEY, revision TEXT NOT NULL)",
    c"CREATE TRIGGER IF NOT EXISTS storage_part_review_updated AFTER UPDATE ON message_parts BEGIN DELETE FROM \
       storage_part_reviews WHERE part_id IN (OLD.id,NEW.id); END",
    c"CREATE TRIGGER IF NOT EXISTS storage_part_review_deleted AFTER DELETE ON message_parts BEGIN DELETE FROM \
       storage_part_reviews WHERE part_id=OLD.id; END",
    c"CREATE TRIGGER IF NOT EXISTS storage_part_review_inserted AFTER INSERT ON message_parts BEGIN DELETE FROM \
       storage_part_reviews WHERE part_id=NEW.id; END",
];

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum ResultCode { Unsupported = -1, NonEmpty = -2, Current = 0, Created = VERSION }

fn batch(run: &mut impl FnMut(&CStr) -> Option<bool>, statements: &[&CStr]) -> Option<()> {
    for sql in statements { run(sql)?.then_some(())?; }
    Some(())
}

/// SELECT returns presence, DDL/DML returns success. On any error abort the
/// enclosing transaction. Only Created permits stamping the new version.
pub fn install(
    version: i32, allow_create: bool, mut step: impl FnMut(&CStr) -> Option<bool>,
) -> Option<ResultCode> {
    use ResultCode::*;
    let status = match version {
        VERSION => Current,
        0 if allow_create => {
            if step(NONEMPTY)? { return Some(NonEmpty); }
            batch(&mut step, FRESH)?;
            Created
        }
        _ => return Some(Unsupported),
    };
    batch(&mut step, COMPOSE)?;
    if !step(HAS_RECEIPTS)? { batch(&mut step, OUTBOX)?; }
    batch(&mut step, FOLDERS)?;
    // Do not force a full index build on populated historic stores at startup.
    if step(INDEX_NEEDED)? { step(INDEX)?.then_some(())?; }
    batch(&mut step, PARTS)?;
    Some(status)
}
