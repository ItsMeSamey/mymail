//! Portable mail operations. The caller owns transport and account state.
#![no_std]
#![deny(unsafe_op_in_unsafe_fn)]

extern crate alloc;

pub mod ffi;
mod folder_name;
pub mod imap;
mod smtp;
pub mod storage;
