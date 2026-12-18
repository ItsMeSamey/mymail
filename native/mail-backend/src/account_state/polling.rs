//! Portable polling-settings lifecycle. Keep one owner across screens. The
//! host serializes callers, drives the requested operations, and reports their
//! results even if the initiating screen is dismissed.

use alloc::{collections::BTreeMap, sync::Arc};

/// Account scheduling and individual folders share one wall-clock policy.
/// A clock rollback makes an enabled poll due immediately. Subtract elapsed
/// time instead of adding to a persisted timestamp that may be near i64::MAX.
pub fn periodic_delay(minutes: i32, last: i64, now: i64) -> Option<i64> {
    if minutes <= 0 { return None; }
    if last > now { return Some(0); }
    Some((i64::from(minutes) * 60_000 - now.saturating_sub(last)).max(0))
}

#[cfg(test)]
#[test]
fn periodic_clock_boundaries() {
    assert_eq!(periodic_delay(-1, 0, 1), None);
    assert_eq!(periodic_delay(0, i64::MAX, 1), None);
    assert_eq!(periodic_delay(15, 12, 11), Some(0));
    assert_eq!(periodic_delay(15, 12, 900_011), Some(1));
    assert_eq!(periodic_delay(15, 12, 900_012), Some(0));
    assert_eq!(periodic_delay(15, i64::MIN, i64::MAX), Some(0));
    assert_eq!(periodic_delay(15, i64::MAX, i64::MAX), Some(900_000));
}

#[derive(Clone)]
pub struct Attempt(Arc<()>);

pub enum Change {
    Persist { minutes: i32, attempt: Attempt },
    ReadLatest { attempt: Attempt },
    NoPending,
    /// No operation was admitted. Queue and retry the original command when idle.
    Busy,
}

pub enum FollowUp {
    /// Reconcile through the scheduler owner, which may re-read current
    /// account state immediately before scheduling.
    Reconcile { attempt: Attempt },
    MissingAccount,
    StoreFailed,
    Cancelled,
    Stale,
}

pub enum StoreResult {
    /// Interval from the actual saved/read account, not the requested value.
    Found { minutes: i32 },
    MissingAccount,
    Failed,
    Cancelled,
}

pub enum ScheduleResult {
    Reconciled,
    Failed,
    Cancelled,
}

#[derive(Debug, PartialEq, Eq)]
pub enum Completion {
    Saved,
    Retried { minutes: i32 },
    SchedulingPending,
    Cancelled,
    Stale,
}

// The Android mutex already owns serialization. Give its holder one plan
// before touching storage, so no second JNI call can strand a committed edit.
enum Command<T> { Idle, Persist(T), ReadLatest }

fn command<T>(selection: Option<T>, pending: bool) -> Command<T> {
    match selection {
        Some(value) => Command::Persist(value),
        None if pending => Command::ReadLatest,
        None => Command::Idle,
    }
}

#[repr(u8)]
enum Pending { Keep, Clear, RememberSaved }

impl StoreResult {
    const fn pending(&self) -> Pending {
        match self {
            Self::MissingAccount => Pending::Clear,
            Self::Found { .. } | Self::Failed | Self::Cancelled => Pending::Keep,
        }
    }
}

impl ScheduleResult {
    const fn pending(&self) -> Pending {
        match self {
            Self::Reconciled => Pending::Clear,
            Self::Failed | Self::Cancelled => Pending::RememberSaved,
        }
    }
}

/// Two-bit command, then pending-map effects for each terminal host outcome.
/// A found account always proceeds to reconciliation using its actual interval.
pub fn plan_v1(retry: bool, pending: bool) -> i32 {
    let action = match command((!retry).then_some(()), pending) {
        Command::Idle => 0,
        Command::Persist(()) => 1,
        Command::ReadLatest => 2,
    };
    action | (StoreResult::MissingAccount.pending() as i32) << 2
        | (StoreResult::Failed.pending() as i32) << 4
        | (StoreResult::Cancelled.pending() as i32) << 6
        | (ScheduleResult::Reconciled.pending() as i32) << 8
        | (ScheduleResult::Failed.pending() as i32) << 10
        | (ScheduleResult::Cancelled.pending() as i32) << 12
}

