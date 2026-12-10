//! Existing Mail JVM entry points, linked into the single Android runtime DSO.
// Keep the backend dependency in the link graph for the C-ABI domain calls.
extern crate mail_backend;

mod buffers;
#[cfg(feature = "inbox-selection")]
mod inbox;
#[cfg(feature = "compose-quote")]
mod compose;
#[cfg(any(feature = "message-preview", feature = "flowed-body"))]
mod text;
#[cfg(any(feature = "reader-css", feature = "thread-headers", feature = "reader-refile"))]
mod reader;

#[cfg(feature = "mime-catalog")]
mod mime_catalog;
#[cfg(feature = "mime-parameters")]
mod mime_decode;
#[cfg(feature = "mime-parameters")]
mod mime_encode;
#[cfg(feature = "mime-parameters")]
mod mime_params;
#[cfg(feature = "mime-parameters")]
mod mime_transfer;

#[cfg(feature = "folder-roles")]
mod folder_roles;

#[cfg(feature = "storage-accounting")]
mod storage;
#[cfg(feature = "imap-folder-name")]
mod folder_name;
#[cfg(feature = "mailbox")]
mod mailbox;
#[cfg(feature = "account-setup")]
mod account_setup;

#[cfg(feature = "download-plan")]
mod download_plan;
#[cfg(feature = "server-form")]
mod server_form;
#[cfg(feature = "imap-plan")]
mod imap;
#[cfg(feature = "smtp-status")]
mod smtp;
