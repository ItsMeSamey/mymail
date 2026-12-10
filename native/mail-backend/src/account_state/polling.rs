//! Portable polling-settings lifecycle. Keep one owner across screens. The
//! host serializes callers, drives the requested operations, and reports their
//! results even if the initiating screen is dismissed.

use alloc::{collections::BTreeMap, sync::Arc};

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
        if self.active.is_some() {
            return Change::Busy;
        }
        // The settings owner round-trips signed intervals, including off.
        let attempt = self.begin(account, Phase::Persisting);
        Change::Persist { minutes, attempt }
    }

    pub fn retry(&mut self, account: AccountId) -> Change {
        if self.active.is_some() {
            return Change::Busy;
        }
        if !self.pending.contains_key(&account) {
            return Change::NoPending;
        }
        let attempt = self.begin(account, Phase::Reading);
        Change::ReadLatest { attempt }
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
        match result {
            StoreResult::Found { minutes } => {
                active.phase = Phase::Scheduling { minutes, retry };
                FollowUp::Reconcile { attempt: attempt.clone() }
            }
            StoreResult::MissingAccount => {
                self.pending.remove(&active.account);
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
        let completion = match result {
            ScheduleResult::Reconciled => {
                self.pending.remove(&active.account);
                if retry { Completion::Retried { minutes } } else { Completion::Saved }
            }
            ScheduleResult::Failed | ScheduleResult::Cancelled => {
                self.pending.insert(active.account.clone(), minutes);
                match result {
                    ScheduleResult::Failed => Completion::SchedulingPending,
                    _ => Completion::Cancelled,
                }
            }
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
