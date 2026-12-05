use super::super::super::maildir::{FLAGGED, SEEN, TRASHED};
use super::{fetch_flags, FlagsSnapshot};
use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{Shutdown, TcpListener, TcpStream};
use std::thread;
use std::time::Duration;

const SELECTED: &[u8] = b"* 3 EXISTS\r\n* OK [UIDVALIDITY 92] epoch\r\n* OK [UIDNEXT 100] next\r\nR1 OK [READ-ONLY] selected\r\n";

fn reconcile(selected: &[u8], flags: Option<&[u8]>) -> io::Result<FlagsSnapshot> {
    let listener = TcpListener::bind(("127.0.0.1", 0))?;
    let address = listener.local_addr()?;
    let timeout = Some(Duration::from_secs(5));
    thread::scope(|scope| {
        let peer = scope.spawn(|| {
            let mut reader = BufReader::new(listener.accept().unwrap().0);
            reader.get_ref().set_read_timeout(timeout).unwrap();
            reader.get_ref().set_write_timeout(timeout).unwrap();
            let steps = [
                Some(("R1 EXAMINE \"INBOX\"\r\n", selected)),
                flags.map(|reply| ("R2 UID FETCH 5,21,42 (UID FLAGS)\r\n", reply)),
            ];
            for (expected, response) in steps.into_iter().flatten() {
                let mut command = String::new();
                reader.read_line(&mut command).unwrap();
                assert_eq!(command, expected);
                reader.get_mut().write_all(response).unwrap();
            }
            reader.get_mut().shutdown(Shutdown::Write).unwrap();
            let mut trailing = Vec::new();
            reader.read_to_end(&mut trailing).unwrap();
            assert!(trailing.is_empty(), "unexpected follow-up command");
        });
        let stream = TcpStream::connect(address)?;
        stream.set_read_timeout(timeout)?;
        stream.set_write_timeout(timeout)?;
        let result = fetch_flags(&mut BufReader::new(stream), "INBOX", 92, &[5, 21, 42]);
        peer.join().unwrap();
        result
    })
}

#[test]
fn keyed_results_sort_survivors_and_ignore_unrelated_unsolicited_uid() {
    let frames = b"* 3 FETCH (FLAGS (\\Seen \\Flagged) UID 42)\r\n* 1 FETCH (UID 5 FLAGS (\\Seen))\r\n* 2 FETCH (UID 20 FLAGS (\\Answered))\r\nR2 OK completed\r\n";
    assert_eq!(
        reconcile(SELECTED, Some(frames)).unwrap(),
        FlagsSnapshot::Matched(vec![(5, SEEN), (42, SEEN | FLAGGED)])
    );
}

#[test]
fn new_epoch_is_distinct_from_all_requested_uids_being_absent() {
    let changed = b"* 3 EXISTS\r\n* OK [UIDVALIDITY 93] epoch\r\n* OK [UIDNEXT 100] next\r\nR1 OK selected\r\n";
    assert_eq!(
        reconcile(changed, None).unwrap(),
        FlagsSnapshot::EpochChanged
    );
    assert_eq!(
        reconcile(SELECTED, Some(b"R2 OK none\r\n")).unwrap(),
        FlagsSnapshot::Matched(Vec::new())
    );
}

#[test]
fn epoch_change_requires_terminal_ok_not_just_a_provisional_code() {
    let changed = b"* 3 EXISTS\r\n* OK [UIDVALIDITY 93] epoch\r\n* OK [UIDNEXT 100] next\r\nR1 NO unavailable\r\n";
    assert!(reconcile(changed, None).is_err());
}

#[test]
fn exam_without_complete_mailbox_state_does_not_request_flags() {
    let incomplete: &[&[u8]] = &[
        b"* OK [UIDVALIDITY 92] epoch\r\n* OK [UIDNEXT 100] next\r\nR1 OK selected\r\n",
        b"* 3 EXISTS\r\n* OK [UIDVALIDITY 92] epoch\r\nR1 OK selected\r\n",
        b"* 3 EXISTS\r\n* OK [UIDNEXT 100] next\r\nR1 OK selected\r\n",
    ];
    for selected in incomplete {
        assert!(reconcile(selected, None).is_err());
    }
}

