//! Indexed, retained and restored reader action custody. The host still owns
//! exact row/window/account identity, loader receipts and existing-store proof.
const HAD_INDEXED_SOURCE: i32 = 1;
const WAS_LISTED: i32 = 2;
const REVOKED: i32 = 4;
const RETIRE_HEADER_AND_ADVANCE_REVISION: i32 = 8;
const ALLOW_ROW_PROBE: i32 = 1;
const NEED_RETAINED_SOURCE: i32 = 2;
const ACCOUNT_ONLY: i32 = 0;
const CHECK_HEADER: i32 = 1;
const CHECK_BODY: i32 = 2;

const fn observe(state: i32, listed: bool) -> i32 {
    if listed { return state | HAD_INDEXED_SOURCE | WAS_LISTED; }
    if state & WAS_LISTED != 0 {
        return (state & !WAS_LISTED) | REVOKED | RETIRE_HEADER_AND_ADVANCE_REVISION;
    }
    state
}
const fn decoded(state: i32, owns_fresh_header: bool) -> i32 {
    if owns_fresh_header { state & !REVOKED } else { state }
}
const fn action(state: i32, row_present: bool) -> i32 {
    if row_present {
        if state & REVOKED == 0 { ALLOW_ROW_PROBE } else { 0 }
    } else {
        ALLOW_ROW_PROBE | if state & HAD_INDEXED_SOURCE != 0 { NEED_RETAINED_SOURCE } else { 0 }
    }
}
const fn evidence(retained: bool, missing_root: bool, no_part_id: bool) -> i32 {
    if !retained { ACCOUNT_ONLY }
    else if missing_root && no_part_id { CHECK_HEADER }
    else { CHECK_BODY }
}
const WAIT_MILLIS: [i32; 5] = [16, 32, 64, 128, 250];

const fn plan() -> [i32; 65] {
    let mut out = [0; 65];
    let mut i = 0;
    while i < 16 {
        let (state, fact) = ((i & 7) as i32, i & 8 != 0);
        out[i] = observe(state, fact);
        out[16 + i] = decoded(state, fact);
        out[32 + i] = action(state, fact);
        i += 1;
    }
    i = 0;
    while i < 8 {
        out[48 + i] = evidence(i & 1 != 0, i & 2 != 0, i & 4 != 0);
        i += 1;
    }
    i = 0;
    while i < WAIT_MILLIS.len() {
        let next = if i + 1 < WAIT_MILLIS.len() { i + 1 } else { i };
        out[56 + i] = WAIT_MILLIS[i] | (next as i32) << 8;
        i += 1;
    }
    i = 0;
    while i < 4 {
        let (loaded, outbox) = (i & 1 != 0, i & 2 != 0);
        out[61 + i] = (loaded as i32) | (((loaded && !outbox) as i32) << 1);
        i += 1;
    }
    out
}
pub static POLICY: [i32; 65] = plan();

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn disappearance_revokes_current_row_until_its_fresh_decoded_receipt() {
        let listed = observe(0, true);
        assert_eq!(listed, HAD_INDEXED_SOURCE | WAS_LISTED);
        assert_eq!(action(listed, true), ALLOW_ROW_PROBE);
        let missing = observe(listed, false);
        assert_eq!(missing, HAD_INDEXED_SOURCE | REVOKED | RETIRE_HEADER_AND_ADVANCE_REVISION);
        let missing = missing & 7;
        assert_eq!(observe(missing, false), missing);
        assert_eq!(action(missing, false), ALLOW_ROW_PROBE | NEED_RETAINED_SOURCE);
        let recycled = observe(missing, true);
        assert_eq!(action(recycled, true), 0);
        assert_eq!(action(decoded(recycled, false), true), 0);
        assert_eq!(action(decoded(recycled, true), true), ALLOW_ROW_PROBE);
        assert_eq!(action(0, false), ALLOW_ROW_PROBE);
    }

    #[test]
    fn retained_proof_and_retry_budget_keep_the_prior_order() {
        for facts in 0..8 {
            assert_eq!(POLICY[48 + facts], match facts {
                7 => CHECK_HEADER, _ if facts & 1 != 0 => CHECK_BODY, _ => ACCOUNT_ONLY,
            });
        }
        let mut step = 0;
        for expected in [16,32,64,128,250,250,250] {
            let tick = POLICY[56 + step];
            assert_eq!(tick & 255, expected);
            step = (tick >> 8) as usize;
        }
        assert_eq!(&POLICY[61..65], &[0,3,0,1]);
    }
}
