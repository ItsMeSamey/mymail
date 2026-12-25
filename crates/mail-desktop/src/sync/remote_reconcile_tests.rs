// Exercise the admitted worker and desktop reader across explicit activations.
// The peer uses a loopback socket (not TLS; peer trust has its own tests).
use super::*;
use std::{
    fmt::Write as _,
    io::{BufRead, BufReader, Write},
    net::{Shutdown, TcpListener, TcpStream},
    ops::RangeInclusive,
    thread,
    time::Duration,
};

type Step = (String, String);

fn examine(tag: &str, epoch: u32, exists: u32, next: u32) -> Step {
    (
        format!("{tag} EXAMINE \"INBOX\""),
        format!("* {exists} EXISTS\r\n* OK [UIDVALIDITY {epoch}] stable\r\n* OK [UIDNEXT {next}] next\r\n{tag} OK [READ-ONLY] done\r\n"),
    )
}

fn bodies(range: RangeInclusive<u32>, rows: RangeInclusive<u32>, end: &str) -> Step {
    let mut reply = String::new();
    for uid in rows {
        let body = format!("Subject: Item {uid}\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<p>Stored <b>body {uid}</b>.</p>");
        write!(
            reply,
            "* {uid} FETCH (UID {uid} FLAGS () BODY[]<0> {{{}}}\r\n{body})\r\n",
            body.len()
        )
        .unwrap();
    }
    reply += end;
    (
        format!(
            "M2 UID FETCH {}:{} (UID FLAGS INTERNALDATE BODY.PEEK[]<0.1048577>)",
            range.start(),
            range.end()
        ),
        reply,
    )
}

fn flags(range: RangeInclusive<u32>, reply: &str) -> Step {
    let set = range.map(|n| n.to_string()).collect::<Vec<_>>().join(",");
    (format!("R2 UID FETCH {set} (UID FLAGS)"), reply.into())
}

struct Peer {
    listener: TcpListener,
    mailbox: imap_mirror::Mailbox,
}
impl Peer {
    fn register(profile: &Path) -> Self {
        let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        configure_imap(
            profile,
            "127.0.0.1",
            listener.local_addr().unwrap().port(),
            "fixture",
            "INBOX",
        )
        .unwrap();
        let mailbox = imap_mirror::registered(profile).unwrap().unwrap();
        Self { listener, mailbox }
    }

    fn pass(&self, profile: &Path, steps: Vec<Step>) -> Result<Outcome, String> {
        let client = TcpStream::connect(self.listener.local_addr().unwrap()).unwrap();
        let (server, _) = self.listener.accept().unwrap();
        for stream in [&server, &client] {
            let timeout = Some(Duration::from_secs(5));
            stream.set_read_timeout(timeout).unwrap();
            stream.set_write_timeout(timeout).unwrap();
        }
        let peer = thread::spawn(move || {
            let mut stream = BufReader::new(server);
            stream
                .get_mut()
                .write_all(b"* PREAUTH fixture\r\n")
                .unwrap();
            let mut command = String::new();
            for (expected, reply) in steps {
                command.clear();
                stream.read_line(&mut command).unwrap();
                assert_eq!(command, expected + "\r\n");
                stream.get_mut().write_all(reply.as_bytes()).unwrap();
            }
            stream.get_mut().shutdown(Shutdown::Write).unwrap();
            command.clear();
            assert_eq!(
                stream.read_line(&mut command).unwrap(),
                0,
                "extra command: {command}"
            );
        });
        let outcome = run_imap_pass(profile, &self.mailbox, client, None);
        peer.join().unwrap();
        outcome
    }
}

fn meta(profile: &Path, id: i64) -> Option<(i64, i64)> {
    let db = sqlite::Db::open_readonly(profile).unwrap();
    let q = db
        .prepare(c"SELECT read,flagged FROM messages WHERE id=?")
        .unwrap();
    q.bind_int(1, id).unwrap();
    q.row().unwrap().then(|| (q.integer(0), q.integer(1)))
}

