mod html;
mod mail_dom;
mod mail_names;
mod node;
mod span_css;
mod span_grid;
mod span_table;
#[path = "../third_party/blitz/styling.rs"]
mod styling;
#[path = "../third_party/blitz/stylo_data.rs"]
mod stylo_data;
#[path = "../third_party/blitz/stylo_dom.rs"]
mod stylo_dom;
mod view;

pub use span_grid::layout as layout_intrinsic_table;

#[cfg(target_os = "android")]
mod android;
#[cfg(target_os = "android")]
mod android_surface;
#[cfg(target_os = "android")]
mod android_render_work;
#[cfg(target_os = "android")]
mod android_text_events;
#[cfg(target_os = "android")]
mod android_document;
#[cfg(target_os = "android")]
mod android_message_lifecycle;
#[cfg(target_os = "android")]
mod android_image;
#[cfg(target_os = "android")]
mod android_layout;
#[cfg(target_os = "android")]
mod android_layout_tables;
#[cfg(target_os = "android")]
mod android_span_table;
#[cfg(target_os = "android")]
mod android_layout_wire;
#[cfg(target_os = "android")]
mod android_layout_inline;
#[cfg(target_os = "android")]
mod android_layout_pictures;
#[cfg(target_os = "android")]
mod android_layout_measure;
#[cfg(target_os = "android")]
mod android_message_images;
#[cfg(target_os = "android")]
mod android_message_request;
#[cfg(target_os = "android")]
mod android_table_viewport;
#[cfg(any(target_os = "android", test))]
mod android_view_tree;
#[cfg(target_os = "android")]
mod android_table_plan;
#[cfg(target_os = "android")]
mod android_table_witness;
#[cfg(target_os = "android")]
mod android_plain_layout;
mod android_reader_contrast;
#[cfg(target_os = "android")]
use jni::sys as jni_sys;
#[cfg(target_os = "android")]
mod android_canvas;

const MAX_DOM_BYTES: usize = 8 * 1024 * 1024;
const MAX_ELEMENTS: usize = 10_000;
const MAX_DEPTH: usize = 64;

/// Cascade a bounded diagnostic DOM wire into the host's view description.
pub fn render_dom(
    dom: &[u8],
    width: f32,
    height: f32,
    density: f32,
    dark: bool,
) -> Result<Vec<u8>, &'static str> {
    render_with_font_metrics(
        dom,
        width,
        height,
        density,
        dark,
        style::device::servo::MailFonts::default(),
    )
}

fn render_with_font_metrics(
    dom: &[u8],
    width: f32,
    height: f32,
    density: f32,
    dark: bool,
    font_metrics: style::device::servo::MailFonts,
) -> Result<Vec<u8>, &'static str> {
    if dom.len() > MAX_DOM_BYTES {
        return Err("Expanded message DOM is too large");
    }
    validate_viewport(width, height, density)?;
    let tree = mail_dom::decode(dom)?;
    render_tree(tree, width, height, density, dark, font_metrics)
}

#[derive(Debug, Eq, PartialEq)]
pub enum HtmlRenderError {
    /// This document is outside the caller's compact projection contract.
    UseHost,
    /// The bounded document has an actual multirow cell outside the intrinsic grid.
    NeedsExtendedTable,
    Render(&'static str),
}

/// Render final, already sanitized and themed UTF-8 HTML into the existing view
/// wire and paragraph-flow hint. This parser performs no resource loading.
pub fn render_html(
    html: &[u8],
    width: f32,
    height: f32,
    density: f32,
    dark: bool,
) -> Result<(Vec<u8>, String), HtmlRenderError> {
    render_html_with_font_metrics(
        html,
        width,
        height,
        density,
        dark,
        style::device::servo::MailFonts::default(),
        html::Mode::Strict,
    )
}

fn render_html_with_font_metrics(
    html: &[u8],
    width: f32,
    height: f32,
    density: f32,
    dark: bool,
    font_metrics: style::device::servo::MailFonts,
    mode: html::Mode,
) -> Result<(Vec<u8>, String), HtmlRenderError> {
    validate_viewport(width, height, density).map_err(HtmlRenderError::Render)?;
    let (tree, flow) = html::parse(html, mode).ok_or(HtmlRenderError::UseHost)?;
    let view = if tree.has_rowspans {
        if !tree.has_standalone_table() {
            return Err(HtmlRenderError::NeedsExtendedTable);
        }
        let (tree, in_flow) = styling::resolve(tree, width, height, density, dark, font_metrics)
            .map_err(HtmlRenderError::Render)?;
        let body = tree.body().ok_or(HtmlRenderError::NeedsExtendedTable)?;
        let table =
            span_table::Plan::for_body(body, in_flow).ok_or(HtmlRenderError::NeedsExtendedTable)?;
        view::encode_table(body, in_flow, Some(&table))
    } else {
        render_tree(tree, width, height, density, dark, font_metrics)
            .map_err(HtmlRenderError::Render)?
    };
    Ok((view, flow))
}

fn render_tree(
    tree: node::Tree,
    width: f32,
    height: f32,
    density: f32,
    dark: bool,
    font_metrics: style::device::servo::MailFonts,
) -> Result<Vec<u8>, &'static str> {
    let (tree, in_flow_tables) =
        styling::resolve(tree, width, height, density, dark, font_metrics)?;
    let body = tree.body().ok_or("Missing HTML body")?;
    Ok(view::encode(body, in_flow_tables))
}

fn validate_viewport(width: f32, height: f32, density: f32) -> Result<(), &'static str> {
    if [width, height, density]
        .iter()
        .all(|x| x.is_finite() && *x > 0.0)
    {
        Ok(())
    } else {
        Err("Invalid viewport")
    }
}
