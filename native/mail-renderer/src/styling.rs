// Adapted from the upstream Blitz Stylo device and traversal.
use std::collections::VecDeque;
use std::fmt::Write as _;
use std::sync::OnceLock;

use style::context::{
    QuirksMode, SharedStyleContext, StyleContext, StyleSystemOptions, ThreadLocalStyleContext,
};
use style::device::Device;
use style::device::servo::{MailFonts, MediaData};
use style::dom::{TElement, TNode};
use style::matching::MatchMethods;
use style::media_queries::{MediaList, MediaType};
use style::properties::{ComputedValues, parse_style_attribute, style_structs::Font};
use style::queries::values::PrefersColorScheme;
use style::selector_parser::SnapshotMap;
use style::servo::media_features::PointerCapabilities;
use style::servo_arc::Arc;
use style::shared_lock::{SharedRwLock, StylesheetGuards};
use style::sharing::StyleSharingTarget;
use style::style_resolver::{
    PseudoElementResolution, ResolvedElementStyles, StyleResolverForElement,
};
use style::stylesheets::UrlExtraData;
use style::stylesheets::{AllowImportRules, CssRuleType, DocumentStyleSheet, Origin, Stylesheet};
use style::stylist::{RuleInclusion, Stylist};
use style::thread_state::{self, ThreadState};
use style::traversal_flags::TraversalFlags;

use crate::node::{Attribute, ElementData, FrozenTree, Tree};
use crate::stylo_dom::BlitzNode;

