//! Streaming received MIME. Parser-local IDs never grant storage authority.
//! Leaves stream to the caller factory without a whole-message body buffer.
//! Legacy quoted-printable decoding retains an undecided whitespace run until
//! its line ending; memory is proportional to that run, not strictly constant.
//! BodyFactory owns staging cleanup, including every finished handle on abort.
use alloc::{string::String, vec::Vec};
use super::Headers;
mod input;
mod boundary;
mod headers;
mod descriptor;
mod parser;
mod size;
mod transfer;
mod memory;
#[cfg(test)]
mod tests;
pub use memory::{MemoryFactory, MemoryError, Slice};
pub use parser::parse;
pub use size::decoded_size;

pub trait Read {
    type Error;
    /// Zero means EOF for a nonempty destination; short positive reads are allowed.
    fn read(&mut self, output: &mut [u8]) -> Result<usize, Self::Error>;
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Segment { Leaf, Preamble, Epilogue }
pub struct BodyInfo<'a> { pub part: PartId, pub segment: Segment, pub media_type: &'a str, pub encoding: &'a str }
/// One parse transaction, at most one active writer. Abort reclaims every staged
/// body, including finished handles. Commit transfers handle ownership, but never
/// authorizes store adoption or closes/deletes the caller's source stream.
pub trait BodyFactory {
    type Body;
    type Error;
    /// Failure must be atomic: do not leave a newly admitted transaction.
    fn begin_message(&mut self) -> Result<(), Self::Error>;
    fn begin_body(&mut self, info: BodyInfo<'_>) -> Result<(), Self::Error>;
    fn write_body(&mut self, bytes: &[u8]) -> Result<(), Self::Error>;
    fn finish_body(&mut self) -> Result<Self::Body, Self::Error>;
    fn commit_message(&mut self) -> Result<(), Self::Error>;
    fn abort_message(&mut self);
    /// Delete a finished but unreferenced body within this transaction.
    fn discard_body(&mut self, body: Self::Body) -> Result<(), Self::Error>;
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PartId(pub usize);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Recursion { Recurse, OpaqueMessages, ExceptAttachedMessages }
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Config {
    pub recursion: Recursion,
    /// Legacy EOLConvertingInputStream canonicalizes bare CR/LF globally.
    pub normalize_eol: bool,
    pub max_depth: usize,
    /// Includes the root; the legacy discovered-parts cap is 512 excluding root.
    pub max_parts: usize,
    pub max_header_bytes: usize,
    pub max_fields: usize,
}
impl Default for Config {
    fn default() -> Self { Self { recursion: Recursion::Recurse, normalize_eol: true,
        max_depth: 64, max_parts: 513, max_header_bytes: 1024 * 1024, max_fields: 16_384 } }
}
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Descriptor {
    pub media_type: String,
    pub encoding: String,
    pub boundary: Option<String>,
    pub charset: Option<String>,
    /// Decrypted profile's sticky explicit message/rfc822 plus attachment fields.
    pub attached: bool,
}
pub enum Body<B> {
    Missing,
    Leaf(B),
    Multipart { boundary: String, preamble: Option<B>, epilogue: Option<B>, children: Vec<PartId> },
    Message(PartId),
}
pub struct Part<B> {
    pub parent: Option<PartId>,
    pub raw_header: Vec<u8>,
    pub headers: Headers,
    pub descriptor: Descriptor,
    pub body: Body<B>,
}
pub struct Message<B> {
    pub parts: Vec<Part<B>>,
    /// MIME framing evidence only; transport completeness remains caller-owned.
    pub framing_complete: bool,
}
#[derive(Debug, Eq, PartialEq)]
pub enum Error<R, F> { Read(R), Factory(F), InvalidReadCount, HeaderBudget, PartBudget, DepthBudget, InvalidState, Resource }