enum Phase {
    Persisting,
    Reading,
    Scheduling { minutes: i32, retry: bool },
}

struct Active<AccountId> {
    account: AccountId,
    attempt: Attempt,
    phase: Phase,
}

pub struct Polling<AccountId> {
    active: Option<Active<AccountId>>,
    pending: BTreeMap<AccountId, i32>,
}

impl<AccountId> Default for Polling<AccountId> {
    fn default() -> Self {
        Self { active: None, pending: BTreeMap::new() }
    }
}

impl<AccountId: Ord + Clone> Polling<AccountId> {
    pub fn pending_frequency(&self, account: &AccountId) -> Option<i32> {
        self.pending.get(account).copied()
    }

    pub fn select(&mut self, account: AccountId, minutes: i32) -> Change {
        self.request(account, Some(minutes))
    }

    pub fn retry(&mut self, account: AccountId) -> Change {
        self.request(account, None)
    }

    fn request(&mut self, account: AccountId, minutes: Option<i32>) -> Change {
        if self.active.is_some() {
            return Change::Busy;
        }
        match command(minutes, minutes.is_none() && self.pending.contains_key(&account)) {
            Command::Idle => Change::NoPending,
            Command::ReadLatest => Change::ReadLatest { attempt: self.begin(account, Phase::Reading) },
            Command::Persist(minutes) => Change::Persist { minutes, attempt: self.begin(account, Phase::Persisting) },
        }
    }

    pub fn store_completed(&mut self, attempt: &Attempt, result: StoreResult) -> FollowUp {
        let Some(active) = self.active.as_mut() else { return FollowUp::Stale };
        if !Arc::ptr_eq(&active.attempt.0, &attempt.0) {
            return FollowUp::Stale;
        }
        let retry = match active.phase {
            Phase::Reading => true,
            Phase::Persisting => false,
            Phase::Scheduling { .. } => return FollowUp::Stale,
        };
        if matches!(result.pending(), Pending::Clear) {
            self.pending.remove(&active.account);
        }
        match result {
            StoreResult::Found { minutes } => {
                active.phase = Phase::Scheduling { minutes, retry };
                FollowUp::Reconcile { attempt: attempt.clone() }
            }
            StoreResult::MissingAccount => {
                self.active = None;
                FollowUp::MissingAccount
            }
            StoreResult::Failed | StoreResult::Cancelled => {
                self.active = None;
                match result {
                    StoreResult::Failed => FollowUp::StoreFailed,
                    _ => FollowUp::Cancelled,
                }
            }
        }
    }

    pub fn schedule_completed(
        &mut self,
        attempt: &Attempt,
        result: ScheduleResult,
    ) -> Completion {
        let Some(active) = self.active.as_ref() else { return Completion::Stale };
        if !Arc::ptr_eq(&active.attempt.0, &attempt.0) {
            return Completion::Stale;
        }
        let Phase::Scheduling { minutes, retry } = active.phase else {
            return Completion::Stale;
        };
        match result.pending() {
            Pending::Keep => {}
            Pending::Clear => { self.pending.remove(&active.account); }
            Pending::RememberSaved => { self.pending.insert(active.account.clone(), minutes); }
        }
        let completion = match result {
            ScheduleResult::Reconciled if retry => Completion::Retried { minutes },
            ScheduleResult::Reconciled => Completion::Saved,
            ScheduleResult::Failed => Completion::SchedulingPending,
            ScheduleResult::Cancelled => Completion::Cancelled,
        };
        self.active = None;
        completion
    }

    fn begin(&mut self, account: AccountId, phase: Phase) -> Attempt {
        let attempt = Attempt(Arc::new(()));
        self.active = Some(Active { account, phase, attempt: attempt.clone() });
        attempt
    }
}
