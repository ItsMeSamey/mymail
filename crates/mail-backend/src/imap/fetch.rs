//! IMAP FETCH control plane. Only protocol facts and transient UID/sequence
//! tokens cross this boundary. The stream owner keeps sockets, callbacks, and bodies.
use super::replies::keyword;

const WINDOW: i32 = 100;
const BODY_SANE: i32 = 8;
const BODY: i32 = 16;
const ENVELOPE: i32 = 2;
const STRUCTURE: i32 = 4;

/// Request bits use the same stable wire vocabulary as fields::fetch.
/// Decode only when a body was requested. An explicit BODY always requires
/// a complete result, even if the profile also contains BODY_SANE.
fn request(bits: i32, maximum: i32) -> i32 {
    if bits & !31 != 0 { return -1; }
    let body = bits & (BODY_SANE | BODY) != 0;
    let partial = body && bits & BODY == 0 && maximum > 0;
    (WINDOW << 8) | i32::from(body) | (i32::from(partial) << 1)
}

/// A tagged NO/BAD is a *completed* command. A mismatched tag or malformed
/// data does not complete it and must leave the socket closed. The transport
/// compares the exact tag, not the case-insensitive status keyword.
fn read(facts: i32, length: i32, head: &[u16]) -> i32 {
    if length < 0 { return -1; }
    let word = if facts & 1 != 0 && keyword(head, b"OK") { 1 }
        else if facts & 1 == 0 && keyword(head, b"BYE") { 2 }
        else { 0 };
    reply_action(facts, length == 3, word)
}

const fn reply_action(facts: i32, exact_shape: bool, word: i32) -> i32 {
    const TAGGED: i32 = 1;
    const MATCHED: i32 = 2;
    const CONTINUATION: i32 = 4;
    const DATA: i32 = 8;
    const POSITIVE_SEQUENCE: i32 = 16;
    if facts & !31 != 0 { return -1; }
    if facts & TAGGED != 0 {
        if facts & MATCHED == 0 { return 3; }
        return if word == 1 { 1 } else { 2 };
    }
    if facts & MATCHED != 0 { return -1; }
    if facts & CONTINUATION != 0 || word == 2 { return 4; }
    if facts & DATA == 0 { return 0; } // asynchronous mailbox update
    if !exact_shape || facts & POSITIVE_SEQUENCE == 0 { return 5; }
    6
}

/// An iterative BODYSTRUCTURE cursor. Each host frame owns the corresponding
/// platform part, the child ordinal and the section-path rollback position.
/// A multipart consumes the leading list prefix only, then a single subtype.
/// Its extensions (which can themselves be lists) are not more children.
fn node(position: i32, shape: i32, ty: &[u16], subtype: &[u16]) -> i32 {
    if position < 0 { return -1; }
    let leaf = if shape != 1 && position == 0 {
        if keyword(ty, b"MESSAGE") && keyword(subtype, b"RFC822") { 2 }
        else if keyword(ty, b"TEXT") { 1 } else { 0 }
    } else { 0 };
    node_action(position > 0, shape, leaf)
}

const fn node_action(has_prefix: bool, shape: i32, leaf: i32) -> i32 {
    match shape {
        1 => 1,                                 // descend into the next list
        0 if has_prefix => 2,                   // close with subtype
        2 if has_prefix => 3,                   // close without subtype
        0 | 2 if leaf == 2 => 7,                // unsupported nested message
        0 | 2 if leaf == 1 => 9,                // TEXT has an extra line count
        0 | 2 => 8,
        _ => -1,
    }
}

