use super::super::{scalar, Db, Mailbox, SCHEMA};
use super::reconcile_buffered;
use crate::{store::Store, sync::integration_tests::Fixture};
use std::{
    io::{self, BufReader, Read, Write},
    path::Path,
};

const ORIGINAL: &[u8] = b"From: Real Author <author@example.invalid>\r\nSubject: Old mirror\r\n\r\nKeep these bytes.";
const BODY: &str = "Keep these bytes.";

fn seed_v1(profile: &Path) -> Mailbox {
    assert!(Db::publish_new(profile, |db| {
        db.exec(SCHEMA)?;
        db.exec(
            c"INSERT INTO remote(id,host,port,account,mailbox,active,epoch,through_uid)
                 VALUES(1,'example.invalid',993,'synthetic','INBOX',7,7,9)",
        )?;
        let q = db.prepare(
            c"INSERT INTO imap_messages(id,epoch,uid,flags,subject,sender,raw,complete,html,text_start)
                          VALUES(41,7,9,0,'Old mirror','Decoy Old <previous@example.invalid>',?,1,0,?)",
        )?;
        q.bind_blob(1, ORIGINAL)?;
        q.bind_int(2, (ORIGINAL.len() - BODY.len() + 1) as i64)?;
        q.row()?;
        db.exec(
            c"CREATE TRIGGER immutable_payload BEFORE UPDATE ON imap_messages
                   BEGIN SELECT RAISE(ABORT,'flag-only sync modified payload'); END; COMMIT",
        )
    })
    .unwrap());
    Mailbox {
        host: "example.invalid".into(),
        port: 993,
        account: "synthetic".into(),
        mailbox: "INBOX".into(),
    }
}

struct Reply<'a> {
    input: &'a [u8],
    commands: Vec<u8>,
}
impl Read for Reply<'_> {
    fn read(&mut self, bytes: &mut [u8]) -> io::Result<usize> {
        self.input.read(bytes)
    }
}
impl Write for Reply<'_> {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        self.commands.write(bytes)
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

fn verify_reader(profile: &Path) {
    let db = Db::open_readonly(profile).unwrap();
    let q = db
        .prepare(c"SELECT raw,flags FROM imap_messages WHERE id=41 AND uid=9 AND epoch=7")
        .unwrap();
    assert!(q.row().unwrap());
    assert_eq!(q.bytes(0).unwrap(), ORIGINAL);
    assert_eq!(q.integer(1), 0);
    assert_eq!(
        Store::open(profile)
            .unwrap()
            .read_scene(1, 41)
            .unwrap()
            .text,
        BODY
    );
}

#[test]
fn matched_snapshot_upgrades_v1_without_rewriting_payload_or_changing_reader_identity() {
    let tmp = Fixture::new();
    let profile = tmp.0.join("old.sqlite");
    let mailbox = seed_v1(&profile);
    let folders = Store::open(&profile).unwrap().folder_list().unwrap().0;
    assert_eq!(folders[0].display_name(&crate::catalog::FolderNames::from_ids(&["fr"])), "Boîte de réception");
    for (epoch, flags, done, should_succeed, version, overrides) in [
        (7, "\\Seen", "NO failed", false, 1, 0),
        (8, "", "", true, 1, 0),
        (7, "\\Seen", "OK done", true, 4, 1),
        (7, "", "OK done", true, 4, 0),
    ] {
        let header=format!("* 1 EXISTS\r\n* OK [UIDVALIDITY {epoch}] epoch\r\n* OK [UIDNEXT 11] next\r\nR1 OK [READ-ONLY] done\r\n");
        let wire = if done.is_empty() {
            header
        } else {
            format!("{header}* 1 FETCH (UID 9 FLAGS ({flags}))\r\nR2 {done}\r\n")
        };
        let mut reply = Reply {
            input: wire.as_bytes(),
            commands: Vec::new(),
        };
        let result = reconcile_buffered(&profile, &mailbox, &mut BufReader::new(&mut reply));
        assert_eq!(result.is_ok(), should_succeed);
        let expected = if epoch == 7 {
            "R1 EXAMINE \"INBOX\"\r\nR2 UID FETCH 9 (UID FLAGS)\r\n"
        } else {
            "R1 EXAMINE \"INBOX\"\r\n"
        };
        assert_eq!(reply.commands, expected.as_bytes());
        let db = Db::open_readonly(&profile).unwrap();
        assert_eq!(scalar(&db, c"PRAGMA user_version").unwrap(), version);
        if version == 1 {
            assert_eq!(
                scalar(
                    &db,
                    c"SELECT count(*) FROM sqlite_master WHERE name='imap_flag_overrides'"
                )
                .unwrap(),
                0
            );
        } else {
            assert_eq!(
                scalar(&db, c"SELECT count(*) FROM imap_flag_overrides").unwrap(),
                overrides
            );
            assert_eq!(
                scalar(&db, c"SELECT read FROM messages WHERE id=41").unwrap(),
                overrides
            );
        }
        verify_reader(&profile);
    }
}

