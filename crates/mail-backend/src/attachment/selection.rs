//! Stable targeting within one mounted reader attachment sheet. The sheet has no
//! checked rows: selection identifies one row for an action, not a UI toggle.

/// A committed, visible sheet row. Inline parts are excluded by the reader.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct AttachmentSelectionRow {
    /// The sheet owner's token for this mounted occurrence of the original
    /// attachment object. Never derive it from a filename, provider URI, or
    /// current index, and do not reuse retired tokens within the owner.
    pub identity: Option<u64>,
    pub has_reader_actions: bool,
    pub locked: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AttachmentPrimaryAction {
    Open,
    Unlock,
}

/// A uniquely resolved, actionable row. The platform supplies the existing
/// localized action labels. Save is available for either primary action.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct BoundAttachmentSelection {
    /// Index into the current committed rows, valid only for this binding.
    pub row_index: usize,
    pub primary_action: AttachmentPrimaryAction,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AttachmentSelectionError {
    NoSelection,
    MissingIdentity,
    OwnerChanged,
    MissingRow,
    DuplicateIdentity,
    Unavailable,
}

#[derive(Default)]
pub struct AttachmentSelection {
    target: Option<(u64, u64)>,
}

impl AttachmentSelection {
    /// Target an activated row by its original identity. Use a fresh owner token
    /// for every sheet/reader owner replacement, even for the same message.
    /// Admit the captured event through the live dialog/window guard first, then
    /// pass the current owner's token and its committed rows.
    /// A failed activation retires the old target instead of keeping it.
    pub fn select(
        &mut self,
        owner: u64,
        identity: Option<u64>,
        rows: &[AttachmentSelectionRow],
    ) -> Result<BoundAttachmentSelection, AttachmentSelectionError> {
        self.clear();
        let identity = identity.ok_or(AttachmentSelectionError::MissingIdentity)?;
        let bound = bind(identity, rows)?;
        self.target = Some((owner, identity));
        Ok(bound)
    }

    /// Resolve against the latest committed rows of the active sheet owner.
    /// Reorder with the same tokens preserves the target. Owner replacement,
    /// disappearance, ambiguity or loss of capability clears it permanently.
    pub fn rebind(
        &mut self,
        owner: u64,
        rows: &[AttachmentSelectionRow],
    ) -> Result<BoundAttachmentSelection, AttachmentSelectionError> {
        let (selected_owner, identity) = self.target.ok_or(AttachmentSelectionError::NoSelection)?;
        let result = if owner == selected_owner {
            bind(identity, rows)
        } else {
            Err(AttachmentSelectionError::OwnerChanged)
        };
        if result.is_err() {
            self.clear();
        }
        result
    }

    /// Retire the target when the sheet/dialog or reader owner retires.
    pub fn clear(&mut self) {
        self.target = None;
    }
}

fn bind(
    identity: u64,
    rows: &[AttachmentSelectionRow],
) -> Result<BoundAttachmentSelection, AttachmentSelectionError> {
    let mut matches = rows.iter().enumerate().filter(|(_, row)| row.identity == Some(identity));
    let (row_index, row) = matches.next().ok_or(AttachmentSelectionError::MissingRow)?;
    // A repeated token is invalid even if one occurrence is unavailable.
    if matches.next().is_some() {
        return Err(AttachmentSelectionError::DuplicateIdentity);
    }
    if !row.has_reader_actions {
        return Err(AttachmentSelectionError::Unavailable);
    }
    let primary_action = if row.locked {
        AttachmentPrimaryAction::Unlock
    } else {
        AttachmentPrimaryAction::Open
    };
    Ok(BoundAttachmentSelection { row_index, primary_action })
}
