use super::*;
use std::io::{self, Read, Write};

// The third part is deliberately inline and has a readable body of its own.
// A mirror must never select it in place of the report's human explanation.
macro_rules! report {
    ($subject:literal, $kind:literal, $human:expr, $machine:literal, $end:literal) => {
        concat!("Subject: ", $subject, "\r\nContent-Type: multipart/report; boundary=r; report-type=",
            $kind, "\r\n\r\n--r\r\n", $human, "\r\n--r\r\nContent-Type: ", $machine,
            "\r\n\r\nFinal-Recipient: rfc822; fixture@example.invalid\r\n--r\r\n",
            "Content-Type: message/rfc822\r\n\r\nSubject: Returned\r\nContent-Type: text/plain\r\n\r\n",
            "Original message, not a human report.\r\n", $end).as_bytes()
    };
}

const RAW: &[&[u8]] = &[
    concat!(
        "Subject: Alternative\r\nMIME-Version: 1.0\r\n",
        "Content-Type: multipart/alternative; boundary=\"a-1\"\r\n\r\n",
        "--a-1\r\nContent-Type: text/plain\r\n\r\nOther representation\r\n",
        "--a-1\r\nContent-Type: text/html; charset=utf-8\r\n",
        "Content-Transfer-Encoding: quoted-printable\r\n\r\n",
        "<p>Read <b>caf=C3=A9</b>.</p>\r\n--a-1--\r\n"
    )
    .as_bytes(),
    concat!(
        "Subject: Plain fallback\r\nMIME-Version: 1.0\r\n",
        "Content-Type: multipart/alternative; boundary=b\r\n\r\n",
        "--b\r\nContent-Type: text/plain\r\n\r\nUse <plain> instead.\r\n",
        "--b\r\nContent-Type: text/html\r\nContent-Transfer-Encoding: base64\r\n\r\n",
        "not*base64\r\n--b--\r\n"
    )
    .as_bytes(),
    concat!(
        "Subject: Attachment only\r\nMIME-Version: 1.0\r\n",
        "Content-Type: multipart/mixed; boundary=c\r\n\r\n",
        "--c\r\nContent-Type: text/html\r\n",
        "Content-Disposition: attachment; filename=\"page.html\"\r\n\r\n",
        "<b>Never display this attachment.</b>\r\n--c--\r\n"
    )
    .as_bytes(),
    concat!(
        "Subject: Japanese letter\r\nContent-Type: text/plain; charset=CP932\r\n",
        "Content-Transfer-Encoding: base64\r\n\r\nk/qWe4zqgsyO6I6G"
    ).as_bytes(),
    b"Subject: Traditional Chinese\r\nContent-Type: text/plain; charset=Big5\r\nContent-Transfer-Encoding: base64\r\n\r\nwWPF6atIpfM=",
    b"Subject: Simplified Chinese\r\nContent-Type: text/plain; charset=GB2312\r\nContent-Transfer-Encoding: base64\r\n\r\n1tDOxMC00MU=",
    b"Subject: Korean letter\r\nContent-Type: text/plain; charset=windows-949\r\nContent-Transfer-Encoding: base64\r\n\r\nx9GxuSDG7cH2",
    b"Subject: Newsletter\r\nContent-Type: multipart/alternative;boundary=a\r\n\r\n\
      --a\r\nContent-Type: text/plain\r\n\r\nPlain newsletter.\r\n\
      --a\r\nContent-Type: text/html; charset=windows-1252;\r\n CHARSET=\"Windows\\-1252\"\r\n\
      Content-Transfer-Encoding: 8bit\r\n\r\n<p>Offer: <b>\x805</b>.</p>\r\n--a--\r\n",
    b"Subject: Newsletter fallback\r\nContent-Type: multipart/alternative;boundary=a\r\n\r\n\
      --a\r\nContent-Type: text/plain; charset=\"ISO-8859-1\"; charset=iso-8859-1\r\n\
      Content-Transfer-Encoding: 8bit\r\n\r\nCaf\xe9.\r\n\
      --a\r\nContent-Type: text/html; charset=windows-1252; charset=iso-8859-1\r\n\r\n\
      <p>Do not choose either decoder.</p>\r\n--a--\r\n",
    b"Subject: Conflicting charset\r\nContent-Type: text/plain; charset=utf-8; charset=us-ascii\r\n\r\nAmbiguous.",
    report!("Delivery delayed", "delivery-status", "Content-Type: text/plain\r\n\r\nDelivery is delayed.",
        "message/delivery-status", "--r--\r\n"),
    report!("Read receipt", "disposition-notification", concat!("Content-Type: multipart/alternative;boundary=a\r\n\r\n",
        "--a\r\nContent-Type: text/plain\r\n\r\nPlain receipt.\r\n--a\r\nContent-Type: text/html\r\n\r\n",
        "<p>Read <b>receipt</b>.</p>\r\n--a--"), "message/disposition-notification", "--r--\r\n"),
    report!("Vendor report", "x-transport", "Content-Type: text/html\r\n\r\n<p>Transport complete.</p>",
        "application/x-status-data", "--r--\r\n"),
    report!("Named report file", "delivery-status", "Content-Type: text/html;name=log.html\r\n\r\n<p>Named file</p>",
        "message/delivery-status", "--r--\r\n"),
    report!("Broken report", "delivery-status", "Content-Type: text/plain\r\n\r\nIncomplete envelope.",
        "message/delivery-status", ""),
];