#[test]
fn foreign_v1_is_not_contacted_or_migrated() {
    let tmp = Fixture::new();
    let profile = tmp.0.join("foreign.sqlite");
    let mailbox = seed_v1(&profile);
    Db::open(&profile)
        .unwrap()
        .exec(c"PRAGMA application_id=12345")
        .unwrap();
    let snapshot = std::fs::read(&profile).unwrap();
    let mut reply = Reply {
        input: &[],
        commands: Vec::new(),
    };
    assert!(reconcile_buffered(&profile, &mailbox, &mut BufReader::new(&mut reply)).is_err());
    assert!(reply.commands.is_empty());
    assert_eq!(std::fs::read(profile).unwrap(), snapshot);
}

#[test]
fn original_ingest_refuses_customized_v1_views_before_touching_the_legacy_store() {
    let tmp = Fixture::new();
    for (name, ddl) in [
        ("messages", c"DROP VIEW messages; CREATE VIEW messages AS SELECT id+40 AS id,subject FROM imap_messages"),
        ("folders", c"DROP VIEW folders; CREATE VIEW folders AS SELECT id+40 AS id,mailbox AS name FROM remote"),
    ] {
        let profile = tmp.0.join(name);
        seed_v1(&profile);
        let db = Db::open(&profile).unwrap();
        db.exec(ddl).unwrap();
        let before = std::fs::read(&profile).unwrap();
        db.exec(c"BEGIN IMMEDIATE").unwrap();
        assert!(super::super::prepare_ingest(&db).is_err());
        // Inspect the transaction itself: no v2 schema can replace a foreign
        // view and then masquerade as the canonical input to a later verifier.
        assert_eq!(scalar(&db, c"PRAGMA user_version").unwrap(), 1);
        assert_eq!(scalar(&db, c"SELECT count(*) FROM main.sqlite_master WHERE name='imap_sweep'").unwrap(), 0);
        db.exec(c"ROLLBACK").unwrap();
        assert_eq!(std::fs::read(&profile).unwrap(), before);
    }
}

#[test]
fn canonical_v1_enters_the_current_publisher_without_rewriting_historical_mail() {
    let tmp = Fixture::new();
    let profile = tmp.0.join("genuine-v1");
    seed_v1(&profile);
    let db = Db::open(&profile).unwrap();
    db.exec(c"BEGIN IMMEDIATE").unwrap();
    super::super::prepare_ingest(&db).unwrap();
    db.exec(c"COMMIT").unwrap();
    assert_eq!(scalar(&db, c"PRAGMA user_version").unwrap(), 5);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM imap_messages WHERE id=41 AND uid=9
        AND epoch=7 AND has_attachments IS NULL").unwrap(), 1);
    verify_reader(&profile);
}

#[test]
fn incompatible_overlay_rolls_back_the_entire_v1_upgrade() {
    let tmp = Fixture::new();
    let profile = tmp.0.join("incompatible.sqlite");
    let mailbox = seed_v1(&profile);
    Db::open(&profile)
        .unwrap()
        .exec(
            c"CREATE TABLE imap_flag_overrides(unrelated TEXT);
        INSERT INTO imap_flag_overrides VALUES('retain')",
        )
        .unwrap();
    let mut reply = Reply {
        input: b"* 1 EXISTS\r\n* OK [UIDVALIDITY 7] ok\r\n* OK [UIDNEXT 11] next\r\nR1 OK done\r\n* 1 FETCH (UID 9 FLAGS (\\Seen))\r\nR2 OK done\r\n",
        commands: Vec::new(),
    };
    assert!(reconcile_buffered(&profile, &mailbox, &mut BufReader::new(&mut reply)).is_err());
    let db = Db::open_readonly(&profile).unwrap();
    assert_eq!(scalar(&db, c"PRAGMA user_version").unwrap(), 1);
    assert_eq!(
        scalar(
            &db,
            c"SELECT count(*) FROM imap_flag_overrides WHERE unrelated='retain'"
        )
        .unwrap(),
        1
    );
    assert_eq!(
        scalar(
            &db,
            c"SELECT count(*) FROM sqlite_master WHERE name='imap_sweep'"
        )
        .unwrap(),
        0
    );
    verify_reader(&profile);
}


