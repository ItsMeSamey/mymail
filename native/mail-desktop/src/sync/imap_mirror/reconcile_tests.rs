use super::super::{register, Mailbox};
use super::reconcile_buffered;
use crate::sync::{
    maildir::{FLAGGED, SEEN},
    sqlite::Db,
};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::{
    fs,
    io::{self, BufReader, Cursor, Read, Write},
    path::PathBuf,
};

const EPOCH: u32 = 92;
const DONE: &str = "R2 OK flags fetched\r\n";
const EXAMINE: &str = "R1 EXAMINE \"INBOX\"\r\n";

struct Fixture {
    dir: PathBuf,
    profile: PathBuf,
    mailbox: Mailbox,
}
impl Fixture {
    fn new(uids: &[u32]) -> Self {
        static NEXT: AtomicUsize = AtomicUsize::new(0);
        let dir = loop {
            let dir = std::env::temp_dir().join(format!(
                "mail-flag-mirror-{}-{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            match fs::create_dir(&dir) {
                Ok(()) => break dir,
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
                Err(e) => panic!("create fixture directory: {e}"),
            }
        };
        let profile = dir.join("mail.sqlite");
        let mailbox = Mailbox {
            host: "example.invalid".into(),
            port: 993,
            mailbox: "INBOX".into(),
            account: "user@example.invalid".into(),
        };
        register(&profile, &mailbox).unwrap();
        let fixture = Self {
            dir,
            profile,
            mailbox,
        };
        Db::open(&fixture.profile)
            .unwrap()
            .exec(c"UPDATE remote SET active=92, epoch=92 WHERE id=1")
            .unwrap();
        fixture.append(uids);
        fixture
    }
    fn append(&self, uids: &[u32]) {
        let db = Db::open(&self.profile).unwrap();
        db.exec(c"BEGIN IMMEDIATE").unwrap();
        let insert = db.prepare(c"INSERT INTO imap_messages(epoch,uid,flags,subject,raw,complete,html,text_start) VALUES(92,?,0,?, ?,1,0,1)").unwrap();
        for &uid in uids {
            insert.bind_int(1, uid.into()).unwrap();
            insert.bind_text(2, &format!("Synthetic {uid}")).unwrap();
            insert
                .bind_blob(3, format!("Body {uid}").as_bytes())
                .unwrap();
            insert.row().unwrap();
            insert.reset().unwrap();
            super::super::dates::record_insert(&db, None).unwrap();
        }
        let advance = db
            .prepare(c"UPDATE remote SET through_uid=max(through_uid,?) WHERE id=1")
            .unwrap();
        advance
            .bind_int(1, uids.last().copied().unwrap_or_default().into())
            .unwrap();
        advance.row().unwrap();
        db.exec(c"COMMIT").unwrap();
    }
    fn rows(&self) -> Vec<(i64, u32, u8)> {
        let db = Db::open(&self.profile).unwrap();
        let query = db.prepare(c"SELECT m.id,m.uid,v.read*4+v.flagged*32 FROM imap_messages m JOIN messages v ON v.id=m.id WHERE epoch=92 ORDER BY uid").unwrap();
        let mut rows = Vec::new();
        while query.row().unwrap() {
            rows.push((
                query.integer(0),
                query.integer(1) as u32,
                query.integer(2) as u8,
            ));
        }
        rows
    }
}
impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.dir);
    }
}

