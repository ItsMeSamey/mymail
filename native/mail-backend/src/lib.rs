//! Portable mail operations. The caller owns transport and account state.
#![no_std]
#![deny(unsafe_op_in_unsafe_fn)]

extern crate alloc;

mod account_setup;
pub mod compose_quote;
mod download_plan;
#[cfg(any(feature = "compose-launch", test))]
pub mod draft;
mod email_sections;
pub mod ffi;
mod flowed;
mod folder_name;
pub mod folder_roles;
pub mod imap;
mod inbox_index;
mod inbox_selection;
pub mod mailbox;
mod mailbox_ffi;
pub mod message_capability;
#[cfg(feature = "mime-catalog")]
mod mime_catalog;
mod mime_decode;
mod mime_encode;
mod mime_params;
#[cfg(any(feature = "inbox-preview", test))]
pub use mime_params::attachment_disposition;
#[cfg(any(feature = "mime-structure", test))]
pub mod mime_structure;
mod mime_transfer;
mod mime_words;
mod preview;
#[cfg(feature = "inbox-preview")]
pub use preview::inbox_text as inbox_preview;
mod reader_css;
mod server_form;
mod smtp;
pub mod storage;
mod thread_headers;
