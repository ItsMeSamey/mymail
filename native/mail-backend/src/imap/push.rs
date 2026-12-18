//! Reconcile the current push subscriptions against one coherent observation.
//! The host retains account identity, resources and Android service ownership.
#[repr(i32)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Service { Stop, WaitSync, WaitNetwork, WaitAlarm, Listen }

#[repr(u8)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Action { Keep, Start, Stop, Replace, Reconnect }

pub struct Gates {
    pub enabled: bool,
    pub system_sync: bool,
    pub network: bool,
    pub exact_alarms: bool,
    pub network_changed: bool,
}

const CONFIGURED: u8 = 1;
const RUNNING: u8 = 2;
const INVALIDATED: u8 = 4;

impl Gates {
    /// One slot per union member (configured, running, or both), replaced
    /// in place by the effect. Apply all stops before opening new sessions.
    pub fn reconcile(&self, rows: &mut [u8]) -> Service {
        let service = if !self.enabled || !rows.iter().any(|r| r & CONFIGURED != 0) {
            Service::Stop
        } else if !self.system_sync {
            Service::WaitSync
        } else if !self.network {
            Service::WaitNetwork
        } else if !self.exact_alarms {
            Service::WaitAlarm
        } else {
            Service::Listen
        };
        for row in rows {
            let wanted = service == Service::Listen && *row & CONFIGURED != 0;
            *row = match (*row & RUNNING != 0, wanted) {
                (true, false) => Action::Stop,
                (false, true) => Action::Start,
                (true, true) if *row & INVALIDATED != 0 => Action::Replace,
                (true, true) if self.network_changed => Action::Reconnect,
                _ => Action::Keep,
            } as u8;
        }
        service
    }
}

/// Fold distinct folder IDs in configured order, followed by obsolete owners.
/// Sleeping subscriptions still count toward the limit; never start a second
/// connection for the same ID before its timer expires.
pub fn folders(limit: i32, rows: &mut [u8]) -> bool {
    const WAITING: u8 = 4;
    const DUE: u8 = 8;
    let mut remaining = limit.max(0);
    let mut changed = false;
    for row in rows {
        let wanted = *row & CONFIGURED != 0 && remaining > 0;
        if wanted { remaining -= 1; }
        let action = if !wanted && *row & (RUNNING | WAITING | DUE) != 0 {
            Action::Stop
        } else if wanted && *row & (RUNNING | WAITING) == 0 {
            Action::Start
        } else {
            Action::Keep
        };
        changed |= action != Action::Keep;
        *row = action as u8;
    }
    changed
}

/// Preserve provider backoff. An authentication or unknown failure must not
/// inherit the faster retry of a transient network loss.
pub fn retry_ms(reason: i32) -> i64 {
    match reason {
        1 | 2 => 5 * 60_000,
        _ => 60 * 60_000,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn allowed() -> Gates {
        Gates { enabled: true, system_sync: true, network: true, exact_alarms: true, network_changed: true }
    }

    #[test]
    fn folder_budget_reserves_retry_slots_and_retires_excess_workers() {
        let mut rows = [5, 3, 9, 3, 1, 4, 8, 2];
        assert!(folders(3, &mut rows));
        assert_eq!(rows, [0, 0, 1, 2, 0, 2, 2, 2]);
        let mut disabled = [3, 1, 5, 9];
        assert!(folders(-1, &mut disabled));
        assert_eq!(disabled, [2, 0, 2, 2]);
        assert!(!folders(2, &mut [3, 5, 1]));
    }

    #[test]
    fn retries_preserve_long_wait_for_permanent_or_unknown_errors() {
        assert_eq!(retry_ms(0), 3_600_000);
        assert_eq!(retry_ms(1), 300_000);
        assert_eq!(retry_ms(2), 300_000);
        assert_eq!(retry_ms(3), 3_600_000);
        assert_eq!(retry_ms(-1), 3_600_000);
    }

    #[test]
    fn never_wakes_for_disabled_or_unconfigured_accounts() {
        let mut gate = allowed();
        let mut rows = [RUNNING, 0];
        assert_eq!(gate.reconcile(&mut rows), Service::Stop);
        assert_eq!(rows, [Action::Stop as u8, Action::Keep as u8]);
        gate.enabled = false;
        gate.network = false;
        gate.exact_alarms = false;
        let mut rows = [CONFIGURED, CONFIGURED | RUNNING];
        assert_eq!(gate.reconcile(&mut rows), Service::Stop);
        assert_eq!(rows, [Action::Keep as u8, Action::Stop as u8]);
    }

    #[test]
    fn wait_states_never_reconnect_an_existing_session() {
        let mut gate = allowed();
        gate.exact_alarms = false;
        let mut row = [CONFIGURED | RUNNING];
        assert_eq!(gate.reconcile(&mut row), Service::WaitAlarm);
        assert_eq!(row[0], Action::Stop as u8);
        gate.network = false;
        assert_eq!(gate.reconcile(&mut [CONFIGURED]), Service::WaitNetwork);
        gate.system_sync = false;
        assert_eq!(gate.reconcile(&mut [CONFIGURED]), Service::WaitSync);
    }

    #[test]
    fn backend_invalidation_wins_over_a_coalesced_reconnect() {
        let mut rows = [1, 2, 3, 7];
        assert_eq!(allowed().reconcile(&mut rows), Service::Listen);
        assert_eq!(rows, [Action::Start as u8, Action::Stop as u8, Action::Reconnect as u8, Action::Replace as u8]);
        let mut steady = allowed();
        steady.network_changed = false;
        let mut stable = [3];
        assert_eq!(steady.reconcile(&mut stable), Service::Listen);
        assert_eq!(stable[0], Action::Keep as u8);
    }
}