/// Bare atoms only; never inspect a quoted string or streamed literal as
/// protocol syntax. Preserve the old signed-i64 grammar, including leading
/// zeros, + and MIN. Only the exact spelling <0> grants partial authority.
pub fn atom(token: &[u16]) -> i32 {
    if keyword(token, b"NIL") { return 1; }
    let [60, first, rest @ .., 62] = token else { return 0; };
    if *first == 48 && rest.is_empty() { return 2; }
    let digits = if matches!(*first, 43 | 45) { rest } else { &token[1..token.len() - 1] };
    if digits.is_empty() { return 0; }
    let mut n = 0i64;
    for &unit in digits {
        if !(48..=57).contains(&unit) { return 0; }
        let digit = i64::from(unit - 48);
        let Some(next) = n.checked_mul(10).and_then(|v| {
            if *first == 45 { v.checked_sub(digit) } else { v.checked_add(digit) }
        }) else { return 0; };
        n = next;
    }
    3
}

const fn literal(section: i32, uid: i32) -> i32 {
    // section: fields match, origin present, exact zero origin, partial allowed.
    // uid: missing, matching, different. Missing UIDs spool until the row ends.
    if section & !15 != 0 || uid < 0 || uid > 2 { return -1; }
    if section & 1 == 0 || (section & 2 != 0 && section & 12 != 12) || uid == 2 { return 0; }
    if uid == 0 { 1 } else { 2 }
}

const fn delivery(required: i32, observed: i32) -> i32 {
    const STREAM: i32 = 8;
    if required & !(ENVELOPE | STRUCTURE) != 0 ||
        observed & !(ENVELOPE | STRUCTURE | STREAM) != 0 { return -1; }
    if observed & STREAM != 0 { return 3; } // Candidate only; never decode header text as a full body.
    if required & observed != required { return 0; }
    if observed & ENVELOPE != 0 { 2 } else { 1 }
}

fn valid_search_uid(text: &[u16]) -> bool {
    if !matches!(text.first(), Some(49..=57)) { return false; }
    text.iter().try_fold(0u32, |acc, &unit| {
        let digit = u32::from(unit).checked_sub(48)?;
        if digit > 9 { return None; }
        acc.checked_mul(10)?.checked_add(digit)
    }).is_some()
}

/// One selected-folder owner. Read/write requirements deliberately preserve
/// legacy part retrieval and message-ID lookup modes. A replay fence is not
/// interchangeable with a check made before opening the actual mailbox.
fn select(task: i32, bound: i32) -> i32 {
    match (task, bound) {
        (1..=3, 0) => 1, // download, search, find draft
        (4..=8, 0) => 2, // part, find, append, remove draft by identity, delete all
        (9..=12, 0 | 1) => 3, // flags, mark all, expunge, delete: check selected epoch
        _ => -1,
    }
}

/// Progress once through each applicable pass. Envelope callbacks can populate
/// both body queues, so take a fresh observation after each transport effect.
fn poll(after: i32, queued: i32) -> i32 {
    if !(0..=4).contains(&after) || queued & !15 != 0 { return -1; }
    for index in after..4 {
        if queued & (1 << index) != 0 { return index + 1; }
    }
    0
}

const fn can_adopt(part: bool, partial: bool, complete: bool) -> bool {
    complete || (!part && partial)
}

// The socket owner interprets this bounded table synchronously. No native
// references survive an exchange. Reply, delivery, node and literal routing
// use this table without another JNI call; stream ownership remains local.
const fn exchange_plan() -> [u8; 304] {
    let mut plan = [0; 304];
    let mut i = 0;
    while i < 192 {
        plan[i] = reply_action((i & 31) as i32, i & 32 != 0, (i / 64) as i32) as u8;
        i += 1;
    }
    i = 0;
    while i < 32 {
        plan[192 + i] = delivery(((i & 3) as i32) << 1, ((i >> 2) as i32) << 1) as u8;
        i += 1;
    }
    i = 0;
    while i < 8 {
        plan[224 + i] = can_adopt(i & 1 != 0, i & 2 != 0, i & 4 != 0) as u8;
        i += 1;
    }
    i = 0;
    while i < 24 {
        plan[232 + i] = node_action(i & 4 != 0, (i & 3) as i32, (i >> 3) as i32) as u8;
        i += 1;
    }
    i = 0;
    while i < 48 {
        plan[256 + i] = literal((i & 15) as i32, (i >> 4) as i32) as u8;
        i += 1;
    }
    plan
}

