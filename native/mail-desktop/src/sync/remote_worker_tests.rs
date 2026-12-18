use super::*;
use std::{
    cell::RefCell,
    io::{Cursor, Read, Write},
    rc::Rc,
};
struct Transcript {
    replies: Cursor<Vec<u8>>,
    commands: Rc<RefCell<Vec<u8>>>,
}
impl Read for Transcript {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        self.replies.read(buf)
    }
}
impl Write for Transcript {
    fn write(&mut self, bytes: &[u8]) -> std::io::Result<usize> {
        self.commands.borrow_mut().extend_from_slice(bytes);
        Ok(bytes.len())
    }
    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

#[test]
fn password_policy_refuses_unattended_access_and_preauth_even_when_the_server_offers_it() {
    let root = integration_tests::Fixture::new();
    let path = root.0.join("synthetic.db");
    configure_imap(&path, "mail.invalid", 993, "synthetic", "INBOX").unwrap();
    let original = imap_mirror::Registration::capture(&path).unwrap().unwrap();
    let db = sqlite::Db::open(&path).unwrap();
    let q = db.prepare(c"UPDATE remote SET account=? WHERE id=1").unwrap();
    q.bind_text(1, &vault::identifier(original.instance)).unwrap();
    q.row().unwrap();
    drop(q);
    drop(db);
    let target = imap_mirror::Registration::capture(&path).unwrap().unwrap();
    assert!(original.current(&path).is_err());
    assert!(password_policy(&target, false).is_err());
    assert!(password_policy(&target, true).unwrap());
    // Only transcript-backed sessions here. No transport or system store.
    let commands = Rc::new(RefCell::new(Vec::new()));
    let reply = || Transcript {
        replies: Cursor::new(b"* PREAUTH fixture\r\n".to_vec()), commands: commands.clone(),
    };
    assert!(run_session(&path, &target, reply(), None).is_err());
    let mut load = || -> Result<imap_admission::Response, imap_admission::AdmissionError> { panic!("unexpected credential request") };
    assert!(run_session(&path, &target, reply(), Some(imap_admission::Method::AppPassword(&mut load))).is_err());
    assert!(commands.borrow().is_empty());
}

#[test]
fn a_copied_profile_cannot_reuse_the_running_pass() {
    let root = integration_tests::Fixture::new();
    let profile = root.0.join("original.db");
    configure_imap(&profile, "mail.invalid", 993, "synthetic", "INBOX").unwrap();
    let admitted = imap_mirror::Registration::capture(&profile).unwrap().unwrap();
    std::fs::rename(&profile, root.0.join("old.db")).unwrap();
    std::fs::copy(root.0.join("old.db"), &profile).unwrap();

    let commands = Rc::new(RefCell::new(Vec::new()));
    let reply = || Transcript {
        replies: Cursor::new(b"* PREAUTH fixture\r\n".to_vec()),
        commands: commands.clone(),
    };
    assert!(imap_mirror::repair_bound(&profile, &admitted).is_err());
    assert!(run_session(&profile, &admitted, reply(), None).is_err());
    assert!(imap_mirror::sync_bound(&profile, &admitted, &mut std::io::BufReader::new(reply())).is_err());
    assert!(commands.borrow().is_empty());
    assert!(imap_mirror::Registration::capture(&profile).unwrap().unwrap().current(&profile).is_ok());
}

#[test]
fn matching_path_and_file_do_not_override_another_registration() {
    let root = integration_tests::Fixture::new();
    let profile = root.0.join("original.db");
    configure_imap(&profile, "mail.invalid", 993, "synthetic", "INBOX").unwrap();
    let admitted = imap_mirror::Registration::capture(&profile).unwrap().unwrap();
    let db = sqlite::Db::open(&profile).unwrap();
    db.exec(c"UPDATE remote SET instance=CASE instance WHEN 1 THEN 2 ELSE 1 END").unwrap();
    drop(db);
    assert!(admitted.current(&profile).is_err());
    assert!(imap_mirror::repair_bound(&profile, &admitted).is_err());
}

#[test]
fn selected_imap_worker_requires_admission_and_feeds_the_desktop_reader() {
    let root = integration_tests::Fixture::new();
    let profile = root.0.join("explicit/profile.db");
    configure_imap(&profile, "mail.invalid", 993, "synthetic", "INBOX").unwrap();
    assert!(source_path(&profile).unwrap().is_none());
    let registration = imap_mirror::registered(&profile).unwrap().unwrap();
    let run = |reply: Vec<u8>| {
        let commands = Rc::new(RefCell::new(Vec::new()));
        let out = run_imap_pass(
            &profile,
            &registration,
            Transcript {
                replies: Cursor::new(reply),
                commands: commands.clone(),
            },
            None,
        );
        (out, String::from_utf8(commands.take()).unwrap())
    };
    let (needs_sign_in, sent) = run(b"* OK mailbox ready\r\n".to_vec());
    assert!(needs_sign_in.unwrap_err().contains("sign-in"));
    assert!(sent.is_empty());
    let body = b"Subject: Saved subject\r\nContent-Type: text/plain\r\n\r\nHello from the fixture.";
    let mut reply=b"* PREAUTH synthetic\r\n* 1 EXISTS\r\n* OK [UIDVALIDITY 42] stable\r\n* OK [UIDNEXT 2] next\r\nM1 OK examined\r\n".to_vec();
    reply.extend_from_slice(
        format!("* 1 FETCH (UID 1 FLAGS () BODY[]<0> {{{}}}\r\n", body.len()).as_bytes(),
    );
    reply.extend_from_slice(body);
    reply.extend_from_slice(b")\r\nM2 OK done\r\n");
    let (out, sent) = run(reply);
    assert_eq!(
        out.unwrap(),
        Outcome::Synced {
            added: 1,
            updated: 0,
            removed: 0
        }
    );
    assert!(sent.contains("UID FETCH 1:1 "));
    let ui = crate::store::Store::open(&profile).unwrap();
    let folder = ui.folders().unwrap().pop().unwrap().0;
    let (id, subject) = ui.messages(folder).unwrap().pop().unwrap();
    assert_eq!(subject, "Saved subject");
    assert_eq!(
        ui.read_scene(folder, id).unwrap().text,
        "Hello from the fixture."
    );
    assert!(configure_imap(&profile, "mail.invalid", 993, "different identity", "INBOX").is_err());
}

#[path = "remote_batch_tests.rs"]
mod batches;
