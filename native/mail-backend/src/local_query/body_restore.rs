//! Plans for rehydrating the durable MIME tree. The storage/part host supplies
//! observations at their original effect boundary, not a detached snapshot:
//! invalid inline data must still fail before creating a child or parsing its
//! header, and the current platform MIME body's type decides parent admission.
//! This table consumes no message identity, cursor or payload bytes.

const INLINE: usize = 1;
const FILE: usize = 2;
const CHILD_DATA: usize = 3;

const fn body(location: usize, multipart: bool, root: bool, lease: bool) -> u8 {
    let apply = if multipart { 1 } // preserve multipart's precedence over payload slots
        else if location == INLINE { 2 } // use the previously validated inline bytes
        else if location == FILE { if lease { 4 } else { 3 } }
        else { 0 }; // leave current body unmodified, never clear a missing body
    apply | if !root && (multipart || location == CHILD_DATA) { 8 } else { 0 }
}

const fn parent(multipart_platform_body: bool, rfc822: bool) -> u8 {
    if multipart_platform_body { 1 } else if rfc822 { 2 } else { 0 }
}

const fn plan() -> [u8; 40] {
    let mut out = [0; 40];
    let mut i = 0;
    while i < 4 {
        // Check inline even if multipart metadata will take precedence later.
        out[i] = (i == INLINE) as u8;
        i += 1;
    }
    i = 0;
    while i < 32 {
        out[4 + i] = body(i & 3, i & 4 != 0, i & 8 != 0, i & 16 != 0);
        i += 1;
    }
    i = 0;
    while i < 4 {
        out[36 + i] = parent(i & 1 != 0, i & 2 != 0);
        i += 1;
    }
    out
}

pub static BODY_RESTORE_PLAN: [u8; 40] = plan();

#[cfg(test)]
mod tests {
    use super::BODY_RESTORE_PLAN;

    #[test]
    fn persistent_rows_keep_precheck_body_priority_and_container_lifetime() {
        assert_eq!(&BODY_RESTORE_PLAN[..4], &[0, 1, 0, 0]);
        // No multipart: missing, inline, file, nested message. A descendant
        // carrying its own nested body is indexed even before that body arrives.
        assert_eq!(&BODY_RESTORE_PLAN[4..8], &[0, 2, 3, 8]);
        assert_eq!(&BODY_RESTORE_PLAN[8..12], &[9, 9, 9, 9]);
        assert_eq!(&BODY_RESTORE_PLAN[12..16], &[0, 2, 3, 0]);
        assert_eq!(&BODY_RESTORE_PLAN[16..20], &[1, 1, 1, 1]);
        // An owned path bypasses the eager file-existence probe and resolves
        // only at stream open through the preexisting store lease.
        assert_eq!(&BODY_RESTORE_PLAN[20..24], &[0, 2, 4, 8]);
        assert_eq!(&BODY_RESTORE_PLAN[24..28], &[9, 9, 9, 9]);
        assert_eq!(&BODY_RESTORE_PLAN[28..32], &[0, 2, 4, 0]);
        assert_eq!(&BODY_RESTORE_PLAN[32..36], &[1, 1, 1, 1]);
        assert_eq!(&BODY_RESTORE_PLAN[36..40], &[0, 1, 2, 1]);
    }
}
