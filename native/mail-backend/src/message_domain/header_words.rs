//! Decode display text only after separating addresses and structured fields.
//! The original header bytes remain authoritative for routing and signatures.
pub use mailcraft_mime::decode_words as decode;
