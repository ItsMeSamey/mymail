//! Projection of an already parsed IMAP response. Unlike retrieval, count
//! commands count atoms *after* an invalid token too. Each SEARCH line has
//! its own legacy numeric prefix. Only definitive queries require canonical
//! values, exactly one SEARCH, and one positive, final tagged completion.
use super::acknowledgement::strict_search;

pub const PAGE: usize = 32;
pub const HEADER: usize = 3;
pub const WORDS: usize = HEADER + 2 * PAGE;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum Error { Invalid = -1, Incomplete = 1, Missing = 2, BadPayload = 3, Ambiguous = 4, Overflow = 5 }

/// Header: strict state, one-based source row (0 absent, -1 merge),
/// scalar or exact merge length. Row: [length:32 | canonical:1 | typed:1 |
/// event:2], followed by atom count or the first signed number. Numeric
/// payloads are visited in bounded pieces, only for maximum and uniqueness.
pub fn project(
    mode: i32, base: i32, last: bool, packet: &mut [i64],
    mut numbers: impl FnMut(usize, i32, &mut [i64]) -> bool,
) -> Result<(), Error> {
    const MERGE: i32 = 0;
    const STRICT: i32 = 1;
    const COUNT: i32 = 2;
    const FIRST: i32 = 3;
    const MAX: i32 = 4;
    const UNIQUE: i32 = 5;
    if !(MERGE..=UNIQUE).contains(&mode) || base < 0 || !(HEADER..=WORDS).contains(&packet.len())
        || (packet.len() - HEADER) % 2 != 0 { return Err(Error::Invalid); }
    let (header, entries) = packet.split_at_mut(HEADER);
    let [state, selected, value] = header else { return Err(Error::Invalid) };
    if !(0..18).contains(&*state) || !(-1..=i64::from(base)).contains(&*selected)
        || (base == 0 && (*state != 0 || *selected != 0 || *value != 0)) { return Err(Error::Invalid); }
    for (i, row) in entries.chunks_exact(2).enumerate() {
        let index = base.checked_add(i as i32 + 1).ok_or(Error::Overflow)?;
        let length = (row[0] >> 32) as i32;
        let facts = row[0] as u32;
        if length < 0 || facts > 15 { return Err(Error::Invalid); }
        let event = (facts & 3) as u16;
        let typed = facts & 4 != 0;
        if mode == STRICT {
            *state = i64::from(strict_search(*state as u16, event));
            if event == 3 { *selected = if typed && facts & 8 != 0 { i64::from(index) } else { 0 }; }
            continue;
        }
        if !typed { continue; }
        match mode {
            MERGE => {
                *selected = if *selected == 0 { i64::from(index) } else { -1 };
                *value = i64::from(i32::try_from(*value).ok()
                    .and_then(|n| n.checked_add(length)).ok_or(Error::Overflow)?);
            }
            COUNT => *value = i64::from((*value as i32).wrapping_add(row[1] as i32)),
            FIRST if length > 0 && *selected == 0 => {
                *selected = i64::from(index);
                *value = row[1];
            }
            MAX | UNIQUE if length == 1 => {
                if *selected == 0 {
                    *selected = i64::from(index);
                    *value = row[1];
                } else if mode == MAX { *value = (*value).max(row[1]); }
                else if row[1] != *value { return Err(Error::Ambiguous); }
            }
            MAX | UNIQUE if length > 1 => {
                let mut buf = [0i64; 256];
                let mut offset = 0;
                while offset < length {
                    let n = (length - offset).min(buf.len() as i32);
                    let chunk = &mut buf[..n as usize];
                    if !numbers(i, offset, chunk) { return Err(Error::Invalid); }
                    if *selected == 0 {
                        *selected = i64::from(index);
                        *value = chunk[0];
                    }
                    if mode == MAX {
                        for &uid in chunk.iter() { *value = (*value).max(uid); }
                    } else if chunk.iter().any(|uid| *uid != *value) {
                        return Err(Error::Ambiguous);
                    }
                    offset += n;
                }
            }
            _ => {}
        }
    }
    if last && mode == STRICT {
        match strict_search(*state as u16, 4) {
            0 => return Err(Error::Incomplete),
            1 => return Err(Error::Missing),
            _ if *selected == 0 => return Err(Error::BadPayload),
            _ => {}
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn strict_errors_preserve_completion_priority_across_pages() {
        let mut p = [0, 0, 0, 3, 0, 0, 0];
        project(1, 0, false, &mut p, |_, _, _| unreachable!()).unwrap();
        p[3] = 1;
        assert_eq!(project(1, 2, true, &mut p, |_, _, _| unreachable!()), Err(Error::Incomplete));
        for (search, expected) in [(3, Err(Error::BadPayload)), (7, Err(Error::BadPayload)), (15, Ok(()))] {
            let mut p = [0, 0, 0, search, 0, 1, 0];
            assert_eq!(project(1, 0, true, &mut p, |_, _, _| unreachable!()), expected);
        }
        let mut duplicate = [0, 0, 0, 15, 0, 3, 0, 1, 0];
        assert_eq!(project(1, 0, true, &mut duplicate, |_, _, _| unreachable!()), Err(Error::Missing));
    }

    #[test]
    fn signed_extremes_and_boundaries_do_not_need_a_sentinel() {
        for (mode, result) in [(4, Ok(())), (5, Err(Error::Ambiguous))] {
            let mut p = [0, 0, 0, (257i64 << 32) | 4, 0];
            let got = project(mode, 0, true, &mut p, |i, offset, block| {
                assert_eq!(i, 0);
                block.fill(if offset == 0 { i64::MIN } else { -7 });
                true
            });
            assert_eq!(got, result);
            if mode == 4 { assert_eq!(p[2], -7); }
        }
        let mut p = [0, 0, 0, 4, 5, (1i64 << 32) | 4, 2];
        project(2, 0, true, &mut p, |_, _, _| unreachable!()).unwrap();
        assert_eq!(p[2], 7);
        p[..3].fill(0);
        project(0, 0, true, &mut p, |_, _, _| unreachable!()).unwrap();
        assert_eq!(&p[..3], &[0, -1, 1]);
    }
}
