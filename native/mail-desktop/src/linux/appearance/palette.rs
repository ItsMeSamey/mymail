//! Project the shared material roles onto GTK paint nodes; leave native geometry,
//! indicators, text shaping and keyboard behavior to GTK.
use super::grain::PAINT_ALPHA;
use smallthingz_native_ui::surface::{
    opaque_grain_bounds, stui_v1_inspection_color as role, stui_v1_reader_page_ink,
};

const RGB: u32 = 0x00ff_ffff;
const BLACK: u32 = 0xff00_0000;
const WHITE: u32 = 0xffff_ffff;

fn portal_color(rgb: Option<[f64; 3]>) -> Option<u32> {
    let rgb = rgb?;
    if !rgb.iter().all(|channel| (0.0..=1.0).contains(channel)) {
        return None;
    }
    let [r, g, b] = rgb.map(|v| (255.0 * v).round() as u32);
    Some(BLACK | (r << 16) | (g << 8) | b)
}

fn ink(fill: u32, grain_alpha: u8, preferred: u32) -> u32 {
    stui_v1_reader_page_ink(fill, grain_alpha, preferred) as u32
}

// On a narrow band of mid-tone accents neither black nor white can achieve
// 4.5:1 against *both* grain extremes. Nudge only these colors towards their
// existing light/dark side; leave all other system-selected colors unchanged.
fn selection(fill: u32, grain_alpha: u8, preferred: u32) -> (u32, u32) {
    let fg = ink(fill, grain_alpha, preferred);
    if grain_alpha > 0 && (fg == WHITE || fg == BLACK) {
        let [low, high] = opaque_grain_bounds(fill, grain_alpha).unwrap();
        let worst = if fg == WHITE { high } else { low };
        if ink(worst, 0, fg) != fg {
            let move_channel = |shift: u32| {
                let v = (fill >> shift) & 255;
                (if fg == WHITE { v * 7 / 8 } else { v + (255 - v) / 8 }) << shift
            };
            let adjusted = BLACK | move_channel(16) | move_channel(8) | move_channel(0);
            return (adjusted, ink(adjusted, grain_alpha, preferred));
        }
    }
    (fill, fg)
}

/// Geometry and relative type survive high contrast, without overriding
/// system colors, focus paint, texture or control indicators.
pub(super) const STRUCTURE: &str = r#"
#mail-folder-rail row { margin: 3px 6px; border-radius: 9999px; -gtk-outline-radius: 9999px; }
#mail-feed row { margin: 2px 4px; border-radius: 8px; -gtk-outline-radius: 8px; }
/* Persistent reading marker, independent of GTK cursor fill/focus outline.
   System high contrast keeps its own foreground; normal palettes override below. */
#mail-feed row.mail-open-message:dir(ltr) { box-shadow: inset 5px 0 currentColor; }
#mail-feed row.mail-open-message:dir(rtl) { box-shadow: inset -5px 0 currentColor; }
#mail-folder-title { font-size: 1.22em; font-weight: bold; }
#mail-subject { font-size: 1.32em; font-weight: bold; }
"#;

fn tint_surface(base: u32, tone: u32) -> u32 {
    let blend = |s: u32| ((((base >> s) & 255) * 2 + ((tone >> s) & 255)) / 3) << s;
    BLACK | blend(16) | blend(8) | blend(0)
}

pub(super) fn stylesheet(dark: bool, accent: Option<[f64; 3]>, grain: Option<&str>) -> String {
    let mode = u32::from(dark);
    let g = if grain.is_some() { PAINT_ALPHA } else { 0 };
    let color = |idx| role(mode, idx);
    let background = color(6);
    let page_ink = ink(background, g, color(7)) & RGB;
    let raised = color(0);
    let raised_ink = ink(raised, g, color(1)) & RGB;
    let muted = ink(raised, g, color(5)) & RGB;
    let hover = color(11);
    let nav = tint_surface(background, hover);
    let nav_ink = ink(nav, g, color(7)) & RGB;
    let nav_secondary = ink(nav, g, color(5)) & RGB;
    let selected_secondary = ink(hover, g, color(5)) & RGB;
    let nav = nav & RGB;
    let hover_ink = ink(hover, g, color(12)) & RGB;
    let (active, active_ink) = selection(portal_color(accent).unwrap_or_else(|| color(2)), g, color(3));
    let tip = role(1 - mode, 0);
    let tip_ink = ink(tip, g, role(1 - mode, 1)) & RGB;
    let (page, raised, hover, active, active_ink, edge, tip) =
        (background & RGB, raised & RGB, hover & RGB, active & RGB, active_ink & RGB, color(8) & RGB, tip & RGB);

    // Menu and tooltip windows can live outside their owner in the GTK CSS
    // tree. The screen's provider belongs to this single-application process.
    let texture = grain.unwrap_or("none");
    // Custom shapes use the alpha of this color for SDK contrast bounds.
    // High contrast and missing tiles advertise no overlay.
    let grain_marker = grain.map_or_else(String::new, |_| format!(
        "@define-color mail_storage_grain rgba(0,0,0,{:.6});", f64::from(PAINT_ALPHA) / 255.
    ));
    format!(
        r#"{grain_marker}
{STRUCTURE}
#smallthingz-mail, textview#mail-reader-text, textview#mail-reader-text > text {{
    background-color: #{page:06x}; color: #{page_ink:06x};
}}
/* GtkTextView scrolls its own native text window. Its text node owns one
   opaque textured page; the outer node only supplies the solid gutter. */
