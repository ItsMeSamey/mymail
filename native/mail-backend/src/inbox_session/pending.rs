//! Toolbar draft and in-flight UI intents. No operation is executed by this state.

use alloc::{string::String, vec::Vec};

use super::{Binding, identity::RowIdentity, refiling::{PickerReply, picker_reply}};

const DESTRUCTIVE: u8 = 1;
const TOOLBAR: u8 = 2;
const FOLDER_SNAPSHOT: u8 = 4;
const COUNT: u8 = 8;
const TOKENLESS_READ: u8 = 64;

// Row token kind uses bits 4..5: zero = no row token, otherwise Kind.wire + 1.
// The dialog slot only projects presentation/admission; it cannot authorize
// the callback, which still needs the pending row token or live folder proof.
pub static CONFIRMATIONS: [u8; 5] = [
    COUNT | (2 << 4), // Spam
    COUNT | DESTRUCTIVE | (1 << 4), // Delete
    TOOLBAR | TOKENLESS_READ,
    TOOLBAR | DESTRUCTIVE | FOLDER_SNAPSHOT, // Empty spam
    TOOLBAR | DESTRUCTIVE | FOLDER_SNAPSHOT, // Empty trash
];

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum Receipt {
    Ignore,
    Consume,
    Delete,
    Spam,
    Refile,
    RestoreSwipe,
}

/// Android passes only opaque token equality and target counts. A dispatch
/// does not authorize a folder, account, writes, or any unconfirmed operation.
pub fn action_completion(
    expected: i32, reply: i32, matches: bool, channel: i32, destination: i64, rows: i32, delete_proof: bool,
) -> Receipt {
    use Receipt::{Consume, Delete, Ignore, Refile, RestoreSwipe, Spam};
    if !matches || expected != reply || rows <= 0 { return Ignore; }
    match (reply, channel) {
        (0, 0) if !delete_proof => Consume,
        (0, 0) => Delete,
        (1, 0) => Spam,
        (0 | 1, 1) if rows == 1 => RestoreSwipe,
        (0 | 1, 1) => Consume,
        (2 | 3, 2) => match picker_reply(true, Some(destination)) {
            PickerReply::Dispatch => Refile,
            PickerReply::Consume => Consume,
            PickerReply::Ignore => Ignore,
        },
        _ => Ignore,
    }
}

#[cfg(test)]
mod android_receipt_tests {
    use super::{Receipt::*, action_completion};

    #[test]
    fn inbox_confirmations_preserve_native_tone_edge_count_and_authority() {
        use super::CONFIRMATIONS;
        assert_eq!(CONFIRMATIONS, [40, 25, 66, 7, 7]);
        for (plan, receipt) in [(CONFIRMATIONS[0], Spam), (CONFIRMATIONS[1], Delete)] {
            let kind = i32::from((plan >> 4) & 3) - 1;
            assert_eq!(action_completion(kind, kind, false, 0, 0, 1, true), Ignore);
            assert_eq!(action_completion(kind, kind, true, 0, 0, 1, true), receipt);
        }
    }

