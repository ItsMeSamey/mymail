//! Display selection over the shared parsed MIME tree. No decryption, downloads,
//! charset conversion or HTML execution occurs here. Paths refer to the selected
//! source tree (replacement for decrypted results), never the encrypted original.
use alloc::{string::String, vec::Vec};
use crate::message_domain::Entity;
pub mod assembly;

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Protection { Ordinary, Signed, Decrypted, EncryptedOpaque, Failed(String) }
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Availability { Complete, Partial, Missing }
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PartRef { pub path: Vec<usize>, pub media_type: String, pub content_id: Option<String> }
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Viewable { Plain(PartRef), Html(PartRef), Alternative { plain: Vec<Viewable>, html: Vec<Viewable> }, MessageHeader { part: PartRef, headers: Vec<(String, String)> } }
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Extraction {
    pub display: Option<assembly::DisplayContent>, pub protection: Protection, pub availability: Availability,
    pub viewables: Vec<Viewable>, pub attachments: Vec<PartRef>,
    pub signed_parts: Vec<PartRef>, pub errors: Vec<PartRef>,
}
impl Extraction {
    pub fn no_viewable_parts(&self) -> bool { self.viewables.is_empty() }

}
/// Caller supplies crypto classification from its existing crypto structure owner.
/// Missing or opaque sources do not become a decoded empty body.
pub fn extract(root: Option<&Entity<'_>>, availability: Availability, protection: Protection) -> Extraction {
    let mut out = Extraction { display: None, protection, availability, viewables: Vec::new(), attachments: Vec::new(), signed_parts: Vec::new(), errors: Vec::new() };
    if out.availability == Availability::Missing || matches!(out.protection, Protection::EncryptedOpaque | Protection::Failed(_)) { return out; }
    if let Some(root) = root { let mut viewables = Vec::new(); walk(root, &mut Vec::new(), &mut viewables, &mut out); out.viewables = viewables; }
    else { out.availability = Availability::Missing; }
    out
}
fn reference(e: &Entity<'_>, path: &[usize]) -> PartRef {
    PartRef { path: path.into(), media_type: e.media_type.clone(), content_id: e.fields.content_id.clone() }
}
fn walk(e: &Entity<'_>, path: &mut Vec<usize>, views: &mut Vec<Viewable>, out: &mut Extraction) {
    let part = reference(e, path);
    let attachment = e.fields.disposition.as_deref().is_some_and(|s| s.split(';').next().unwrap_or("").trim().eq_ignore_ascii_case("attachment"));
    if e.media_type == "multipart/signed" {
        out.signed_parts.push(part);
        if let Some(child) = e.children.first() { path.push(0); walk(child, path, views, out); path.pop(); }
    } else if e.media_type == "multipart/alternative" {
        let mut plain = Vec::new();
        alternative_plain(e, path, true, &mut plain);
        let known: Vec<_> = plain.iter().filter_map(|v| if let Viewable::Plain(p) = v { Some(p.path.clone()) } else { None }).collect();
        let mut html = Vec::new();
        alternative_html(e, path, true, &known, &mut html, out);
        if !plain.is_empty() || !html.is_empty() { views.push(Viewable::Alternative { plain, html }); }
    } else if e.media_type.starts_with("multipart/") {
        for (index, child) in e.children.iter().enumerate() { path.push(index); walk(child, path, views, out); path.pop(); }
    } else if textual(e) && e.media_type == "text/plain" { views.push(Viewable::Plain(part)); }
    else if textual(e) && (e.media_type == "text/html" || e.media_type == "application/pgp") { views.push(Viewable::Html(part)); }
    else if !attachment && e.media_type == "message/rfc822" { if path.len() >= crate::mime_structure::MAX_DEPTH { out.errors.push(part); return; }
        match e.decode_body(crate::mime_structure::MAX_COMPLETE).ok().and_then(|bytes| {
            let message = crate::message_domain::Message::parse_complete(&bytes).ok()?;
            let headers = message.headers.fields().iter().filter_map(|h| h.text().map(|value| (String::from(h.name()), crate::message_domain::header_words::decode(value)))).collect();
            views.push(Viewable::MessageHeader { part: part.clone(), headers });
            path.push(0); walk(&message.entity, path, views, out); path.pop(); Some(())
        }) { Some(()) => {}, None => { out.errors.push(part.clone()); out.attachments.push(part); } } }
    else if !matches!(e.media_type.as_str(), "application/pgp-signature" | "text/rfc822-headers") { out.attachments.push(part); }
}

