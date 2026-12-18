//! Folder catalog search shared by the settings list and destination picker.
//! The host owns Android locale/Unicode folding and navigation/view dispatch.
pub(super) const PLAN_LEN: usize = 20;

const EXPAND: i32 = 1;
const COLLAPSE: i32 = 2;
const EDIT: i32 = 3;

pub(super) fn policy(output: &mut [i32]) {
    for (i, slot) in output[..16].iter_mut().enumerate() {
        let chooser = i & 4 == 0;
        let current = i & 8 != 0;
        *slot = match i & 3 {
            0 => EXPAND,
            1 if chooser || current => COLLAPSE,
            2 if chooser || current => EDIT,
            3 if chooser => EDIT,
            _ => 0,
        };
    }
    // Original list/filtered-list emptiness: ready, empty source, no match.
    output[16..20].copy_from_slice(&[0, 1, 2, 1]);
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn chooser_accepts_submit_while_settings_requires_the_mounted_owner() {
        let mut rows = [0; PLAN_LEN];
        policy(&mut rows);
        assert_eq!(&rows, &[1,2,3,3, 1,0,0,0, 1,2,3,3, 1,2,3,0, 0,1,2,1]);
    }
}
