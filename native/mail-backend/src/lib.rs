//! Portable mail operations. The caller owns transport and account state.
#![no_std]
#![deny(unsafe_op_in_unsafe_fn)]

extern crate alloc;

pub mod ffi;
mod flowed;
mod folder_name;
pub mod imap;
mod mime_params;
mod smtp;
pub mod storage;
mod thread_headers;
