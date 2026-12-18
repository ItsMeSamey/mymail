//! Streaming SMTP replies. The transport lends a window, retains its own
//! text bytes and consumes exactly the indicated prefix. Leave CRLF to the
//! reader so a rejected line still leaves the original delimiter unread.
use super::{parse, Field, Reply, Token};

#[repr(i32)]
enum AuthPlanV1 {
    NoAuth = 0,
    Plain = 1,
    Login = 2,
    CramMd5 = 3,
    OAuthBearer = 4,
    XOAuth2 = 5,
    External = 6,
    MissingPlain = -1,
    MissingCramMd5 = -2,
    MissingOAuth = -3,
    MissingExternal = -4,
    NoOAuthProvider = -5,
    Invalid = -6,
}

/// Post-EHLO mechanism admission. This selects a host effect only and never
/// initiates authentication, accesses credentials, or selects TLS.
pub const fn auth_plan_v1(mode: i32, facts: i32) -> i32 {
    use AuthPlanV1::*;

    const PLAIN: i32 = 1 << 0;
    const LOGIN: i32 = 1 << 1;
    const CRAM_MD5: i32 = 1 << 2;
    const OAUTH_BEARER: i32 = 1 << 3;
    const XOAUTH2: i32 = 1 << 4;
    const EXTERNAL: i32 = 1 << 5;
    const HAS_OAUTH_PROVIDER: i32 = 1 << 6;
    const FACTS: i32 = PLAIN | LOGIN | CRAM_MD5 | OAUTH_BEARER | XOAUTH2 | EXTERNAL | HAS_OAUTH_PROVIDER;

    if facts & !FACTS != 0 {
        return Invalid as i32;
    }
    let plan = match mode {
        0 => NoAuth,
        1 if facts & PLAIN != 0 => Plain,
        1 if facts & LOGIN != 0 => Login,
        1 => MissingPlain,
        2 if facts & CRAM_MD5 != 0 => CramMd5,
        2 => MissingCramMd5,
        3 if facts & HAS_OAUTH_PROVIDER == 0 => NoOAuthProvider,
        3 if facts & OAUTH_BEARER != 0 => OAuthBearer,
        3 if facts & XOAUTH2 != 0 => XOAuth2,
        3 => MissingOAuth,
        4 if facts & EXTERNAL != 0 => External,
        4 => MissingExternal,
        _ => Invalid,
    };
    plan as i32
}

#[cfg(test)]
mod auth_plan_v1_tests {
    use super::auth_plan_v1;

    #[test]
    fn prefers_plain_over_login_but_accepts_login_alone() {
        assert_eq!(auth_plan_v1(1, 3), 1);
        assert_eq!(auth_plan_v1(1, 2), 2);
        assert_eq!(auth_plan_v1(1, 0), -1);
    }

    #[test]
    fn missing_oauth_provider_takes_precedence_over_advertised_capabilities() {
        assert_eq!(auth_plan_v1(3, 0), -5);
        assert_eq!(auth_plan_v1(3, 24), -5);
        assert_eq!(auth_plan_v1(3, 64 | 24), 4);
        assert_eq!(auth_plan_v1(3, 64 | 16), 5);
        assert_eq!(auth_plan_v1(3, 64), -3);
    }

    #[test]
    fn rejects_unknown_facts_and_modes() {
        assert_eq!(auth_plan_v1(1, 128 | 1), -6);
        assert_eq!(auth_plan_v1(1, -1), -6);
        assert_eq!(auth_plan_v1(5, 0), -6);
    }
}

pub const WIDTH: usize = 20;
pub type State = [i32; WIDTH];
const CODE: usize = 1;
const LINE: usize = 2;
const USED: usize = 3;
const TEXT: usize = 4;
const OFFENDING: usize = 5;
const UNUSUAL: usize = 6;
const NON_ASCII: usize = 7;
const ENHANCED: usize = 8;
const STORED: usize = 9;
const PREFIX: usize = 10;

#[repr(i32)]
#[derive(Debug, PartialEq, Eq)]
pub enum Step { Invalid = -1, More, Complete, Mismatch, Unsupported, Unexpected }

