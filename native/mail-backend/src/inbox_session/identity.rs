//! Exact message identity and opaque stable row IDs for a live Inbox session.

use alloc::{collections::BTreeMap, string::String};

#[derive(Clone, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct RowIdentity {
    pub account: String,
    pub folder: i64,
    pub uid: String,
    pub database_id: i64,
    pub uid_validity: i64,
    pub thread_root: i64,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Row {
    pub id: i64,
    pub identity: RowIdentity,
    pub thread_count: u32,
    pub read: bool,
    pub starred: bool,
}

/// Assigns opaque positive IDs. Exact ordered keys cannot alias message identities,
/// and rows absent from a later snapshot do not free IDs for reuse.
#[derive(Default)]
pub struct RowIdRegistry {
    ids: BTreeMap<RowIdentity, i64>,
    last_id: i64,
}

impl RowIdRegistry {
    pub fn get(&self, identity: &RowIdentity) -> Option<i64> {
        self.ids.get(identity).copied()
    }

    /// Returns `None` only if the positive ID space is exhausted for a new identity.
    pub fn id_for(&mut self, identity: &RowIdentity) -> Option<i64> {
        if let Some(id) = self.get(identity) {
            return Some(id);
        }
        let id = self.last_id.checked_add(1)?;
        self.ids.insert(identity.clone(), id);
        self.last_id = id;
        Some(id)
    }
}
