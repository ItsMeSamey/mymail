//! Android attachment binding. Compile once for all rows; no fragment,
//! account, filename, URI, permission, digest or serialized token crosses
//! the boundary. Live owner and provider checks remain mandatory.
use super::{
    model::card_source,
    presentation::{has_reader_actions, SheetAction},
};

const OPEN: i32 = 1;
const UNLOCK: i32 = 2;
const DIRECTORY: i32 = 4;

fn affordance(actionable: bool, locked: bool, inline: bool) -> i32 {
    let action = SheetAction::for_row(actionable, locked);
    let control = match action {
        SheetAction::Unavailable => 0,
        SheetAction::Open => OPEN,
        SheetAction::Unlock => OPEN | UNLOCK,
    };
    control | if action.directory_target(inline) { DIRECTORY } else { 0 }
}

/// Only consulted with a live destination and a matching message reference.
/// These are the next checks to make, not permission to write a file.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
enum Picker { Unavailable, Waiting, Export, CheckPart, CheckDirectory }

fn picker(kind: usize, failed: bool, manifest: bool, ready: bool) -> Picker {
    use Picker::*;
    match kind {
        0 => Export, // raw export doesn't require decoded attachments
        1 | 2 if failed => Unavailable,
        2 if !manifest => Unavailable, // old saved requests never acquire new targets
        1 | 2 if !ready => Waiting,
        1 => CheckPart,
        2 => CheckDirectory,
        _ => Unavailable,
    }
}

pub fn plans() -> [i32; 60] {
    let mut table = [0; 60];
    for index in 0..16 {
        let (a, b, c, d) = (index & 1 != 0, index & 2 != 0, index & 4 != 0, index & 8 != 0);
        table[index] = card_source(a, b, c, d) as i32;
        table[16 + index] = affordance(has_reader_actions(a, b), c, d);
    }
    // A card's download control becomes Unlock when encrypted; unlike the
    // sheet, it never offers bulk save and doesn't infer URIs from labels.
    for index in 0..4 {
        table[32 + index] = affordance(index & 1 == 0, index & 2 != 0, true);
    }
    for index in 0..24 {
        table[36 + index] = picker(index / 8, index & 1 != 0, index & 2 != 0, index & 4 != 0) as i32;
    }
    table
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn all_card_and_sheet_combinations() {
        let table = plans();
        assert_eq!(&table[..16], &[0, 4, 0, 4, 0, 4, 2, 4, 1, 4, 3, 4, 1, 4, 2, 4]);
        assert_eq!(&table[16..32], &[0, 0, 5, 0, 0, 0, 3, 0, 0, 0, 1, 0, 0, 0, 3, 0]);
        assert_eq!(&table[32..36], &[1, 0, 3, 0]);
    }

    #[test]
    fn picker_metadata_ordering() {
        let table = plans();
        assert_eq!(&table[36..44], &[2; 8]);
        assert_eq!(&table[44..52], &[1, 0, 1, 0, 3, 0, 3, 0]);
        assert_eq!(&table[52..], &[0, 0, 1, 0, 0, 0, 4, 0]);
        assert_eq!(picker(3, false, true, true), Picker::Unavailable);
    }
}
