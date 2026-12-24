use super::{inbox, register, Fixture};
use crate::{store::{PageRequest, Store}, sync::sqlite::Db};
#[cfg(feature = "legacy-ui")]
use smallthingz_native_ui::mail::inbox_row::ATTACHMENT;
use std::fs;

const MIXED: &[u8] = b"Subject: Files\r\nContent-Type: multipart/mixed; boundary=m\r\n\r\n--m\r\nContent-Type: text/plain\r\n\r\nBody\r\n--m\r\nContent-Type: application/pdf\r\n\r\n%PDF\r\n--m--\r\n";

fn check(store: &Store, expected: bool) -> i64 {
    let rows = store.message_page(1, PageRequest::Newest).unwrap().rows;
    assert_eq!(rows.len(), 1);
    let row = &rows[0];
    assert_eq!(row.2.has_attachments, expected);
    #[cfg(feature = "legacy-ui")]
    assert_eq!(row.inbox_presentation("No subject", "To:", "<Unknown Recipient>", true).plan & ATTACHMENT != 0, expected);
    row.0
}

fn stored(db: &Db) -> Option<i64> {
    let q = db.prepare(c"SELECT has_attachments,has_attachments IS NOT NULL FROM maildir_messages").unwrap();
    assert!(q.row().unwrap());
    (q.integer(1) != 0).then(|| q.integer(0))
}

#[test]
fn maildir_attachment_projection_follows_only_a_complete_replacement_not_flags_or_names() {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    let path = f.maildir.join("new/message.pdf");
    fs::write(&path, MIXED).unwrap();
    assert_eq!(f.sync(), (1,0,0));
    let (store, _) = inbox(&f.profile);
    let db = Db::open_readonly(&f.profile).unwrap();
    let id = check(&store, true);
    assert_eq!(stored(&db), Some(1));
    let moved = f.maildir.join("cur/message.pdf!2,S");
    fs::rename(&path, &moved).unwrap();
    assert_eq!(f.sync(), (0,1,0));
    assert_eq!(check(&store, true), id);
    fs::write(&moved, b"Subject: File mentioned\r\n\r\nRetrieve report.pdf").unwrap();
    assert_eq!(f.sync(), (0,1,0));
    assert_eq!(check(&store, false), id);
    assert_eq!(stored(&db), Some(0));
    fs::write(&moved, MIXED).unwrap();
    fs::OpenOptions::new().write(true).open(&moved).unwrap().set_len((1 << 20) + 1).unwrap();
    assert_eq!(f.sync(), (0,1,0));
    assert_eq!(check(&store, false), id);
    assert_eq!(stored(&db), None, "header-only prefix is not a complete MIME tree");
    fs::remove_file(moved).unwrap();
    assert_eq!(f.sync(), (0,0,1));
    assert!(store.message_page(1, PageRequest::Newest).unwrap().rows.is_empty());
}

#[test]
fn v8_keeps_rows_unknown_without_reopening_sources_or_publishing_a_failed_upgrade() {
    let f = Fixture::new();
    register(&f.profile, &f.maildir).unwrap();
    let path = f.maildir.join("new/source");
    fs::write(&path, MIXED).unwrap();
    assert_eq!(f.sync(), (1,0,0));
    let db = Db::open(&f.profile).unwrap();
    db.exec(crate::tests::pre_forward_maildir!("BEGIN IMMEDIATE;", "ALTER TABLE maildir_bodies DROP COLUMN recipient_headers; ALTER TABLE maildir_reply DROP COLUMN sent_ms; ALTER TABLE mirror DROP COLUMN first_scan_pending; ALTER TABLE maildir_messages DROP COLUMN has_attachments; PRAGMA user_version=8; COMMIT")).unwrap();
    let prior = fs::read(&f.profile).unwrap();
    crate::sync::prepare_profile(&f.profile).unwrap();
    let (store, _) = inbox(&f.profile);
    let id = check(&store, false);
    crate::sync::run_automatic(&f.profile).unwrap();
    let offline = f.root.join("offline");
    fs::rename(&f.maildir, &offline).unwrap();
    assert!(crate::sync::run_pending(&f.profile).is_err());
    assert_eq!(fs::read(&f.profile).unwrap(), prior);
    fs::rename(offline, &f.maildir).unwrap();
    assert_eq!(f.sync(), (0,0,0));
    assert_eq!(stored(&db), None);
    assert_eq!(check(&store, false), id);
    let mut changed = MIXED.to_vec();
    changed.extend_from_slice(b"new epilogue\r\n");
    fs::write(&path, changed).unwrap();
    assert_eq!(f.sync(), (0,1,0));
    assert_eq!(check(&store, true), id);
    for damaged in [
        c"UPDATE maildir_messages SET has_attachments=2", c"UPDATE maildir_messages SET has_attachments=1.5",
        c"UPDATE maildir_messages SET has_attachments=x'31'", c"UPDATE maildir_messages SET has_attachments='true'",
    ] {
        db.exec(damaged).unwrap();
        assert_eq!(check(&store, false), id);
    }
    // A plausible column alone is not the producer: the exact registered
    // layout and version must still agree in this page's snapshot.
    db.exec(c"UPDATE maildir_messages SET has_attachments=1; PRAGMA user_version=8").unwrap();
    assert_eq!(check(&store, false), id);
}
