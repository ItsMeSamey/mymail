use super::repair_cached;
use super::super::{reconcile::upgrade_v3, scalar, Db, Mailbox, SCHEMA};
use crate::{store::Store, sync::integration_tests::Fixture};
use std::path::Path;

const RICH: &[u8] = b"From: Old label <actual@example.invalid>\r\nSubject: Fixture\r\nMIME-Version: 1.0\r\nContent-Type: multipart/alternative; boundary=b\r\n\r\n--b\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nPlain fallback.\r\n--b\r\nContent-Type: text/html; charset=UTF-8\r\n\r\n<p>Recovered <b>HTML</b> &amp; styling.</p>\r\n--b--\r\n";
const PLAIN: &[u8] = b"From: Fixture <sender@example.invalid>\r\nContent-Type: text/plain\r\n\r\nExisting <b>plain</b>.";
const PLAIN_TEXT: &str = "Existing <b>plain</b>.";
const INVALID: &[u8] = b"Content-Type: multipart/alternative; boundary=absent\r\n\r\nno parts";
const EMPTY: &[u8] = b"Content-Type: text/plain\r\n\r\n";

type LegacyRow<'a> = (&'a [u8], bool, Option<i64>);

fn seed(profile: &Path, rows: &[LegacyRow<'_>]) -> Mailbox {
    assert!(Db::publish_new(profile, |db| {
        db.exec(SCHEMA)?;
        db.exec(c"INSERT INTO remote(id,host,port,account,mailbox,active,epoch,through_uid)
            VALUES(1,'imap.example.invalid',993,'fixture','INBOX',71,71,100)")?;
        let insert = db.prepare(c"INSERT INTO imap_messages(id,epoch,uid,flags,subject,sender,raw,complete,html,text_start)
            VALUES(?,71,?,0,'Legacy fixture','Cached label, not an author',?,?,0,?)")?;
        for (n, &(raw, complete, start)) in rows.iter().enumerate() {
            let id = n as i64 + 1;
            insert.bind_int(1, id)?;
            insert.bind_int(2, id + 11)?;
            insert.bind_blob(3, raw)?;
            insert.bind_int(4, i64::from(complete))?;
            if let Some(start) = start { insert.bind_int(5, start)?; }
            insert.row()?;
            insert.reset()?;
        }
        db.exec(c"CREATE TRIGGER frozen_payload BEFORE UPDATE ON imap_messages
            BEGIN SELECT RAISE(ABORT,'repair rewrote an immutable message'); END")?;
        upgrade_v3(db)?;
        db.exec(c"COMMIT")
    }).unwrap());
    Mailbox {host:"imap.example.invalid".into(),port:993,account:"fixture".into(),mailbox:"INBOX".into()}
}

fn assert_original(db: &Db, rows: &[LegacyRow<'_>]) {
    let q = db.prepare(c"SELECT id,epoch,uid,raw,complete FROM imap_messages ORDER BY id").unwrap();
    for (index, &(raw, complete, _)) in rows.iter().enumerate() {
        let id = index as i64 + 1;
        assert!(q.row().unwrap());
        assert_eq!((q.integer(0), q.integer(1), q.integer(2)), (id, 71, id + 11));
        assert_eq!(q.bytes(3).unwrap().as_slice(), raw);
        assert_eq!(q.integer(4), i64::from(complete));
    }
    assert!(!q.row().unwrap());
}

#[test]
fn cached_complete_multipart_becomes_readable_without_touching_original_or_known_root() {
    let dir = Fixture::new();
    let file = dir.0.join("owned.sqlite");
    let existing = Some((PLAIN.len() - PLAIN_TEXT.len() + 1) as i64);
    let rows = [(RICH, true, None), (PLAIN, true, existing), (RICH, false, None),
                (INVALID, true, None), (EMPTY, true, None)];
    let mailbox = seed(&file, &rows);
    let reader = Store::open(&file).unwrap();
    assert!(reader.read_scene(1, 1).is_err());
    assert_eq!(reader.read_scene(1, 2).unwrap().text, PLAIN_TEXT);
    let report = repair_cached(&file, &mailbox).unwrap();
    assert_eq!((report.scanned, report.repaired, report.more), (4, 1, true));
    let last = repair_cached(&file, &mailbox).unwrap();
    assert_eq!((last.scanned, last.repaired, last.more), (1, 0, false));
    let document = reader.read_scene(1, 1).unwrap();
    assert_eq!(document.text, "Recovered HTML & styling.");
    assert!(document.runs().any(|(s, style)| s.contains("HTML")
        && style.contains(mail_reader_document::InlineStyle::BOLD)));
    assert_eq!(reader.read_scene(1, 2).unwrap().text, PLAIN_TEXT);
    for id in [3,4,5] { assert!(reader.read_scene(1, id).is_err()); }
    let db = Db::open(&file).unwrap();
    assert_original(&db, &rows);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM mail_authors").unwrap(), 0);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM imap_repaired_bodies WHERE id=1").unwrap(), 1);
    let idle = repair_cached(&file, &mailbox).unwrap();
    assert_eq!((idle.scanned, idle.repaired, idle.more), (0, 0, false));

    db.exec(c"DELETE FROM imap_messages WHERE id=1").unwrap();
    assert!(reader.read_scene(1, 1).is_err());
    assert_eq!(scalar(&db, c"SELECT count(*) FROM message_parts WHERE id=1").unwrap(), 0);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM imap_repaired_bodies").unwrap(), 0);
    assert_eq!(reader.read_scene(1, 2).unwrap().text, PLAIN_TEXT);
}

#[test]
fn outstanding_repair_spans_four_row_budget_then_stops() {
    let dir = Fixture::new();
    let file = dir.0.join("batch.sqlite");
    let rows = [(RICH, true, None); 10];
    let mailbox = seed(&file, &rows);
    let first = repair_cached(&file, &mailbox).unwrap();
    assert_eq!((first.scanned, first.repaired, first.more), (4, 4, true));
    let db = Db::open_readonly(&file).unwrap();
    assert_eq!(scalar(&db, c"SELECT count(*) FROM message_parts").unwrap(), 4);
    let second = repair_cached(&file, &mailbox).unwrap();
    assert_eq!((second.scanned, second.repaired, second.more), (4, 4, true));
    let third = repair_cached(&file, &mailbox).unwrap();
    assert_eq!((third.scanned, third.repaired, third.more), (2, 2, false));
    assert_eq!(scalar(&db, c"SELECT count(*) FROM message_parts").unwrap(), 10);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM imap_body_repair").unwrap(), 0);
    let done = repair_cached(&file, &mailbox).unwrap();
    assert_eq!((done.scanned, done.repaired, done.more), (0, 0, false));
    assert_original(&db, &rows);
}
