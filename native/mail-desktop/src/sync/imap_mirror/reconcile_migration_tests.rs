use super::super::{scalar, Db, Mailbox, SCHEMA};
use super::reconcile_buffered;
use crate::{store::Store, sync::integration_tests::Fixture};
use std::{
    io::{self, BufReader, Read, Write},
    path::Path,
};

const ORIGINAL: &[u8] = b"Subject: Old mirror\r\n\r\nKeep these bytes.";
const BODY: &str = "Keep these bytes.";

fn seed_v1(profile: &Path) -> Mailbox {
    assert!(Db::publish_new(profile, |db| {
        db.exec(SCHEMA)?;
        db.exec(
            c"INSERT INTO remote(id,host,port,account,mailbox,active,epoch,through_uid)
                 VALUES(1,'example.invalid',993,'synthetic','INBOX',7,7,9)",
        )?;
        let q = db.prepare(
            c"INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,text_start)
                          VALUES(41,7,9,0,'Old mirror',?,1,0,?)",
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
    for (epoch, flags, done, should_succeed, version, overrides) in [
        (7, "\\Seen", "NO failed", false, 1, 0),
        (8, "", "", true, 1, 0),
        (7, "\\Seen", "OK done", true, 2, 1),
        (7, "", "OK done", true, 2, 0),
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