textview#mail-reader-text {{ background-image: none; }}
#smallthingz-mail viewport, #smallthingz-mail row:not(:hover):not(:selected) {{
    background-color: transparent; background-image: none;
}}
#smallthingz-mail #mail-folder-rail {{
    background-color: #{nav:06x}; color: #{nav_ink:06x};
}}
#smallthingz-mail list, #smallthingz-mail button:not(.flat):not(:disabled), popover.background, menu {{
    background-color: #{raised:06x}; color: #{raised_ink:06x};
}}
#smallthingz-mail button:not(:disabled), popover.background, menu {{
    border-color: #{edge:06x}; text-shadow: none; -gtk-icon-shadow: none;
}}
#smallthingz-mail button.flat {{
    border-color: transparent; box-shadow: none;
}}
#smallthingz-mail button.flat:not(:hover):not(:checked):not(:active) {{
    background-color: transparent; background-image: none;
}}
#smallthingz-mail row:not(:disabled):hover, #smallthingz-mail button:not(:disabled):hover,
menu menuitem:not(:disabled):hover {{
    background-color: #{hover:06x}; color: #{hover_ink:06x};
}}
#smallthingz-mail row:not(:disabled):selected, #smallthingz-mail button:not(:disabled):checked,
#smallthingz-mail button:not(:disabled):active, #smallthingz-mail selection,
textview#mail-reader-text > text > selection {{
    background-color: #{active:06x}; color: #{active_ink:06x};
}}
#smallthingz-mail #mail-feed row:not(:disabled):hover {{
    background-color: #{nav:06x}; color: #{nav_ink:06x};
}}
#smallthingz-mail #mail-feed row:not(:disabled):selected {{
    background-color: #{hover:06x}; color: #{hover_ink:06x};
}}
/* GTK 3 paints the later inset over the earlier one. Lay down the rim
   first; the accent remains visible inside the native 2px focus outline. */
#smallthingz-mail #mail-feed row.mail-open-message:dir(ltr) {{
    box-shadow: inset 8px 0 #{active_ink:06x}, inset 7px 0 #{active:06x};
}}
#smallthingz-mail #mail-feed row.mail-open-message:dir(rtl) {{
    box-shadow: inset -8px 0 #{active_ink:06x}, inset -7px 0 #{active:06x};
}}
#smallthingz-mail row:not(:disabled):selected label {{ color: inherit; }}
/* Metadata hierarchy comes from the shared on-surface-variant ink, never
   GTK dim-label opacity: compositing translucent text loses contrast. */
