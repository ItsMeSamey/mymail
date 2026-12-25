use super::*;
use super::super::readable::{resolve, Variables};
use crate::reader_css::paint::{shorthand, Paint};

const ADAPTED: u64 = 1;
const DEFAULT_LINK: u64 = 2;
const EDIT: u64 = 4;
const EXTENDED: u64 = 8;
const LOCAL: u64 = 16;
const CACHE: u64 = 32;
const BUTTON_PAPER: u64 = 128;

pub(super) struct Edit {
    node: Handle,
    paint: String,
    backing: Option<String>,
    extended: Option<u32>,
    pub link: bool,
    pub invisible: bool,
    inert: bool,
}
impl Edit {
    pub fn apply(self, dom: &RcDom) {
        let n = &self.node;
        if self.link { set(n, "data-email-reader-default-link", ""); }
        if self.inert { set(n, "aria-hidden", "true"); set(n, "inert", ""); }
        if let Some(ink) = self.extended { set(n, "data-email-reader-canvas-ink", &css(ink)); }
        if !self.paint.is_empty() { append_style(n, &self.paint); }
        if let Some(backing) = self.backing {
            for child in n.children.borrow_mut().iter_mut().filter(|n| text(n)) {
                let span = element(dom, "span");
                set(&span, "style", &backing);
                span.parent.set(Some(Rc::downgrade(n)));
                child.parent.set(Some(Rc::downgrade(&span)));
                span.children.borrow_mut().push(child.clone());
                *child = span;
            }
        }
    }
}

type Decl = (u32, Rc<str>);
enum Layer { Solid(u32, bool), Image(Rc<str>), Unknown }
fn decode(value: &Rc<str>, vars: &Variables) -> Layer {
    let units: Vec<_> = value.encode_utf16().take(4097).collect();
    match shorthand(&units, false) {
        Some(Paint::Solid { argb, len, .. }) => Layer::Solid(argb, len != units.len()),
        Some(Paint::Image) => Layer::Image(value.clone()),
        Some(Paint::Variable { start, len }) => {
            let Some(raw) = value.get(start..start + len).and_then(|key| vars.get(key)) else { return Layer::Unknown; };
            match shorthand(&raw.encode_utf16().take(129).collect::<Vec<_>>(), true) {
                Some(Paint::Solid { argb, .. }) => Layer::Solid(argb, true),
                _ => Layer::Unknown,
            }
        }
        None => Layer::Unknown,
    }
}
fn layer(decl: Option<&Decl>, vars: &Variables) -> Option<Layer> {
    let (priority, value) = decl?;
    match priority & !PRIORITY {
        BACKGROUND => Some(decode(value, vars)),
        RESET => Some(Layer::Unknown),
        _ => None,
    }
}
fn proved(decl: Option<&Decl>, vars: &Variables, expected: u32) -> bool {
    decl.is_some_and(|(priority, value)| priority & RESET == 0 &&
        matches!(decode(value, vars), Layer::Solid(rgb, _) if rgb == expected))
}

fn gaps(rules: &Declarations, vars: &Variables) -> bool {
    static POSITION: LazyLock<Regex> = LazyLock::new(|| Regex::new(
        r"\A(?:left|right|top|bottom|center|0(?:px)?|[+-]?[0-9]{1,3}(?:\.[0-9]{1,3})?%)\z").unwrap());
    static TILE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\A(?:auto|[1-9][0-9]{0,3}(?:%|px))\z").unwrap());
    let get = |key: &str| rules.get(key);
    let normalized = |decl: Option<&Decl>| -> Option<String> {
        let Some(d) = decl else { return Some("auto".into()); };
        match layer(Some(d), vars) {
            None => resolve(&d.1, vars).map(str::to_ascii_lowercase),
            Some(Layer::Unknown) => None,
            _ => Some("auto".into()),
        }
    };
    let pair = |s: &str, pattern: &Regex| {
        let mut parts = s.split_ascii_whitespace();
        parts.next().is_some_and(|v| pattern.is_match(v)) &&
            parts.next().is_none_or(|v| pattern.is_match(v)) && parts.next().is_none()
    };
    let aligned = |k: &str| get(k).is_none_or(|d| match layer(Some(d), vars) {
        Some(Layer::Unknown) => false,
        Some(_) => true,
        None => resolve(&d.1, vars).is_some_and(|v| pair(&v.to_ascii_lowercase(), &POSITION)),
    });
    let Some(size) = normalized(get("background-size")) else { return true; };
    let full = matches!(&*size, "auto" | "auto auto" | "100%" | "100% auto" | "auto 100%" |
        "100% 100%" | "contain" | "cover" | "initial" | "unset");
    if full && aligned("background-position-x") && aligned("background-position-y") { return false; }
    let repeats = get("background-repeat").is_none_or(|d| match layer(Some(d), vars) {
        Some(Layer::Image(_)) => true,
        Some(_) => false,
        None => resolve(&d.1, vars).is_some_and(|v| matches!(v.to_ascii_lowercase().as_str(),
            "repeat" | "repeat repeat" | "initial" | "unset")),
    });
    !repeats || !full && !pair(&size, &TILE)
}

