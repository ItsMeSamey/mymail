//! Portable account values and settings decisions. Hosts supply completely
//! initialized snapshots and execute effects under existing account ownership.
//! This module neither opens a store nor authenticates.

pub mod catalog;
pub mod controls;
pub mod defaults;
pub mod folders;
pub mod model;
pub mod mutations;
pub mod navigation;
pub mod notifications;
pub mod openpgp;
pub mod polling;
pub mod session;

pub use catalog::{AccountRow, HydratedAccountSnapshot, RecoveryTicket, SnapshotLoad};
pub use crate::account_setup::{Action as SetupAction, Event as SetupEvent, Route as SetupRoute, Setup};