fn textual(e: &Entity<'_>) -> bool {
    !e.fields.disposition.as_deref().is_some_and(|d| crate::mime_structure::framing::disposition(d).is_none_or(|d| d.kind.eq_ignore_ascii_case("attachment") || d.named))
}
fn alternative_plain(e: &Entity<'_>, path: &mut Vec<usize>, direct: bool, views: &mut Vec<Viewable>) {
    for (i, child) in e.children.iter().enumerate() {
        let before = views.len(); path.push(i);
        if !child.children.is_empty() { alternative_plain(child, path, false, views); }
        else if textual(child) && child.media_type == "text/plain" { views.push(Viewable::Plain(reference(child, path))); }
        path.pop(); if direct && views.len() > before { break; }
    }
}
fn alternative_html(e: &Entity<'_>, path: &mut Vec<usize>, direct: bool, known: &[Vec<usize>], views: &mut Vec<Viewable>, out: &mut Extraction) {
    let mut found = false;
    for (i, child) in e.children.iter().enumerate() {
        path.push(i);
        if !child.children.is_empty() {
            if direct && found { remaining_attachments(child, path, known, out); }
            else { let before = views.len(); alternative_html(child, path, false, known, views, out); found |= views.len() > before; }
        } else if !(direct && found) && textual(child) && child.media_type == "text/html" {
            views.push(Viewable::Html(reference(child, path))); found = true;
        } else if !known.contains(path) { out.attachments.push(reference(child, path)); }
        path.pop();
    }
}
fn remaining_attachments(e: &Entity<'_>, path: &mut Vec<usize>, known: &[Vec<usize>], out: &mut Extraction) {
    for (i, child) in e.children.iter().enumerate() {
        path.push(i);
        if !child.children.is_empty() { remaining_attachments(child, path, known, out); }
        else if !known.contains(path) { out.attachments.push(reference(child, path)); }
        path.pop();
    }
}

/// Header values are already unfolded/decoded by message_domain header owners.
/// A present empty protected Subject intentionally replaces the outer subject.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Subject { pub value: Option<String>, pub protected: bool }
pub fn select_subject(outer: Option<String>, encrypted_annotation: bool, protected_headers_parameter: Option<&str>, inner: Option<String>) -> Subject {
    if encrypted_annotation && protected_headers_parameter.is_some_and(|v| v.eq_ignore_ascii_case("v1")) {
        if let Some(value) = inner { return Subject { value: Some(value), protected: true }; }
    }
    Subject { value: outer, protected: false }
}

/// Resolve a selected path while decoded encapsulated storage remains alive.
/// The callback prevents a borrowed entity escaping its temporary decoded bytes.
pub fn with_part<R>(root: &Entity<'_>, path: &[usize], use_part: impl FnOnce(&Entity<'_>) -> R) -> Option<R> {
    fn descend<R>(entity: &Entity<'_>, path: &[usize], use_part: impl FnOnce(&Entity<'_>) -> R) -> Option<R> {
        let Some((&index, tail)) = path.split_first() else { return Some(use_part(entity)); };
        if entity.media_type == "message/rfc822" {
            if index != 0 { return None; }
            let bytes = entity.decode_body(crate::mime_structure::MAX_COMPLETE).ok()?;
            let message = crate::message_domain::Message::parse_complete(&bytes).ok()?;
            descend(&message.entity, tail, use_part)
        } else { descend(entity.children.get(index)?, tail, use_part) }
    }
    if path.len() > crate::mime_structure::MAX_DEPTH { return None; }
    descend(root, path, use_part)
}

#[cfg(all(feature = "html-conversion", feature = "charset"))]
pub mod adapter;

/// Complete extraction transaction: conversion errors leave the caller's active
/// session untouched. Successful results carry display content into Extracted.
pub fn extract_for_display<C: assembly::DisplayText>(root: Option<&Entity<'_>>, availability: Availability, protection: Protection, include_plain: bool, converter: &mut C) -> Result<Extraction, C::Error> {
    let mut result = extract(root, availability, protection);
    if result.availability != Availability::Missing && !matches!(result.protection, Protection::EncryptedOpaque | Protection::Failed(_)) {
        result.display = Some(assembly::assemble(&result, include_plain, converter)?);
    }
    Ok(result)
}

#[cfg(feature = "html-conversion")]
mod cleaner;

/// Resolve content together with its nearest enclosing message's charset context.
pub fn with_part_context<R>(root: &Entity<'_>, headers: Option<&crate::message_domain::Headers>, path: &[usize], callback: impl FnOnce(&Entity<'_>, Option<&crate::message_domain::Headers>) -> R) -> Option<R> {
    fn descend<R>(entity: &Entity<'_>, headers: Option<&crate::message_domain::Headers>, path: &[usize], callback: impl FnOnce(&Entity<'_>, Option<&crate::message_domain::Headers>) -> R) -> Option<R> {
        let Some((&index, tail)) = path.split_first() else { return Some(callback(entity, headers)); };
        if entity.media_type == "message/rfc822" {
            if index != 0 { return None; }
            let bytes = entity.decode_body(crate::mime_structure::MAX_COMPLETE).ok()?;
            let message = crate::message_domain::Message::parse_complete(&bytes).ok()?;
            descend(&message.entity, Some(&message.headers), tail, callback)
        } else { descend(entity.children.get(index)?, headers, tail, callback) }
    }
    if path.len() > crate::mime_structure::MAX_DEPTH { return None; }
    descend(root, headers, path, callback)
}

#[cfg(feature = "html-conversion")]
mod annotations;
#[cfg(feature = "html-conversion")]
mod body_paint;
#[cfg(feature = "html-conversion")]
mod prose_layout;
#[cfg(feature = "html-conversion")]
mod paragraph_flow;
#[cfg(feature = "html-conversion")]
mod white_paper;
#[cfg(feature = "html-conversion")]
mod neutral_paper;
#[cfg(feature = "html-conversion")]
mod text_edges;
#[cfg(feature = "html-conversion")]
mod inline_card;
