//! Mail destination policy. Hosts resolve identifiers against their own store
//! and keep serialized searches, message references and UI state on their side.

#[repr(i32)]
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Entry {
    Unified = 0,
    DefaultFolder = 1,
    AccountFolder = 2,
    Query = 3,
    Message = 4,
    SavedSearch = 5,
}

/// Identifiers and destination payloads remain with the host that resolved them.
pub enum HomeRequest {
    Shortcut {
        requested_account: bool,
        known_account: bool,
        unified: bool,
        inbox: bool,
    },
    Payloads {
        query: bool,
        message: bool,
        saved_search: bool,
    },
}

pub fn home_entry(request: HomeRequest) -> Entry {
    match request {
        HomeRequest::Shortcut {
            requested_account,
            known_account,
            unified,
            inbox,
        } => {
            if !requested_account || (unified && inbox) {
                Entry::Unified
            } else if !unified && known_account {
                Entry::AccountFolder
            } else {
                Entry::DefaultFolder
            }
        }
        HomeRequest::Payloads { query: true, .. } => Entry::Query,
        HomeRequest::Payloads { message: true, .. } => Entry::Message,
        HomeRequest::Payloads { saved_search: true, .. } => Entry::SavedSearch,
        HomeRequest::Payloads { .. } => Entry::Unified,
    }
}

#[no_mangle]
pub extern "C" fn mail_home_entry_v1(
    shortcut: u8,
    requested: u8,
    known_account: u8,
    unified: u8,
    inbox: u8,
    query: u8,
    message: u8,
    saved: u8,
) -> i32 {
    let request = if shortcut != 0 {
        HomeRequest::Shortcut {
            requested_account: requested != 0,
            known_account: known_account != 0,
            unified: unified != 0,
            inbox: inbox != 0,
        }
    } else {
        HomeRequest::Payloads {
            query: query != 0,
            message: message != 0,
            saved_search: saved != 0,
        }
    };
    home_entry(request) as i32
}

/// Account binding for a fresh launch or a replacement of the currently
/// displayed route. Only a unified search may retain the previous selection.
#[repr(i32)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum HomeAccount {
    Explicit = 0,
    Retain = 1,
    ResolveSearch = 2,
}

pub fn home_account(explicit: bool, active: bool, unified: bool) -> HomeAccount {
    if explicit {
        HomeAccount::Explicit
    } else if active && unified {
        HomeAccount::Retain
    } else {
        HomeAccount::ResolveSearch
    }
}

#[repr(i32)]
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Pane {
    List = 0,
    Reader = 1,
    Split = 2,
}

pub mod input;

/// Resolved home state. On restore, a stale reference is not an actual reader.
pub struct HomePaneState {
    pub saved_list: bool,
    pub restoring: bool,
    pub reader: bool,
    pub reference: bool,
    pub split: bool,
}

pub fn home_pane(state: HomePaneState) -> Pane {
    if state.split {
        Pane::Split
    } else if !state.saved_list && (state.reader || (!state.restoring && state.reference)) {
        Pane::Reader
    } else {
        Pane::List
    }
}

#[no_mangle]
pub extern "C" fn mail_home_pane_v1(
    saved_list: u8,
    restoring: u8,
    reader: u8,
    reference: u8,
    split: u8,
) -> i32 {
    home_pane(HomePaneState {
        saved_list: saved_list != 0,
        restoring: restoring != 0,
        reader: reader != 0,
        reference: reference != 0,
        split: split != 0,
    }) as i32
}

#[repr(i64)]
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum StartupDestination {
    Onboarding = 0,
    Home = 1,
}

/// One row from the account owner's fully initialized, ordered snapshot.
/// Identifiers are opaque: the planner neither parses them nor invents a token.
pub use crate::account_state::catalog::AccountRow as StartupAccount;

/// Recovery must use this exact ticket and the existing owner's durable recheck.
pub use crate::account_state::catalog::RecoveryTicket;

/// A decision over one snapshot, not execution or authority to remove an account.
#[must_use]
pub struct StartupPlan<'a, AccountId, RemovalId> {
    destination: StartupDestination,
    accounts: &'a [StartupAccount<AccountId, RemovalId>],
}

impl<'a, AccountId, RemovalId> StartupPlan<'a, AccountId, RemovalId> {
    /// Consume the plan to inspect its destination and pending tickets in original
    /// order. The launch owner resumes pending removals before opening the
    /// destination; it owns lifecycle admission and must not replay attempts.
    pub fn into_parts(
        self,
    ) -> (
        StartupDestination,
        impl Iterator<Item = RecoveryTicket<'a, AccountId, RemovalId>>,
    ) {
        let recoveries = self
            .accounts
            .iter()
            .filter(|row| !row.finished)
            .map(|row| RecoveryTicket {
                account_id: &row.id,
                removal_id: row.removal_id.as_ref(),
            });
        (self.destination, recoveries)
    }
}

