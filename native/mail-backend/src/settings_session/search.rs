//! Read-only localized settings metadata and local (never account-backup) search history.
//! Resource adapters resolve strings and section XML into `Node` before indexing.

use alloc::{boxed::Box, format, string::String, vec, vec::Vec};
pub const MAX_RESULTS: usize = 10;
pub const HISTORY_LIMIT: usize = 5;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Entry {
    pub key: String,
    pub screen: Option<String>,
    pub title: String,
    pub summary: Option<String>,
    pub breadcrumbs: String,
    pub entries: Option<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum NodeKind { Preference, Screen, Category }

#[derive(Clone, Debug)]
pub struct Node {
    pub kind: NodeKind,
    pub key: Option<String>,
    pub title: Option<String>,
    pub summary: Option<String>,
    /// `Some("")` intentionally suppresses the ordinary summary.
    pub search_summary: Option<String>,
    pub entries: Option<Vec<String>>,
    pub search_ignore: bool,
    pub children: Vec<Node>,
    /// Resolved standalone document for a known section. Its root is visited with
    /// the current ancestors, not with this placeholder screen as an ancestor.
    pub section_document: Option<Box<Node>>,
}

#[derive(Clone, Debug, Default)]
pub struct Index { pub entries: Vec<Entry> }

impl Index {
    pub fn from_document(document: &Node, debug_build: bool, fonts_disabled: bool,
        connected_apps_title: String, connected_apps_terms: [String; 2]) -> Self {
        let policy = super::routes::RoutePolicy { debug_build, fonts_disabled };
        let mut entries = Vec::new();
        walk(document, &[], &[], false, policy, &mut entries);
        entries.push(Entry { key: "mcp_connected_apps".into(), screen: None,
            title: connected_apps_title, summary: None, breadcrumbs: String::new(),
            entries: Some(connected_apps_terms.join("ø")) });
        Self { entries }
    }

    /// The supplied fold operation must use the active UI locale (including
    /// Turkish/Azeri I handling). UTF-16 scoring preserves legacy non-BMP behavior.
    pub fn search<'a>(&'a self, query: &str, fold: impl Fn(&str) -> String) -> Vec<&'a Entry> {
        if query.is_empty() { return Vec::new(); }
        let needle: Vec<u16> = fold(&format!("ø{query}")).encode_utf16().collect();
        let denominator = query.encode_utf16().count() as f32 * 3.0 + 1.0;
        ranked_indices(rank(self.entries.iter().map(|entry| {
            let information = [&entry.title[..], entry.summary.as_deref().unwrap_or(""),
                entry.entries.as_deref().unwrap_or(""), &entry.breadcrumbs[..]]
                .into_iter().filter(|value| !value.is_empty()).collect::<Vec<_>>().join("ø");
            score(fold(&format!("ø{information}")).encode_utf16(), &needle, denominator)
        }))).map(|index| &self.entries[index]).collect()
    }

    /// Lossless query path: raw UTF-16 (including unpaired surrogates) is
    /// passed unchanged to the locale fold adapter. Query identity never passes
    /// through a UTF-8 String. Metadata originates in the localized catalog.
    pub fn search_utf16<'a>(&'a self, query: &[u16], fold: impl Fn(&[u16]) -> Vec<u16>) -> Vec<&'a Entry> {
        if query.is_empty() { return Vec::new(); }
        let mut prefixed = Vec::with_capacity(query.len() + 1);
        prefixed.push(0x00f8);
        prefixed.extend_from_slice(query);
        let needle = fold(&prefixed);
        let denominator = query.len() as f32 * 3.0 + 1.0;
        ranked_indices(rank(self.entries.iter().map(|entry| {
            let mut information = vec![0x00f8];
            let mut first = true;
            for text in [entry.title.as_str(), entry.summary.as_deref().unwrap_or(""),
                entry.entries.as_deref().unwrap_or(""), entry.breadcrumbs.as_str()] {
                if text.is_empty() { continue; }
                if !first { information.push(0x00f8); }
                information.extend(text.encode_utf16());
                first = false;
            }
            score(fold(&information).into_iter(), &needle, denominator)
        }))).map(|index| &self.entries[index]).collect()
    }

    pub fn find(&self, key: &str, screen: Option<&str>) -> Option<&Entry> {
        let screen = super::routes::resolve(screen, Some(key));
        self.entries.iter().find(|entry| entry.key == key && entry.screen.as_deref() == screen)
    }
}

/// Native locale adapters fold whole rows and the prefixed query once before entry.
pub fn rank_folded_utf16<'a>(
    rows: impl Iterator<Item = &'a [u16]>,
    needle: &[u16],
    query_length: i32,
) -> impl Iterator<Item = usize> {
    // Keep the Android expression's signed Int arithmetic and one final Float conversion.
    let denominator = query_length.wrapping_add(1).wrapping_mul(3).wrapping_sub(2) as f32;
    ranked_indices(rank(rows.map(|row| {
        if query_length <= 0 || needle.is_empty() { 0.0 } else {
            score(row.iter().copied(), needle, denominator)
        }
    })))
}

type Hits = ([(usize, f32); MAX_RESULTS], usize);

fn rank(scores: impl Iterator<Item = f32>) -> Hits {
    let mut hits = [(0, 0.0); MAX_RESULTS];
    let mut len = 0;
    for (index, score) in scores.enumerate() {
        if score.partial_cmp(&0.3) != Some(core::cmp::Ordering::Greater) { continue; }
        // Inserting after ties keeps source order, including the last tie.
        let at = hits[..len].partition_point(|&(_, previous)| previous >= score);
        if at == MAX_RESULTS { continue; }
        len = (len + 1).min(MAX_RESULTS);
        hits.copy_within(at..len - 1, at + 1);
        hits[at] = (index, score);
    }
    (hits, len)
}