#[test]
fn loopback_reconciles_only_completed_requested_slice_without_refetching_bodies() {
    let f = integration_tests::Fixture::new();
    let profile = f.0.join("owned.sqlite");
    let peer = Peer::register(&profile);
    let done = "M2 OK complete\r\n";
    let selection = |tag, exists| examine(tag, 17, exists, 35);

    assert_eq!(
        peer.pass(
            &profile,
            vec![
                selection("M1", 34),
                bodies(1..=32, 1..=32, done),
                selection("M1", 34),
                bodies(33..=34, 33..=34, done),
            ]
        )
        .unwrap(),
        Outcome::Synced {
            added: 34,
            updated: 0,
            removed: 0
        }
    );
    let ui = crate::store::Store::open(&profile).unwrap();
    let folder = ui.folders().unwrap()[0].0;
    let listed = ui.messages(folder).unwrap();
    assert_eq!(listed.len(), 34);
    let item = |uid| {
        listed
            .iter()
            .find(|(_, subject)| *subject == format!("Item {uid}"))
            .unwrap()
            .0
    };
    let (kept, gone, tail) = (item(1), item(2), item(34));
    let check_body =
        || {
            let doc = ui.read_scene(folder, kept).unwrap();
            assert_eq!(doc.text, "Stored body 1.");
            assert!(doc.runs().any(|(s, style)| s == "body 1"
                && style.contains(mail_reader_document::InlineStyle::BOLD)));
        };
    check_body();
    let first = "* 1 FETCH (UID 1 FLAGS (\\Seen \\Flagged))\r\n";
    // A fully parsed flag row before EOF guarantees neither an update nor an expunge.
    assert!(peer
        .pass(&profile, vec![selection("R1", 33), flags(1..=32, first)])
        .is_err());
    assert_eq!(meta(&profile, kept), Some((0, 0)));
    assert_eq!(ui.messages(folder).unwrap(), listed);

    let mut complete = first.to_owned();
    for uid in 3..=32 {
        write!(complete, "* {} FETCH (UID {uid} FLAGS ())\r\n", uid - 1).unwrap();
    }
    complete += "R2 OK complete\r\n";
    assert_eq!(
        peer.pass(
            &profile,
            vec![
                selection("R1", 33),
                flags(1..=32, &complete),
                selection("M1", 33)
            ]
        )
        .unwrap(),
        Outcome::MoreAvailable {
            added: 0,
            updated: 1,
            removed: 1
        }
    );
    assert_eq!(meta(&profile, kept), Some((1, 1)));
    assert_eq!(meta(&profile, gone), None);
    assert!(ui.read_scene(folder, gone).is_err());
    assert_eq!(
        meta(&profile, tail),
        Some((0, 0)),
        "outside requested slice"
    );
    check_body();

    let rest = "* 32 FETCH (UID 33 FLAGS ())\r\n* 33 FETCH (UID 34 FLAGS (\\Flagged))\r\nR2 OK complete\r\n";
    assert_eq!(
        peer.pass(
            &profile,
            vec![
                selection("R1", 33),
                flags(33..=34, rest),
                selection("M1", 33)
            ]
        )
        .unwrap(),
        Outcome::Synced {
            added: 0,
            updated: 1,
            removed: 0
        }
    );
    assert_eq!(meta(&profile, tail), Some((0, 1)));
    assert_eq!(ui.messages(folder).unwrap().len(), 33);
}

#[test]
fn loopback_interrupted_epoch_replacement_keeps_previous_reader() {
    let f = integration_tests::Fixture::new();
    let profile = f.0.join("replacement.sqlite");
    let peer = Peer::register(&profile);
    peer.pass(
        &profile,
        vec![
            examine("M1", 7, 1, 2),
            bodies(1..=1, 1..=1, "M2 OK done\r\n"),
        ],
    )
    .unwrap();
    let ui = crate::store::Store::open(&profile).unwrap();
    let folder = ui.folders().unwrap()[0].0;
    let before = ui.messages(folder).unwrap();
    let id = before[0].0;
    // R1 observes a different epoch; an R2 against these reused UIDs would be wrong.
    let mut replacement = bodies(1..=32, 1..=1, "M2 OK done\r\n");
    // Keep the literal size unchanged while making accidental publication visible.
    replacement.1 = replacement.1.replace("Stored", "Staged");
    assert!(peer
        .pass(
            &profile,
            vec![
                examine("R1", 8, 2, 34),
                examine("M1", 8, 2, 34),
                replacement,
                examine("M1", 8, 2, 34),
                (
                    "M2 UID FETCH 33:33 (UID FLAGS INTERNALDATE BODY.PEEK[]<0.1048577>)".into(),
                    String::new()
                ),
            ]
        )
        .is_err());
    assert_eq!(ui.messages(folder).unwrap(), before);
    assert_eq!(ui.read_scene(folder, id).unwrap().text, "Stored body 1.");
}

#[test]
fn admitted_worker_issues_no_mailbox_commands_against_foreign_profile() {
    let f = integration_tests::Fixture::new();
    let peer = Peer::register(&f.0.join("owned.sqlite"));
    let profile = f.0.join("foreign.sqlite");
    assert!(sqlite::Db::publish_new(&profile, |db| db
        .exec(c"CREATE TABLE unrelated(value TEXT)"))
    .unwrap());
    let original = fs::read(&profile).unwrap();
    assert!(peer.pass(&profile, vec![]).is_err());
    assert_eq!(fs::read(&profile).unwrap(), original);
}

#[test]
fn clearing_deleted_flag_restores_the_same_reader_without_a_body_fetch() {
    let f = integration_tests::Fixture::new();
    let profile = f.0.join("deleted-flag.sqlite");
    let peer = Peer::register(&profile);
    let selection = |tag| examine(tag, 19, 1, 2);
    peer.pass(
        &profile,
        vec![selection("M1"), bodies(1..=1, 1..=1, "M2 OK done\r\n")],
    )
    .unwrap();
    let ui = crate::store::Store::open(&profile).unwrap();
    let folder = ui.folders().unwrap()[0].0;
    let visible = ui.messages(folder).unwrap();
    let id = visible[0].0;
    for state in ["\\Deleted", ""] {
        let row = format!("* 1 FETCH (UID 1 FLAGS ({state}))\r\nR2 OK done\r\n");
        assert_eq!(
            peer.pass(
                &profile,
                vec![selection("R1"), flags(1..=1, &row), selection("M1")]
            )
            .unwrap(),
            Outcome::Synced {
                added: 0,
                updated: 1,
                removed: 0
            }
        );
        if !state.is_empty() {
            assert!(ui.messages(folder).unwrap().is_empty());
            assert_eq!(
                meta(&profile, id),
                Some((0, 0)),
                "flagged deleted, not expunged"
            );
        }
    }
    assert_eq!(ui.messages(folder).unwrap(), visible);
    assert_eq!(ui.read_scene(folder, id).unwrap().text, "Stored body 1.");
}