fn check_reader(profile: &Path) {
    let ui = crate::store::Store::open(profile).unwrap();
    let folder = ui.folders().unwrap()[0].0;
    let rows = ui.messages(folder).unwrap();
    assert_eq!(rows.len(), RAW.len());
    let read = |subject| {
        let id = rows.iter().find(|(_, s)| s == subject).unwrap().0;
        ui.read_scene(folder, id)
    };
    for (subject, text) in [("Japanese letter", "日本語の手紙"), ("Traditional Chinese", "繁體信件"),
        ("Simplified Chinese", "中文来信"), ("Korean letter", "한국 편지")] {
        assert_eq!(read(subject).unwrap().text, text);
    }
    let styled = read("Alternative").unwrap();
    assert_eq!(styled.text, "Read café.");
    assert!(styled
        .runs()
        .any(|(s, flags)| s.contains("café")
            && flags.contains(mail_reader_document::InlineStyle::BOLD)));
    let plain = read("Plain fallback").unwrap();
    assert_eq!(plain.text, "Use <plain> instead.");
    let newsletter = read("Newsletter").unwrap();
    assert_eq!(newsletter.text, "Offer: €5.");
    assert!(newsletter.runs().any(|(s, flags)| s.contains("€5")
        && flags.contains(mail_reader_document::InlineStyle::BOLD)));
    assert_eq!(read("Newsletter fallback").unwrap().text, "Café.");
    assert!(read("Conflicting charset").is_err());
    assert!(read("Attachment only").is_err());
    assert_eq!(read("Delivery delayed").unwrap().text, "Delivery is delayed.");
    assert_eq!(read("Vendor report").unwrap().text, "Transport complete.");
    let receipt = read("Read receipt").unwrap();
    assert_eq!(receipt.text, "Read receipt.");
    assert!(receipt.runs().any(|(s, flags)| s.contains("receipt")
        && flags.contains(mail_reader_document::InlineStyle::BOLD)));
    for name in ["Named report file", "Broken report"] { assert!(read(name).is_err(), "{name}"); }
}

fn imported() -> Outcome {
    Outcome::Synced {
        added: RAW.len(),
        updated: 0,
        removed: 0,
    }
}

#[test]
fn maildir_multipart_projection_preserves_source_files() {
    let root = integration_tests::Fixture::new();
    let source = root.0.join("mail");
    let profile = root.0.join("local.db");
    for sub in ["cur", "new", "tmp"] {
        fs::create_dir_all(source.join(sub)).unwrap();
    }
    let path = |i| source.join("new").join(format!("message-{i}"));
    for (i, &raw) in RAW.iter().enumerate() {
        fs::write(path(i), raw).unwrap();
    }
    configure_maildir(&profile, &source).unwrap();
    assert_eq!(run_pending(&profile).unwrap(), imported());
    check_reader(&profile);
    for (i, &raw) in RAW.iter().enumerate() {
        assert_eq!(fs::read(path(i)).unwrap(), raw);
    }
}

