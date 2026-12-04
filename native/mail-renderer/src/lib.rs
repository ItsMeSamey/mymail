mod mail_dom;
mod mail_names;
mod node;
mod styling;
mod stylo_data;
mod stylo_dom;
mod view;

#[cfg(target_os = "android")]
mod android;

const MAX_DOM_BYTES: usize = 8 * 1024 * 1024;
const MAX_ELEMENTS: usize = 10_000;
const MAX_DEPTH: usize = 64;

/// Cascade a bounded document encoded by MailDom.java into the Android host's view description.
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
    if ![width, height, density]
        .iter()
        .all(|x| x.is_finite() && *x > 0.0)
    {
        return Err("Invalid viewport");
    }
    let tree = mail_dom::decode(dom)?;
    let (tree, in_flow_tables) = styling::resolve(tree, width, height, density, dark, font_metrics)?;
    let body = tree.body().ok_or("Missing HTML body")?;
    Ok(view::encode(body, in_flow_tables))
}
