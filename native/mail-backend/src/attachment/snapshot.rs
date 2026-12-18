//! Two-slot decoded-snapshot policy for read-only attachments. The host owns
//! opaque keys, payloads, current source proof, the elapsed clock and the
//! non-waking coroutine. Only this immutable plan crosses JNI.

const TTL_MS: u32 = 120_000;
const KEEP_OLDER: u8 = 1;
const KEEP_NEWER: u8 = 2;
const OLDER: u8 = 4;
const NEWER: u8 = 8;
const PROMOTE_OLDER: u8 = 16;
const STALE_PUBLICATION: u8 = 16;

const fn lookup(older: usize, newer: usize) -> u8 {
    // 0 absent/expired, 1 distinct live part, 2 exact, 3 same part superseded.
    let keep_older = older == 1 || older == 2;
    let keep_newer = newer == 1 || newer == 2;
    let retained = (if keep_older { KEEP_OLDER } else { 0 })
        | (if keep_newer { KEEP_NEWER } else { 0 });
    if older == 2 {
        retained | OLDER | if keep_newer { PROMOTE_OLDER } else { 0 }
    } else if newer == 2 {
        retained | NEWER
    } else if keep_older && keep_newer {
        KEEP_NEWER // Evict LRU before loading, including if that load fails.
    } else {
        retained
    }
}

const fn publish(older: usize, newer: usize) -> u8 {
    // 0 empty, 1 unrelated, 2 exact now retained, 3 this part at another key.
    // Do not replace fresh nested results or evict anything for a stale load.
    if older >= 2 || newer >= 2 {
        STALE_PUBLICATION
    } else if newer == 1 {
        KEEP_NEWER
    } else if older == 1 {
        KEEP_OLDER
    } else {
        0
    }
}

const fn expiry(facts: usize) -> u8 {
    match facts & 3 {
        1 => KEEP_OLDER | OLDER,
        2 => KEEP_NEWER | NEWER,
        3 if facts & 4 != 0 => KEEP_OLDER | KEEP_NEWER | OLDER,
        3 => KEEP_OLDER | KEEP_NEWER | NEWER,
        _ => 0,
    }
}

const fn plan() -> [u8; 48] {
    let mut out = [0; 48];
    let time = TTL_MS.to_le_bytes();
    let mut i = 0;
    while i < 4 {
        out[i] = time[i];
        out[44 + i] = (i == 3) as u8; // unchanged generation and still fresh
        i += 1;
    }
    i = 0;
    while i < 16 {
        out[4 + i] = lookup(i & 3, i >> 2);
        out[20 + i] = publish(i & 3, i >> 2);
        i += 1;
    }
    i = 0;
    while i < 8 {
        out[36 + i] = expiry(i);
        i += 1;
    }
    out
}

pub static SNAPSHOT_CACHE_PLAN: [u8; 48] = plan();

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_reads_promote_and_a_failed_miss_keeps_its_eviction() {
        assert_eq!(lookup(2, 1), KEEP_OLDER | KEEP_NEWER | OLDER | PROMOTE_OLDER);
        assert_eq!(lookup(1, 2), KEEP_OLDER | KEEP_NEWER | NEWER);
        assert_eq!(lookup(1, 1), KEEP_NEWER);
        assert_eq!(lookup(3, 1), KEEP_NEWER);
        assert_eq!(lookup(0, 2), KEEP_NEWER | NEWER);
        assert_eq!(lookup(0, 3), 0);
    }

    #[test]
    fn publication_is_bounded_and_preserves_newer_authority_after_reentry() {
        assert_eq!(publish(0, 0), 0);
        assert_eq!(publish(1, 1), KEEP_NEWER);
        assert_eq!(publish(1, 2), STALE_PUBLICATION);
        assert_eq!(publish(3, 1), STALE_PUBLICATION);
        assert_eq!(&SNAPSHOT_CACHE_PLAN[44..48], &[0, 0, 0, 1]);
    }

    #[test]
    fn expiry_uses_original_sample_time_not_access_order() {
        assert_eq!(expiry(0), 0);
        assert_eq!(expiry(1), KEEP_OLDER | OLDER);
        assert_eq!(expiry(2), KEEP_NEWER | NEWER);
        assert_eq!(expiry(3), KEEP_OLDER | KEEP_NEWER | NEWER);
        assert_eq!(expiry(7), KEEP_OLDER | KEEP_NEWER | OLDER);
        assert_eq!(u32::from_le_bytes(SNAPSHOT_CACHE_PLAN[..4].try_into().unwrap()), 120_000);
    }
}
