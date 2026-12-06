//! Optional inline-image payloads. The caller owns the same write transaction
//! as the message change; a storage error rolls everything back together.
use super::Db;
use crate::sync::message::InlineCidPart;

const MAX_PARTS: usize = 4;
const PART_BYTES: usize = 128 << 10;
const MESSAGE_BYTES: usize = 256 << 10;
// This bounds stored MIME wire bytes, not SQLite pages or total profile size.
const TOTAL_BYTES: i64 = 32 << 20;
const TOTAL_RECORDS: i64 = 2048;
const INVALID: &str = "Invalid inline image cache accounting.";

fn fits(bytes: i64, records: i64) -> bool {
    bytes <= TOTAL_BYTES && records <= TOTAL_RECORDS
}

fn valid(bytes: i64, records: i64) -> bool {
    (0..=TOTAL_RECORDS).contains(&records)
        && (records..=TOTAL_BYTES.min(records * PART_BYTES as i64)).contains(&bytes)
}

fn usage(db: &Db) -> Result<(i64, i64), String> {
    let q = db.prepare(c"SELECT wire_bytes,records FROM maildir_cid_usage
        WHERE slot=1 AND typeof(wire_bytes)='integer' AND typeof(records)='integer'")?;
    if !q.row()? { return Err(INVALID.into()); }
    let (bytes, records) = (q.integer(0), q.integer(1));
    if !valid(bytes, records) { return Err(INVALID.into()); }
    Ok((bytes, records))
}

fn set_usage(db: &Db, bytes: i64, records: i64) -> Result<(), String> {
    let q = db.prepare(c"UPDATE maildir_cid_usage SET wire_bytes=?,records=? WHERE slot=1")?;
    q.bind_int(1, bytes)?;
    q.bind_int(2, records)?;
    q.row()?;
    Ok(())
}

/// Insert an entire eligible set, or none. Capacity pressure never evicts other
/// messages or prevents the mail itself being committed.
pub(super) fn insert(db: &Db, id: i64, parts: &[InlineCidPart]) -> Result<(), String> {
    if id <= 0 { return Err("Invalid message identifier.".into()); }
    if parts.is_empty() || parts.len() > MAX_PARTS { return Ok(()); }
    let mut size = 0;
    for (i, p) in parts.iter().enumerate() {
        let len = p.wire.len();
        if !(1..=PART_BYTES).contains(&len) || p.cid.is_empty() || p.encoding.is_empty()
            || parts[..i].iter().any(|q| q.cid == p.cid)
        {
            return Ok(());
        }
        size += len;
    }
    if size > MESSAGE_BYTES { return Ok(()); }
    let (bytes, records) = usage(db)?;
    let next = (bytes + size as i64, records + parts.len() as i64);
    if !fits(next.0, next.1) { return Ok(()); }

    let q = db.prepare(c"INSERT INTO maildir_cids(message_id,cid,encoding,wire) VALUES(?,?,?,?)")?;
    for p in parts {
        q.bind_int(1, id)?;
        q.bind_text(2, &p.cid)?;
        q.bind_text(3, &p.encoding)?;
        q.bind_blob(4, &p.wire)?;
        q.row()?;
        q.reset()?;
    }
    set_usage(db, next.0, next.1)
}

/// Inspect at most five size fields from the message-ID primary-key prefix;
/// even an inconsistent cache cannot force a whole-cache scan or BLOB read.
pub(super) fn remove(db: &Db, id: i64) -> Result<(), String> {
    if id <= 0 { return Err("Invalid message identifier.".into()); }
    let (mut removed_bytes, mut removed_rows) = (0i64, 0i64);
    {
        let q = db.prepare(c"SELECT CASE WHEN typeof(wire)='blob' THEN length(wire) ELSE -1 END
            FROM maildir_cids WHERE message_id=? LIMIT 5")?;
        q.bind_int(1, id)?;
        while q.row()? {
            let len = q.integer(0);
            if removed_rows == MAX_PARTS as i64 || !(1..=PART_BYTES as i64).contains(&len) {
                return Err(INVALID.into());
            }
            removed_bytes += len;
            removed_rows += 1;
        }
    }
    if removed_rows == 0 { return Ok(()); }
    if removed_bytes > MESSAGE_BYTES as i64 { return Err(INVALID.into()); }
    let (bytes, records) = usage(db)?;
    let next = (bytes - removed_bytes, records - removed_rows);
    if !valid(next.0, next.1) { return Err(INVALID.into()); }
    let del = db.prepare(c"DELETE FROM maildir_cids WHERE message_id=?")?;
    del.bind_int(1, id)?;
    del.row()?;
    set_usage(db, next.0, next.1)
}


#[cfg(test)]
mod tests {
    use super::fits;

    #[test]
    fn exact_wire_and_record_limits_are_independent() {
        assert!(fits(32 * 1024 * 1024, 2048));
        assert!(!fits(32 * 1024 * 1024 + 1, 1024));
        assert!(!fits(2049, 2049));
    }
}
