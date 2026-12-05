// One explicit OS activation admits one session and publishes at most eight
// append pages. A later activation resumes from the durable SQLite checkpoint.
use super::*;

struct Pass {
    reply: Vec<u8>,
    expect: String,
}

impl Pass {
    fn new() -> Self {
        Self {
            reply: b"* PREAUTH synthetic\r\n".to_vec(),
            expect: String::new(),
        }
    }

    fn selection(&mut self, tag: &str, count: u32, next_uid: u32) {
        self.expect
            .push_str(&format!("{tag} EXAMINE \"INBOX\"\r\n"));
        write!(
            self.reply,
            "* {count} EXISTS\r\n* OK [UIDVALIDITY 17] stable\r\n* OK [UIDNEXT {next_uid}] next\r\n{tag} OK read-only\r\n"
        )
        .unwrap();
    }

    fn reconcile(&mut self, count: u32, next_uid: u32, uids: &[u32]) {
        self.selection("R1", count, next_uid);
        let set = uids
            .iter()
            .map(u32::to_string)
            .collect::<Vec<_>>()
            .join(",");
        self.expect
            .push_str(&format!("R2 UID FETCH {set} (UID FLAGS)\r\n"));
        for (i, uid) in uids.iter().enumerate() {
            write!(self.reply, "* {} FETCH (UID {uid} FLAGS ())\r\n", i + 1).unwrap();
        }
        self.reply.extend_from_slice(b"R2 OK complete\r\n");
    }

    fn page(&mut self, count: u32, next_uid: u32, start: u32, end: u32, seq: u32, uid: u32) {
        self.selection("M1", count, next_uid);
        self.expect.push_str(&format!(
            "M2 UID FETCH {start}:{end} (UID FLAGS INTERNALDATE BODY.PEEK[]<0.1048577>)\r\n"
        ));
        let message = format!("Subject: Item {uid}\r\nContent-Type: text/plain\r\n\r\nBody {uid}.");
        write!(
            self.reply,
            "* {seq} FETCH (UID {uid} FLAGS () BODY[]<0> {{{}}}\r\n{message})\r\nM2 OK fetched\r\n",
            message.len()
        )
        .unwrap();
    }

    fn run(self, profile: &Path, mailbox: &imap_mirror::Mailbox) -> Outcome {
        let commands = Rc::new(RefCell::new(Vec::new()));
        let stream = Transcript {
            replies: Cursor::new(self.reply),
            commands: commands.clone(),
        };
        let outcome = run_imap_pass(profile, mailbox, stream, None).unwrap();
        assert_eq!(
            commands.take(),
            self.expect.as_bytes(),
            "unexpected implicit retry, skipped page, or extra request"
        );
        outcome
    }
}

#[test]
fn bounded_worker_yields_then_resumes_without_replaying_existing_messages() {
    let fixture = integration_tests::Fixture::new();
    let profile = fixture.0.join("batch.sqlite");
    configure_imap(&profile, "batch.invalid", 993, "test", "INBOX").unwrap();
    let mailbox = imap_mirror::registered(&profile).unwrap().unwrap();
    let entries = || {
        let reader = crate::store::Store::open(&profile).unwrap();
        let folder = reader.folders().unwrap()[0].0;
        reader.messages(folder).unwrap()
    };
    let mut seed = Pass::new();
    seed.page(1, 2, 1, 1, 1, 1);
    assert_eq!(
        seed.run(&profile, &mailbox),
        Outcome::Synced {
            added: 1,
            updated: 0,
            removed: 0
        }
    );
    let original = entries().pop().unwrap();

    // UIDs need not be contiguous. One retained message per 32-UID range
    // keeps the SQLite read model small while exercising eight actual commits.
    let mut first = Pass::new();
    first.reconcile(10, 281, &[1]);
    for page in 0..8 {
        let start = 2 + page * 32;
        first.page(10, 281, start, start + 31, page + 2, start + 31);
    }
    assert_eq!(
        first.run(&profile, &mailbox),
        Outcome::MoreAvailable {
            added: 8,
            updated: 0,
            removed: 0
        }
    );
    let before_resume = entries();
    assert_eq!(before_resume.len(), 9);
    assert!(before_resume.contains(&original));

    // New connection (not a continuation of the transcript), same profile.
    let mut second = Pass::new();
    second.reconcile(10, 281, &[1, 33, 65, 97, 129, 161, 193, 225, 257]);
    second.page(10, 281, 258, 280, 10, 272);
    assert_eq!(
        second.run(&profile, &mailbox),
        Outcome::Synced {
            added: 1,
            updated: 0,
            removed: 0
        }
    );
    let finished = entries();
    assert_eq!(finished.len(), 10);
    assert!(before_resume.iter().all(|row| finished.contains(row)));
    assert!(finished.iter().any(|(_, subject)| subject == "Item 272"));

    let mut idle = Pass::new();
    idle.reconcile(10, 281, &[1, 33, 65, 97, 129, 161, 193, 225, 257, 272]);
    idle.selection("M1", 10, 281);
    assert_eq!(
        idle.run(&profile, &mailbox),
        Outcome::Synced {
            added: 0,
            updated: 0,
            removed: 0
        }
    );
    assert_eq!(entries(), finished);
}
