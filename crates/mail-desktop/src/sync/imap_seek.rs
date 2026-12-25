use super::{invalid, number, record, response_code, status, word, Wire};
use std::io::{self, Read, Write};

fn changed() -> io::Error {
    io::Error::new(
        io::ErrorKind::Interrupted,
        "Mailbox changed during UID discovery",
    )
}

// Sequence numbers are stable only while membership is unchanged.
fn fetch<S: Read + Write>(
    wire: &mut Wire<'_, S>,
    exists: u32,
    lo: u32,
    hi: u32,
    epoch: u32,
) -> io::Result<[u32; 32]> {
    let out = wire.reader.get_mut();
    if lo == hi {
        write!(out, "M3 FETCH {lo} (UID)\r\n")?;
    } else {
        write!(out, "M3 FETCH {lo}:{hi} (UID)\r\n")?;
    }
    out.flush()?;
    let mut uids = [0; 32];
    loop {
        let line = wire.line()?;
        let mut validity = None;
        response_code(&line, &mut validity, &mut None)?;
        if validity.is_some_and(|v| v != epoch) {
            return Err(changed());
        }
        if status(&line, b"M3")? {
            break;
        }
        let mut s = line.as_slice();
        word(&mut s);
        let count = word(&mut s);
        let kind = word(&mut s);
        if kind.eq_ignore_ascii_case(b"EXPUNGE")
            || (kind.eq_ignore_ascii_case(b"EXISTS") && number(count)? != exists)
        {
            return Err(changed());
        }
        if let Some(r) = record(wire, &line)? {
            if r.seq > exists {
                return Err(changed());
            }
            if let Some(uid) = r.uid {
                if uid == 0 {
                    return Err(invalid());
                }
                if (lo..=hi).contains(&r.seq) {
                    let slot = &mut uids[(r.seq - lo) as usize];
                    if *slot != 0 && *slot != uid {
                        return Err(changed());
                    }
                    *slot = uid;
                }
            }
        }
    }
    let slice = &uids[..=(hi - lo) as usize];
    if slice[0] == 0 || slice.windows(2).any(|p| p[0] >= p[1]) {
        return Err(changed());
    }
    Ok(uids)
}

pub(super) fn range<S: Read + Write>(
    wire: &mut Wire<'_, S>,
    exists: u32,
    prev: u32,
    last: u32,
    epoch: u32,
) -> io::Result<Option<(u32, u32)>> {
    if exists == 0 || prev >= last {
        return Ok(None);
    }
    let mut start = 1;
    let mut lower = 0;
    let mut upper = None;
    if prev != 0 {
        let mut end = exists;
        while start <= end {
            let mid = start + (end - start) / 2;
            let uid = fetch(wire, exists, mid, mid, epoch)?[0];
            if uid <= lower || upper.is_some_and(|(_, u)| uid >= u) {
                return Err(changed());
            }
            if uid <= prev {
                if mid == exists {
                    return Ok(None);
                }
                lower = uid;
                start = mid + 1;
            } else {
                upper = Some((mid, uid));
                end = mid - 1;
            }
        }
    }
    let hi = start.saturating_add(31).min(exists);
    if start == hi {
        if let Some((index, uid)) = upper {
            if index != start {
                return Err(changed());
            }
            return Ok((uid <= last).then_some((uid, last)));
        }
    }
    let uids = fetch(wire, exists, start, hi, epoch)?;
    if uids[0] <= prev || upper.is_some_and(|p| p != (start, uids[0])) {
        return Err(changed());
    }
    if uids[0] > last {
        return Ok(None);
    }
    let tail = uids[(hi - start) as usize];
    Ok(Some((
        uids[0],
        if hi == exists { last } else { tail.min(last) },
    )))
}