#[derive(Default, Clone)]
struct Context {
    bg: u32, browser: u32, source: u32, ink: u32,
    adapted: bool, button: bool, hidden: bool, unproven: bool, obscured: bool,
    image: Option<Rc<str>>, invisible: Option<usize>,
}
fn busy(css: &str) -> bool { contains(css, "animation") || contains(css, "transition") }

pub(super) fn plan(t: &Theme<'_>, elements: &[Element], body: &Handle, buttons: &mut Vec<Handle>) -> Vec<Edit> {
    if t.surface >> 24 != 255 || t.ink >> 24 != 255 { return Vec::new(); }
    let Some((mut styles, incomplete)) = cascade(elements, false, &mut || true) else { return Vec::new(); };
    let animated = elements.iter().filter(|e| name(&e.node) == "style").any(|e|
        sheet(&e.node).is_none_or(|s| contains(&s, "opacity") && (busy(&s) || contains(&s, ":hover") || contains(&s, ":focus"))));
    let default_links = !has(body, "link");
    let defaults = Context { bg: t.surface, browser: if t.dark { 0xff121212 } else { u32::MAX },
        source: t.ink, ink: t.ink, ..Context::default() };
    let mut stack: Vec<(usize, Context, usize)> = Vec::new();
    let mut variables = Variables::new();
    let mut undo: Vec<(Rc<str>, Option<Rc<str>>)> = Vec::new();
    let mut edits = Vec::new();
    let mut invisible = vec![false; elements.len()];
    let mut previous: Option<Rc<str>> = None;
    let mut proof = 0;
    for (i, e) in elements.iter().enumerate() {
        while stack.last().is_some_and(|(id, _, _)| Some(*id) != e.parent) {
            let (_, _, start) = stack.pop().unwrap();
            for (key, old) in undo.drain(start..).rev() {
                if let Some(value) = old { variables.insert(key, value); } else { variables.remove(&key); }
            }
        }
        let n = &e.node;
        let tag = name(n);
        let parent = stack.last().map_or(&defaults, |(_, ctx, _)| ctx).clone();
        let boundary = undo.len();
        if parent.hidden || matches!(tag, "" | "head" | "style" | "meta" | "title" | "link") {
            stack.push((i, parent, boundary)); continue;
        }
        let rules = resolve_rules(&mut styles, i, n, false);
        for (key, (_, v)) in &rules {
            if key.starts_with("--") && variables.get(key) != Some(v) {
                undo.push((key.clone(), variables.insert(key.clone(), v.clone())));
            }
        }
        let prop = |k: &str| rules.get(k).and_then(|(_, v)| resolve(v, &variables));
        let display = prop("display");
        if has(n, "hidden") || display == Some("none") || matches!(prop("visibility"), Some("hidden" | "collapse")) {
            stack.push((i, Context { hidden: true, ..parent }, boundary)); continue;
        }
        let visible = n.children.borrow().iter().any(text);
        let zero = prop("opacity").and_then(|v| v.strip_suffix('%').unwrap_or(v).trim().parse::<f64>().ok())
            .is_some_and(|v| v <= 0.);
        if let Some(owner) = parent.invisible.or_else(|| (zero && display != Some("contents")).then_some(i)) {
            invisible[owner] |= visible && !matches!(prop("font-size"), Some("0" | "0px" | "0em")) ||
                tag == "img" && has(n, "src") && attr(n, "width") != "0" && attr(n, "height") != "0";
            stack.push((i, Context { invisible: Some(owner), ..parent }, boundary)); continue;
        }
        if t.original { stack.push((i, parent, boundary)); continue; }
        let legacy = match tag { "font" => attribute(n, "color"), "body" => attribute(n, "text"), _ => None };
        let explicit = prop("color").or(legacy.as_deref());
        let ink = explicit.and_then(|s| color(s, true));
        let inherits = ink.is_none() && explicit.is_some_and(|v| matches!(v.to_ascii_lowercase().as_str(), "inherit" | "unset" | "currentcolor"));
        let anchor = tag == "a" && has(n, "href");
        let raw = ink.unwrap_or(if anchor && !inherits { t.link } else { parent.source });
        let blank = explicit.is_none_or(|v| v.trim().is_empty());
        let old = if inherits || blank && tag != "a" { parent.ink } else { raw };
        let button = parent.button || matches!(tag, "a" | "button" | "input") || tag == "td" && !visible && {
            let children = n.children.borrow();
            let mut tags = children.iter().map(name).filter(|s| !s.is_empty());
            tags.next() == Some("a") && tags.next().is_none()
        };
        let fill_decl = rules.get("background-color");
        let image_decl = rules.get("background-image");
        let fill_layer = layer(fill_decl, &variables);
        let image_layer = layer(image_decl, &variables);
        let fill = match &fill_layer {
            None => prop("background-color").map_or_else(|| attribute(n, "bgcolor").and_then(|v| color(&v, true)), |v| color(v, true)),
            Some(Layer::Solid(c, _)) => Some(*c),
            Some(Layer::Image(_)) => Some(0),
            Some(Layer::Unknown) => None,
        };
        let image: Option<Rc<str>> = match &image_layer {
            Some(Layer::Image(s)) => Some(s.clone()),
            Some(_) => None,
            None if image_decl.is_some() => prop("background-image").filter(|s| !s.eq_ignore_ascii_case("none")).map(Rc::from),
            None => attribute(n, "background").filter(|v| !v.trim().is_empty()).map(Rc::from),
        };
        let qualified = matches!(fill_layer, Some(Layer::Solid(_, true)));
        let opaque = fill.is_some_and(|c| c >> 24 == 255);
        let unproven = matches!(fill_layer, Some(Layer::Unknown)) || matches!(image_layer, Some(Layer::Unknown)) ||
            qualified && incomplete || parent.unproven && !opaque;
        let active = image.clone().or_else(|| if opaque { None } else { parent.image.clone() });
        let obscured = if image.is_some() { gaps(&rules, &variables) } else {
            active.is_some() && (parent.obscured || (fill_decl.is_some() || has(n, "bgcolor")) &&
                !fill.is_some_and(|c| c >> 24 == 0 && proved(fill_decl, &variables, c)))
        };
        let matte = tag == "img" && parent.adapted && fill.is_none() && image.is_none() &&
            (attribute_is(n, "src", |v| v.get(..4).is_some_and(|s| s.eq_ignore_ascii_case("cid:"))) ||
             attribute_is(n, "alt", |v| contains(v, "logo")) || attr(n, "height").parse::<u32>().is_ok_and(|v| (1..=96).contains(&v)));
        let default_link = anchor && blank && default_links;
        let mut next = Context { source: raw, ink: old, button, image: active.clone(), unproven, obscured, ..parent.clone() };
        if !visible && fill.is_none() && image.is_none() && !matte && !default_link {
            stack.push((i, next, boundary)); continue;
        }
        let fallback = image.is_some() && obscured && !incomplete && !unproven && opaque &&
            (!rules.contains_key("background-blend-mode") || prop("background-blend-mode").is_some_and(|v|
                matches!(v.to_ascii_lowercase().as_str(), "normal" | "initial" | "unset"))) &&
            fill.is_some_and(|c| proved(fill_decl, &variables, c));
        let facts = Facts { bg: parent.bg, browser: parent.browser, adapted: parent.adapted, old, raw,
            fill: fill.unwrap_or(0), visible, button, unproven, image: image.is_some(), obscured, fallback, matte, default_link };
        let cached = if active == previous { proof } else { 0 };
        let (flags, out) = (t.project)(facts, active.as_deref(), cached);
        if flags & CACHE != 0 { previous = active; proof = flags; }
        if !incomplete && flags & BUTTON_PAPER != 0 { buttons.push(n.clone()); }
        if flags & EDIT != 0 {
            let local = flags & LOCAL != 0;
            let mut paint = String::new();
            for (key, c) in [("background-color", out[3]), ("color", if local { 0 } else { out[4] })] {
                if c == 0 { continue; }
                let _ = write!(paint, ";{key}:{}", css(c));
                if !qualified || rules.get(key).is_some_and(|(r, _)| r & PRIORITY >= 500_000_000) { paint.push_str(" !important"); }
            }
            let backing = (out[5] != 0).then(|| {
                let ink = if local && out[4] != 0 { format!("{} !important", css(out[4])) } else { "inherit".into() };
                format!("background-color:{} !important;color:{ink}", css(out[5]))
            });
            edits.push(Edit { node: n.clone(), paint, backing, extended: (flags & EXTENDED != 0).then_some(out[6]),
                link: flags & DEFAULT_LINK != 0, invisible: false, inert: false });
        }
        next.bg = out[0]; next.browser = out[1]; next.ink = out[2]; next.adapted = flags & ADAPTED != 0;
        stack.push((i, next, boundary));
    }
    for (i, _) in invisible.iter().enumerate().filter(|(_, hidden)| **hidden) {
        let n = &elements[i].node;
        edits.push(Edit { node: n.clone(), paint: String::new(), backing: None, extended: None,
            link: false, invisible: true, inert: !animated && !attribute_is(n, "style", busy) });
    }
    edits
}
