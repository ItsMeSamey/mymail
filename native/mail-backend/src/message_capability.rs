//! Pure, per-message menu projection. Dispatch still belongs to the message owner.

#[derive(Clone, Copy)]
#[repr(u8)]
pub enum RefileAction {
    Move = 1,
    Archive = 2,
    Spam = 4,
    Copy = 8,
}

#[derive(Clone, Copy)]
#[repr(transparent)]
pub struct RefileActions(u8);

impl RefileActions {
    /// Project a loaded, non-outbox message. An unknown destination cannot be targeted.
    pub fn for_message(
        can_move: bool,
        can_copy: bool,
        current: i64,
        archive: Option<i64>,
        spam: Option<i64>,
    ) -> Self {
        let mut mask = if can_copy { RefileAction::Copy as u8 } else { 0 };
        if can_move {
            mask |= RefileAction::Move as u8;
            if archive.is_some_and(|id| id != current) {
                mask |= RefileAction::Archive as u8;
            }
            if spam.is_some_and(|id| id != current) {
                mask |= RefileAction::Spam as u8;
            }
        }
        Self(mask)
    }

    pub const fn allows(self, action: RefileAction) -> bool {
        self.0 & action as u8 != 0
    }
}

// Android passes current for a missing destination: no reserved or truncated folder ID.
#[no_mangle]
pub extern "C" fn mail_reader_refile_capabilities_v1(
    can_move: bool,
    can_copy: bool,
    current: i64,
    archive: i64,
    spam: i64,
) -> u8 {
    RefileActions::for_message(can_move, can_copy, current, Some(archive), Some(spam)).0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn movement_copy_and_folder_identity_are_independent() {
        for current in [i64::MIN, -1, 0, i64::MAX] {
            let other = !current;
            for archive in [None, Some(current), Some(other)] {
                for spam in [None, Some(current), Some(other)] {
                    for can_move in [false, true] {
                        for can_copy in [false, true] {
                            let mask = RefileActions::for_message(
                                can_move, can_copy, current, archive, spam,
                            );
                            assert_eq!(mask.allows(RefileAction::Move), can_move);
                            assert_eq!(mask.allows(RefileAction::Copy), can_copy);
                            assert_eq!(mask.allows(RefileAction::Archive), can_move && archive == Some(other));
                            assert_eq!(mask.allows(RefileAction::Spam), can_move && spam == Some(other));
                            let wire = mail_reader_refile_capabilities_v1(
                                can_move, can_copy, current,
                                archive.unwrap_or(current), spam.unwrap_or(current),
                            );
                            assert_eq!(wire, mask.0);
                        }
                    }
                }
            }
        }
    }
}