fn ranked_indices((hits, len): Hits) -> impl Iterator<Item = usize> {
    hits.into_iter().take(len).map(|(index, _)| index)
}

fn score(row: impl Iterator<Item=u16>, needle: &[u16], denominator: f32) -> f32 {
    let mut matched = 0;
    let mut adjacent = false;
    let mut points = 0i32;
    for unit in row {
        if matched == needle.len() { break; }
        if unit == needle[matched] {
            points = points.wrapping_add(if adjacent { 3 } else { 1 });
            adjacent = true;
            matched += 1;
        } else { adjacent = false; }
    }
    points as f32 / denominator
}

fn walk(node: &Node, titles: &[String], screens: &[String], parent_excluded: bool,
    policy: super::routes::RoutePolicy, entries: &mut Vec<Entry>) {
    let excluded = parent_excluded || node.key.as_deref().is_some_and(|key| !policy.is_searchable(key));
    if let Some(document) = &node.section_document {
        if !excluded { walk(document, titles, screens, false, policy, entries); }
        return;
    }
    if !excluded && node.kind != NodeKind::Category && !node.search_ignore {
        if let (Some(key), Some(title)) = (&node.key, &node.title) {
            if !key.is_empty() && !title.is_empty() {
                entries.push(Entry { key: key.clone(), title: title.clone(),
                    screen: screens.last().cloned(),
                    summary: node.search_summary.as_ref().or(node.summary.as_ref())
                        .filter(|value| !value.is_empty()).cloned(),
                    breadcrumbs: titles.join(" > "),
                    entries: node.entries.as_ref().map(|values| values.join(",")) });
            }
        }
    }
    let mut titles = titles.to_vec();
    let mut screens = screens.to_vec();
    if node.kind != NodeKind::Preference {
        if let Some(title) = node.title.as_ref().filter(|value| !value.is_empty()) { titles.push(title.clone()); }
        if node.kind == NodeKind::Screen {
            if let Some(key) = &node.key { screens.push(key.clone()); }
        }
    }
    for child in &node.children { walk(child, &titles, &screens, excluded, policy, entries); }
}

/// Reuses a bounded, read-only snapshot of existing terms. A duplicate new term
/// leaves existing order and storage untouched; preserved terms are never deduped.
/// The host retains ownership of immutable strings and platform preference writes.
pub fn project_history<T: Copy>(
    slots: [Option<T>; HISTORY_LIMIT],
    query: Option<T>,
    mut equals: impl FnMut(T, T) -> Option<bool>,
) -> Option<[Option<T>; HISTORY_LIMIT]> {
    if let Some(query) = query {
        for term in slots.into_iter().flatten() {
            if equals(query, term)? { return None; }
        }
    }
    let mut history = [None; HISTORY_LIMIT];
    for (slot, value) in history.iter_mut().zip(query.into_iter().chain(slots.into_iter().flatten())) {
        *slot = Some(value);
    }
    Some(history)
}

#[cfg(test)]
mod rank_tests {
    use super::*;

    #[test]
    fn history_compacts_sparse_legacy_slots_without_reordering_or_deduping_them() {
        let stored = [Some("theme"), None, Some(" "), Some("theme"), None];
        let exact = |left, right| Some(left == right);
        assert_eq!(project_history(stored, None, exact), Some([Some("theme"), Some(" "), Some("theme"), None, None]));
        assert_eq!(project_history(stored, Some("theme"), exact), None);
        assert_eq!(project_history(stored, Some("THEME"), exact),
            Some([Some("THEME"), Some("theme"), Some(" "), Some("theme"), None]));
        assert_eq!(project_history([Some(1), Some(2), Some(3), Some(4), Some(5)], Some(6), exact_int),
            Some([Some(6), Some(1), Some(2), Some(3), Some(4)]));
        fn exact_int(left: i32, right: i32) -> Option<bool> { Some(left == right) }
    }

    #[test]
    fn rank_retains_source_ties_and_exact_positive_threshold() {
        let mut points = [0.8; 15];
        points[0] = f32::NAN;
        points[1] = 0.3;
        points[2] = 0.29;
        points[14] = 0.9;
        assert_eq!(ranked_indices(rank(points.into_iter())).collect::<Vec<_>>(),
            [14, 3, 4, 5, 6, 7, 8, 9, 10, 11]);
        assert_eq!(ranked_indices(rank([0.3, f32::NAN, 0.31].into_iter())).collect::<Vec<_>>(), [2]);
    }

    #[test]
    fn folded_rows_compare_raw_utf16_and_use_original_query_length() {
        // Unpaired D800 is data, not a replacement character. A two-unit folded
        // expansion has the original single-unit denominator.
        let exact = [0x00f8, 0xd800];
        let replacement = [0x00f8, 0xfffd];
        let split = [0x00f8, 0x0061, 0xd800];
        assert_eq!(rank_folded_utf16([&split[..], &replacement, &exact].into_iter(), &exact, 1)
            .collect::<Vec<_>>(), [2, 0]);
        let expanded = [0x00f8, 0x0069, 0x0307];
        assert_eq!(score(expanded.into_iter(), &expanded, 4.0), 1.75);
        assert_eq!(rank_folded_utf16([&expanded[..]].into_iter(), &expanded, 1)
            .collect::<Vec<_>>(), [0]);
        assert!(rank_folded_utf16([&expanded[..]].into_iter(), &expanded, 0).next().is_none());
    }
}
