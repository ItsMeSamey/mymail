//! Durable Android preferences format and ordered edit admission. SQL values
//! never leave the platform database adapter; only opaque observation bits do.
use core::ffi::CStr;

pub const FORMAT: [&CStr; 7] = [
    c"32",
    c"preferences_storage",
    c"SELECT 1 FROM sqlite_master WHERE name != 'android_metadata' AND name NOT GLOB 'sqlite_*' LIMIT 1",
    c"CREATE TABLE preferences_storage (primkey TEXT PRIMARY KEY ON CONFLICT REPLACE, value TEXT)",
    c"INSERT INTO preferences_storage (primkey, value) VALUES (?, ?)",
    c"DELETE FROM preferences_storage WHERE primkey = ?",
    c"SELECT primkey, value FROM preferences_storage",
];

#[repr(i32)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EditEffect { ApplyDeletes, InspectPut, ApplyPut }

/// Synchronous and single owner. Finish every delete (including duplicates)
/// before inspecting any put. Inspect immediately before using its admission,
/// not in an up-front batch that could move failures across SQL effects.
pub fn edit(mut host: impl FnMut(EditEffect) -> Option<i32>) -> Option<()> {
    use EditEffect::*;
    if host(ApplyDeletes)? != 1 { return None; }
    loop {
        match host(InspectPut)? {
            0 => return Some(()),
            5 => (),
            // Present, changed (1), or restored after delete (3).
            1 | 3 => if host(ApplyPut)? != 1 { return None; },
            _ => return None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{edit, EditEffect::*};

    #[test]
    fn edit_completes_delete_pass_before_restore_and_ignores_unchanged() {
        let expected = [
            (ApplyDeletes, 1),
            (InspectPut, 5), (InspectPut, 3), (ApplyPut, 1),
            (InspectPut, 1), (ApplyPut, 1), (InspectPut, 0),
        ];
        let mut seen = 0;
        assert_eq!(edit(|action| {
            let (want, reply) = expected[seen];
            assert_eq!(want, action);
            seen += 1;
            Some(reply)
        }), Some(()));
        assert_eq!(seen, expected.len());
    }

    #[test]
    fn grouped_delete_callback_runs_once_even_when_empty() {
        for deletes in [&[][..], &[3, 3, 5][..]] {
            let mut visits = 0;
            let mut removed = alloc::vec::Vec::new();
            assert_eq!(edit(|action| match action {
                ApplyDeletes => {
                    visits += 1;
                    removed.extend_from_slice(deletes);
                    Some(1)
                }
                InspectPut => Some(0),
                ApplyPut => panic!("no puts"),
            }), Some(()));
            assert_eq!(visits, 1);
            assert_eq!(removed.as_slice(), deletes);
        }
    }

    #[test]
    fn first_platform_failure_stops_all_remaining_effects() {
        let expected = [
            (ApplyDeletes, Some(1)), (InspectPut, Some(1)), (ApplyPut, None),
        ];
        let mut seen = 0;
        assert_eq!(edit(|action| {
            let (want, reply) = expected[seen];
            assert_eq!(want, action);
            seen += 1;
            reply
        }), None);
        assert_eq!(seen, expected.len());
        assert_eq!(edit(|_| Some(-1)), None);
        let mut first = true;
        assert_eq!(edit(|action| {
            assert!(first && action == ApplyDeletes);
            first = false;
            None
        }), None);
        assert!(!first);
    }
}