struct Exchange {
    responses: Cursor<Vec<u8>>,
    commands: Vec<u8>,
}
impl Exchange {
    fn new(epoch: u32, flags: &[(u32, &str)], trailer: &str) -> Self {
        let mut wire=format!("* 512 EXISTS\r\n* OK [UIDVALIDITY {epoch}] epoch\r\n* OK [UIDNEXT 1000001] next\r\nR1 OK [READ-ONLY] done\r\n").into_bytes();
        for (n, (uid, flags)) in flags.iter().enumerate() {
            write!(wire, "* {} FETCH (UID {uid} FLAGS ({flags}))\r\n", n + 1).unwrap();
        }
        wire.extend_from_slice(trailer.as_bytes());
        Self {
            responses: Cursor::new(wire),
            commands: Vec::new(),
        }
    }
    fn check(&self, uids: &[u32]) {
        let mut want = EXAMINE.to_owned();
        if !uids.is_empty() {
            let set = uids
                .iter()
                .map(u32::to_string)
                .collect::<Vec<_>>()
                .join(",");
            want += &format!("R2 UID FETCH {set} (UID FLAGS)\r\n");
        }
        assert_eq!(self.commands, want.as_bytes());
    }
}
impl Read for Exchange {
    fn read(&mut self, b: &mut [u8]) -> io::Result<usize> {
        self.responses.read(b)
    }
}
impl Write for Exchange {
    fn write(&mut self, b: &[u8]) -> io::Result<usize> {
        self.commands.write(b)
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}
fn unchanged(uids: &[u32]) -> Vec<(u32, &'static str)> {
    uids.iter().map(|&uid| (uid, "")).collect()
}
fn sweep(f: &Fixture, expected: &[u32], replies: &[(u32, &str)]) -> (usize, usize, bool) {
    let mut io = Exchange::new(EPOCH, replies, DONE);
    let r = reconcile_buffered(&f.profile, &f.mailbox, &mut BufReader::new(&mut io)).unwrap();
    io.check(expected);
    (r.updated as usize, r.removed as usize, r.more)
}
fn overrides(f: &Fixture) -> usize {
    let db = Db::open(&f.profile).unwrap();
    let s = db
        .prepare(c"SELECT COUNT(*) FROM imap_flag_overrides")
        .unwrap();
    assert!(s.row().unwrap());
    s.integer(0) as usize
}

#[test]
fn bounded_sparse_sweep_has_fixed_ceiling_then_wraps_for_higher_uids() {
    let uids: Vec<u32> = (1..=34).map(|v| v * 13).collect();
    let f = Fixture::new(&uids);
    let baseline = f.rows();
    let mut first = unchanged(&uids[..32]);
    first[0].1 = "\\Seen \\Flagged";
    first.remove(9);
    assert_eq!(sweep(&f, &uids[..32], &first), (1, 1, true));
    let mut expected = baseline.clone();
    expected[0].2 = SEEN | FLAGGED;
    expected.remove(9);
    assert_eq!(f.rows(), expected);
    assert_eq!(overrides(&f), 1);

    // A new append during the sweep cannot push its ceiling forward.
    let appended = 900_000;
    f.append(&[appended]);
    let tail = [(uids[32], "\\Flagged"), (uids[33], "")];
    assert_eq!(sweep(&f, &uids[32..], &tail), (1, 0, false));
    expected[31].2 = FLAGGED;
    assert_eq!(f.rows()[..33], expected);
    assert_eq!(overrides(&f), 2);

    // First UID is gone entirely on the next pass; its override must go too.
    let now: Vec<_> = f.rows().iter().map(|r| r.1).collect();
    let mut wrap = unchanged(&now[1..32]);
    wrap.last_mut().unwrap().1 = "\\Flagged";
    assert_eq!(sweep(&f, &now[..32], &wrap), (0, 1, true));
    assert_eq!(overrides(&f), 1);
    let last = [(uids[33], ""), (appended, "\\Seen")];
    assert_eq!(sweep(&f, &now[32..], &last), (1, 0, false));
    let final_rows = f.rows();
    assert_eq!(final_rows.last().unwrap().1, appended);
    assert_eq!(final_rows.last().unwrap().2, SEEN);
    assert_eq!(final_rows[0].0, baseline[1].0);
}

#[test]
fn incomplete_scan_or_changed_epoch_keeps_the_saved_page_and_flags() {
    let uids: Vec<u32> = (1..=35).map(|v| v * 17).collect();
    let f = Fixture::new(&uids);
    let mut head = unchanged(&uids[..32]);
    head[4].1 = "\\Flagged";
    assert_eq!(sweep(&f, &uids[..32], &head), (1, 0, true));
    let before = f.rows();
    let tail = &uids[32..];
    for end in ["", "R2 NO temporary error\r\n"] {
        let mut failed = Exchange::new(EPOCH, &[(tail[0], "\\Seen")], end);
        assert!(
            reconcile_buffered(&f.profile, &f.mailbox, &mut BufReader::new(&mut failed)).is_err()
        );
        failed.check(tail);
        assert_eq!(f.rows(), before);
    }
    let mut reset = Exchange::new(EPOCH + 1, &[], "");
    let r = reconcile_buffered(&f.profile, &f.mailbox, &mut BufReader::new(&mut reset)).unwrap();
    assert_eq!((r.updated, r.removed, r.more), (0, 0, false));
    reset.check(&[]);
    assert_eq!(f.rows(), before);
    assert_eq!(
        sweep(&f, tail, &[(tail[0], "\\Seen"), (tail[2], "")]),
        (1, 1, false)
    );
    let after = f.rows();
    assert_eq!(after[..32], before[..32]);
    assert_eq!(after[32], (before[32].0, tail[0], SEEN));
    assert_eq!(after[33], before[34]);
}

#[test]
fn sqlite_failure_rolls_back_flags_expunges_and_progress_as_one_commit() {
    let uids = [3, 9, 21, 55];
    let f = Fixture::new(&uids);
    assert_eq!(
        sweep(&f, &uids, &[(3, "\\Seen"), (9, ""), (21, ""), (55, "")]),
        (1, 0, false)
    );
    let before = f.rows();
    let db = Db::open(&f.profile).unwrap();
    db.exec(c"CREATE TRIGGER reject_expunged_fixture BEFORE DELETE ON imap_messages WHEN OLD.uid=55 BEGIN SELECT RAISE(ABORT,'synthetic write failure'); END").unwrap();
    let replies = [(9, "\\Flagged"), (21, "")];
    let mut io = Exchange::new(EPOCH, &replies, DONE);
    assert!(reconcile_buffered(&f.profile, &f.mailbox, &mut BufReader::new(&mut io)).is_err());
    io.check(&uids);
    assert_eq!(f.rows(), before);
    assert_eq!(overrides(&f), 1);
    db.exec(c"DROP TRIGGER reject_expunged_fixture").unwrap();
    assert_eq!(sweep(&f, &uids, &replies), (1, 2, false));
    assert_eq!(f.rows(), [(before[1].0, 9, FLAGGED), before[2]]);
    assert_eq!(overrides(&f), 1);
}

#[test]
fn overlapping_noop_cannot_overtake_an_older_flags_observation() {
    struct OnRead<F> {
        wire: Exchange,
        run: Option<F>,
    }
    impl<F: FnOnce()> Read for OnRead<F> {
        fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
            if let Some(run) = self.run.take() {
                run();
            }
            self.wire.read(buf)
        }
    }
    impl<F> Write for OnRead<F> {
        fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
            self.wire.write(buf)
        }
        fn flush(&mut self) -> io::Result<()> {
            self.wire.flush()
        }
    }
    let uids = [3, 11, 71];
    let f = Fixture::new(&uids);
    let mut late = OnRead {
        wire: Exchange::new(EPOCH, &[(3, "\\Seen"), (11, ""), (71, "")], DONE),
        run: Some(|| {
            // This newer no-op would not have bumped the database revision.
            // It must not reach the wire while the older call is admitted.
            let mut inner = Exchange::new(EPOCH, &unchanged(&uids), DONE);
            assert!(
                reconcile_buffered(&f.profile, &f.mailbox, &mut BufReader::new(&mut inner))
                    .is_err()
            );
            assert!(inner.commands.is_empty());
        }),
    };
    let first = reconcile_buffered(&f.profile, &f.mailbox, &mut BufReader::new(&mut late)).unwrap();
    late.wire.check(&uids);
    assert_eq!((first.updated, first.removed), (1, 0));
    assert_eq!(sweep(&f, &uids, &unchanged(&uids)), (1, 0, false));
    assert!(f.rows().iter().all(|r| r.2 == 0));

    let before = f.rows();
    let mut stale = OnRead {
        wire: Exchange::new(EPOCH, &[(3, "\\Flagged")], DONE),
        run: Some(|| f.append(&[99])),
    };
    assert!(reconcile_buffered(&f.profile, &f.mailbox, &mut BufReader::new(&mut stale)).is_err());
    assert_eq!(f.rows()[..3], before);
    assert_eq!(f.rows()[3].1, 99);
}

#[test]
fn same_flags_on_complete_cohort_remain_read_only_under_reserved_writer() {
    let f = Fixture::new(&[4, 12]);
    assert_eq!(sweep(&f, &[4, 12], &[(4, ""), (12, "")]), (0, 0, false));
    let other = Db::open(&f.profile).unwrap();
    other.exec(c"BEGIN IMMEDIATE").unwrap();
    assert_eq!(sweep(&f, &[4, 12], &[(4, ""), (12, "")]), (0, 0, false));
    other.exec(c"ROLLBACK").unwrap();
}
