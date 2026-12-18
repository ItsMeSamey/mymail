//! One tape per live reply. The four header words hold phase, root with
//! depth, signed literal accumulator, and consumed bytes. After 32 actions
//! comes one bracket bit per nesting level. Never read past a literal or EOL.
use super::{atom, literal, quoted, search, BATCH, WINDOW};

const HEADER: usize = 4;
pub const MIN_WORDS: usize = HEADER + BATCH + 1;

const START: u8 = 0;
const STAR: u8 = 1;
const TAG: u8 = 2;
const TOKEN: u8 = 3;
const ROUTE: u8 = 4;
const OPTIONAL_CODE: u8 = 5;
const CODE: u8 = 6;
const OPTIONAL_TEXT: u8 = 7;
const TEXT: u8 = 8;
const LINE_FEED: u8 = 9;
const LIST_SPACE: u8 = 10;
const ATTRS: u8 = 11;
const BEFORE_DELIMITER: u8 = 12;
const DELIMITER: u8 = 13;
const NIL_I: u8 = 14;
const NIL_L: u8 = 15;
const BEFORE_NAME: u8 = 16;
const NAME: u8 = 17;
const LIST_CR: u8 = 18;
const QUOTED: u8 = 19;
const ESCAPED: u8 = 20;
const SIZE: u8 = 21;
const LITERAL_CR: u8 = 22;
const LITERAL_LF: u8 = 23;
const CONTINUED_ATOM: u8 = 24;
const SPLIT_EOL: u8 = 25;

const FIRST: u8 = 0;
const SECOND: u8 = 1;
const DATA: u8 = 2;
const FETCH: u8 = 3;
const SEARCH: u8 = 4;
const STATUS: u8 = 5;
const LIST: u8 = 6;
const LIST_DELIMITER: u8 = 7;
const MAILBOX: u8 = 8;
const TAGGED: u8 = 9;
const INVALID_FIRST: u8 = 10;

// [action:8 | unused:8 | end:16 | argument:32]. Text arguments are
// [start:16 | length:16] relative to the borrowed transport window.
const UNTAGGED: u8 = 1;
const TAGGED_LINE: u8 = 2;
const CONTINUE: u8 = 3;
const PART: u8 = 4;
const ATOM: u8 = 5;
const STRING: u8 = 6;
const BODY: u8 = 7;
const BEGIN: u8 = 8;
const END: u8 = 9;
const NIL: u8 = 10;
const REST: u8 = 11;
const BEGIN_SEARCH: u8 = 12;
const IDS: u8 = 13;
const INVALID_ID: u8 = 14;
const FINISH: u8 = 15;
const ERROR: u8 = 16;
const GROW: u8 = 17;
const AS_NAME: u8 = 32;
const AS_SEARCH: u8 = 64;
const FEEDBACK: u8 = 128;

struct Reader<'a> {
    phase: u8,
    root: u8,
    depth: usize,
    size: i32,
    at: usize,
    used: usize,
    events: &'a mut [i64],
    brackets: &'a mut [i64],
}

