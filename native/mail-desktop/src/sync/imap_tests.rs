use super::{fetch_buffered_page, Checkpoint, Page};
use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{Shutdown, TcpListener, TcpStream};
use std::thread;
use std::time::Duration;

const EXAMINE: &str = "M1 EXAMINE \"INBOX\"\r\n";
const FETCH: &str = "M2 UID FETCH 1:4 (UID FLAGS INTERNALDATE BODY.PEEK[]<0.1048577>)\r\n";
const SELECTED: &[u8] =
    b"* 1 EXISTS\r\n* OK [UIDVALIDITY 92] epoch\r\n* OK [UIDNEXT 5] next\r\nM1 OK [READ-ONLY] selected\r\n";

fn exchange(
    steps: Vec<(&'static str, Vec<u8>)>,
    checkpoint: Option<Checkpoint>,
) -> io::Result<Page> {
    let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
    let address = listener.local_addr().unwrap();
    let timeout = Some(Duration::from_secs(5));
    let peer = thread::spawn(move || {
        let (stream, _) = listener.accept().unwrap();
        stream.set_read_timeout(timeout).unwrap();
        stream.set_write_timeout(timeout).unwrap();
        let mut reader = BufReader::new(stream);
        for (request, reply) in steps {
            let mut command = String::new();
            reader.read_line(&mut command).unwrap();
            assert_eq!(command, request);
            reader.get_mut().write_all(&reply).unwrap();
        }
        reader.get_mut().shutdown(Shutdown::Write).unwrap();
        let mut trailing = Vec::new();
        reader.read_to_end(&mut trailing).unwrap();
        assert!(trailing.is_empty(), "unexpected additional IMAP command");
    });

    let stream = TcpStream::connect(address).unwrap();
    stream.set_read_timeout(timeout).unwrap();
    stream.set_write_timeout(timeout).unwrap();
    let page = fetch_buffered_page(&mut BufReader::new(stream), "INBOX", checkpoint);
    peer.join().unwrap();
    page
}

#[test]
fn epoch_change_refetches_and_preserves_binary_literal_and_following_attributes() {
    let body = b"Subject: synthetic\r\n\r\n)\r\n\x00\xff";
    let mut response = format!("* 1 FETCH (BODY[]<0> {{{}}}\r\n", body.len()).into_bytes();
    response.extend_from_slice(body);
    response.extend_from_slice(b" FLAGS (\\Seen \\Flagged) UID 4)\r\nM2 OK fetched\r\n");
    let old = Checkpoint {
        uid_validity: 91,
        through_uid: 500,
    };
    let page = exchange(
        vec![(EXAMINE, SELECTED.to_vec()), (FETCH, response)],
        Some(old),
    )
    .unwrap();
    assert_eq!(page.uid_validity, 92);
    assert_eq!(page.through_uid, 4);
    assert!(page.caught_up);
    assert_eq!(page.messages.len(), 1);
    assert_eq!(page.messages[0].uid, 4);
    assert_eq!(page.messages[0].body.as_slice(), body);
    assert_ne!(page.messages[0].flags, 0);
}

#[test]
fn valid_checkpoint_resumes_after_last_scanned_uid_and_ignores_unsolicited_flags() {
    let checkpoint = Checkpoint {
        uid_validity: 92,
        through_uid: 2,
    };
    let response = b"* 2 FETCH (FLAGS (\\Answered))\r\n* 1 FETCH (UID 4 FLAGS () BODY[]<0> {3}\r\nabc)\r\nM2 OK fetched\r\n";
    let page = exchange(
        vec![
            (EXAMINE, SELECTED.to_vec()),
            (
                "M2 UID FETCH 3:4 (UID FLAGS INTERNALDATE BODY.PEEK[]<0.1048577>)\r\n",
                response.to_vec(),
            ),
        ],
        Some(checkpoint),
    )
    .unwrap();
    assert_eq!(page.through_uid, 4);
    assert!(page.caught_up);
    assert_eq!(page.messages.len(), 1);
    assert_eq!(page.messages[0].uid, 4);
    assert_eq!(page.messages[0].body, b"abc");
}

#[test]
fn caught_up_checkpoint_finishes_without_sending_fetch() {
    let checkpoint = Checkpoint {
        uid_validity: 92,
        through_uid: 4,
    };
    let page = exchange(vec![(EXAMINE, SELECTED.to_vec())], Some(checkpoint)).unwrap();
    assert!(page.caught_up);
    assert!(page.messages.is_empty());
    assert_eq!(page.through_uid, 4);
    assert_eq!(page.uid_validity, 92);
}

#[test]
fn sparse_page_advances_only_through_the_bounded_requested_range() {
    let selected = b"* OK [UIDVALIDITY 92] epoch\r\n* OK [UIDNEXT 98] next\r\nM1 OK selected\r\n";
    let page = exchange(
        vec![
            (EXAMINE, selected.to_vec()),
            (
                "M2 UID FETCH 1:32 (UID FLAGS INTERNALDATE BODY.PEEK[]<0.1048577>)\r\n",
                b"M2 OK no matching messages\r\n".to_vec(),
            ),
        ],
        None,
    )
    .unwrap();
    assert!(!page.caught_up);
    assert!(page.messages.is_empty());
    assert_eq!(page.through_uid, 32);
}

#[test]
fn disconnect_inside_literal_returns_error_instead_of_advancing_checkpoint() {
    let response = b"* 1 FETCH (UID 4 FLAGS () BODY[]<0> {9}\r\nabc";
    assert!(exchange(
        vec![(EXAMINE, SELECTED.to_vec()), (FETCH, response.to_vec())],
        None
    )
    .is_err());
}

#[test]
fn tagged_no_discards_complete_bodies_received_before_the_failure() {
    let response =
        b"* 1 FETCH (UID 4 FLAGS () BODY[]<0> {3}\r\nabc)\r\nM2 NO temporary failure\r\n";
    assert!(exchange(
        vec![(EXAMINE, SELECTED.to_vec()), (FETCH, response.to_vec())],
        None
    )
    .is_err());
}

#[test]
fn conflicting_uidvalidity_values_end_examination_without_fetching() {
    let selected = b"* OK [UIDVALIDITY 92] epoch\r\n* OK [UIDVALIDITY 93] new epoch\r\n* OK [UIDNEXT 5] next\r\nM1 OK selected\r\n";
    assert!(exchange(vec![(EXAMINE, selected.to_vec())], None).is_err());
}

#[test]
fn repeated_uid_is_rejected_even_when_the_page_has_a_successful_tag() {
    let response = b"* 1 FETCH (UID 4 FLAGS () BODY[]<0> {3}\r\nabc)\r\n* 2 FETCH (UID 4 FLAGS () BODY[]<0> {3}\r\nxyz)\r\nM2 OK fetched\r\n";
    assert!(exchange(
        vec![(EXAMINE, SELECTED.to_vec()), (FETCH, response.to_vec())],
        None
    )
    .is_err());
}

#[test]
fn oversized_message_retains_only_its_headers_and_the_next_uid_still_fetches() {
    let header = b"Subject: synthetic large\r\n\r\n";
    // The server returns only the requested first 1 MiB + 1 bytes of a 20 MiB body.
    let prefix_len = 1_048_577;
    let mut response =
        format!("* 1 FETCH (UID 2 FLAGS () BODY[]<0> {{{prefix_len}}}\r\n").into_bytes();
    let literal_start = response.len();
    response.extend_from_slice(header);
    response.resize(literal_start + prefix_len, b'x');
    response.extend_from_slice(
        b")\r\n* 2 FETCH (UID 4 FLAGS () BODY[]<0> {3}\r\nabc)\r\nM2 OK fetched\r\n",
    );

    let page = exchange(vec![(EXAMINE, SELECTED.to_vec()), (FETCH, response)], None).unwrap();
    assert!(page.caught_up);
    assert_eq!(page.through_uid, 4);
    assert_eq!(page.messages.len(), 2);
    let large = &page.messages[0];
    assert_eq!(large.uid, 2);
    assert!(!large.body_complete);
    assert_eq!(large.body.as_slice(), header);
    let small = &page.messages[1];
    assert_eq!(small.uid, 4);
    assert!(small.body_complete);
    assert_eq!(small.body, b"abc");
}

#[test]
fn empty_mailbox_with_large_uidnext_catches_up_without_a_fetch() {
    let selected = b"* 0 EXISTS\r\n* OK [UIDVALIDITY 92] epoch\r\n* OK [UIDNEXT 10000001] next\r\nM1 OK [READ-ONLY] selected\r\n";
    let page = exchange(vec![(EXAMINE, selected.to_vec())], None).unwrap();
    assert!(page.caught_up);
    assert!(page.messages.is_empty());
    assert_eq!(page.uid_validity, 92);
    assert_eq!(page.through_uid, 10_000_000);
}

#[test]
fn sparse_initial_page_locates_existing_messages_before_fetching_bodies() {
    let selected = b"* 2 EXISTS\r\n* OK [UIDVALIDITY 92] epoch\r\n* OK [UIDNEXT 10000001] next\r\nM1 OK [READ-ONLY] selected\r\n";
    let uids = b"* 1 FETCH (UID 9900000)\r\n* 2 FETCH (UID 10000000)\r\nM3 OK found\r\n";
    let bodies = b"* 1 FETCH (UID 9900000 FLAGS () BODY[]<0> {3}\r\none)\r\n* 2 FETCH (UID 10000000 FLAGS () BODY[]<0> {3}\r\ntwo)\r\nM2 OK fetched\r\n";
    let page = exchange(
        vec![
            (EXAMINE, selected.to_vec()),
            ("M3 FETCH 1:2 (UID)\r\n", uids.to_vec()),
            (
                "M2 UID FETCH 9900000:10000000 (UID FLAGS INTERNALDATE BODY.PEEK[]<0.1048577>)\r\n",
                bodies.to_vec(),
            ),
        ],
        None,
    )
    .unwrap();
    assert!(page.caught_up);
    assert_eq!(page.uid_validity, 92);
    assert_eq!(page.through_uid, 10_000_000);
    let [first, second] = page.messages.as_slice() else {
        panic!("expected two retained messages")
    };
    assert_eq!(first.uid, 9_900_000);
    assert_eq!(first.body, b"one");
    assert!(first.body_complete);
    assert_eq!(second.uid, 10_000_000);
    assert_eq!(second.body, b"two");
    assert!(second.body_complete);
}

#[test]
fn sparse_resume_finds_first_uid_strictly_after_checkpoint() {
    let selected = b"* 3 EXISTS\r\n* OK [UIDVALIDITY 92] epoch\r\n* OK [UIDNEXT 10000001] next\r\nM1 OK [READ-ONLY] selected\r\n";
    let at_checkpoint = b"* 2 FETCH (UID 600000)\r\nM3 OK found\r\n";
    let after_checkpoint = b"* 3 FETCH (UID 9000000)\r\nM3 OK found\r\n";
    let body = b"* 3 FETCH (UID 9000000 FLAGS () BODY[]<0> {4}\r\nlast)\r\nM2 OK fetched\r\n";
    let checkpoint = Checkpoint {
        uid_validity: 92,
        through_uid: 600_000,
    };
    let page = exchange(
        vec![
            (EXAMINE, selected.to_vec()),
            ("M3 FETCH 2 (UID)\r\n", at_checkpoint.to_vec()),
            ("M3 FETCH 3 (UID)\r\n", after_checkpoint.to_vec()),
            (
                "M2 UID FETCH 9000000:10000000 (UID FLAGS INTERNALDATE BODY.PEEK[]<0.1048577>)\r\n",
                body.to_vec(),
            ),
        ],
        Some(checkpoint),
    )
    .unwrap();
    assert!(page.caught_up);
    assert_eq!(page.uid_validity, 92);
    assert_eq!(page.through_uid, 10_000_000);
    let [message] = page.messages.as_slice() else {
        panic!("expected only the newer UID")
    };
    assert_eq!(message.uid, 9_000_000);
    assert_eq!(message.body, b"last");
    assert!(message.body_complete);
}

#[test]
fn expunge_during_sequence_seek_interrupts_before_fetching_bodies() {
    let selected = b"* 2 EXISTS\r\n* OK [UIDVALIDITY 92] epoch\r\n* OK [UIDNEXT 10000001] next\r\nM1 OK [READ-ONLY] selected\r\n";
    let err = exchange(
        vec![
            (EXAMINE, selected.to_vec()),
            ("M3 FETCH 1:2 (UID)\r\n", b"* 1 EXPUNGE\r\n".to_vec()),
        ],
        None,
    )
    .err()
    .expect("changed mailbox must not yield a page or checkpoint");
    assert_eq!(err.kind(), io::ErrorKind::Interrupted);
}

#[test]
fn append_prefers_original_date_then_internaldate_and_does_not_invent_a_date() {
    let raw = b"Date: 1 Jan 1970 00:59:59 +0100\r\n\r\nbody";
    let raw_body = b"Subject: example\r\n\r\nDate: 1 Jan 1970 00:00 GMT\r\n";
    let mut response = format!(
        "* 1 FETCH (UID 1 FLAGS () INTERNALDATE \" 1-Jan-2000 00:00:00 +0000\" BODY[] {{{}}}\r\n",
        raw.len()
    )
    .into_bytes();
    response.extend_from_slice(raw);
    response.extend_from_slice(
        format!(
            ")\r\n* 2 FETCH (UID 2 FLAGS () BODY[] {{{}}}\r\n",
            raw_body.len()
        )
        .as_bytes(),
    );
    response.extend_from_slice(raw_body);
    response.extend_from_slice(b" INTERNALDATE \"31-Dec-1969 23:00:00 -0100\")\r\n* 3 FETCH (UID 3 FLAGS () INTERNALDATE \"invalid\" BODY[] \"body\")\r\n* 4 FETCH (UID 4 FLAGS () BODY[] \"body\")\r\nM2 OK fetched\r\n");
    let page = exchange(vec![(EXAMINE, SELECTED.to_vec()), (FETCH, response)], None).unwrap();
    assert_eq!(
        page.messages.iter().map(|m| m.date_ms).collect::<Vec<_>>(),
        [Some(-1000), Some(0), None, None]
    );
}
