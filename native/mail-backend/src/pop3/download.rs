//! Read-only POP3 operation planner. This immutable projection can be loaded
//! once before visiting message objects; deciding receipt actions never needs
//! JNI per message, carries no UID data, and does not own socket effects.

const SPARSE_MISSING_LIMIT: i32 = 50;
const LARGE_MAILBOX_MIN: i32 = 5000;
const TOP_LINE_BYTES: i32 = 76;

// The request enums supplied by a profile are opaque platform values. Its
// projection has three stable facts, and full body dominates partial/MIME.
const fn body(word: i32) -> i32 {
    if word & 1 != 0 { 2 }       // RETR
    else if word & 2 != 0 { 3 }  // TOP when the download budget is positive
    else if word & 4 != 0 { 1 }  // clear unsupported BODYSTRUCTURE
    else { 0 }
}

const fn envelope(word: i32) -> i32 {
    let requested = word & 1 != 0;
    let alone = word & 2 != 0;
    let listener = word & 4 != 0;
    // An envelope-only listener belongs to LIST itself. In particular do
    // not deliver redundant per-message callbacks if LIST had no pending size.
    (requested as i32) | (((requested && alone && listener) as i32) << 1)
        | (((listener && !(requested && alone)) as i32) << 2)
}

const fn top(word: i32) -> i32 {
    let not_advertised = word & 1 != 0;
    let previously_supported = word & 2 != 0;
    (!not_advertised || previously_supported) as i32
}

const fn received(full: bool) -> i32 {
    if full { 3 } else { 0 } // propagate MIME errors; publish full-download receipt
}

const fn projection() -> [i32; 27] {
    let mut out = [0; 27];
    out[0] = SPARSE_MISSING_LIMIT;
    out[1] = LARGE_MAILBOX_MIN;
    out[2] = TOP_LINE_BYTES;
    let mut i = 0;
    while i < 8 {
        out[3 + i] = body(i as i32);
        out[11 + i] = envelope(i as i32);
        i += 1;
    }
    i = 0;
    while i < 4 {
        out[19 + i] = top(i as i32);
        i += 1;
    }
    // Unsupported TOP can fall back; a known supported TOP failure must
    // never be treated as an implicit authorization to retrieve the body.
    out[23] = 0;
    out[24] = 1;
    out[25] = received(false);
    out[26] = received(true);
    out
}

pub static PLAN: [i32; 27] = projection();

#[cfg(test)]
mod tests {
    use super::PLAN;

    #[test]
    fn wire_budget_and_route_projection_are_stable() {
        assert_eq!(&PLAN[..3], &[50, 5000, 76]);
        assert_eq!(&PLAN[3..11], &[0, 2, 3, 2, 1, 2, 3, 2]);
        assert_eq!(&PLAN[11..19], &[0, 1, 0, 1, 4, 5, 4, 3]);
        assert_eq!(&PLAN[19..23], &[1, 0, 1, 1]);
        assert_eq!(&PLAN[23..], &[0, 1, 0, 3]);
    }
}
