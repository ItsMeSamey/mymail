//! One control decision per requested response, independent of transport or
//! account. Only protocol names and shape cross the boundary; message bytes,
//! credentials, status prose, folders and decoded names stay with the caller.
pub fn keyword(word: &[u16], ascii: &[u8]) -> bool {
    word.len() == ascii.len() && word.iter().zip(ascii).all(|(&ch, &expected)| match ch {
        0..=127 => (ch as u8).eq_ignore_ascii_case(&expected),
        0x130 | 0x131 => expected == b'I',
        0x17f => expected == b'S',
        0x212a => expected == b'K',
        _ => false,
    })
}

// Action in the low byte, with orthogonal views of status text and code.
// A LIST can expose a delimiter for connection setup without being a usable
// mailbox listing. Never confuse an absent code with an empty bracket pair.
pub const CODE: i32 = 1 << 8;
pub const ALERT: i32 = 1 << 9;
pub const DELIMITER: i32 = 1 << 10;
pub const LIST: i32 = 1 << 11;
pub const LSUB: i32 = 1 << 12;
pub const OK: i32 = 1 << 13;
pub const COPY_UID: i32 = 1 << 14;
pub const APPEND_UID: i32 = 1 << 15;

pub struct Shape<'a> {
    pub head: &'a [u16],
    pub key: &'a [u16],
    pub tagged: bool,
    pub length: i32,
    pub children: i32,
    pub third: i32,
    pub value: i64,
}

impl Shape<'_> {
    pub fn inspect(&self) -> i32 {
        let head = |s: &[u8]| keyword(self.head, s);
        let key = |s: &[u8]| keyword(self.key, s);
        let mut flags = if self.children == 1 {
            CODE | if key(b"ALERT") && self.third >= 0 { ALERT } else { 0 }
        } else { 0 };
        if head(b"OK") {
            flags |= OK;
            if self.children > 0 && key(b"COPYUID") { flags |= COPY_UID; }
            // Legacy APPENDUID compares the code exactly, unlike COPYUID.
            if self.children >= 3 && self.key.iter().copied().eq("APPENDUID".encode_utf16()) {
                flags |= APPEND_UID;
            }
        }
        if head(b"LIST") { flags |= LIST; }
        if head(b"LSUB") { flags |= LSUB; }
        if self.length >= 4 && self.third >= 0 && head(b"LIST") { flags |= DELIMITER; }
        let action = if self.length >= 4 && (flags & (LIST | LSUB)) != 0 &&
            self.children >= 0 && matches!(self.third, -1 | 1) {
            1 // LIST/LSUB, including NIL delimiter
        } else if head(b"NAMESPACE") && self.length >= 4 && self.children > 0 {
            2 // first personal namespace
        } else if !self.tagged && head(b"CAPABILITY") {
            3
        } else if !self.tagged && head(b"ENABLED") {
            4
        } else if head(b"OK") && self.children > 0 && key(b"CAPABILITY") {
            5 // both tagged and untagged post-auth banners
        } else if self.tagged && head(b"OK") {
            if self.children > 0 && key(b"READ-ONLY") { 6 }
            else if self.children > 0 && key(b"READ-WRITE") { 7 }
            else { 8 }
        } else if !self.tagged && self.children < 0 && key(b"EXISTS") {
            9
        } else if !self.tagged && self.children < 0 && key(b"EXPUNGE") {
            10
        } else if !self.tagged && head(b"OK") && self.children > 0 {
            if key(b"UIDNEXT") { 11 }
            else if key(b"UIDVALIDITY") && (1..=i64::from(u32::MAX)).contains(&self.value) { 12 }
            else if key(b"PERMANENTFLAGS") && self.children >= 2 { 13 }
            else { 0 }
        } else { 0 };
        let text = if self.children >= 0 { 2 } else { 1 };
        flags | action | (text << 16)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;

    fn inspect(head: &str, key: &str, tagged: bool, children: i32, third: i32, value: i64) -> i32 {
        Shape {
            head: &head.encode_utf16().collect::<Vec<_>>(),
            key: &key.encode_utf16().collect::<Vec<_>>(),
            tagged, children, third, value, length: 4,
        }.inspect()
    }

    #[test]
    fn assignment_code_case_and_shape() {
        assert_ne!(inspect("Ok", "copyuid", false, 1, 0, 0) & COPY_UID, 0);
        assert_eq!(inspect("No", "COPYUID", true, 4, 0, 0) & COPY_UID, 0);
        assert_ne!(inspect("OK", "APPENDUID", true, 3, 0, 0) & APPEND_UID, 0);
        assert_eq!(inspect("OK", "appenduid", true, 3, 0, 0) & APPEND_UID, 0);
        assert_eq!(inspect("OK", "APPENDUID", true, 2, 0, 0) & APPEND_UID, 0);
    }

    #[test]
    fn generation_is_never_taken_from_a_tagged_or_invalid_response() {
        for v in [0, -1, 1, 4_294_967_295, 4_294_967_296, i64::MAX] {
            let result = inspect("Ok", "uidValidity", false, 2, 0, v);
            assert_eq!(result & 255, if (1..=4_294_967_295).contains(&v) { 12 } else { 0 });
            assert_eq!(inspect("OK", "UIDVALIDITY", true, 2, 0, v) & 255, 8);
        }
        assert_eq!(inspect("NO", "UIDVALIDITY", false, 2, 0, 42) & 255, 0);
    }

    #[test]
    fn malformed_lists_cannot_masquerade_as_empty_listings() {
        assert_eq!(inspect("LIST", "", false, 0, 2, 0) & (LIST | DELIMITER | 255), LIST | DELIMITER);
        assert_eq!(inspect("LSUB", "", false, 0, -1, 0) & (LSUB | DELIMITER | 255), LSUB | 1);
        assert_eq!(inspect("OK", "CAPABILITY", true, 2, 1, 0) & 255, 5);
        assert_eq!(inspect("OK", "ALERT", true, 1, 5, 0) & (ALERT | CODE), ALERT | CODE);
        assert_eq!(inspect("OK", "ALERT", true, 2, 5, 0) & (ALERT | CODE), 0);
    }
}