#mail-feed row label.mail-secondary {{ opacity: 1; color: #{muted:06x}; }}
#mail-feed row:not(:disabled):hover label.mail-secondary {{ color: #{nav_secondary:06x}; }}
#mail-feed row:not(:disabled):selected label.mail-secondary {{ color: #{selected_secondary:06x}; }}
#smallthingz-mail button:disabled label, menu menuitem:disabled label {{ color: #{muted:06x}; }}
#smallthingz-mail :focus, menu menuitem:focus, popover checkbutton:focus {{
    outline-color: currentColor; outline-style: solid; outline-width: 2px; outline-offset: -2px;
}}
#smallthingz-mail paned > separator:hover {{ background-color: #{hover:06x}; }}
tooltip.background {{ background-color: #{tip:06x}; border-color: #{edge:06x}; }}
tooltip label {{ color: #{tip_ink:06x}; text-shadow: none; }}
.mail-material-grain {{ background-color: transparent; }}
/* Only opaque material owners get tiles. Normal rows, the reader viewport
   and resting flat actions show the grain of the surface underneath. The
   chart explicitly clips the transparent overlay to its opaque ring. */
.mail-material-grain, #smallthingz-mail, #smallthingz-mail list, textview#mail-reader-text > text,
#smallthingz-mail row:not(:disabled):hover, #smallthingz-mail row:not(:disabled):selected,
#smallthingz-mail button:not(.flat):not(:disabled), #smallthingz-mail button.flat:not(:disabled):hover,
#smallthingz-mail button.flat:not(:disabled):checked, #smallthingz-mail button.flat:not(:disabled):active,
popover.background, menu, menu menuitem:not(:disabled):hover, tooltip.background {{ background-image: {texture}; background-repeat: repeat; }}
"#
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn material_matches_shared_roles_in_both_modes_and_only_one_tile_is_bound() {
        for dark in [false, true] {
            let css = stylesheet(dark, None, Some("url(test-grain)"));
            assert_eq!(css.matches("url(test-grain)").count(), 1);
            for idx in [0, 6, 11] {
                assert!(css.contains(&format!("background-color: #{:06x}", role(u32::from(dark), idx) & RGB)));
            }
            assert!(css.contains("outline-color: currentColor"));
            assert!(css.contains("tooltip label"));
            assert!(css.contains("textview#mail-reader-text { background-image: none; }"));
            assert!(css.contains("textview#mail-reader-text > text > selection"));
            assert!(!STRUCTURE.contains("mail-reader-text"));
        }
    }

    #[test]
    fn high_contrast_structure_keeps_hierarchy_without_overriding_system_paint() {
        for rule in ["#mail-folder-rail row", "margin: 3px 6px", "border-radius: 9999px",
                     "#mail-folder-title", "#mail-subject"] {
            assert!(STRUCTURE.contains(rule));
        }
        for paint in ["color:", "background", "outline-color", "opacity", "image:"] {
            assert!(!STRUCTURE.contains(paint));
        }
    }

    #[test]
    fn storage_chart_can_reuse_a_tile_only_when_material_provides_it() {
        for dark in [false, true] {
            let enabled = stylesheet(dark, None, Some("url(test-tile)"));
            let opacity = enabled.split("@define-color mail_storage_grain rgba(0,0,0,")
                .nth(1).unwrap().split(");").next().unwrap().parse::<f64>().unwrap();
            assert_eq!((opacity * 255.).round() as u8, PAINT_ALPHA);
            assert!(enabled.contains(".mail-material-grain { background-color: transparent; }"));
            assert_eq!(enabled.matches("url(test-tile)").count(), 1);
            assert!(!stylesheet(dark, None, None).contains("mail_storage_grain"));
        }
        assert!(!STRUCTURE.contains("mail_storage_grain"));
        assert!(!STRUCTURE.contains(".mail-material-grain"));
    }

    #[test]
    fn open_marker_layers_selection_accent_over_its_contrasting_rim() {
        for dark in [false, true] {
            let mode = u32::from(dark);
            let (accent, rim) = selection(role(mode, 2), PAINT_ALPHA, role(mode, 3));
            let css = stylesheet(dark, None, Some("url(grain)"));
            for (dir, sign) in [("ltr", ""), ("rtl", "-")] {
                let selector = format!("#smallthingz-mail #mail-feed row.mail-open-message:dir({dir})");
                let block = css.split_once(&selector).unwrap().1.split_once('}').unwrap().0;
                assert!(block.contains(&format!(
                    "box-shadow: inset {sign}8px 0 #{:06x}, inset {sign}7px 0 #{:06x};",
                    rim & RGB, accent & RGB
                )));
            }
        }
    }

    #[test]
    fn metadata_stays_opaque_and_readable_on_every_feed_surface() {
        for dark in [false, true] {
            let mode = u32::from(dark);
            let css = stylesheet(dark, None, Some("url(grain)"));
            let selected = role(mode, 11);
            for (state, fill, opacity) in [
                ("", role(mode, 0), "opacity: 1; "),
                (":not(:disabled):hover", tint_surface(role(mode, 6), selected), ""),
                (":not(:disabled):selected", selected, ""),
            ] {
                let color = ink(fill, PAINT_ALPHA, role(mode, 5));
                assert!(css.contains(&format!(
                    "#mail-feed row{state} label.mail-secondary {{ {opacity}color: #{:06x}; }}",
                    color & RGB
                )));
                for extreme in opaque_grain_bounds(fill, PAINT_ALPHA).unwrap() {
                    assert_eq!(ink(extreme, 0, color), color);
                }
            }
        }
        assert!(!STRUCTURE.contains("mail-secondary")); // high contrast uses native ink
    }

    #[test]
    fn malformed_accents_fall_back_to_shared_selection() {
        for bad in [f64::NAN, f64::INFINITY, -0.1, 1.01] {
            assert_eq!(stylesheet(true, Some([0.2, bad, 0.4]), None), stylesheet(true, None, None));
        }
    }

    #[test]
    fn grain_contrast_across_grays_preserves_extreme_system_accents() {
        for fill in [BLACK, WHITE] {
            assert_eq!(selection(fill, 255, WHITE).0, fill);
        }
        for gray in 0..=255 {
            let (fill, text) = selection(BLACK | gray * 0x010101, 255, WHITE);
            let bounds = opaque_grain_bounds(fill, 255).unwrap();
            assert!(bounds.into_iter().all(|surface| ink(surface, 0, text) == text), "{gray}");
        }
    }
}
