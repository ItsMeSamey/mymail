//! MIME structure and the distinct legacy text selection policies.
use alloc::{string::String, vec::Vec};

use crate::mime_structure::{framing, part_headers, Fields, MAX_COMPLETE, MAX_DEPTH, MAX_PARTS};

/// An entity borrows its original wire body, including transfer encoding.
/// Encapsulated messages are opaque to the text selectors (not multipart bodies).
pub struct Entity<'a> {
    pub fields: Fields,
    pub body: &'a [u8],
    pub media_type: String,
    pub children: Vec<Entity<'a>>,
}

impl<'a> Entity<'a> {
    /// Parse a complete message, rejecting incomplete or over-budget structure
    /// rather than selecting a part from an ambiguous prefix.
    pub fn parse(raw: &'a [u8]) -> Result<Self, ()> {
        if raw.len() > MAX_COMPLETE {
            return Err(());
        }
        let mut remaining = MAX_PARTS;
        Self::parse_part(raw, "text/plain", 0, &mut remaining)
    }

    fn parse_part(
        raw: &'a [u8],
        default: &str,
        depth: usize,
        remaining: &mut usize,
    ) -> Result<Self, ()> {
        let (fields, body) = part_headers(raw, true).ok_or(())?;
        let content_type =
            framing::structural_type(fields.media.as_deref().unwrap_or(default)).ok_or(())?;
        let media_type = content_type.kind.to_ascii_lowercase();
        let children = if media_type.starts_with("multipart/") {
            if depth >= MAX_DEPTH
                || fields.encoding.as_deref().is_some_and(|encoding| {
                    !["7bit", "8bit", "binary"]
                        .iter()
                        .any(|kind| encoding.eq_ignore_ascii_case(kind))
                })
            {
                return Err(());
            }
            let parts =
                framing::children(body, content_type.boundary.as_deref().ok_or(())?, *remaining)
                    .ok_or(())?;
            *remaining = (*remaining).checked_sub(parts.len()).ok_or(())?;
            let default = framing::default_child_type(&media_type);
            parts
                .into_iter()
                .map(|part| Self::parse_part(part, default, depth + 1, remaining))
                .collect::<Result<Vec<_>, _>>()?
        } else {
            Vec::new()
        };
        Ok(Self { fields, body, media_type, children })
    }

    /// TextPartFinder: use the first matching part except in an alternative,
    /// where direct plain text wins, nested matches replace the fallback,
    /// and direct HTML can only initialize the fallback.
    pub fn first_text(&self) -> Option<&Self> {
        match self.media_type.as_str() {
            "text/plain" | "text/html" => Some(self),
            "multipart/alternative" => {
                let mut fallback = None;
                for child in &self.children {
                    match child.media_type.as_str() {
                        "text/plain" => return Some(child),
                        "text/html" if fallback.is_none() => fallback = Some(child),
                        _ if !child.children.is_empty() => {
                            if let Some(candidate) = child.first_text() {
                                fallback = Some(candidate);
                            }
                        }
                        _ => {}
                    }
                }
                fallback
            }
            _ => self.children.iter().find_map(Self::first_text),
        }
    }

    /// MimeUtility.findFirstPartByMimeType: depth-first in wire order.
    pub fn find_type(&self, media_type: &str) -> Option<&Self> {
        if self.media_type.starts_with("multipart/") {
            self.children.iter().find_map(|child| child.find_type(media_type))
        } else {
            self.media_type.eq_ignore_ascii_case(media_type).then_some(self)
        }
    }

    /// BodyTextExtractor: select the preferred type across the entire tree
    /// before falling back to the other type. Conversion is caller-owned.
    pub fn preferred_text(&self, prefer_html: bool) -> Option<&Self> {
        let (primary, fallback) = if prefer_html {
            ("text/html", "text/plain")
        } else {
            ("text/plain", "text/html")
        };
        self.find_type(primary).or_else(|| self.find_type(fallback))
    }
}
