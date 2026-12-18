//! Ordered account state after the host account owner has completed hydration.
//! The host owns parsing persisted identifiers, initializing rows, and publishing
//! the cache. This snapshot neither opens storage nor performs account operations.

use alloc::vec::Vec;
use alloc::string::String;

/// One contribution per visible account row, including repeated counts.
/// A fresh accumulator per snapshot drops removed accounts and cleared errors.
#[derive(Default, Clone, Copy, PartialEq, Eq)]
pub struct DrawerBadge {
    pub unread: i32,
    pub starred: i32,
    pub has_error: bool,
}

impl DrawerBadge {
    pub fn include(&mut self, unread: i32, starred: i32, has_error: bool) {
        // Android's Int sums wrap independently, including negative counts.
        self.unread = self.unread.wrapping_add(unread);
        self.starred = self.starred.wrapping_add(starred);
        self.has_error |= has_error;
    }
}

/// Kotlin Uuid.parse accepts compact hex or exact 8-4-4-4-12 spelling.
/// Preserve its lowercase dashed storage keys, not Java UUID's short groups.
/// https://kotlinlang.org/api/core/2.2/kotlin-stdlib/kotlin.uuid/-uuid/-companion/parse.html
pub fn parse_stored_id(input: &str) -> Option<String> {
    let bytes = input.as_bytes();
    if !matches!(bytes.len(), 32 | 36) { return None; }
    let dashed = bytes.len() == 36;
    let mut result = String::with_capacity(36);
    let mut source = 0;
    for digit in 0..32 {
        if matches!(digit, 8 | 12 | 16 | 20) {
            if dashed {
                if bytes.get(source) != Some(&b'-') { return None; }
                source += 1;
            }
            result.push('-');
        }
        let byte = *bytes.get(source)?;
        if !byte.is_ascii_hexdigit() { return None; }
        result.push(char::from(byte.to_ascii_lowercase()));
        source += 1;
    }
    (source == bytes.len()).then_some(result)
}

/// One hydrated row. Identifiers are opaque, and `finished` is the resolved
/// account-model value, not a raw preference.
#[derive(Clone, PartialEq, Eq)]
pub struct AccountRow<AccountId, RemovalId> {
    pub id: AccountId,
    pub finished: bool,
    pub removal_id: Option<RemovalId>,
}

/// A reference to a pending row's exact ticket. The account owner must still
/// recheck the current account and ticket before removing anything.
pub struct RecoveryTicket<'a, AccountId, RemovalId> {
    pub account_id: &'a AccountId,
    pub removal_id: Option<&'a RemovalId>,
}

/// An immutable copy of the published account list, preserving order and
/// duplicates. Row indices identify positions in this snapshot only.
#[derive(Clone, PartialEq, Eq)]
pub struct HydratedAccountSnapshot<AccountId, RemovalId> {
    rows: Vec<AccountRow<AccountId, RemovalId>>,
}

/// An empty snapshot represents a successful load with no accounts. A failed
/// or unavailable load is an error and must not produce a route or recovery.
pub type SnapshotLoad<AccountId, RemovalId, LoadError> =
    Result<HydratedAccountSnapshot<AccountId, RemovalId>, LoadError>;

impl<AccountId, RemovalId> HydratedAccountSnapshot<AccountId, RemovalId> {
    /// Takes ownership of the complete, already initialized rows. Call only
    /// after the account owner's load succeeded.
    pub fn new(rows: Vec<AccountRow<AccountId, RemovalId>>) -> Self {
        Self { rows }
    }

    pub fn rows(&self) -> &[AccountRow<AccountId, RemovalId>] {
        &self.rows
    }

    pub fn row(&self, index: usize) -> Option<&AccountRow<AccountId, RemovalId>> {
        self.rows.get(index)
    }

    /// Resolve an index against this same snapshot. Finished or out-of-range
    /// rows have no recovery ticket; a pending row may have a null removal ID.
    pub fn recovery_ticket(&self, index: usize) -> Option<RecoveryTicket<'_, AccountId, RemovalId>> {
        let row = self.row(index)?;
        if row.finished {
            return None;
        }
        Some(RecoveryTicket {
            account_id: &row.id,
            removal_id: row.removal_id.as_ref(),
        })
    }
}
