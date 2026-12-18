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
    let before = std::fs::read(&file).unwrap();
    assert_eq!(reader.read_scene(1, 1).unwrap().text, "Recovered HTML & styling.");
    assert_eq!(std::fs::read(&file).unwrap(), before, "v3 selection must not migrate the mirror");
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

#[test]
fn inbox_excerpts_follow_the_selected_complete_imap_body_and_its_epoch() {
    use crate::store::PageRequest;
    let dir = Fixture::new();
    let file = dir.0.join("excerpts.sqlite");
    const WIRE: &[u8] = b"Subject: Never an excerpt\r\nContent-Type: text/plain\r\n\r\nVisible.\r\n-- \r\nSignature";
    let offset = Some((WIRE.iter().position(|&b| b == b'V').unwrap() + 1) as i64);
    let mailbox = seed(&file, &[(WIRE, true, offset), (RICH, true, None), (WIRE, false, offset),
        (WIRE, true, Some(1))]);
    let db = Db::open(&file).unwrap();
    db.exec(c"INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,decoded)
        VALUES(5,71,51,0,'HTML',x'',1,1,cast('<p>Decoded &amp; visible</p>' as blob)),
              (6,72,51,0,'Staged',x'',1,0,cast('Not published' as blob)),
              (7,71,52,0,'Damaged',x'',1,0,x'ff00'),
              (8,71,53,0,'Large plain',x'',1,0,cast(replace(printf('%09000d',0),'0','x') as blob)),
              (9,71,54,0,'Large rich',x'',1,1,zeroblob(9000));
        WITH body(head,tail) AS (SELECT 'Content-Type: text/plain'||char(13,10,13,10),
            replace(printf('%09000d',0),'0','y'))
        INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,text_start)
            SELECT 10,71,55,0,'Plain suffix',cast(head||tail AS blob),1,0,length(head)+1 FROM body;").unwrap();
    let reader = Store::open(&file).unwrap();
    let excerpts = || reader.message_page(1, PageRequest::Newest).unwrap().rows.into_iter()
        .map(|r| (r.0, r.2.preview)).collect::<std::collections::BTreeMap<_, _>>();
    let before = excerpts();
    assert_eq!(before[&1], "Visible.");
    assert_eq!(before[&5], "Decoded & visible");
    assert_eq!(before[&8], format!("{}…", "x".repeat(511)));
    assert_eq!(before[&10], format!("{}…", "y".repeat(511)));
    for id in [2, 3, 4, 7, 9] { assert_eq!(before[&id], ""); }
    assert!(!before.contains_key(&6));

    repair_cached(&file, &mailbox).unwrap();
    let after = excerpts();
    assert_eq!(after[&2], "Recovered HTML & styling.");
    assert_eq!(before[&1], after[&1]);
    // Changing the registered overlay must remove its optional presentation;
    // rows remain navigable and a view with the same name gives no authority.
    db.exec(c"ALTER TABLE imap_repaired_bodies RENAME TO original_repair;
        CREATE VIEW imap_repaired_bodies AS SELECT * FROM original_repair").unwrap();
    let unknown = excerpts();
    assert_eq!(unknown.keys().collect::<Vec<_>>(), after.keys().collect::<Vec<_>>());
    assert!(unknown.values().all(String::is_empty));
}
