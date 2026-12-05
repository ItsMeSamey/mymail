use super::{admit, AdmissionError, Bearer, Xoauth2Session};
use std::io::{self, Cursor, Read, Write};

struct Wire<'a> {
    input: Cursor<&'a [u8]>,
    sent: &'a mut Vec<u8>,
}
impl Read for Wire<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.input.read(buf)
    }
}
impl Write for Wire<'_> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        self.sent.write(buf)
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}
struct Fake;
impl Xoauth2Session for Fake {
    fn credentials(&mut self) -> Option<Bearer<'_>> {
        Some(Bearer {
            username: "test@example.invalid",
            token: "synthetic",
        })
    }
}
const OFFER: &str = "* OK synthetic\r\n* CAPABILITY IMAP4rev1 AUTH=XOAUTH2\r\nA1 OK capability\r\n";
const COMMAND: &str = "A1 CAPABILITY\r\nA2 AUTHENTICATE XOAUTH2\r\n";
const RESPONSE: &str = "dXNlcj10ZXN0QGV4YW1wbGUuaW52YWxpZAFhdXRoPUJlYXJlciBzeW50aGV0aWMBAQ==\r\n";
fn run(
    reply: &str,
    provider: Option<&mut dyn Xoauth2Session>,
) -> (Result<(), AdmissionError>, Vec<u8>) {
    let mut sent = Vec::new();
    let result = admit(
        Wire {
            input: Cursor::new(reply.as_bytes()),
            sent: &mut sent,
        },
        provider,
    )
    .map(drop);
    (result, sent)
}

#[test]
fn ordinary_continuation_authenticates_once() {
    let (result, sent) = run(
        &format!("{OFFER}+ \r\nA2 OK authenticated\r\n"),
        Some(&mut Fake),
    );
    assert!(result.is_ok());
    assert_eq!(sent, format!("{COMMAND}{RESPONSE}").as_bytes());
}

#[test]
fn error_challenge_gets_empty_response_not_credentials_again() {
    let (result, sent) = run(
        &format!("{OFFER}+ \r\n+ e30=\r\nA2 NO rejected\r\n"),
        Some(&mut Fake),
    );
    assert!(result.is_err());
    assert_eq!(sent, format!("{COMMAND}{RESPONSE}\r\n").as_bytes());
}

#[test]
fn missing_session_does_not_start_authentication() {
    let (result, sent) = run(OFFER, None);
    assert!(matches!(result, Err(AdmissionError::NeedsSignIn)));
    assert!(sent.is_empty() || sent == b"A1 CAPABILITY\r\n");
}

#[test]
fn capability_substring_is_not_an_offer() {
    let reply = OFFER.replace("AUTH=XOAUTH2", "AUTH=XOAUTH2-OTHER");
    let (result, sent) = run(&reply, Some(&mut Fake));
    assert!(matches!(result, Err(AdmissionError::NeedsSignIn)));
    assert_eq!(sent, b"A1 CAPABILITY\r\n");
}

#[test]
fn tagged_refusal_before_continuation_sends_no_secret() {
    let (result, sent) = run(&format!("{OFFER}A2 NO not allowed\r\n"), Some(&mut Fake));
    assert!(matches!(result, Err(AdmissionError::Rejected)));
    assert_eq!(sent, COMMAND.as_bytes());
}

#[test]
fn bad_greeting_is_not_a_session() {
    let (result, sent) = run("* NOTOK synthetic\r\n", Some(&mut Fake));
    assert!(result.is_err());
    assert!(sent.is_empty());
}

#[test]
fn preauth_keeps_coalesced_data_for_next_command() {
    let mut sent = Vec::new();
    let input = Cursor::new(b"* pReAuTh ready\r\n* 2 EXISTS\r\n".as_slice());
    let mut session = admit(
        Wire {
            input,
            sent: &mut sent,
        },
        None,
    )
    .unwrap();
    let mut rest = Vec::new();
    session.read_to_end(&mut rest).unwrap();
    assert_eq!(rest, b"* 2 EXISTS\r\n");
    assert!(sent.is_empty());
}

#[test]
fn unterminated_or_overlong_greeting_does_not_admit() {
    for input in [
        "* PREAUTH ready\n".to_owned(),
        format!("* OK {}\r\n", "x".repeat(16 * 1024)),
    ] {
        assert_eq!(
            run(&input, None),
            (Err(AdmissionError::InvalidReply), Vec::new())
        );
    }
}