pub static EXCHANGE_PLAN: [u8; 304] = exchange_plan();

pub fn step(op: i32, a: i32, b: i32, head: &[u16], detail: &[u16]) -> i32 {
    match op {
        0 => request(a, b),
        1 => read(a, b, head),
        2 => node(a, b, head, detail),
        3 => delivery(a, b),
        4 => i32::from(a > 0 && keyword(head, b"TEXT")),
        5 => atom(head),
        6 => literal(a, b),
        7 => super::fields::read_flag(head, a != 0),
        8 => i32::from(valid_search_uid(head)),
        9 => select(a, b),
        10 => match (a, b) {
            (1, 0) => 1, // exact full-body receipt: store locally
            (1, 1) => 2, // bound reader: publish without an unguarded save
            _ => 0,
        },
        11 => poll(a, b),
        12 => i32::from(can_adopt(false, a != 0, b != 0)), // listener handles partial results, otherwise require every UID
        _ => -1,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;

    fn action(op: i32, a: i32, b: i32, head: &str, detail: &str) -> i32 {
        step(op, a, b, &head.encode_utf16().collect::<Vec<_>>(), &detail.encode_utf16().collect::<Vec<_>>())
    }

    #[test]
    fn compact_exchange_table_matches_the_original_dynamic_actions() {
        const PLAN: &[u8] = &EXCHANGE_PLAN;
        let at = |i: usize| PLAN[i] as i8 as i32;
        for facts in 0..32 {
            for size in [0, 2, 3, 4] {
                for (head, class) in [("", 0), ("NO", 0), ("oK", 1), ("bYe", 2), ("BYEx", 0)] {
                    let index = (class << 6) + facts + if size == 3 { 32 } else { 0 };
                    assert_eq!(at(index as usize), action(1, facts, size, head, ""));
                }
            }
        }
        for required in [0, 2, 4, 6] {
            for observed in [0, 2, 4, 6, 8, 10, 12, 14] {
                let index = 192 + (required >> 1) + ((observed >> 1) << 2);
                assert_eq!(at(index as usize), action(3, required, observed, "", ""));
            }
        }
        for pos in [0, 1, 24] {
            for shape in 0..4 {
                for (ty, detail, leaf) in [
                    ("message", "global", 0), ("text", "html", 1),
                    ("meſſage", "rfc822", 2), ("text/plain", "", 0),
                ] {
                    let index = 232 + shape + (if pos > 0 { 4 } else { 0 }) + (leaf << 3);
                    assert_eq!(at(index as usize), action(2, pos, shape, ty, detail));
                }
            }
        }
        for uid in 0..3 {
            for section in 0..16 {
                assert_eq!(at(256 + (uid * 16 + section) as usize), action(6, section, uid, "", ""));
            }
        }
        for i in 0..8 {
            let (part, partial, complete) = (i & 1 != 0, i & 2 != 0, i & 4 != 0);
            let old = if part {
                complete
            } else {
                action(12, i32::from(partial), i32::from(complete), "", "") != 0
            };
            assert_eq!(at(224 + i) != 0, old);
        }
    }

    #[test]
    fn only_matching_tags_end_the_exchange() {
        for (facts, len, word, expected) in [
            (3, 1, "oK", 1), (3, 1, "NO", 2), (3, 0, "", 2), (1, 1, "OK", 3),
            (4, 0, "", 4), (0, 2, "bYe", 4), (0, 2, "2", 0), (8, 3, "0", 5),
            (24, 4, "1", 5), (24, 3, "1", 6), (2, 1, "OK", -1),
        ] {
            assert_eq!(action(1, facts, len, word, ""), expected);
        }
    }

    #[test]
    fn complete_body_dominates_and_section_receipts_require_all_requested_data() {
        assert_eq!(request(0, 10), 100 << 8);
        assert_eq!(request(8, 0) & 3, 1);
        assert_eq!(request(8, 1) & 3, 3);
        assert_eq!(request(24, 1) & 3, 1);
        for need in [0, 2, 4, 6] {
            for seen in [0, 2, 4, 6] {
                assert_eq!(step(3, need, seen, &[], &[]) != 0, need & !seen == 0);
            }
        }
        assert_eq!(action(4, 10, 0, "tExT", ""), 1);
        assert_eq!(action(4, 10, 0, "1.TEXT", ""), 0);
        assert_eq!(action(4, 0, 0, "TEXT", ""), 0);
    }

    #[test]
    fn body_cursor_closes_before_multipart_extensions_and_preserves_text_offsets() {
        assert_eq!(action(2, 0, 1, "", ""), 1);
        assert_eq!(action(2, 1, 1, "", ""), 1);
        assert_eq!(action(2, 2, 0, "mixed", ""), 2);
        assert_eq!(action(2, 1, 2, "", ""), 3);
        assert_eq!(action(2, 0, 0, "text", "plain"), 9);
        assert_eq!(action(2, 0, 0, "application", "pdf"), 8);
        assert_eq!(action(2, 0, 0, "message", "RFC822"), 7);
        assert_eq!(action(2, 0, 0, "message", "global"), 8);
    }

    #[test]
    fn bare_origin_and_literal_authority_do_not_conflate_absence_with_mismatch() {
        for (word, expected) in [
            ("Nil", 1), ("<0>", 2), ("<00>", 3), ("<+0>", 3), ("<-0>", 3),
            ("<-9223372036854775808>", 3), ("<9223372036854775807>", 3),
            ("<9223372036854775808>", 0), ("<-9223372036854775809>", 0),
            ("<+>", 0), ("<>", 0), ("none", 0), ("<12><0>", 0),
        ] { assert_eq!(action(5, 0, 0, word, ""), expected); }
        assert_eq!(literal(1, 0), 1);
        assert_eq!(literal(1, 1), 2);
        assert_eq!(literal(1, 2), 0);
        assert_eq!(literal(0, 1), 0);
        assert_eq!(literal(7, 1), 0);
        assert_eq!(literal(11, 1), 0);
        assert_eq!(literal(15, 1), 2);
        assert_eq!(delivery(6, 4), 0);
        assert_eq!(delivery(0, 0), 1);
        assert_eq!(delivery(6, 6), 2);
        assert_eq!(delivery(6, 8), 3);
    }

    #[test]
    fn canonical_search_and_flag_receipts_use_the_wire_domain() {
        for bad in ["", "0", "01", "-1", "+1", "4294967296", "3x"] {
            assert_eq!(action(8, 0, 0, bad, ""), 0);
        }
        assert_eq!(action(8, 0, 0, "4294967295", ""), 1);
        assert_eq!(action(7, 0, 0, r"\dRaFt", ""), 5);
        assert_eq!(action(7, 1, 0, r"\Draft", ""), 0);
        assert_eq!(action(7, 0, 0, "$FORWARDED", ""), 6);
        assert_eq!(action(7, 0, 0, r"\Recent", ""), 0);
    }

    #[test]
    fn mailbox_modes_and_ordered_passes_fail_closed() {
        for task in 1..=8 {
            assert_eq!(select(task, 0), if task <= 3 { 1 } else { 2 });
            assert_eq!(select(task, 1), -1);
        }
        for task in 9..=12 {
            assert_eq!(select(task, 1), 3);
            assert_eq!(select(task, 0), 3);
        }
        assert_eq!(select(13, 0), -1);
        assert_eq!(poll(0, 9), 1);
        assert_eq!(poll(1, 15), 2);
        assert_eq!(poll(2, 12), 3);
        assert_eq!(poll(3, 12), 4);
        assert_eq!(poll(4, 15), 0);
        assert_eq!(poll(0, 0), 0);
        assert_eq!(step(10, 0, 1, &[], &[]), 0);
        assert_eq!(step(10, 1, 0, &[], &[]), 1);
        assert_eq!(step(10, 1, 1, &[], &[]), 2);
    }
}
