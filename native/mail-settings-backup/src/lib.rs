//! Portable `.k9s` / `k9settings` compatibility codec and import plans.
//! No filesystem, database, account publication, authentication or network effects.
//! Credential-bearing models intentionally omit Debug and diagnostics omit values.
pub mod account;
pub mod combined;
pub mod folder;
pub mod global;
pub mod identity;
pub mod model;
pub mod reader;
pub mod server;
pub mod transaction;
pub mod writer;
pub const CONTENT_VERSION:i32=119;
pub const FILE_FORMAT_VERSION:i32=1;
pub const FILE_EXTENSION:&str="k9s";
pub const ROOT_ELEMENT:&str="k9settings";
pub use reader::parse;
pub use writer::serialize;

pub mod pipeline;
pub mod export;

/// UTF-8 document entry point for host-provided bytes, with no URI/file access.
pub fn parse_bytes(bytes:&[u8])->Result<model::Contents,reader::ReadError>{
 let text=core::str::from_utf8(bytes).map_err(|_|reader::ReadError::InvalidXml)?;
 reader::parse(text)
}
/// Public export always projects through registered schemas before serialization.
pub fn export_document(snapshot:export::ExportSnapshot<'_>,options:export::ExportOptions<'_>,
 valid_address:impl Fn(&str)->bool)->Result<String,writer::WriteError>{
 writer::serialize(&export::project_export(snapshot,options,valid_address))
}
