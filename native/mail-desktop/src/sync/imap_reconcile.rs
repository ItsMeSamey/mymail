//! Snapshot mutable flags and confirm remote membership for an exact set of
//! locally mirrored message UIDs. No sequence-number deletion inference.
use super::{examine, invalid, number, record, response_code, status, trim, word, Wire};
use std::fmt::Write as _;
use std::io::{self, BufReader, Read, Write};

pub const MAX_UIDS: usize = 32;

#[derive(Debug, PartialEq, Eq)]
pub enum FlagsSnapshot {
    /// Only the requested UIDs omitted from this complete result were absent.
    Matched(Vec<(u32, u8)>),
    /// Confirmed by a successful EXAMINE; hand off to epoch replacement.
    EpochChanged,
}

fn changed() -> io::Error {
    io::Error::new(
        io::ErrorKind::Interrupted,
        "Mailbox changed during flag reconciliation",
    )
}

/// The account, selected mailbox and epoch must match the stored rows. The
/// caller must keep that binding and local revision unchanged through commit.
pub fn fetch_flags<S: Read + Write>(
    stream: &mut BufReader<S>,
    mailbox: &str,
    expected_epoch: u32,
    uids: &[u32],
) -> io::Result<FlagsSnapshot> {
    if expected_epoch == 0
        || uids.is_empty()
        || uids.len() > MAX_UIDS
        || uids[0] == 0
        || uids.windows(2).any(|w| w[0] >= w[1])
    {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "Expected a bounded, sorted set of mirrored message UIDs",
        ));
    }
    let mut wire = Wire {
        reader: stream,
        lines_left: 512,
        text_left: 512 * 1024,
        body_left: 0,
    };
    let selected = examine(&mut wire, mailbox, "R1")?;
    let exists = selected.exists.ok_or_else(invalid)?;
    if selected.epoch != expected_epoch {
        return Ok(FlagsSnapshot::EpochChanged);
    }
    // A previously observed UID cannot be in this epoch at or above UIDNEXT.
    if uids[uids.len() - 1] >= selected.next {
        return Err(invalid());
    }

    // Nothing can subsequently be appended with one of these old UIDs.
    if exists == 0 {
        return Ok(FlagsSnapshot::Matched(Vec::new()));
    }

    let mut query = String::with_capacity(26 + uids.len() * 11);
    query.push_str("R2 UID FETCH ");
    for (i, uid) in uids.iter().enumerate() {
        if i != 0 {
            query.push(',');
        }
        write!(&mut query, "{uid}").unwrap();
    }
    query.push_str(" (UID FLAGS)\r\n");
    wire.reader.get_mut().write_all(query.as_bytes())?;
    wire.reader.get_mut().flush()?;

    // Per requested UID: stable sequence number (zero means not observed), flags.
    let mut rows = [(0u32, 0u8); MAX_UIDS];
    let rows = &mut rows[..uids.len()];
    let mut ambiguous = false;
    let mut observed_exists = exists;
    let mut epoch = Some(expected_epoch);
    loop {
        let line = wire.line()?;
        response_code(&line, &mut epoch, &mut None)?;
        let done = status(&line, b"R2")?;
        let mut fields = line.as_slice();
        word(&mut fields);
        let atom = word(&mut fields);
        if atom.eq_ignore_ascii_case(b"OK") {
            if let Some(tail) = trim(fields).strip_prefix(b"[") {
                let name = tail
                    .split(|&c| c == b' ' || c == b']')
                    .next()
                    .unwrap_or_default();
                if [b"CLOSED".as_slice(), b"EXPUNGEISSUED"]
                    .iter()
                    .any(|n| name.eq_ignore_ascii_case(n))
                {
                    return Err(changed());
                }
            }
            if done {
                break;
            }
            continue;
        }
        let kind = word(&mut fields);
        if kind.eq_ignore_ascii_case(b"EXISTS") {
            let n = number(atom)?;
            if n < observed_exists {
                return Err(changed());
            }
            observed_exists = n;
            continue;
        }
        if kind.eq_ignore_ascii_case(b"RECENT") {
            number(atom)?;
            continue;
        }
        if kind.eq_ignore_ascii_case(b"EXPUNGE") || atom.eq_ignore_ascii_case(b"VANISHED") {
            return Err(changed());
        }
        // An unexpected/malformed untagged response cannot justify pruning.
        let record = record(&mut wire, &line)?.ok_or_else(invalid)?;
        if record.seq > observed_exists || record.message.is_some() {
            return Err(invalid());
        }
        let flags = record.flags.ok_or_else(invalid)?;
        // A newly appended sequence cannot identify any member of the old
        // UID set. Its unsolicited update must not starve the next append scan.
        if record.seq > exists {
            if record.uid.is_some_and(|uid| uid < selected.next) {
                return Err(changed());
            }
            continue;
        }
        let mapped = rows.iter().position(|row| row.0 == record.seq);
        if let Some(uid) = record.uid {
            if uid >= selected.next {
                return Err(changed());
            }
            let slot = uids.binary_search(&uid).ok();
            if mapped.is_some() && slot != mapped {
                return Err(changed());
            }
            if let Some(i) = slot {
                if rows[i].0 != 0 && rows[i].0 != record.seq {
                    return Err(changed());
                }
                rows[i] = (record.seq, flags);
            }
        } else if let Some(i) = mapped {
            rows[i].1 = flags; // Later unsolicited flag-only update to a safely mapped sequence.
        } else {
            ambiguous = true;
        }
    }
    if ambiguous && rows.iter().any(|r| r.0 == 0) {
        return Err(changed());
    }
    // A sequence-number reversal across sorted UIDs contradicts this snapshot.
    let mut last_seq = 0;
    for &(seq, _) in rows.iter().filter(|r| r.0 != 0) {
        if seq <= last_seq {
            return Err(changed());
        }
        last_seq = seq;
    }
    Ok(FlagsSnapshot::Matched(
        uids.iter()
            .zip(rows.iter())
            .filter_map(|(&uid, &(seq, flags))| (seq != 0).then_some((uid, flags)))
            .collect(),
    ))
}

#[cfg(test)]
#[path = "imap_reconcile_tests.rs"]
mod tests;
