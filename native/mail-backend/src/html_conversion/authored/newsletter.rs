use super::*;

const CAP: usize = 384 * 1024;
const PAPER: &str = "data-email-reader-adaptive-paper";
static HIDDEN: LazyLock<Regex> = LazyLock::new(|| Regex::new(
    r"(?i-u)(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*hidden)\s*(?:!important\s*)?(?:;|$)").unwrap());

pub(super) fn wrappers(root: &Handle, body: &Handle, elements: &[Element]) -> Vec<Handle> {
    let mut path = vec![root.clone(), body.clone()];
    while path.len() < 24 {
        let next = {
            let children = path.last().unwrap().children.borrow();
            if children.iter().any(text) { break; }
            let mut nodes = children.iter().filter(|n| !name(n).is_empty());
            let Some(n) = nodes.next() else { break; };
            if nodes.next().is_some() || !matches!(name(n), "table" | "tbody" | "thead" | "tfoot" | "tr" | "td" | "div") { break; }
            n.clone()
        };
        path.push(next);
    }
    if !path.iter().any(|n| name(n) == "table") { return Vec::new(); }
    let mut fields = Vec::new();
    for node in &path {
        if has(node, "background") || ["border", "hspace", "vspace", "marginwidth", "leftmargin", "rightmargin"].iter()
            .any(|key| attribute_is(node, key, |s| s != "0")) ||
            ["width", "bgcolor"].iter().any(|key| attribute_is(node, key, |s| s.trim().is_empty())) { break; }
        fields.extend([name(node).into(), attr(node, "id"), attr(node, "class"), attr(node, "width").trim().into(),
            attr(node, "bgcolor").trim().into(), attr(node, "style")]);
    }
    let mut sheets = Vec::new();
    for e in elements {
        let n = &e.node;
        if name(n) == "link" && attribute_is(n, "rel", |s| contains(s, "stylesheet")) { return Vec::new(); }
        if name(n) != "style" || attribute_is(n, "type", |s| !s.trim().is_empty() && !s.trim().eq_ignore_ascii_case("text/css")) { continue; }
        let Some(css) = sheet(n) else { return Vec::new(); };
        let css = css.trim();
        if css.is_empty() { continue; }
        match attr(n, "media").trim().to_ascii_lowercase().as_str() {
            "print" => continue,
            "" | "screen" | "all" if css.encode_utf16().count() <= 32768 => sheets.push(css.into()),
            _ => return Vec::new(),
        }
    }
    let mask = crate::reader_extract::page_paper(&fields, &sheets);
    path.into_iter().enumerate().filter_map(|(i, n)| (mask & (1 << i) != 0).then_some(n)).collect()
}

pub(super) fn legacy(elements: &[Element], body: &Handle) -> String {
    let mut css = String::new();
    let mut ids = BTreeMap::new();
    for e in elements.iter().filter(|e| name(&e.node) == "font") {
        let Some(rgb) = color(&attr(&e.node, "color"), false) else { continue; };
        let id = if let Some(&i) = ids.get(&rgb) { i } else {
            let i = ids.len();
            if i == 256 { continue; }
            ids.insert(rgb, i);
            let _ = write!(css, ":where(font[data-email-reader-font='{i}']){{color:#{rgb:06x}}}");
            i
        };
        set(&e.node, "data-email-reader-font", &id.to_string());
    }
    for (key, target) in [("text", "body"), ("link", "body a:link"), ("vlink", "body a:visited"), ("alink", "body a:active")] {
        if let Some(c) = color(&attr(body, key), false) {
            let _ = write!(css, ":where({target}){{color:#{c:06x}}}");
        }
    }
    css
}

