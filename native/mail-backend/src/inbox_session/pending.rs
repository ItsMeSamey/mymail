//! Toolbar draft and in-flight UI intents. No operation is executed by this state.

use alloc::{string::String, vec::Vec};

use super::{Binding, identity::RowIdentity};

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
        if operation != *expected || request_id != Some(expected_id.as_str()) {
            return PendingReply::Ignored;
        }
        match (self.action.take(), destination) {
            (Some(PendingAction::Refile { proof, .. }), Some(destination))
                if destination > 0 && proof.common_account().is_some() =>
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
