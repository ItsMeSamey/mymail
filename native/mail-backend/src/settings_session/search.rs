//! Read-only localized settings metadata and local (never account-backup) search history.
//! Resource adapters resolve strings and section XML into `Node` before indexing.

use alloc::{boxed::Box, format, string::String, vec, vec::Vec};
pub const MAX_RESULTS: usize = 10;
pub const HISTORY_NAMESPACE: &str = "preferenceSearch";
pub const HISTORY_SIZE_KEY: &str = "history_size";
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
        let mut ranked: Vec<(&Entry, f32)> = Vec::with_capacity(MAX_RESULTS);
        for entry in &self.entries {
            let information = [&entry.title[..], entry.summary.as_deref().unwrap_or(""),
                entry.entries.as_deref().unwrap_or(""), &entry.breadcrumbs[..]]
                .into_iter().filter(|value| !value.is_empty()).collect::<Vec<_>>().join("ø");
            let row = fold(&format!("ø{information}"));
            let score = score(row.encode_utf16(), &needle, denominator);
            if score <= 0.3 { continue; }
            // Inserting after ties keeps the source order, including the last tie.
            let at = ranked.partition_point(|(_, previous)| *previous >= score);
            if at < MAX_RESULTS {
                ranked.insert(at, (entry, score));
                ranked.truncate(MAX_RESULTS);
            }
        }
        ranked.into_iter().map(|(entry, _)| entry).collect()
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
        let mut ranked: Vec<(&Entry, f32)> = Vec::with_capacity(MAX_RESULTS);
        for entry in &self.entries {
            let mut information = vec![0x00f8];
            let mut first = true;
            for text in [entry.title.as_str(), entry.summary.as_deref().unwrap_or(""),
                entry.entries.as_deref().unwrap_or(""), entry.breadcrumbs.as_str()] {
                if text.is_empty() { continue; }
                if !first { information.push(0x00f8); }
                information.extend(text.encode_utf16());
                first = false;
            }
            let points = score(fold(&information).into_iter(), &needle, denominator);
            if points <= 0.3 { continue; }
            let at = ranked.partition_point(|(_, previous)| *previous >= points);
            if at < MAX_RESULTS {
                ranked.insert(at, (entry, points));
                ranked.truncate(MAX_RESULTS);
            }
        }
        ranked.into_iter().map(|(entry, _)| entry).collect()
    }

    pub fn find(&self, key: &str, screen: Option<&str>) -> Option<&Entry> {
        let screen = super::routes::resolve(screen, Some(key));
        self.entries.iter().find(|entry| entry.key == key && entry.screen.as_deref() == screen)
    }
}

fn score(row: impl Iterator<Item=u16>, needle: &[u16], denominator: f32) -> f32 {
    let mut matched = 0;
    let mut adjacent = false;
    let mut points = 0usize;
    for unit in row {
        if matched == needle.len() { break; }
        if unit == needle[matched] {
            points += if adjacent { 3 } else { 1 };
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

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum HistoryChange { SetSize(i32), SetQuery { key: String, query: Vec<u16> }, Remove { key: String } }

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct History { queries: Vec<Vec<u16>> }
impl History {
    pub fn read(size: i32, mut query_at: impl FnMut(usize) -> Option<Vec<u16>>) -> Self {
        let queries = (0..size.clamp(0, HISTORY_LIMIT as i32) as usize)
            .filter_map(|index| query_at(index).filter(|query| !query.is_empty())).collect();
        Self { queries }
    }
    pub fn queries(&self) -> &[Vec<u16>] { &self.queries }
    /// Duplicates retain their previous position; whitespace is not trimmed.
    pub fn remember(&mut self, query: Vec<u16>) -> Vec<HistoryChange> {
        if query.is_empty() || self.queries.contains(&query) { return Vec::new(); }
        self.queries.insert(0, query);
        self.queries.truncate(HISTORY_LIMIT);
        self.changes()
    }
    pub fn clear(&mut self) -> Vec<HistoryChange> { self.queries.clear(); self.changes() }
    fn changes(&self) -> Vec<HistoryChange> {
        let mut result = vec![HistoryChange::SetSize(self.queries.len() as i32)];
        for index in 0..HISTORY_LIMIT {
            let key = format!("history_{index}");
            result.push(match self.queries.get(index) {
                Some(query) => HistoryChange::SetQuery { key, query: query.clone() },
                None => HistoryChange::Remove { key },
            });
        }
        result
    }
}
