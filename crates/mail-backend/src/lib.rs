//! Shared wire protocols, address policies, compose links and MIME reading.
extern crate alloc;
pub mod mail_file;
mod inline_image;
mod calendar;
pub use inline_image::is_mail_thumbnail;
pub mod passive_action;
pub mod pimalaya;
