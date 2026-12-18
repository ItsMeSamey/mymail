use super::{register, registered, sync_authenticated_buffered, Mailbox, PageReport};
use crate::store::Store;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::{
    fs,
    io::{self, BufReader, Cursor, Read, Write},
    path::{Path, PathBuf},
};

fn sync_authenticated(profile: &Path, mailbox: &Mailbox, stream: impl Read + Write) -> Result<PageReport, String> {
    sync_authenticated_buffered(profile, mailbox, &mut BufReader::new(stream))
}

fn inbox() -> Mailbox {
    Mailbox {
        host: "mail.example.invalid".into(),
        port: 993,
        account: "person@example.invalid".into(),
        mailbox: "INBOX".into(),
    }
}

struct Fixture(PathBuf);
impl Fixture {
    fn new() -> Self {
        static NEXT: AtomicUsize = AtomicUsize::new(0);
        loop {
            let dir = std::env::temp_dir().join(format!(
                "email-imap-mirror-{}-{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            match fs::create_dir(&dir) {
                Ok(()) => return Self(dir),
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
                Err(e) => panic!("create test directory: {e}"),
            }
        }
    }
    fn profile(&self) -> PathBuf {
        self.0.join("mail.sqlite")
    }
}
impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

struct Exchange {
    responses: Cursor<Vec<u8>>,
    commands: Vec<u8>,
}
impl Exchange {
    fn new(epoch: u32, next: u32, rows: &[(u32, &str, &str)], trailer: &str) -> Self {
        let mut wire=format!("* OK [UIDVALIDITY {epoch}] epoch\r\n* OK [UIDNEXT {next}] next\r\nM1 OK [READ-ONLY] done\r\n").into_bytes();
        for (i, (uid, subject, body)) in rows.iter().enumerate() {
            let msg = format!(
                "Subject: {subject}\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n{body}"
            );
            write!(
                wire,
                "* {} FETCH (UID {uid} FLAGS () BODY[]<0> {{{}}}\r\n{msg})\r\n",
                i + 1,
                msg.len()
            )
            .unwrap();
        }
        wire.extend_from_slice(trailer.as_bytes());
        Self {
            responses: Cursor::new(wire),
            commands: Vec::new(),
        }
    }
    fn assert_commands(&self, range: Option<(u32, u32)>) {
        let mut expected = "M1 EXAMINE \"INBOX\"\r\n".to_owned();
        if let Some((begin, end)) = range {
            expected += &format!(
                "M2 UID FETCH {begin}:{end} (UID FLAGS INTERNALDATE BODY.PEEK[]<0.1048577>)\r\n"
            );
        }
        assert_eq!(self.commands, expected.as_bytes());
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
fn visible(profile: &Path) -> Vec<(i64, String, String)> {
    let store = Store::open(profile).unwrap();
    let folder = store
        .folders()
        .unwrap()
        .into_iter()
        .find(|(_, s)| s.eq_ignore_ascii_case("INBOX"))
        .unwrap()
        .0;
    let mut rows: Vec<_> = store
        .messages(folder)
        .unwrap()
        .into_iter()
        .map(|(id, s)| (id, s, store.read_scene(folder, id).unwrap().text))
        .collect();
    rows.sort_unstable_by(|a, b| a.1.cmp(&b.1));
    rows
}
const DONE: &str = "M2 OK fetched\r\n";

#[test]
fn persists_reader_bodies_and_sparse_checkpoint_across_reopens() {
    let f = Fixture::new();
    let db = f.profile();
    let mailbox = inbox();
    assert!(registered(&db).unwrap().is_none());
    register(&db, &mailbox).unwrap();
    assert_eq!(registered(&db).unwrap().as_ref(), Some(&mailbox));
    let mut first = Exchange::new(81, 6, &[(4, "A", "Actual UTF-8 body — one.")], DONE);
    sync_authenticated(&db, &mailbox, &mut first).unwrap();
    first.assert_commands(Some((1, 5)));
    let previous = visible(&db);
    assert_eq!(previous.len(), 1);
    assert_eq!(previous[0].1, "A");
    assert_eq!(previous[0].2, "Actual UTF-8 body — one.");
    let mut next = Exchange::new(81, 10, &[(9, "B", "Second body.")], DONE);
    sync_authenticated(&db, &mailbox, &mut next).unwrap();
    next.assert_commands(Some((6, 9)));
    let updated = visible(&db);
    assert_eq!(updated.len(), 2);
    assert_eq!(updated[0], previous[0]);
    assert_eq!(updated[1].2, "Second body.");
    let mut current = Exchange::new(81, 10, &[], "");
    sync_authenticated(&db, &mailbox, &mut current).unwrap();
    current.assert_commands(None);
    assert_eq!(visible(&db), updated);
}

#[test]
fn disconnect_mid_fetch_keeps_previous_reader_and_retries_same_range() {
    let f = Fixture::new();
    let db = f.profile();
    let mailbox = inbox();
    register(&db, &mailbox).unwrap();
    let mut first = Exchange::new(25, 2, &[(1, "Before", "Retained.")], DONE);
    sync_authenticated(&db, &mailbox, &mut first).unwrap();
    let retained = visible(&db);
    let mut broken = Exchange::new(
        25,
        5,
        &[(2, "Incomplete batch", "Do not publish.")],
        "* 3 FETCH (UID 4 FLAGS () BODY[]<0> {128}\r\ntruncated",
    );
    assert!(sync_authenticated(&db, &mailbox, &mut broken).is_err());
    broken.assert_commands(Some((2, 4)));
    assert_eq!(visible(&db), retained);
    let mut retry = Exchange::new(25, 5, &[(4, "After", "Recovered.")], DONE);
    sync_authenticated(&db, &mailbox, &mut retry).unwrap();
    retry.assert_commands(Some((2, 4)));
    let rows = visible(&db);
    assert_eq!(rows.len(), 2);
    assert_eq!(rows[0].2, "Recovered.");
    assert_eq!(rows[1], retained[0]);
}

#[test]
fn epoch_replacement_publishes_complete_generation_without_reusing_reader_ids() {
    let f = Fixture::new();
    let db = f.profile();
    let mailbox = inbox();
    register(&db, &mailbox).unwrap();
    let mut first = Exchange::new(7, 2, &[(1, "Old", "Previous epoch.")], DONE);
    sync_authenticated(&db, &mailbox, &mut first).unwrap();
    let old = visible(&db);
    let mut changed = Exchange::new(8, 36, &[(1, "A", "Reused UID; different mail.")], DONE);
    let staged = sync_authenticated(&db, &mailbox, &mut changed).unwrap();
    assert_eq!(
        (staged.added, staged.removed, staged.caught_up),
        (0, 0, false)
    );
    changed.assert_commands(Some((1, 32)));
    assert_eq!(visible(&db), old);
    let mut unavailable = Exchange::new(8, 36, &[], "M2 NO unavailable\r\n");
    assert!(sync_authenticated(&db, &mailbox, &mut unavailable).is_err());
    unavailable.assert_commands(Some((33, 35)));
    assert_eq!(visible(&db), old);
    let mut complete = Exchange::new(8, 36, &[(35, "B", "New tail.")], DONE);
    let published = sync_authenticated(&db, &mailbox, &mut complete).unwrap();
    assert_eq!(
        (published.added, published.removed, published.caught_up),
        (2, 1, true)
    );
    complete.assert_commands(Some((33, 35)));
    let new = visible(&db);
    assert_eq!(new.len(), 2);
    assert_eq!(new[0].2, "Reused UID; different mail.");
    assert_eq!(new[1].2, "New tail.");
    assert!(new.iter().all(|row| row.0 != old[0].0));
    assert!(Store::open(&db).unwrap().read_scene(1, old[0].0).is_err());
}

#[test]
fn foreign_profile_and_wrong_source_are_not_modified_or_contacted() {
    let f = Fixture::new();
    let db = f.profile();
    fs::write(&db, b"foreign bytes").unwrap();
    assert!(register(&db, &inbox()).is_err());
    assert_eq!(fs::read(&db).unwrap(), b"foreign bytes");
    let profile = f.0.join("actual.sqlite");
    register(&profile, &inbox()).unwrap();
    let mut first = Exchange::new(10, 2, &[(1, "Real source", "Keep body.")], DONE);
    sync_authenticated(&profile, &inbox(), &mut first).unwrap();
    let old = visible(&profile);
    for other in [
        Mailbox {
            host: "other.example.invalid".into(),
            ..inbox()
        },
        Mailbox {
            port: 1993,
            ..inbox()
        },
        Mailbox {
            account: "other@example.invalid".into(),
            ..inbox()
        },
        Mailbox {
            mailbox: "Archive".into(),
            ..inbox()
        },
    ] {
        let mut unopened = Exchange::new(99, 1, &[], "");
        assert!(sync_authenticated(&profile, &other, &mut unopened).is_err());
        assert!(unopened.commands.is_empty());
        assert_eq!(visible(&profile), old);
    }
}

#[test]
fn sqlite_rejects_late_row_without_publishing_earlier_row_or_checkpoint() {
    let f = Fixture::new();
    let db = f.profile();
    let mailbox = inbox();
    register(&db, &mailbox).unwrap();
    let mut first = Exchange::new(9, 2, &[(1, "Baseline", "Keep this.")], DONE);
    sync_authenticated(&db, &mailbox, &mut first).unwrap();
    let baseline = visible(&db);
    let sql = crate::sync::sqlite::Db::open(&db).unwrap();
    sql.exec(c"CREATE TRIGGER test_write_failure AFTER INSERT ON imap_messages WHEN NEW.subject='Reject' BEGIN SELECT RAISE(ABORT,'synthetic write failure'); END").unwrap();
    let rows = &[
        (2, "Intermediate", "Atomic."),
        (3, "Reject", "Synthetic failure."),
    ];
    let mut interrupted = Exchange::new(9, 4, rows, DONE);
    assert!(sync_authenticated(&db, &mailbox, &mut interrupted).is_err());
    assert_eq!(visible(&db), baseline);
    sql.exec(c"DROP TRIGGER test_write_failure").unwrap();
    let mut retry = Exchange::new(9, 4, rows, DONE);
    sync_authenticated(&db, &mailbox, &mut retry).unwrap();
    retry.assert_commands(Some((2, 3)));
    assert_eq!(visible(&db).len(), 3);
}

#[test]
fn stale_inflight_page_cannot_regress_a_winning_worker_checkpoint() {
    struct Interleaved<F> {
        transcript: Exchange,
        on_first_read: Option<F>,
    }
    impl<F: FnOnce()> Read for Interleaved<F> {
        fn read(&mut self, bytes: &mut [u8]) -> io::Result<usize> {
            if let Some(run) = self.on_first_read.take() {
                run();
            }
            self.transcript.read(bytes)
        }
    }
    impl<F> Write for Interleaved<F> {
        fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
            self.transcript.write(bytes)
        }
        fn flush(&mut self) -> io::Result<()> {
            self.transcript.flush()
        }
    }

    let f = Fixture::new();
    let db = f.profile();
    let mailbox = inbox();
    register(&db, &mailbox).unwrap();
    let mut seed = Exchange::new(12, 2, &[(1, "Baseline", "Already saved.")], DONE);
    sync_authenticated(&db, &mailbox, &mut seed).unwrap();
    let baseline = visible(&db);
    let mut late = Interleaved {
        transcript: Exchange::new(12, 7, &[(6, "Common", "Same UID.")], DONE),
        on_first_read: Some(|| {
            let mut winner = Exchange::new(
                12,
                9,
                &[(6, "Common", "Same UID."), (8, "Winner", "Newer snapshot.")],
                DONE,
            );
            sync_authenticated(&db, &mailbox, &mut winner).unwrap();
            winner.assert_commands(Some((2, 8)));
        }),
    };
    let error = sync_authenticated(&db, &mailbox, &mut late)
        .err()
        .expect("stale fetch must be rejected");
    assert!(
        error.contains("changed during the fetch"),
        "unexpected error: {error}"
    );
    late.transcript.assert_commands(Some((2, 6)));
    let retained = visible(&db);
    assert_eq!(retained.len(), 3);
    assert_eq!(retained[0], baseline[0]);
    assert_eq!(retained[2].1, "Winner");
    assert_eq!(retained[2].2, "Newer snapshot.");

    let mut retry = Exchange::new(12, 10, &[], DONE);
    sync_authenticated(&db, &mailbox, &mut retry).unwrap();
    retry.assert_commands(Some((9, 9)));
    assert_eq!(visible(&db), retained);
}

#[test]
fn oversize_keeps_headers_without_presenting_truncated_text_as_complete_mail() {
    let f = Fixture::new();
    let profile = f.profile();
    let mailbox = inbox();
    register(&profile, &mailbox).unwrap();
    let header = b"Subject: Large test\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n";
    let mut wire = Exchange::new(123, 3, &[], "");
    let bytes = wire.responses.get_mut();
    let partial = 1_048_577;
    write!(
        bytes,
        "* 1 FETCH (UID 1 FLAGS () BODY[]<0> {{{partial}}}\r\n"
    )
    .unwrap();
    bytes.extend_from_slice(header);
    bytes.resize(bytes.len() + partial - header.len(), b'x');
    let small = b"Subject: Next\r\n\r\nReadable";
    write!(
        bytes,
        ")\r\n* 2 FETCH (UID 2 FLAGS () BODY[]<0> {{{}}}\r\n",
        small.len()
    )
    .unwrap();
    bytes.extend_from_slice(small);
    bytes.extend_from_slice(b")\r\nM2 OK completed\r\n");
    let report = sync_authenticated(&profile, &mailbox, &mut wire).unwrap();
    assert_eq!(
        (report.added, super::read(&super::Db::open_readonly(&profile).unwrap()).unwrap().1.through, report.caught_up),
        (2, 2, true)
    );
    let store = Store::open(&profile).unwrap();
    let folder = store.folders().unwrap()[0].0;
    let list = store.messages(folder).unwrap();
    assert_eq!(list.len(), 2);
    let id = list.iter().find(|(_, s)| s == "Large test").unwrap().0;
    assert!(store.read_scene(folder, id).is_err());
    assert_eq!(
        store
            .read_scene(folder, list.iter().find(|(_, s)| s == "Next").unwrap().0)
            .unwrap()
            .text,
        "Readable"
    );
    let db = crate::sync::sqlite::Db::open_readonly(&profile).unwrap();
    let q = db
        .prepare(c"SELECT raw,complete FROM imap_messages WHERE uid=1")
        .unwrap();
    assert!(q.row().unwrap());
    assert_eq!(q.bytes(0).unwrap(), header);
    assert_eq!(q.integer(1), 0);
}

#[test]
fn html_from_imap_opens_as_styled_native_scene_not_markup() {
    let f = Fixture::new();
    let profile = f.profile();
    let mailbox = inbox();
    register(&profile, &mailbox).unwrap();
    let raw=b"From: reader@example.invalid\r\nSubject: Styled mail\r\nContent-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n<p>Dear <b>caf=C3=A9</b> &amp; friends</p>";
    let mut wire = Exchange::new(223, 2, &[], "");
    let bytes = wire.responses.get_mut();
    write!(
        bytes,
        "* 1 FETCH (UID 1 FLAGS (\\Seen \\Flagged) BODY[]<0> {{{}}}\r\n",
        raw.len()
    )
    .unwrap();
    bytes.extend_from_slice(raw);
    bytes.extend_from_slice(b")\r\nM2 OK done\r\n");
    sync_authenticated(&profile, &mailbox, &mut wire).unwrap();
    let store = Store::open(&profile).unwrap();
    let folder = store.folders().unwrap()[0].0;
    let rows = store.messages(folder).unwrap();
    assert_eq!(rows[0].1, "Styled mail");
    let db = crate::sync::sqlite::Db::open_readonly(&profile).unwrap();
    let meta = db
        .prepare(c"SELECT sender_list,read,flagged,date IS NULL FROM messages WHERE id=?")
        .unwrap();
    meta.bind_int(1, rows[0].0).unwrap();
    assert!(meta.row().unwrap());
    assert_eq!(meta.bytes(0).unwrap(), b"reader@example.invalid");
    assert_eq!(
        (meta.integer(1), meta.integer(2), meta.integer(3)),
        (1, 1, 1)
    );
    let doc = store.read_scene(folder, rows[0].0).unwrap();
    assert_eq!(doc.text, "Dear café & friends");
    assert!(doc
        .runs()
        .any(|(s, style)| s == "café" && style.contains(mail_reader_document::InlineStyle::BOLD)));
}

#[test]
fn caught_up_does_not_compete_with_a_reserved_writer() {
    let f = Fixture::new();
    let profile = f.profile();
    let mailbox = inbox();
    register(&profile, &mailbox).unwrap();
    let mut first = Exchange::new(130, 3, &[(2, "Stored", "Offline.")], DONE);
    sync_authenticated(&profile, &mailbox, &mut first).unwrap();
    let competing = crate::sync::sqlite::Db::open(&profile).unwrap();
    competing.exec(c"BEGIN IMMEDIATE").unwrap();
    let mut idle = Exchange::new(130, 3, &[], "");
    let report = sync_authenticated(&profile, &mailbox, &mut idle).unwrap();
    idle.assert_commands(None);
    assert_eq!(
        (
            report.added,
            report.removed,
            super::read(&competing).unwrap().1.through,
            report.caught_up
        ),
        (0, 0, 2, true)
    );
    competing.exec(c"ROLLBACK").unwrap();
}