#[test]
fn maildir_shows_the_outer_body_after_an_attached_forward() {
    let root = integration_tests::Fixture::new();
    let source = root.0.join("mail");
    let profile = root.0.join("local.db");
    for dir in ["cur", "new", "tmp"] {
        fs::create_dir_all(source.join(dir)).unwrap();
    }
    let forwarded = concat!(
        "Content-Type: message/rfc822\r\nContent-Disposition: attachment; filename=forwarded.eml\r\n\r\n",
        "Subject: Forwarded contents\r\nContent-Type: text/plain\r\n\r\nInside the attached message."
    );
    let outer = "Content-Type: text/plain\r\n\r\nOuter body from sender.";
    let cases = [("Forward first", vec![forwarded, outer]), ("Body first", vec![outer, forwarded]),
        ("Attachment only", vec![forwarded])];
    for (subject, parts) in &cases {
        let mut wire = format!("Subject: {subject}\r\nContent-Type: multipart/mixed; boundary=m\r\n\r\n");
        for part in parts { wire.push_str(&format!("--m\r\n{part}\r\n")); }
        wire.push_str("--m--\r\n");
        fs::write(source.join("new").join(subject), wire).unwrap();
    }
    configure_maildir(&profile, &source).unwrap();
    assert_eq!(run_pending(&profile).unwrap(), Outcome::Synced { added: 3, updated: 0, removed: 0 });
    let store = crate::store::Store::open(&profile).unwrap();
    let folder = store.folders().unwrap()[0].0;
    let rows = store.messages(folder).unwrap();
    for (subject, _) in &cases {
        let id = rows.iter().find(|(_, s)| s == *subject).unwrap().0;
        let body = store.read_scene(folder, id);
        if *subject == "Attachment only" { assert!(body.is_err()); }
        else { assert_eq!(body.unwrap().text, "Outer body from sender."); }
    }
}

struct Transcript<'a> {
    replies: &'a [u8],
    sent: Vec<u8>,
}
impl Read for Transcript<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.replies.read(buf)
    }
}
impl Write for Transcript<'_> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        self.sent.write(buf)
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

#[test]
fn imap_multipart_projection_preserves_complete_literals() {
    let root = integration_tests::Fixture::new();
    let profile = root.0.join("remote.db");
    configure_imap(&profile, "test.invalid", 993, "fixture", "INBOX").unwrap();
    let mailbox = imap_mirror::registered(&profile).unwrap().unwrap();
    let count = RAW.len();
    let mut reply = format!("* PREAUTH fixture\r\n* {count} EXISTS\r\n* OK [UIDVALIDITY 17] stable\r\n* OK [UIDNEXT {}] next\r\nM1 OK [READ-ONLY] done\r\n", count + 1).into_bytes();
    for (i, &raw) in RAW.iter().enumerate() {
        let uid = i + 1;
        write!(
            reply,
            "* {uid} FETCH (UID {uid} FLAGS () BODY[]<0> {{{}}}\r\n",
            raw.len()
        )
        .unwrap();
        reply.extend_from_slice(raw);
        reply.extend_from_slice(b")\r\n");
    }
    reply.extend_from_slice(b"M2 OK complete\r\n");
    let mut wire = Transcript {
        replies: &reply,
        sent: Vec::new(),
    };
    assert_eq!(
        run_imap_pass(&profile, &mailbox, &mut wire, None).unwrap(),
        imported()
    );
    assert_eq!(wire.sent, format!("M1 EXAMINE \"INBOX\"\r\nM2 UID FETCH 1:{count} (UID FLAGS INTERNALDATE BODY.PEEK[]<0.1048577>)\r\n").as_bytes());
    check_reader(&profile);
    let db = sqlite::Db::open_readonly(&profile).unwrap();
    let q = db
        .prepare(c"SELECT uid,complete,raw FROM imap_messages ORDER BY uid")
        .unwrap();
    for (i, &raw) in RAW.iter().enumerate() {
        assert!(q.row().unwrap());
        assert_eq!((q.integer(0), q.integer(1)), ((i + 1) as i64, 1));
        assert_eq!(q.bytes(2).unwrap(), raw);
    }
    assert!(!q.row().unwrap());
}
