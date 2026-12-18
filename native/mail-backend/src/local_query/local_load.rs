//! Local reader admission and retry. The host still resolves the folder,
//! opens SQLite, samples the envelope and rebuilds MIME parts. This plan
//! cannot authorize remote I/O or replace identity from the stamped source.

const FULL: usize = 0;
const METADATA: usize = 1;
const SELECTED: usize = 2;
const HEADER_BODY: u8 = 0;
const FULL_BODY: u8 = 1;
const STAMPED_BODY: u8 = 2;
const GUARDED: u8 = 4;
const ATTEMPTS_SHIFT: usize = 4;

const fn mode(index: usize) -> u8 {
    match index {
        FULL => (1 << ATTEMPTS_SHIFT) | FULL_BODY,
        METADATA => (1 << ATTEMPTS_SHIFT) | HEADER_BODY,
        SELECTED => (2 << ATTEMPTS_SHIFT) | GUARDED | STAMPED_BODY,
        _ => 0,
    }
}

const fn finish(mode: usize, last: bool, body_current: bool) -> u8 {
    if mode != SELECTED { 1 } // ordinary result; not a substitute for a selected source
    else if body_current { 2 } // publish only after the final owner guard
    else if last { 3 } // stale twice; no new guard or fallback to the ordinary source
    else { 0 } // retry at the envelope boundary (with its owner check)
}

const fn stamp(loaded: bool, expected: bool) -> u8 {
    if !loaded { 0 } else if !expected { 1 } else { 2 }
}

const fn plan() -> [u8; 19] {
    let mut out = [0; 19];
    let mut i = 0;
    while i < 3 {
        out[i] = mode(i);
        let mut facts = 0;
        while facts < 4 {
            out[3 + i * 4 + facts] = finish(i, facts & 1 != 0, facts & 2 != 0);
            facts += 1;
        }
        i += 1;
    }
    i = 0;
    while i < 4 {
        out[15 + i] = stamp(i & 1 != 0, i & 2 != 0);
        i += 1;
    }
    out
}

pub static LOCAL_LOAD_PLAN: [u8; 19] = plan();

#[cfg(test)]
mod tests {
    use super::LOCAL_LOAD_PLAN;

    #[test]
    fn selected_load_never_falls_back_and_only_stale_first_observation_retries() {
        assert_eq!(&LOCAL_LOAD_PLAN[..3], &[17, 16, 38]);
        assert_eq!(&LOCAL_LOAD_PLAN[3..11], &[1; 8]);
        assert_eq!(&LOCAL_LOAD_PLAN[11..15], &[0, 3, 2, 2]);
        assert_eq!(&LOCAL_LOAD_PLAN[15..19], &[0, 1, 0, 2]);
    }
}