/// A fresh state is zero-filled. Mode 1 selects EHLO only for a 250 reply;
/// mode 2 probes enhanced codes. Expected zero starts a new response.
pub fn scan(s: &mut State, mode: i32, expected: i32, bytes: &[u8]) -> Step {
    if !(0..=2).contains(&mode) || !(0..=4).contains(&s[0])
        || !(0..=999).contains(&s[CODE]) || !(0..=10).contains(&s[STORED])
        || bytes.is_empty() || bytes.len() > 4096
    {
        return Step::Invalid;
    }
    s[USED] = 0;
    s[TEXT] = 0;
    s[UNUSUAL] = 0;
    for (i, &b) in bytes.iter().enumerate() {
        if s[0] < 3 {
            let field = [Field::Hundreds, Field::Tens, Field::Units][s[0] as usize];
            s[USED] += 1;
            s[TEXT] = s[USED];
            let digit = match field.parse(b) {
                Token::Digit(d) => d,
                Token::UnusualSecond(d) => {
                    s[UNUSUAL] = i32::from(d);
                    d
                }
                Token::UnsupportedFirst(d) => {
                    s[OFFENDING] = i32::from(d);
                    return Step::Unsupported;
                }
                _ => {
                    s[OFFENDING] = i32::from(b);
                    return Step::Unexpected;
                }
            };
            s[CODE] = s[CODE] * 10 + i32::from(digit);
            s[0] += 1;
            if s[0] == 3 && expected != 0 && s[CODE] != expected {
                return Step::Mismatch;
            }
            continue;
        }
        if s[0] == 3 {
            let field = if mode == 1 && s[CODE] == 250 { Field::HelloSeparator } else { Field::ReplySeparator };
            s[LINE] = match field.parse(b) {
                Token::Bare => {
                    s[LINE] = 1;
                    return Step::Complete;
                }
                Token::Last => 2,
                Token::More => 3,
                _ => {
                    s[OFFENDING] = i32::from(b);
                    return Step::Unexpected;
                }
            };
            s[0] = 4;
            s[USED] += 1;
            s[TEXT] = s[USED];
            continue;
        }
        if b == b'\r' {
            let class = Reply::classify(s[CODE]).wire_v1() >> 4;
            if mode == 2 && class != 0 {
                let mut prefix = [0u8; 10];
                for (dst, src) in prefix.iter_mut().zip(&s[PREFIX..]) { *dst = *src as u8; }
                s[ENHANCED] = parse(i32::from(class), &prefix[..s[STORED] as usize])
                    .unwrap_or_else(|error| error);
            }
            return Step::Complete;
        }
        if mode == 2 && s[STORED] < 10 {
            let slot = PREFIX + s[STORED] as usize;
            s[slot] = i32::from(b);
            s[STORED] += 1;
        }
        if !matches!(b, b'\t' | 32..=126) { s[NON_ASCII] = 1; }
        s[USED] = i as i32 + 1;
    }
    Step::More
}

// responseV1 carries the unchanged line window receipt followed by response
// state. Only the bounded enhanced prefix survives a window; no text buffer,
// pointer or protocol handle does. A new response starts with all zeros;
// only a MORE_LINE receipt may be resumed, after the transport consumes CRLF.
pub const RESPONSE_WIDTH: usize = WIDTH + 7;
pub type ReplyState = [i32; RESPONSE_WIDTH];
const EXPECTED: usize = 0;
const PREVIOUS: usize = 1;
const TEXT_BYTES: usize = 2;
const ACTIONS: usize = 3;
const STATUS: usize = 4;
const STATUS_CLASS: usize = 5;
const MODE: usize = 6;

const COMPLETE_LINE: i32 = 1;
const MORE_LINE: i32 = 1 << 1;
const KEEP_TEXT: i32 = 1 << 2;
const EHLO_KEYWORD: i32 = 1 << 3;
const WARN_EMPTY: i32 = 1 << 4;
const WARN_NON_ASCII: i32 = 1 << 5;
const WARN_ENHANCED: i32 = 1 << 6;
const REJECT_EHLO_EMPTY: i32 = 1 << 7;
const REJECT_STATUS: i32 = 1 << 8;
const REJECT_LEXICAL: i32 = 1 << 9;
const REJECT: i32 = REJECT_EHLO_EMPTY | REJECT_STATUS | REJECT_LEXICAL;

