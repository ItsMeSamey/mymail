//! Existing Mail JVM entry points, linked into the single Android runtime DSO.
// Keep the backend dependency in the link graph for the C-ABI domain calls.
extern crate mail_backend;

mod buffers;
#[cfg(any(feature = "reader-css", feature = "compose-quote", feature = "reader-refile",
    feature = "settings-search", feature = "message-preview", feature = "smtp-status"))]
mod jvm_text;
#[cfg(feature = "settings-search")]
mod settings_search;
#[cfg(feature = "settings-search")]
mod backup;
#[cfg(feature = "inbox-selection")]
mod inbox;
#[cfg(feature = "compose-quote")]
mod compose;
#[cfg(any(feature = "message-preview", feature = "flowed-body"))]
mod text;
#[cfg(any(feature = "reader-css", feature = "thread-headers", feature = "reader-refile"))]
mod reader;
// Share only the bounded paint helpers, not the renderer dependency graph.
#[cfg(feature = "reader-css")]
extern crate jni_sys;
#[cfg(feature = "reader-css")]
#[path = "../../mail-renderer/src/android_reader_contrast.rs"]
mod android_reader_contrast;
#[cfg(feature = "reader-css")]
#[path = "../../mail-renderer/src/android_canvas.rs"]
mod android_canvas;
#[cfg(feature = "reader-css")]
mod reader_paint;
#[cfg(feature = "reader-css")]
mod reader_html;

#[cfg(feature = "mime-catalog")]
mod mime_catalog;
#[cfg(feature = "mime-parameters")]
mod autocrypt;
#[cfg(feature = "mime-parameters")]
mod mime_decode;
#[cfg(feature = "mime-parameters")]
mod mime_encode;
#[cfg(feature = "mime-parameters")]
mod mime_params;
#[cfg(feature = "mime-parameters")]
mod mime_transfer;
#[cfg(feature = "mime-parameters")]
mod mime_wire;

#[cfg(feature = "folder-roles")]
mod folder_roles;

#[cfg(feature = "storage-accounting")]
mod storage;
#[cfg(feature = "storage-accounting")]
mod pending;
#[cfg(feature = "storage-accounting")]
mod legacy_row_id;
#[cfg(feature = "imap-folder-name")]
mod folder_name;
#[cfg(feature = "mailbox")]
mod mailbox;
#[cfg(feature = "account-setup")]
mod account_setup;
#[cfg(feature = "account-setup")]
mod launch;

#[cfg(any(feature = "download-plan", feature = "smtp-status"))]
mod capabilities;
#[cfg(feature = "download-plan")]
mod download_plan;
#[cfg(feature = "download-plan")]
mod pop3;
#[cfg(feature = "server-form")]
mod server_form;
#[cfg(feature = "imap-plan")]
mod imap;
#[cfg(feature = "smtp-status")]
mod outbox;
#[cfg(feature = "smtp-status")]
mod smtp;
#[cfg(feature = "smtp-status")]
mod smtp_body;