const USER_AGENT_CSS: &str = "
html, body, address, blockquote, div, p, h1, h2, h3, h4, h5, h6,
article, section, main, header, footer, aside, nav, pre, hr, center,
figure, figcaption, dl, dt, dd { display: block }
head, style, [hidden] { display: none }
body { margin: 8px; font-family: sans-serif }
p, blockquote, pre, ul, ol, dl { margin: 1em 0 }
blockquote, dd { margin-inline-start: 24px }
strong, b, th { font-weight: bold }
em, i, cite { font-style: italic }
s, strike, del { text-decoration: line-through }
u, ins, a[href] { text-decoration: underline }
a[href] { color: #1763bc }
code, pre, kbd, samp, tt { font-family: monospace }
pre { white-space: pre-wrap }
small { font-size: smaller }
big { font-size: larger }
sub, sup { font-size: smaller }
sub { vertical-align: sub }
sup { vertical-align: super }
h1 { font-size: 2em; margin: .67em 0 }
h2 { font-size: 1.5em; margin: .83em 0 }
h3 { font-size: 1.17em; margin: 1em 0 }
h4, h5, h6 { margin: 1em 0 }
h1, h2, h3, h4, h5, h6 { font-weight: bold }
ul, ol { display: block; padding-inline-start: 24px }
li { display: list-item }
table { display: table; border-spacing: 2px }
tbody { display: table-row-group }
thead { display: table-header-group }
tfoot { display: table-footer-group }
thead, tbody, tfoot { vertical-align: middle }
tr { display: table-row; vertical-align: inherit }
td, th { display: table-cell; vertical-align: inherit }
th, center { text-align: center }
@media (prefers-color-scheme: dark) {
    html { color: #eeeeee }
    a[href] { color: #80b9ff }
}
";

// Only immutable built-in rules are shared. Author styles belong to each message.
static USER_AGENT_SHEET: OnceLock<DocumentStyleSheet> = OnceLock::new();

fn sheet(
    css: &str,
    url: &UrlExtraData,
    origin: Origin,
    lock: &SharedRwLock,
    quirks: QuirksMode,
) -> DocumentStyleSheet {
    DocumentStyleSheet(Arc::new(Stylesheet::from_str(
        css,
        url.clone(),
        origin,
        Arc::new(lock.wrap(MediaList::empty())),
        lock.clone(),
        None,
        None,
        quirks,
        AllowImportRules::No,
    )))
}

// The mail cascade does not implement float or positioned layout. An escaped identifier
// can spell either property. Keep the previous table-box placement for the entire document
// if its source could require either, without exposing these unsupported CSS properties.
fn may_position_boxes(css: &str) -> bool {
    let bytes = css.as_bytes();
    bytes.iter().enumerate().any(|(i, &c)| match c {
        b'\\' => true,
        b'f' | b'F' => bytes.get(i..i + 5).is_some_and(|name| name.eq_ignore_ascii_case(b"float")),
        b'p' | b'P' => bytes.get(i..i + 8).is_some_and(|name| name.eq_ignore_ascii_case(b"position")),
        _ => false,
    })
}

pub(crate) fn resolve(
    mut tree: Tree,
    width: f32,
    height: f32,
    density: f32,
    dark: bool,
    font_metrics: MailFonts,
) -> Result<(FrozenTree, bool), &'static str> {
    let _thread_state = LayoutThread::enter();
    let url = UrlExtraData(Arc::new(
        url::Url::parse("about:blank").expect("constant URL"),
    ));
    let lock = &tree.lock;
    let quirks = tree.quirks;

    // The generated CSS already includes every legacy alignment and tag decision.
    // Keep one table declaration block on this document's lock while parsing nested tables.
    const MAX_HINT_BYTES: usize = 1024;
    // Chromium supplies one pixel on table cells by default. Apply the HTML
    // cellpadding hint at its proper low cascade priority only to this path.
    let span_cell_padding = tree.has_rowspans.then(|| {
        tree.elements
            .iter()
            .find(|el| el.name == markup5ever::local_name!("table"))
            .and_then(|el| {
                tree.attrs
                    .get(el.attrs.start as usize..el.attrs.end as usize)
            })
            .and_then(|attrs| {
                attrs
                    .iter()
                    .find(|a| a.name == markup5ever::local_name!("cellpadding"))
            })
            .and_then(|a| a.value.parse::<u8>().ok())
            .unwrap_or(1)
    });
    let mut table_hint = None;
    let mut legacy = String::new();
    let mut in_flow_tables = true;
    for entry in &tree.entries {
        let crate::node::NodeData::Element(index) = entry.data else { continue };
        let index = usize::from(index);
        let el = &tree.elements[index];
        let attrs = &tree.attrs[el.attrs.start as usize..el.attrs.end as usize];
        if legacy.capacity() > MAX_HINT_BYTES {
            legacy = String::new();
        } else {
            legacy.clear();
        }
        if let Some(padding) = span_cell_padding
            && matches!(&*el.name, "td" | "th") {
            let _ = write!(legacy, "padding:{padding}px;");
        }
        legacy_css(&mut legacy, el, attrs, || tree.has_only_image_elements(entry));
        let el = &mut tree.elements[index];
        if !legacy.is_empty() {
            let table = el.name == markup5ever::local_name!("table") && legacy.capacity() <= MAX_HINT_BYTES;
            if table && let Some((css, block)) = &table_hint && css == &legacy {
                el.legacy_style = Some(Arc::clone(block));
            } else {
                let block = Arc::new(lock.wrap(parse_style_attribute(
                    &legacy, &url, None, quirks, CssRuleType::Style,
                )));
                if table {
                    let old = table_hint.replace((std::mem::take(&mut legacy), Arc::clone(&block)));
                    if let Some((buffer, _)) = old {
                        legacy = buffer;
                    }
                }
                el.legacy_style = Some(block);
            }
        }
        for attr in attrs {
            match &*attr.name {
                "id" => el.id = Some(style::Atom::from(attr.value.as_ref())),
                "class" => {
                    let start = tree.classes.len() as u32;
                    tree.classes
                        .extend(attr.value.split_ascii_whitespace().map(style::Atom::from));
                    el.classes = start..tree.classes.len() as u32;
                }
                "href" if el.name == markup5ever::local_name!("a") => el.linked = true,
                "align" if matches!(el.name.as_ref(), "img" | "table" | "object" | "embed" | "iframe" | "applet" | "input") => {
                    let side = attr.value.trim();
                    in_flow_tables &= !side.eq_ignore_ascii_case("left") && !side.eq_ignore_ascii_case("right");
                }
                "style" => {
                    if in_flow_tables && may_position_boxes(&attr.value) { in_flow_tables = false; }
                    el.style_attribute = Some(Arc::new(lock.wrap(parse_style_attribute(
                        &attr.value,
                        &url,
                        None,
                        quirks,
                        CssRuleType::Style,
                    ))))
                }
                _ => {}
            }
        }
    }

    drop(table_hint);
    drop(legacy);
    let tree = tree.freeze();
    let lock = tree.lock();
    let viewport_size = euclid::Size2D::new(width, height);
    let device_pixel_ratio = euclid::Scale::new(density);
    let pointers = PointerCapabilities::COARSE;
    let device = Device::new(
        ComputedValues::initial_values_with_font_override(Font::initial_values()),
        font_metrics,
        "Submit".into(),
        MediaData {
            media_type: MediaType::screen(),
            viewport_size,
            device_size: viewport_size * device_pixel_ratio,
            device_pixel_ratio,
            quirks_mode: quirks,
            prefers_color_scheme: if dark {
                PrefersColorScheme::Dark
            } else {
                PrefersColorScheme::Light
            },
            primary_pointer_capabilities: pointers,
            all_pointer_capabilities: pointers,
        },
    );

    let mut stylist = Stylist::new(device, quirks);
    let read = lock.read();
    let ua = USER_AGENT_SHEET.get_or_init(|| {
        sheet(
            USER_AGENT_CSS,
            &url,
            Origin::UserAgent,
            &SharedRwLock::read_only(),
            QuirksMode::NoQuirks,
        )
    });
    stylist.append_stylesheet(ua.clone(), &read);

    let root = tree
        .root()
        .first_element_child()
        .ok_or("Missing HTML root")?;
    let mut stylesheet_count = 0;
    for node in root.subtree() {
        if node.is_element_with_tag_name(&markup5ever::local_name!("style"))
            && node
                .attr("type")
                .is_none_or(|kind| kind.is_empty() || kind.eq_ignore_ascii_case("text/css"))
        {
            stylesheet_count += 1;
            if stylesheet_count > 64 {
                return Err("Too many embedded stylesheets");
            }
            let css: String = node
                .dom_children()
                .filter_map(|child| child.text())
                .collect();
            if in_flow_tables && may_position_boxes(&css) { in_flow_tables = false; }
            stylist.append_stylesheet(sheet(&css, &url, Origin::Author, lock, quirks), &read);
        }
    }

    let guards = StylesheetGuards {
        author: &read,
        ua_or_user: &read,
    };
    let root = BlitzNode(root);
    // Flush builds the cascade. The tree has no existing styles to invalidate.
    stylist.flush(&guards);
    resolve_document(
        root,
        &SharedStyleContext {
            traversal_flags: TraversalFlags::empty(),
            stylist: &stylist,
            options: StyleSystemOptions::default(),
            guards,
            visited_styles_enabled: false,
            animations: Default::default(),
            current_time_for_animations: 0.0,
            snapshot_map: &SnapshotMap::new(),
        },
    );
    drop(read);
    Ok((tree, in_flow_tables))
}

// Use Stylo's presentational-hint origin so normal author CSS can override these.
fn legacy_css(css: &mut String, el: &ElementData, attrs: &[Attribute], direct_images: impl Fn() -> bool) {
    use style::servo::attr::{LengthOrPercentageOrAuto, parse_legacy_color, parse_length};

    let tag = el.name.as_ref();
    for attr in attrs {
        let key = attr.name.as_ref();
        let value = attr.value.trim();
        match key {
            "width" | "height" if matches!(tag, "img" | "table" | "td" | "th") => {
                match parse_length(value) {
                    LengthOrPercentageOrAuto::Length(len) => {
                        let _ = write!(css, "{key}:{}px;", len.to_f32_px());
                    }
                    LengthOrPercentageOrAuto::Percentage(fraction) => {
                        let _ = write!(css, "{key}:{}%;", 100.0 * fraction);
                    }
                    LengthOrPercentageOrAuto::Auto => {}
                }
            }
            "cellspacing" if tag == "table" => {
                if let LengthOrPercentageOrAuto::Length(len) = parse_length(value) {
                    let _ = write!(css, "border-spacing:{}px;", len.to_f32_px());
                }
            }
            "align"
                if matches!(
                    tag,
                    "div" | "p" | "td" | "th" | "tr" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6"
                ) =>
            {
                let value = value.to_ascii_lowercase();
                if matches!(value.as_str(), "left" | "right" | "center") {
                    // HTML table alignment resets at nested CSS tables. CSS text-align remains
                    // an ordinary inherited declaration and can override this presentational hint.
                    let table_hint = matches!(tag, "td" | "th" | "tr");
                    let prefix = if table_hint || direct_images() { "-webkit-" } else { "" };
                    let _ = write!(css, "text-align:{prefix}{value};");
                } else if value == "justify" {
                    css.push_str("text-align:justify;");
                }
            }
            "valign" if matches!(tag, "thead" | "tbody" | "tfoot" | "tr" | "td" | "th") => {
                let value = value.to_ascii_lowercase();
                if matches!(value.as_str(), "top" | "middle" | "bottom" | "baseline") {
                    let _ = write!(css, "vertical-align:{value};");
                }
            }
            "bgcolor" if matches!(tag, "body" | "table" | "tr" | "td" | "th") => {
                if let Ok(color) = parse_legacy_color(value) {
                    let color = crate::view::argb(color) as u32 & 0x00ff_ffff;
                    let _ = write!(css, "background-color:#{color:06x};");
                }
            }
            "text" if tag == "body" => {
                if let Ok(color) = parse_legacy_color(value) {
                    let color = crate::view::argb(color) as u32 & 0x00ff_ffff;
                    let _ = write!(css, "color:#{color:06x};");
                }
            }
            "dir" => {
                let value = value.to_ascii_lowercase();
                if matches!(value.as_str(), "ltr" | "rtl") {
                    let _ = write!(css, "direction:{value};");
                }
            }
            _ => {}
        }
    }
}

struct LayoutThread;
impl LayoutThread {
    fn enter() -> Self {
        thread_state::enter(ThreadState::LAYOUT);
        Self
    }
}
impl Drop for LayoutThread {
    fn drop(&mut self) {
        thread_state::exit(ThreadState::LAYOUT);
    }
}

// Documents are immutable during and after the cascade. Resolve each element once;
// Stylo's generic restyle driver is for live documents with mutations and animations.
fn resolve_document(root: BlitzNode<'_>, shared: &SharedStyleContext<'_>) {
    let mut thread_local = ThreadLocalStyleContext::new();
    thread_local.current_dom_depth = root.depth();
    let mut context = StyleContext {
        shared,
        thread_local: &mut thread_local,
    };
    let mut pending = VecDeque::from([root]);

    while !pending.is_empty() {
        let depth = context.thread_local.current_dom_depth;
        for _ in 0..pending.len() {
            let element = pending.pop_front().expect("current depth");
            context
                .thread_local
                .bloom_filter
                .insert_parents_recovering(element, depth);
            let mut target = StyleSharingTarget::new(element);
            let resolved = target
                .share_style_if_possible(&mut context)
                .unwrap_or_else(|| {
                    let resolved = resolve_primary(element, &mut context);
                    context.thread_local.sharing_cache.insert_if_possible(
                        &element,
                        &resolved.primary,
                        Some(&mut target),
                        depth,
                        shared,
                    );
                    resolved
                });

            let primary = resolved.primary_style();
            if element == root {
                let device = shared.stylist.device();
                let font = primary.get_font();
                let zoom = primary.effective_zoom;
                device.set_root_style(primary);
                device.set_root_font_size(zoom.unzoom(font.font_size.computed_size().px()));
                let line_height = device.calc_line_height(font, primary.writing_mode, None);
                device.set_root_line_height(zoom.unzoom(line_height.0.px()));
                if device.used_root_font_metrics() {
                    device.update_root_font_metrics();
                }
            }
            if !primary.get_box().get_display().is_none() {
                pending.extend(
                    element
                        .0
                        .dom_children()
                        .filter(crate::node::Node::is_element)
                        .map(BlitzNode),
                );
            }

            // The initial cascade is the only writer and this node has no live style borrows.
            unsafe { element.ensure_data() }.set_styles(resolved);
        }
        context.thread_local.current_dom_depth += 1;
    }
}

// Generated pseudo boxes never reach the native view tree. Resolve the actual
// element using the closest layout parent that generates a box.
fn resolve_primary<'doc>(
    element: BlitzNode<'doc>,
    context: &mut StyleContext<'_, BlitzNode<'doc>>,
) -> ResolvedElementStyles {
    let parent = element.inheritance_parent();
    let parent_data = parent.and_then(|node| node.try_stylo_element_data()?.get());
    let parent_style = parent_data.as_ref().map(|data| &**data.styles.primary());
    let layout_parent_data = parent
        .filter(|_| parent_style.is_some_and(ComputedValues::is_display_contents))
        .and_then(|node| node.layout_parent().try_stylo_element_data()?.get());
    let layout_parent_style = layout_parent_data
        .as_ref()
        .map(|data| &**data.styles.primary())
        .or(parent_style);

    let primary = StyleResolverForElement::new(
        element,
        context,
        RuleInclusion::All,
        PseudoElementResolution::IfApplicable,
    )
    .resolve_primary_style(parent_style, layout_parent_style);
    ResolvedElementStyles {
        primary,
        pseudos: Default::default(),
    }
}