struct Rule { targets: Vec<bool>, rank: i32, flags: i32, conditional: bool }
#[derive(Default)]
pub(super) struct Changes {
    pub adapt: bool,
    pub gradient: bool,
    pub buttons: Vec<Handle>,
    styles: Vec<(Handle, String)>,
    hints: Vec<String>,
    markers: Vec<(Handle, usize)>,
}
impl Changes {
    pub fn apply(self, t: &Theme<'_>, dom: &RcDom, head: &Handle, body: &Handle) {
        for (node, value) in self.styles {
            if name(&node) == "style" {
                node.children.borrow_mut().clear();
                dom.append(&node, AppendText(value.as_str().into()));
            } else { set(&node, "style", &value); }
        }
        for (node, index) in self.markers { set(&node, "data-email-reader-paint", &index.to_string()); }
        set(body, PAPER, "");
        let mut css = (t.rewrite)(None, false).unwrap_or_default();
        if !self.buttons.is_empty() {
            for button in self.buttons { set(&button, "data-email-reader-button-paper", ""); }
            css.push_str(":where([data-email-reader-button-paper]){--mail-paper:initial;--mail-offwhite:initial;--mail-allow-dark: ;--mail-allow-source:initial}");
        }
        for (i, hint) in self.hints.iter().enumerate() {
            let _ = write!(css, ":where([data-email-reader-paint=\"{i}\"]){{{hint}}}");
        }
        prepend(dom, head, &css);
    }
}

fn selected(image: bool, inline: &[i32], legacy: &[i32], rules: &[Rule], unknown: bool, content: &[bool]) -> bool {
    let pick = |flags: i32| if image { flags & 7 } else { (flags >> 3) & 7 };
    let eligible = |v: i32| v & 2 != 0;
    let mut candidates = Vec::with_capacity(96);
    let mut seen = vec![false; inline.len()];
    for (i, &flags) in inline.iter().enumerate() {
        if eligible(pick(flags)) || !image && eligible(legacy[i]) {
            candidates.push(i); seen[i] = true;
            if candidates.len() == 96 { break; }
        }
    }
    for rule in rules {
        if candidates.len() == 96 { break; }
        if rule.conditional || !eligible(pick(rule.flags)) { continue; }
        for (i, &hit) in rule.targets.iter().enumerate() {
            if hit && !seen[i] {
                candidates.push(i); seen[i] = true;
                if candidates.len() == 96 { break; }
            }
        }
    }
    candidates.into_iter().any(|i| {
        if !content[i] { return false; }
        let direct = pick(inline[i]);
        let mut winner = if !image && direct == 0 { legacy[i] } else { direct };
        let mut rank = if direct == 0 { -1 } else { 100_000 };
        let mut ambiguous = image && unknown && direct & 4 == 0;
        for rule in rules {
            let value = pick(rule.flags);
            if value == 0 || !rule.targets[i] || (winner & 4) > (value & 4) ||
                (winner & 4) == (value & 4) && rank > rule.rank { continue; }
            if rule.conditional { ambiguous |= !eligible(value); }
            else { winner = value; rank = rule.rank; }
        }
        !ambiguous && eligible(winner)
    })
}