pub fn scan_reply(state: &mut ReplyState, mode: i32, bytes: &[u8]) -> Step {
    if !(0..=2).contains(&mode) || bytes.is_empty() || bytes.len() > 4096 {
        return Step::Invalid;
    }
    let (raw, reply) = state.split_at_mut(WIDTH);
    let Ok(line) = <&mut State>::try_from(raw) else { return Step::Invalid; };
    if (reply[MODE] != 0 && reply[MODE] != mode + 1) || reply[ACTIONS] & REJECT != 0 {
        return Step::Invalid;
    }
    reply[MODE] = mode + 1;
    if reply[ACTIONS] & COMPLETE_LINE != 0 {
        if reply[ACTIONS] & MORE_LINE == 0 { return Step::Invalid; }
        reply[EXPECTED] = line[CODE];
        reply[PREVIOUS] = reply[STATUS];
        reply[TEXT_BYTES..MODE].fill(0);
        line.fill(0);
    }

    let step = scan(line, mode, reply[EXPECTED], bytes);
    if !matches!(step, Step::More | Step::Complete) {
        reply[ACTIONS] = REJECT_LEXICAL;
        return step;
    }
    // Prefix removal consumes at most ten bytes; eleven proves visible text
    // regardless of how many windows a line spans. Do not count an unbounded line.
    reply[TEXT_BYTES] = reply[TEXT_BYTES].saturating_add(line[USED] - line[TEXT]).min(11);
    if step == Step::Complete { finish_line(line, reply, mode); }
    step
}