/// Plan only after the account owner has completed hydration. An unavailable or
/// failed snapshot returns the original error, never an empty onboarding plan.
pub fn plan_startup<AccountId, RemovalId, LoadError>(
    snapshot: Result<&[StartupAccount<AccountId, RemovalId>], LoadError>,
) -> Result<StartupPlan<'_, AccountId, RemovalId>, LoadError> {
    let accounts = snapshot?;
    Ok(StartupPlan {
        destination: startup_destination(accounts.iter().any(|row| row.finished)),
        accounts,
    })
}

fn startup_destination(has_finished_account: bool) -> StartupDestination {
    if has_finished_account {
        StartupDestination::Home
    } else {
        StartupDestination::Onboarding
    }
}

/// Compact incomplete account indices into the same snapshot scratch space.
/// Low 32 bits: recovery count in original order. High 32 bits: 0 = setup, 1 = home.
/// The caller retains account/removal IDs and performs no effects until planning succeeds.
/// On -1 the scratch contents must be discarded.
///
/// # Safety
/// For an accepted nonzero `len`, `slots` must point to `len` initialized,
/// aligned i32s in one allocation and be exclusively accessible for this call.
/// The Android adapter supplies one 0 (pending) or 1 (finished) per account.
#[no_mangle]
pub unsafe extern "C" fn mail_startup_plan_v1(slots: *mut i32, len: u32) -> i64 {
    if len == 0 {
        return StartupDestination::Onboarding as i64;
    }
    if slots.is_null()
        || len > i32::MAX as u32
        || len as usize > isize::MAX as usize / core::mem::size_of::<i32>()
    {
        return -1;
    }
    // SAFETY: nonempty and representable; caller lends an exclusive array for this call.
    let slots = unsafe { core::slice::from_raw_parts_mut(slots, len as usize) };
    let mut recover = 0;
    for i in 0..slots.len() {
        match slots[i] {
            0 => {
                slots[recover] = i as i32;
                recover += 1;
            }
            1 => (),
            _ => return -1, // No partial plan may be executed.
        }
    }
    let destination = startup_destination(recover != slots.len());
    ((destination as i64) << 32) | recover as i64
}

#[cfg(test)]
mod home_tests {
    use super::*;
    #[test]
    fn startup_recovers_every_pending_account_in_order_before_choosing_home() {
        // All snapshots through eight accounts, including empty, mixed and pending-only.
        for n in 0..=8 {
            for ready in 0..1u32 << n {
                let mut a = [0; 8];
                for (i, v) in a[..n].iter_mut().enumerate() {
                    *v = ((ready >> i) & 1) as i32;
                }
                let plan = unsafe { mail_startup_plan_v1(a.as_mut_ptr(), n as u32) };
                assert_eq!(plan >> 32, i64::from(ready != 0));
                let mut pending = (0..n).filter(|&i| ready & (1 << i) == 0);
                for &slot in &a[..plan as u32 as usize] {
                    assert_eq!(Some(slot as usize), pending.next());
                }
                assert_eq!(pending.next(), None);
            }
        }
        let mut invalid = [0, 2];
        assert_eq!(unsafe { mail_startup_plan_v1(invalid.as_mut_ptr(), 2) }, -1);
    }

    #[test]
    fn launch_precedence_keeps_secondary_payloads_out_of_the_selected_route() {
        use Entry::*;
        for (args, want) in [
            ([1, 0, 0, 0, 0, 1, 1, 1], Unified),
            ([1, 1, 0, 0, 0, 1, 1, 1], DefaultFolder),
            ([1, 1, 0, 1, 0, 0, 1, 1], DefaultFolder),
            ([1, 1, 0, 1, 1, 0, 1, 1], Unified),
            ([1, 1, 1, 0, 0, 0, 1, 1], AccountFolder),
            ([0, 0, 0, 0, 0, 1, 1, 1], Query),
            ([0, 0, 0, 0, 0, 0, 1, 1], Message),
            ([0, 0, 0, 0, 0, 0, 0, 1], SavedSearch),
            ([0; 8], Unified),
        ] {
            let [s, id, known, unified, inbox, query, message, saved] = args;
            assert_eq!(
                mail_home_entry_v1(s, id, known, unified, inbox, query, message, saved),
                want as i32
            );
        }
    }

    #[test]
    fn restore_uses_actual_reader_not_an_old_intent() {
        for (args, want) in [
            ([0, 0, 0, 1, 0], Pane::Reader),
            ([0, 1, 0, 1, 0], Pane::List),
            ([0, 1, 1, 0, 0], Pane::Reader),
            ([1, 1, 1, 1, 0], Pane::List),
            ([1, 1, 1, 1, 1], Pane::Split),
        ] {
            let [list, restore, reader, reference, split] = args;
            assert_eq!(
                mail_home_pane_v1(list, restore, reader, reference, split),
                want as i32
            );
        }
    }
}
