//! Portable mail operations. The caller owns transport and account state.
#![no_std]
#![deny(unsafe_op_in_unsafe_fn)]

extern crate alloc;
#[cfg(feature = "live-mail")]
extern crate std;

pub mod account_setup;
pub mod account_state;
pub mod attachment;
pub mod capabilities;
pub mod compose_envelope;
pub mod compose_presentation;
pub mod compose_quote;
// Share editor decisions without requiring the full MIME/HTML builder.
#[path = "composer_session/attachments.rs"]
pub mod composer_attachments;
#[path = "composer_session/navigation.rs"]
pub mod composer_navigation;
#[path = "composer_session/write.rs"]
pub mod composer_write;
#[path = "composer_session/source.rs"]
pub mod composer_source;
#[path = "composer_session/journal.rs"]
pub mod composer_journal;
pub mod compose_recipients;
#[cfg(any(feature = "compose-launch", test))]
pub mod composer_session;
#[path = "composer_message/draft_identity.rs"]
pub mod draft_identity;
#[path = "composer_message/body.rs"]
pub mod compose_body;
#[cfg(feature = "compose-launch")]
pub mod composer_message;
#[cfg(feature = "html-conversion")]
pub mod html_conversion;
pub mod download_plan;
#[path = "draft/message_id.rs"]
pub mod message_id;
pub mod draft;
mod email_sections;
pub use email_sections::section_spans;
pub mod ffi;
mod flowed;
pub use flowed::deflow_units;
mod folder_name;
pub use folder_name::convert as imap_folder_name;
pub mod folder_roles;
pub mod imap;
pub mod pimalaya;
pub mod autocrypt;
pub mod inbox_index;
mod inbox_selection;
pub mod inbox_sort;
pub mod inbox_session;
pub mod local_query;
pub mod launch;
pub mod mailbox;
mod mailbox_ffi;
#[path = "message_domain/charset_jis.rs"]
pub mod mail_jis;
#[path = "message_domain/charset_iso2022.rs"]
pub mod mail_iso2022;
#[path = "message_domain/charset_policy.rs"]
pub mod mail_charset_policy;
pub mod message_capability;
pub mod mail_file;
#[cfg(feature = "mime-catalog")]
mod mime_catalog;
#[cfg(feature = "mime-catalog")]
pub use mime_catalog::{mime_extension, mime_type_by_extension};
mod mime_decode;
mod mime_encode;
pub use mime_encode::{check_generated_header, format_mime_fields, GeneratedFieldIssue};
pub mod mime_alternative;
pub mod mime_html_hint;
pub mod mime_params;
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
pub mod mime_transfer;
mod mime_words;
pub mod notification;
pub mod outbox;
pub mod pending_commands;
pub mod pop3;
#[cfg(any(feature = "inbox-preview", feature = "html-conversion", test))]
mod preview;
#[cfg(feature = "html-conversion")]
pub use preview::AndroidPreview;
#[cfg(feature = "inbox-preview")]
pub use preview::inbox_text as inbox_preview;
pub mod reader_css;
pub mod reader_session;
#[cfg(any(feature = "mime-structure", test))]
pub mod reader_extract;
pub mod settings_session;
mod server_form;
pub mod smtp;
pub mod storage;
pub mod unread_widget;
mod utf16;
mod thread_headers;
pub use thread_headers::store as thread_store;
#[cfg(feature = "compose-launch")]
pub use thread_headers::message_ids as composer_thread_ids;