impl Reader<'_> {
    fn emit(&mut self, op: u8, argument: u32) {
        self.events[self.used] = (i64::from(op) << 56) | ((self.at as i64) << 32) | i64::from(argument);
        self.used += 1;
    }

    fn enter(&mut self, bracket: bool) {
        let word = &mut self.brackets[self.depth / 64];
        let bit = 1_i64 << (self.depth % 64);
        *word = if bracket { *word | bit } else { *word & !bit };
        self.depth += 1;
        self.phase = TOKEN;
        self.emit(BEGIN, 0);
    }

    fn end_line(&mut self) {
        match self.root {
            FIRST | TAGGED | INVALID_FIRST => self.emit(ERROR, 1),
            FETCH if self.depth > 0 => self.emit(ERROR, 4),
            // Never consume the next reply to repair a truncated control row.
            LIST | STATUS if self.depth > 0 => self.emit(ERROR, 7),
            _ => self.emit(FINISH, u32::from(self.depth > 0 && self.root == SEARCH)),
        }
    }

    fn value(&mut self, op: u8, arg: u32) -> bool {
        self.phase = TOKEN;
        let mut flags = 0;
        if self.depth == 0 {
            match self.root {
                FIRST | TAGGED | SECOND => { self.phase = ROUTE; flags = FEEDBACK; }
                MAILBOX => { self.phase = LIST_CR; flags = AS_NAME; }
                LIST_DELIMITER => self.phase = BEFORE_NAME,
                SEARCH => flags = AS_SEARCH,
                _ => {}
            }
        }
        self.emit(op | flags, arg);
        op == BODY || flags == FEEDBACK
    }

    fn route(&mut self, word: Option<&[u16]>) -> bool {
        let is = |s: &[u8]| word.is_some_and(|w| crate::imap::replies::keyword(w, s));
        self.phase = TOKEN;
        if self.root == SECOND {
            self.root = if is(b"FETCH") { FETCH } else { DATA };
        } else if word.is_none() {
            self.emit(ERROR, 1);
            return false;
        } else if crate::imap::session::STATUS.iter().any(|token| is(token.as_bytes())) {
            self.root = STATUS;
            self.phase = OPTIONAL_CODE;
        } else if is(b"LIST") || is(b"LSUB") {
            self.root = LIST;
            self.phase = LIST_SPACE;
        } else if self.root == FIRST && is(b"SEARCH") {
            self.root = SEARCH;
            self.emit(BEGIN_SEARCH, 0);
        } else {
            self.root = if self.root == TAGGED { DATA } else { SECOND };
        }
        true
    }

    fn run(&mut self, buf: &mut [u8], word: Option<&[u16]>) {
        if self.phase == ROUTE && !self.route(word) { return; }
        let mut batch = [0_i64; BATCH];
        while self.at < buf.len() && self.used < BATCH {
            let start = self.at;
            let b = buf[start];
            let text = |len: usize| ((start as u32) << 16) | len as u32;
            macro_rules! expect {
                ($byte:expr, $phase:expr) => {{
                    self.at += 1;
                    if b != $byte {
                        self.emit(ERROR, 0x10000 | (u32::from($byte) << 8) | u32::from(b));
                        return;
                    }
                    self.phase = $phase;
                }};
            }
            match self.phase {
                START => match b {
                    b'+' => { self.at += 1; self.phase = OPTIONAL_TEXT; self.emit(CONTINUE, 0); }
                    b'*' => { self.at += 1; self.phase = STAR; }
                    _ => self.phase = TAG,
                },
                STAR => { expect!(b' ', TOKEN); self.emit(UNTAGGED, 0); }
                TAG | TEXT => {
                    let tag = self.phase == TAG;
                    let delimiter = if tag { b' ' } else { b'\r' };
                    let slice = &buf[start..];
                    let len = slice.iter().position(|&v| v == delimiter).unwrap_or(slice.len());
                    self.at += len;
                    if len == slice.len() { self.emit(PART, text(len)); }
                    else {
                        self.at += 1;
                        if tag {
                            self.root = TAGGED;
                            self.phase = TOKEN;
                            self.emit(TAGGED_LINE, text(len));
                        } else {
                            self.phase = LINE_FEED;
                            self.emit(REST, text(len));
                        }
                    }
                }
                OPTIONAL_CODE | OPTIONAL_TEXT => {
                    self.at += usize::from(b == b' ');
                    self.phase = if self.phase == OPTIONAL_CODE { CODE } else { TEXT };
                }
                CODE => {
                    if b == b'[' { self.at += 1; self.enter(true); } else { self.phase = TEXT; }
                }
                LIST_SPACE => expect!(b' ', ATTRS),
                ATTRS => { expect!(b'(', TOKEN); self.enter(false); }
                BEFORE_DELIMITER => expect!(b' ', DELIMITER),
                DELIMITER => {
                    self.root = LIST_DELIMITER;
                    if b == b'"' { self.at += 1; self.phase = QUOTED; }
                    else { expect!(b'N', NIL_I); }
                }
                NIL_I => expect!(b'I', NIL_L),
                NIL_L => { expect!(b'L', BEFORE_NAME); self.emit(NIL, 0); }
                BEFORE_NAME => { expect!(b' ', NAME); self.root = MAILBOX; }
                LIST_CR => expect!(b'\r', LINE_FEED),
                LINE_FEED => { expect!(b'\n', START); self.emit(FINISH, 0); return; }
                QUOTED | ESCAPED => {
                    // Never compact bytes beyond a host action that could fail.
                    if self.used != 0 { return; }
                    let span = quoted(&mut buf[start..], self.phase == ESCAPED);
                    self.at += (span & 0xffff) as usize;
                    let n = text((span >> 32) as usize);
                    match (span >> 16) & 0xffff {
                        0 => if self.value(STRING, n) { return; },
                        more => {
                            self.phase = if more == super::ESCAPED { ESCAPED } else { QUOTED };
                            self.emit(PART, n);
                        }
                    }
                }
                SIZE => {
                    let Some(span) = literal(&buf[start..], self.size) else {
                        self.emit(ERROR, 2);
                        return;
                    };
                    self.size = (span >> 32) as i32;
                    self.at += (span & 0xffff) as usize;
                    if span & 0xffff0000 == 0 { self.phase = LITERAL_CR; }
                }
                LITERAL_CR => expect!(b'\r', LITERAL_LF),
                LITERAL_LF => {
                    expect!(b'\n', TOKEN);
                    self.value(BODY, self.size as u32);
                    return;
                }
                SPLIT_EOL => { expect!(b'\n', TOKEN); self.end_line(); return; }
                TOKEN | NAME if matches!(b, b'"' | b'{') => {
                    self.at += 1;
                    self.size = -1;
                    self.phase = if b == b'"' { QUOTED } else { SIZE };
                }
                TOKEN if matches!(b, b' ' | b'\t') => self.at += 1,
                TOKEN if b == b'\r' => { self.at += 1; self.phase = SPLIT_EOL; }
                TOKEN if b == b'\n' => { self.at += 1; self.end_line(); return; }
                TOKEN if matches!(b, b'(' | b'[') => {
                    if self.depth / 64 == self.brackets.len() {
                        self.emit(GROW, 0);
                        return;
                    }
                    if self.root == FIRST || self.root == TAGGED { self.root = INVALID_FIRST; }
                    self.at += 1;
                    self.enter(b == b'[');
                }
                TOKEN if matches!(b, b')' | b']') => {
                    self.at += 1;
                    if self.depth == 0 {
                        if self.root == FETCH { self.emit(ERROR, 5); return; }
                        if self.root == SEARCH { self.emit(INVALID_ID, 0); }
                        continue;
                    }
                    self.depth -= 1;
                    let bit = 1_i64 << (self.depth % 64);
                    let bracket = self.brackets[self.depth / 64] & bit != 0;
                    if bracket != (b == b']') { self.emit(ERROR, 3); return; }
                    if self.depth == 0 {
                        match self.root {
                            STATUS => self.phase = OPTIONAL_TEXT,
                            LIST => self.phase = BEFORE_DELIMITER,
                            SECOND => self.root = DATA,
                            INVALID_FIRST => { self.emit(ERROR, 1); return; }
                            _ => {}
                        }
                    }
                    self.emit(END, u32::from(self.depth == 0 && self.root == SEARCH));
                }
                NAME | TOKEN | CONTINUED_ATOM => {
                    if self.phase == TOKEN && self.depth == 0 && self.root == SEARCH {
                        let n = search(&buf[start..], &mut batch);
                        if n > 0 {
                            if self.used + n > BATCH { return; }
                            self.at += batch[0] as usize;
                            self.emit(IDS, (n - 1) as u32);
                            self.events[self.used..self.used + n - 1].copy_from_slice(&batch[1..n]);
                            self.used += n - 1;
                            continue;
                        }
                    }
                    let (n, more) = atom(&buf[start..], self.root == MAILBOX);
                    self.at += n;
                    if self.phase != CONTINUED_ATOM && n == 0 { self.emit(ERROR, 6); return; }
                    if more {
                        self.phase = CONTINUED_ATOM;
                        self.emit(PART, text(n));
                    } else if self.phase == TOKEN && self.depth == 0 &&
                        matches!(self.root, FIRST | TAGGED | SECOND) && self.used + 2 <= BATCH {
                        // The normal case requires no second JNI trip to identify
                        // the verb. Only split, quoted or literal markers need feedback.
                        let mut token = [0u16; 7];
                        let width = if n > token.len() { 0 } else { n };
                        for (ch, &byte) in token.iter_mut().zip(&buf[start..start + width]) {
                            *ch = u16::from(byte);
                        }
                        self.emit(ATOM, text(n));
                        if !self.route(Some(&token[..width])) { return; }
                    } else if self.value(ATOM, text(n)) { return; }
                }
                _ => { self.emit(ERROR, 1); return; }
            }
        }
    }
}