#[test]
fn incomplete_or_ambiguous_reconciliation_never_yields_partial_changes() {
    let failures: &[(&str, &[u8])] = &[
        ("tagged failure",b"* 1 FETCH (UID 5 FLAGS (\\Seen))\r\nR2 NO temporary failure\r\n"),
        ("expunged during fetch", b"* 1 FETCH (UID 5 FLAGS (\\Seen))\r\n* 2 EXPUNGE\r\nR2 OK completed\r\n"),
        ("lost connection", b"* 1 FETCH (UID 5 FLAGS (\\Seen))\r\n"),
        ("requested UID missing flags", b"* 1 FETCH (UID 5)\r\nR2 OK completed\r\n"),
        ("unkeyed flags with missing requested UID", b"* 1 FETCH (UID 5 FLAGS (\\Seen))\r\n* 2 FETCH (FLAGS (\\Answered))\r\nR2 OK completed\r\n"),
    ];
    for (case, frames) in failures {
        assert!(reconcile(SELECTED, Some(frames)).is_err(), "{case}");
    }
}

#[test]
fn no_flags_and_deleted_flag_are_both_present_messages() {
    let frames = b"* 1 FETCH (UID 5 FLAGS ())\r\n* 2 FETCH (UID 21 FLAGS (\\Deleted))\r\nR2 OK completed\r\n";
    assert_eq!(
        reconcile(SELECTED, Some(frames)).unwrap(),
        FlagsSnapshot::Matched(vec![(5, 0), (21, TRASHED)])
    );
}

#[test]
fn local_uid_at_uidnext_in_the_same_epoch_does_not_fetch_or_prune() {
    let lower_next = b"* 3 EXISTS\r\n* OK [UIDVALIDITY 92] epoch\r\n* OK [UIDNEXT 42] next\r\nR1 OK selected\r\n";
    assert!(reconcile(lower_next, None).is_err());
}

#[test]
fn invalid_requested_sets_fail_locally_without_sending_a_command() {
    let over_limit: Vec<u32> = (1..=(super::MAX_UIDS as u32 + 1)).collect();
    let cases: &[&[u32]] = &[&[], &[0, 1], &[4, 3], &[3, 3], &over_limit];
    for uids in cases {
        let mut stream = BufReader::new(io::Cursor::new(Vec::new()));
        let err = fetch_flags(&mut stream, "INBOX", 92, uids).unwrap_err();
        assert_eq!(err.kind(), io::ErrorKind::InvalidInput);
        assert!(stream.get_ref().get_ref().is_empty());
    }
}

#[test]
fn confirmed_empty_epoch_requires_no_flag_request() {
    let empty = b"* 0 EXISTS\r\n* OK [UIDVALIDITY 92] stable\r\n* OK [UIDNEXT 100] next\r\nR1 OK [READ-ONLY] selected\r\n";
    assert_eq!(
        reconcile(empty, None).unwrap(),
        FlagsSnapshot::Matched(Vec::new())
    );
}

#[test]
fn newly_appended_rows_do_not_hide_absence_among_original_uids() {
    let frames = b"* 1 FETCH (UID 5 FLAGS (\\Seen))\r\n* 4 EXISTS\r\n* 4 FETCH (UID 100 FLAGS ())\r\n* 5 EXISTS\r\n* 5 FETCH (FLAGS (\\Answered))\r\n* 3 FETCH (UID 42 FLAGS (\\Flagged))\r\nR2 OK completed\r\n";
    assert_eq!(
        reconcile(SELECTED, Some(frames)).unwrap(),
        FlagsSnapshot::Matched(vec![(5, SEEN), (42, FLAGGED)])
    );
}

#[test]
fn inconsistent_appended_rows_never_confirm_missing_uids() {
    let bad: &[(&str, &[u8])] = &[
        (
            "count decreased after append",
            b"* 4 EXISTS\r\n* 3 EXISTS\r\n",
        ),
        (
            "new sequence with old UID",
            b"* 4 EXISTS\r\n* 4 FETCH (UID 42 FLAGS ())\r\n",
        ),
        (
            "original sequence with new UID",
            b"* 4 EXISTS\r\n* 1 FETCH (UID 100 FLAGS ())\r\n",
        ),
        (
            "new sequence before count increase",
            b"* 4 FETCH (UID 100 FLAGS ())\r\n",
        ),
    ];
    for (case, events) in bad {
        let mut frames = b"* 2 FETCH (UID 5 FLAGS (\\Seen))\r\n".to_vec();
        frames.extend_from_slice(events);
        frames.extend_from_slice(b"R2 OK completed\r\n");
        assert!(reconcile(SELECTED, Some(&frames)).is_err(), "{case}");
    }
}