pub(super) fn plan(t: &Theme<'_>, elements: &[Element], gradient: bool) -> Changes {
    let mut changes = Changes::default();
    let adapting = t.dark && !t.original && t.surface >> 24 == 255 && t.ink >> 24 == 255;
    if !adapting && !gradient { return changes; }
    let flags = |css: &str| candidates(&css.encode_utf16().collect::<Vec<_>>(), |c| (t.tone)(c) & 1 != 0);
    let mut added = 0usize;
    let mut styles = Vec::new();
    let mut unknown = false;
    let mut hidden = vec![false; elements.len()];
    let mut content = vec![false; elements.len()];
    let mut inline = vec![0; elements.len()];
    let mut legacy = vec![0; elements.len()];
    let mut cache = BTreeMap::<String, (i32, Option<String>)>::new();
    let mut cost = 0;
    let mut ids = BTreeMap::new();
    for (i, e) in elements.iter().enumerate() {
        let n = &e.node;
        let tag = name(n);
        hidden[i] = tag == "head" || e.parent.is_some_and(|p| hidden[p]) || has(n, "hidden") ||
            attribute_is(n, "style", |v| HIDDEN.is_match(v));
        content[i] = !hidden[i] && !matches!(tag, "script" | "style") && n.children.borrow().iter().any(text);
        if tag == "style" {
            let Some(original) = sheet(n) else { continue; };
            let media = attr(n, "media").trim().to_ascii_lowercase();
            if media == "print" || attribute_is(n, "type", |v| !v.is_empty() && !v.eq_ignore_ascii_case("text/css")) { continue; }
            let mut out = String::new();
            let mut at = 0;
            rules(&original, 0, &mut |selectors, props, conditional| {
                if contains(props, "background") {
                    let paint = flags(props);
                    for selector in selectors.split(',').map(str::trim) {
                        if styles.len() >= 128 || selector.len() > 140 || selector.contains(':') { unknown = true; continue; }
                        if paint == 0 { continue; }
                        let Some(targets) = matches(elements, selector) else { unknown = true; continue; };
                        let rank = selector.matches('#').count() * 1024 + selector.matches(['.', '[']).count() * 32 +
                            selector.split([' ', '>', '+', '~']).filter(|s| s.starts_with(|c: char| c.is_ascii_alphabetic())).count();
                        styles.push(Rule { targets, rank: rank as i32, flags: paint,
                            conditional: conditional || !matches!(media.as_str(), "" | "all" | "screen") });
                    }
                }
                if adapting && added <= CAP {
                    if let Some(value) = (t.rewrite)(Some(props), false) {
                        let start = props.as_ptr() as usize - original.as_ptr() as usize;
                        out.push_str(&original[at..start]);
                        out.push_str(&value);
                        at = start + props.len();
                    }
                }
            });
            if at != 0 {
                out.push_str(&original[at..]);
                added += out.encode_utf16().count().saturating_sub(original.encode_utf16().count());
                if added <= CAP { changes.styles.push((n.clone(), out)); }
            }
        }
        if let Some(raw) = attribute(n, "style") {
            let units = raw.encode_utf16().count();
            if units > 131072 { continue; }
            let (paint, value) = if let Some(entry) = cache.get(&raw) { entry.clone() } else {
                let paint = if contains(&raw, "background") || contains(&raw, "all") { flags(&raw) } else { 0 };
                let value = if adapting && added <= CAP { (t.rewrite)(Some(&raw), false) } else { None };
                let size = units + value.as_ref().map_or(0, |v| v.encode_utf16().count());
                if cache.len() < 64 && cost + size <= 16384 {
                    cache.insert(raw, (paint, value.clone())); cost += size;
                }
                (paint, value)
            };
            inline[i] = paint;
            if let Some(value) = value {
                added += value.encode_utf16().count().saturating_sub(units);
                if added <= CAP { changes.styles.push((n.clone(), value)); }
            }
        }
        if adapting && added <= CAP && (has(n, "bgcolor") || has(n, "background") ||
            tag == "font" && has(n, "color") || tag == "body" && has(n, "text")) {
            let mut declarations = String::new();
            if has(n, "bgcolor") {
                legacy[i] = 1;
                if let Some(c) = color(&attr(n, "bgcolor"), false) {
                    if (t.tone)(c) & 1 != 0 { legacy[i] |= 2; }
                    let _ = write!(declarations, "background-color:#{c:06x};");
                }
            }
            if let Some(c) = color(&attr(n, if tag == "font" { "color" } else { "text" }), false) {
                let _ = write!(declarations, "color:#{c:06x};");
            }
            if let Some(value) = (t.rewrite)(Some(&declarations), has(n, "background")) {
                let id = *ids.entry(value).or_insert_with_key(|s: &String| {
                    added += s.encode_utf16().count() + 45;
                    changes.hints.push(s.clone()); changes.hints.len() - 1
                });
                added += 30;
                changes.markers.push((n.clone(), id));
            }
        }
    }
    // One bottom-up pass (instead of walking every candidate's subtree).
    for (i, e) in elements.iter().enumerate().rev() {
        if content[i] { if let Some(parent) = e.parent { content[parent] = true; } }
    }
    changes.gradient = gradient && selected(true, &inline, &legacy, &styles, unknown, &content);
    changes.adapt = adapting && added <= CAP && selected(false, &inline, &legacy, &styles, unknown, &content);
    changes
}
