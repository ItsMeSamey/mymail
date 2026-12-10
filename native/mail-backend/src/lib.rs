//! Portable mail operations. The caller owns transport and account state.
#![no_std]
#![deny(unsafe_op_in_unsafe_fn)]

extern crate alloc;

pub mod account_setup;
pub mod account_state;
pub mod attachment;
#[cfg(any(feature = "compose-launch", test))]
pub mod compose_envelope;
#[cfg(any(feature = "compose-launch", test))]
pub mod compose_presentation;
pub mod compose_quote;
#[cfg(any(feature = "compose-launch", test))]
pub mod compose_recipients;
#[cfg(any(feature = "compose-launch", test))]
pub mod composer_session;
#[cfg(feature = "compose-launch")]
pub mod composer_message;
#[cfg(feature = "html-conversion")]
pub mod html_conversion;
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
pub mod inbox_sort;
pub mod inbox_session;
pub mod launch;
pub mod mailbox;
mod mailbox_ffi;
pub mod message_capability;
#[cfg(feature = "mime-catalog")]
mod mime_catalog;
#[cfg(feature = "mime-catalog")]
pub use mime_catalog::{mime_extension, mime_type_by_extension};
mod mime_decode;
mod mime_encode;
mod mime_params;
#[cfg(feature = "mime-structure")]
pub use mime_params::mime_header_value;
#[cfg(feature = "compose-launch")]
pub use mime_params::decoded_parameter;
#[cfg(any(feature = "inbox-preview", test))]
pub use mime_params::attachment_disposition;
#[cfg(any(feature = "mime-structure", test))]
pub mod mime_structure;
#[cfg(any(feature = "mime-structure", test))]
pub mod message_domain;
#[cfg(any(feature = "mime-structure", test))]
pub mod incoming_message {
    pub mod staging;
}
mod mime_transfer;
mod mime_words;
pub mod notification;
pub mod pending_commands;
mod preview;
#[cfg(feature = "inbox-preview")]
pub use preview::inbox_text as inbox_preview;
mod reader_css;
pub mod reader_session;
#[cfg(any(feature = "mime-structure", test))]
pub mod reader_extract;
pub mod settings_session;
mod server_form;
mod smtp;
pub mod storage;
mod thread_headers;
#[cfg(feature = "compose-launch")]
pub use thread_headers::message_ids as composer_thread_ids;