#[test]
fn owned_v2_upgrade_preserves_indexed_feed_without_guessing_structured_authors() {
    let tmp = Fixture::new();
    let profile = tmp.0.join("owned-v2.sqlite");
    seed_v1(&profile);
    {
        let db = Db::open(&profile).unwrap();
        db.exec(c"BEGIN IMMEDIATE").unwrap();
        db.exec(super::V2).unwrap();
        super::feed::initialize_view(&db).unwrap();
        db.exec(c"INSERT INTO imap_dates(id,date_ms) VALUES(41,1700000000123);
                  INSERT INTO imap_flag_overrides(id,flags) VALUES(41,32)").unwrap();
        super::feed::advance_view(&db).unwrap();
        db.exec(c"COMMIT").unwrap();
        assert_eq!(scalar(&db, c"PRAGMA user_version").unwrap(), 2);
        assert!(!super::super::owns_author_schema(&db).unwrap());
        assert_eq!(scalar(&db, c"SELECT count(*) FROM imap_feed_upgrade").unwrap(), 0);
        db.exec(c"BEGIN IMMEDIATE").unwrap();
        super::upgrade_v3(&db).unwrap();
        db.exec(c"COMMIT").unwrap();
    }
    let db = Db::open_readonly(&profile).unwrap();
    assert_eq!(scalar(&db, c"PRAGMA user_version").unwrap(), 3);
    assert!(super::super::owns_author_schema(&db).unwrap());
    assert_eq!(scalar(&db, c"SELECT count(*) FROM mail_authors").unwrap(), 0);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM remote
        WHERE id=1 AND active=7 AND epoch=7 AND through_uid=9").unwrap(), 1);
    assert_eq!(scalar(&db, c"SELECT date FROM messages WHERE id=41
        AND folder_id=1 AND flagged=1 AND subject='Old mirror'").unwrap(), 1_700_000_000_123);
    assert_eq!(scalar(&db, c"SELECT count(*) FROM imap_messages WHERE id=41 AND uid=9
        AND sender='Decoy Old <previous@example.invalid>'").unwrap(), 1);
    verify_reader(&profile);
}

#[test]
fn author_schema_verifier_rejects_foreign_or_broken_registrations_without_writes() {
    let tmp = Fixture::new();
    let profile = tmp.0.join("bad-registry.sqlite");
    seed_v1(&profile);
    let db = Db::open(&profile).unwrap();
    db.exec(c"BEGIN IMMEDIATE").unwrap();
    super::upgrade_v3(&db).unwrap();
    db.exec(c"COMMIT; PRAGMA application_id=12345").unwrap();
    let readonly = Db::open_readonly(&profile).unwrap();
    assert!(!super::super::owns_author_schema(&readonly).unwrap());
    db.exec(c"PRAGMA application_id=0x4D494D50; DELETE FROM remote").unwrap();
    assert!(super::super::owns_author_schema(&readonly).is_err());
    assert_eq!(scalar(&readonly, c"SELECT count(*) FROM remote").unwrap(), 0);
}

#[test]
fn changed_imap_id_projection_falls_back_to_passive_sender_without_losing_mail() {
    let tmp = Fixture::new();
    let profile = tmp.0.join("changed-view.sqlite");
    seed_v1(&profile);
    let db = Db::open(&profile).unwrap();
    db.exec(c"BEGIN IMMEDIATE").unwrap();
    super::upgrade_v3(&db).unwrap();
    db.exec(c"COMMIT").unwrap();
    assert!(super::feed::still_migrating(&db).unwrap());
    assert!(super::super::owns_author_schema(&db).unwrap());
    db.exec(c"DROP VIEW messages; CREATE VIEW messages AS SELECT v.message_part_id + 1 AS id,
        d.date_ms AS date,v.* FROM imap_content v LEFT JOIN imap_dates d ON d.id=v.message_part_id;
        INSERT INTO mail_authors VALUES(42,0,'other@example.invalid','Someone else')").unwrap();
    assert!(!super::super::owns_author_schema(&db).unwrap());
    let store = Store::open(&profile).unwrap();
    let page = store.message_page(1, crate::store::PageRequest::Newest).unwrap();
    assert_eq!(page.rows.len(), 1);
    assert_eq!(page.rows[0].0, 42);
    assert_eq!(page.rows[0].2.sender, "Decoy Old <previous@example.invalid>");
    assert!(page.rows[0].2.address.is_empty());
    let envelope = store.reader_envelope(1, 42).unwrap();
    assert_eq!(envelope.groups[0].len(), 1);
    assert_eq!(envelope.groups[0][0].name, page.rows[0].2.sender);
    assert!(envelope.groups[0][0].address.is_empty());
    let q = db.prepare(c"SELECT raw FROM imap_messages WHERE id=41").unwrap();
    assert!(q.row().unwrap());
    assert_eq!(q.bytes(0).unwrap(), ORIGINAL);
}