    #[test]
    fn action_channel_and_exact_ticket_are_required_before_a_reply_can_consume() {
        for expected in -1..5 {
            for reply in -1..5 {
                for channel in -1..4 {
                    assert_eq!(action_completion(expected, reply, false, channel, 8, 1, true), Ignore);
                    let outcome = action_completion(expected, reply, true, channel, 8, 1, true);
                    assert_eq!(outcome, match (expected == reply, reply, channel) {
                        (true, 0, 0) => Delete,
                        (true, 1, 0) => Spam,
                        (true, 2 | 3, 2) => Refile,
                        (true, 0 | 1, 1) => RestoreSwipe,
                        _ => Ignore,
                    });
                }
            }
        }
        assert_eq!(action_completion(0, 0, true, 0, 0, 1, false), Consume);
        assert_eq!(action_completion(1, 1, true, 1, 0, 2, false), Consume);
        assert_eq!(action_completion(1, 1, true, 0, 0, 0, true), Ignore);
        for id in [i64::MIN, -1, 0] {
            assert_eq!(action_completion(3, 3, true, 2, id, 1, false), Consume);
        }
        assert_eq!(action_completion(3, 3, true, 2, i64::MAX, 1, false), Refile);
    }
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum SearchInput {
    #[default]
    None,
    FocusOnly,
    WithIme,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SearchDraft {
    pub query: Option<String>,
    pub iconified: bool,
    pub input: SearchInput,
    pub remote_search_performed: bool,
}

impl Default for SearchDraft {
    fn default() -> Self {
        Self {
            query: None,
            iconified: true,
            input: SearchInput::None,
            remote_search_performed: false,
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FolderOperation {
    Copy,
    Move,
}

/// Ordered targets, their original action scope, and their originating commit.
/// These facts identify what to revalidate; they are not permission to execute.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ActionProof {
    pub binding: Binding,
    pub grouped: bool,
    pub targets: Vec<RowIdentity>,
}

impl ActionProof {
    pub fn common_account(&self) -> Option<&str> {
        let owner = self.targets.first()?.account.as_str();
        (!owner.is_empty() && self.targets.iter().all(|row| row.account == owner)).then_some(owner)
    }

    pub fn common_folder(&self) -> Option<i64> {
        let folder = self.targets.first()?.folder;
        self.targets.iter().all(|row| row.folder == folder).then_some(folder)
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RefileIntent {
    pub operation: FolderOperation,
    pub destination: i64,
    pub proof: ActionProof,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum PendingReply<T> {
    Ignored,
    Cancelled,
    Intent(T),
}

#[derive(Clone, Debug, Eq, PartialEq)]
enum PendingAction {
    Delete { request_id: String, proof: ActionProof },
    Refile {
        operation: FolderOperation,
        request_id: String,
        proof: ActionProof,
    },
}

/// Clone into the host's saved state across recreation. Replacing a pending
/// action retires it; any late callback for that action is ignored.
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct PendingActions {
    action: Option<PendingAction>,
}

impl PendingActions {
    /// The host issues a fresh request ID for each confirmation or picker.
    pub fn begin_delete(&mut self, request_id: String, proof: ActionProof) -> bool {
        if request_id.is_empty() || proof.targets.is_empty() {
            return false;
        }
        self.action = Some(PendingAction::Delete { request_id, proof });
        true
    }

    pub fn begin_refile(
        &mut self,
        operation: FolderOperation,
        request_id: String,
        proof: ActionProof,
    ) -> bool {
        if request_id.is_empty() || proof.common_account().is_none() {
            return false;
        }
        self.action = Some(PendingAction::Refile { operation, request_id, proof });
        true
    }

    pub fn finish_delete(
        &mut self,
        request_id: &str,
        confirmed: bool,
    ) -> PendingReply<ActionProof> {
        if !matches!(self.action.as_ref(), Some(PendingAction::Delete { request_id: expected, .. }) if request_id == expected.as_str()) {
            return PendingReply::Ignored;
        }
        match self.action.take() {
            Some(PendingAction::Delete { proof, .. }) if confirmed => PendingReply::Intent(proof),
            _ => PendingReply::Cancelled,
        }
    }

    /// Hosts must issue a fresh, unique request ID for each picker. A matching
    /// callback consumes the request even on cancel or an invalid destination.
    pub fn finish_refile(
        &mut self,
        operation: FolderOperation,
        request_id: Option<&str>,
        destination: Option<i64>,
    ) -> PendingReply<RefileIntent> {
        let Some(PendingAction::Refile { operation: expected, request_id: expected_id, .. }) =
            self.action.as_ref()
        else {
            return PendingReply::Ignored;
        };
        use super::refiling::{picker_reply, PickerReply};
        let disposition = picker_reply(operation == *expected && request_id == Some(expected_id.as_str()), destination);
        if disposition == PickerReply::Ignore { return PendingReply::Ignored; }
        match (self.action.take(), destination) {
            (Some(PendingAction::Refile { proof, .. }), Some(destination))
                if disposition == PickerReply::Dispatch && proof.common_account().is_some() =>
            {
                PendingReply::Intent(RefileIntent { operation, destination, proof })
            }
            _ => PendingReply::Cancelled,
        }
    }

    pub fn clear(&mut self) {
        self.action = None;
    }
}
