//! Portable mail operations. The caller owns transport and account state.
#![no_std]
#![deny(unsafe_op_in_unsafe_fn)]

extern crate alloc;

pub mod ffi;
mod flowed;
mod folder_name;
pub mod folder_roles;
pub mod imap;
pub mod mailbox;
mod mailbox_ffi;
mod mime_catalog;
mod mime_encode;
mod mime_params;
mod mime_words;
mod smtp;
pub mod storage;
mod thread_headers;