fn finish_line(line: &State, reply: &mut [i32], mode: i32) {
    let more = line[LINE] == 3;
    let mut actions = COMPLETE_LINE | if more { MORE_LINE } else { 0 };
    if line[LINE] == 1 {
        // Code-only last lines were accepted without re-probing an enhanced
        // status. Keep the preceding status and do not add empty text.
        reply[STATUS] = reply[PREVIOUS];
    } else if mode == 1 && line[CODE] == 250 {
        actions |= if reply[EXPECTED] == 0 { KEEP_TEXT }
            else if reply[TEXT_BYTES] == 0 { REJECT_EHLO_EMPTY }
            else { KEEP_TEXT | EHLO_KEYWORD };
    } else {
        let class = if mode == 2 { i32::from(Reply::classify(line[CODE]).wire_v1() >> 4) }
            else { 0 };
        let enhanced = line[ENHANCED];
        reply[STATUS_CLASS] = class;
        if class != 0 {
            if enhanced < 0 {
                actions |= WARN_ENHANCED;
            } else {
                // The amount removed is not part of status identity. A padded
                // code and its short version compare equal.
                reply[STATUS] = (class << 20) | (enhanced & 0x000f_ffff);
            }
        }
        if reply[EXPECTED] != 0 && reply[PREVIOUS] != reply[STATUS] {
            actions |= REJECT_STATUS;
        } else {
            let has_text = reply[TEXT_BYTES] > (enhanced.max(0) >> 20);
            if more || has_text { actions |= KEEP_TEXT; }
            if !has_text { actions |= WARN_EMPTY; }
            else if line[NON_ASCII] != 0 { actions |= WARN_NON_ASCII; }
        }
    }
    reply[ACTIONS] = actions;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn enhanced_line_is_independent_of_window_boundaries() {
        let wire = b"550-5.12.003 mail\r\n250 next\r\n";
        for width in 1..=wire.len() {
            let mut s = [0; WIDTH];
            let mut at = 0;
            let mut text = alloc::vec::Vec::new();
            loop {
                let bytes = &wire[at..(at + width).min(wire.len())];
                let step = scan(&mut s, 2, 550, bytes);
                text.extend_from_slice(&bytes[s[TEXT] as usize..s[USED] as usize]);
                at += s[USED] as usize;
                if step == Step::Complete { break; }
                assert_eq!(step, Step::More);
                assert_ne!(s[USED], 0);
            }
            assert_eq!(s[LINE], 3);
            assert_eq!(s[ENHANCED], (9 << 20) | (12 << 10) | 3);
            assert_eq!(text.as_slice(), b"5.12.003 mail");
            assert_eq!(&wire[at..], b"\r\n250 next\r\n");
        }
    }

    #[test]
    fn separators_and_code_errors_preserve_the_stream_cursor() {
        for (wire, mode, expected, result, consumed) in [
            (b"250\r".as_slice(), 1, 0, Step::Unexpected, 3),
            (b"500\r", 1, 0, Step::Complete, 3),
            (b"250-abc", 0, 550, Step::Mismatch, 3),
            (b"610", 0, 0, Step::Unsupported, 1),
            (b"20x", 0, 0, Step::Unexpected, 3),
            (b"200\n", 0, 0, Step::Unexpected, 3),
        ] {
            let mut s = [0; WIDTH];
            assert_eq!(scan(&mut s, mode, expected, wire), result);
            assert_eq!(s[USED], consumed);
        }
    }

    fn next_line(state: &mut ReplyState, mode: i32, wire: &[u8], cursor: &mut usize, width: usize)
        -> (Step, alloc::vec::Vec<u8>)
    {
        let mut text = alloc::vec::Vec::new();
        loop {
            let window = &wire[*cursor..(*cursor + width).min(wire.len())];
            let step = scan_reply(state, mode, window);
            let end = state[USED] as usize;
            text.extend_from_slice(&window[state[TEXT] as usize..end]);
            *cursor += end;
            if step != Step::More {
                if state[ENHANCED] > 0 { drop(text.drain(..(state[ENHANCED] >> 20) as usize)); }
                return (step, text);
            }
            assert!(end > 0);
        }
    }

    #[test]
    fn response_status_ignores_prefix_width_and_survives_bare_final_line() {
        let wire = b"550-5.002.001 first\r\n550-5.2.1 second\r\n550\r\n250 OK\r\n";
        for width in 1..=wire.len() {
            let mut state = [0; RESPONSE_WIDTH];
            let mut cursor = 0;
            for expected in [b"first".as_slice(), b"second", b""] {
                let (step, text) = next_line(&mut state, 2, wire, &mut cursor, width);
                assert_eq!(step, Step::Complete);
                assert_eq!(text.as_slice(), expected);
                assert_eq!(&wire[cursor..cursor + 2], b"\r\n");
                assert_eq!(state[WIDTH + STATUS], (5 << 20) | (2 << 10) | 1);
                assert_eq!(state[WIDTH + ACTIONS], if expected.is_empty() { COMPLETE_LINE }
                    else { COMPLETE_LINE | MORE_LINE | KEEP_TEXT });
                cursor += 2;
            }
            assert_eq!(&wire[cursor..], b"250 OK\r\n");
            // A terminal reply receipt is not another response. A new reader
            // explicitly starts fresh without consuming the next response.
            assert_eq!(scan_reply(&mut state, 0, &wire[cursor..]), Step::Invalid);
            assert_eq!(scan_reply(&mut state, 2, &wire[cursor..]), Step::Invalid);
        }
    }

    #[test]
    fn reject_at_same_byte_as_legacy_multiline_reply() {
        for (mode, wire, expected, actions, unread) in [
            (0, b"200-first\r\n550 second\r\n".as_slice(), Step::Mismatch,
                REJECT_LEXICAL, b' '),
            (2, b"550-5.2.1 first\r\n550 Mailbox unavailable\r\n",
                Step::Complete, COMPLETE_LINE | WARN_ENHANCED | REJECT_STATUS, b'\r'),
            (1, b"250-\r\n250 \r\n", Step::Complete, COMPLETE_LINE | REJECT_EHLO_EMPTY, b'\r'),
        ] {
            for width in 1..=wire.len() {
                let mut state = [0; RESPONSE_WIDTH];
                let mut cursor = 0;
                assert_eq!(next_line(&mut state, mode, wire, &mut cursor, width).0, Step::Complete);
                assert_eq!(state[WIDTH + ACTIONS], COMPLETE_LINE | MORE_LINE | KEEP_TEXT);
                assert_eq!(&wire[cursor..cursor + 2], b"\r\n");
                cursor += 2;
                assert_eq!(next_line(&mut state, mode, wire, &mut cursor, width).0, expected);
                assert_eq!(state[WIDTH + ACTIONS], actions);
                assert_eq!(wire[cursor], unread);
                let failed = state;
                assert_eq!(scan_reply(&mut state, mode, &wire[cursor..]), Step::Invalid);
                assert_eq!(state, failed);
            }
        }
    }

    #[test]
    fn text_diagnostics_distinguish_enhanced_empty_from_visible_bytes() {
        for (wire, actions) in [
            (b"550 5.012.001 \r\n".as_slice(), COMPLETE_LINE | WARN_EMPTY),
            (b"550 5.012.001 \xff\r\n", COMPLETE_LINE | KEEP_TEXT | WARN_NON_ASCII),
            (b"550 invalid code\r\n", COMPLETE_LINE | KEEP_TEXT | WARN_ENHANCED),
            (b"550-\r\n", COMPLETE_LINE | MORE_LINE | KEEP_TEXT | WARN_ENHANCED | WARN_EMPTY),
        ] {
            for width in 1..=wire.len() {
                let mut state = [0; RESPONSE_WIDTH];
                let mut cursor = 0;
                assert_eq!(next_line(&mut state, 2, wire, &mut cursor, width).0, Step::Complete);
                assert_eq!(state[WIDTH + ACTIONS], actions);
                assert_eq!(&wire[cursor..], b"\r\n");
            }
        }
    }
}