/// No allocation or callback during the bounded borrow. A negative result
/// means invalid adapter state.
pub fn decode(buf: &mut [u8], word: Option<&[u16]>, tape: &mut [i64]) -> i32 {
    if buf.is_empty() || buf.len() > WINDOW || tape.len() < MIN_WORDS { return -1; }
    let (header, rest) = tape.split_at_mut(HEADER);
    let (events, brackets) = rest.split_at_mut(BATCH);
    let Ok(depth) = usize::try_from(header[1] >> 8) else { return -1 };
    if depth > brackets.len().saturating_mul(64) || header[0] < 0 || header[0] > i64::from(SPLIT_EOL) ||
        (depth > 0 && !matches!(header[0] as u8,
            TOKEN | CONTINUED_ATOM | QUOTED | ESCAPED | SIZE | LITERAL_CR | LITERAL_LF | SPLIT_EOL)) {
        return -1;
    }
    let mut reader = Reader {
        phase: header[0] as u8, root: header[1] as u8, depth, size: header[2] as i32,
        at: 0, used: 0, events, brackets,
    };
    reader.run(buf, word);
    header[0] = i64::from(reader.phase);
    header[1] = ((reader.depth as i64) << 8) | i64::from(reader.root);
    header[2] = i64::from(reader.size);
    header[3] = reader.at as i64;
    reader.used as i32
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::{vec, vec::Vec};

    // Emulate a windowed host: compacted fields are copied only at their
    // receipt. Opaque bodies bypass the parser; resume at the first byte after.
    fn line(bytes: &[u8], width: usize) -> (Vec<(u8, Vec<u8>)>, usize) {
        let mut data = bytes.to_vec();
        let mut at = 0;
        let mut tape = vec![0; MIN_WORDS];
        let mut events = Vec::new();
        let mut fragment = Vec::new();
        let mut hint: Option<Vec<u16>> = None;
        for _ in 0..bytes.len() * 4 + 1 {
            let end = (at + width).min(bytes.len());
            let count = decode(&mut data[at..end], hint.as_deref(), &mut tape);
            assert!((0..=BATCH as i32).contains(&count));
            assert!(count > 0 || tape[3] > 0);
            hint = None;
            let mut literal = 0;
            let mut i = HEADER;
            while i < HEADER + count as usize {
                let event = tape[i] as u64;
                let flags = (event >> 56) as u8;
                let op = flags & 31;
                let arg = event as u32 as usize;
                let cursor = at + ((event >> 32) as usize & 0xffff);
                assert!(cursor <= end);
                match op {
                    PART | TAGGED_LINE | ATOM | STRING | REST | BODY => {
                        if op == BODY {
                            assert_eq!(i + 1, HEADER + count as usize);
                            assert_eq!(cursor, at + tape[3] as usize);
                            fragment.extend_from_slice(&data[cursor..cursor + arg]);
                            literal = arg;
                        } else {
                            let begin = at + (arg >> 16);
                            fragment.extend_from_slice(&data[begin..begin + (arg & 0xffff)]);
                        }
                        if flags & FEEDBACK != 0 {
                            hint = Some(fragment.iter().copied().map(u16::from).collect());
                        }
                        if op != PART {
                            events.push((flags & !FEEDBACK, core::mem::take(&mut fragment)));
                        }
                    }
                    IDS => {
                        for &uid in &tape[i + 1..i + 1 + arg] {
                            use alloc::string::ToString;
                            events.push((ATOM | AS_SEARCH, uid.to_string().into_bytes()));
                        }
                        i += arg;
                    }
                    GROW => tape.resize(tape.len() * 2, 0),
                    FINISH | ERROR => {
                        events.push((op, (arg as u32).to_le_bytes().to_vec()));
                        return (events, cursor);
                    }
                    _ => events.push((op, Vec::new())),
                }
                i += 1;
            }
            at += tape[3] as usize + literal;
        }
        panic!("decoder stalled")
    }

    #[test]
    fn split_fields_lists_quotes_and_literals_never_take_the_following_reply() {
        for prefix in [
            b"* 1 FETCH (UID 7 BODY[TEXT] {4}\r\nA\r\nB FLAGS (\\Seen))\r\n".as_slice(),
            b"* OK [CAPABILITY IMAP4rev1 (LIST)] {123} [not a code]\r\n",
            b"* LIST (\\NoSelect) NIL [name]\r\n",
            b"* LSUB () \"/\" \"quoted\\\"title\"\r\n",
            b"* LIST () \"/\" {5}\r\nInbox\r\n",
            b"* SEARCH 1 2 4294967295 01 7 ] 9 (nested 9) 10\r\n",
            b"+ challenge {unknown}\r\n",
            b"* ] 3 EXISTS )\n",
            b"* STATUS (partial\r\n",
            b"TAG NO [ALERT] {4}\r\n",
        ] {
            let wire = [prefix, b"NEXT OK\r\n"].concat();
            let expected = line(&wire, WINDOW);
            assert_eq!(expected.1, prefix.len());
            assert_eq!(expected.0.last().unwrap().0, FINISH);
            for width in 1..=prefix.len() { assert_eq!(line(&wire, width), expected); }
        }
    }

    #[test]
    fn structure_batches_spacing_and_stops_at_literal_or_quote() {
        let mut tape = [0; MIN_WORDS];
        let mut wire = *b"* 12 FETCH (UID 7 BODY[TEXT] {4}\r\nA\r\nBTAG OK\r\n";
        let original = wire;
        let count = decode(&mut wire, None, &mut tape);
        assert_eq!(count, 11);
        let mut ops = [0u8; 11];
        for (op, &entry) in ops.iter_mut().zip(&tape[HEADER..]) { *op = (entry >> 56) as u8; }
        assert_eq!(ops, [UNTAGGED, ATOM, ATOM, BEGIN, ATOM, ATOM, ATOM, BEGIN, ATOM, END, BODY]);
        assert_eq!(&wire[tape[3] as usize..], b"A\r\nBTAG OK\r\n");
        assert_eq!(wire, original);

        let mut tape = [0; MIN_WORDS];
        let mut quoted = *b"* 1  2\t123 [foo] \"a\\\"b\"\r\n";
        let original = quoted;
        assert_eq!(decode(&mut quoted, None, &mut tape), 7);
        assert_eq!(&quoted[tape[3] as usize..], b"a\\\"b\"\r\n");
        assert_eq!(quoted, original);
    }

    #[test]
    fn strict_errors_stop_at_exact_byte() {
        for (prefix, code) in [
            (b"* 1 FETCH (UID 2]".as_slice(), 3u32),
            (b"* 1 FETCH UID 2 )", 5),
            (b"* 1 FETCH (UID 2\r\n", 4),
            (b"* 3 EXISTS\rX", 0x10a58),
            (b"* 3 EXISTS \x00", 6),
            (b"* OK [ALERT\r\n", 7),
            (b"* LIST (broken\r\n", 7),
        ] {
            let wire = [prefix, b"NEXT OK\r\n"].concat();
            for width in 1..=wire.len() {
                let (events, n) = line(&wire, width);
                assert_eq!(n, prefix.len() - usize::from(code == 6));
                assert_eq!(events.last(), Some(&(ERROR, code.to_le_bytes().to_vec())));
            }
        }
    }

    #[test]
    fn nested_stack_growth_and_full_search_batches_make_progress() {
        let deep = [b"* STATUS ".as_slice(), &b"([".repeat(85), b"token", &b"])".repeat(85), b"\r\n"].concat();
        let ids = [b"* SEARCH".as_slice(), &b" 45".repeat(3 * BATCH), b"\r\n"].concat();
        for row in [deep, ids] {
            let expected = line(&row, WINDOW);
            assert_eq!(expected.1, row.len());
            assert_eq!(expected.0.last().unwrap().0, FINISH);
            for width in [1, 2, 7, 31, 64] { assert_eq!(line(&row, width), expected); }
        }
    }
}
