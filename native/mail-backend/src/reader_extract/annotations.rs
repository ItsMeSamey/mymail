//! Optional reader contrast and prose annotations over the sanitized DOM.
use alloc::{format, vec, vec::Vec};
use html5ever::{namespace_url, ns, tree_builder::QuirksMode, Attribute, QualName};
use markup5ever_rcdom::{Handle, NodeData, RcDom};

use super::{body_paint, inline_card, neutral_paper, paragraph_flow, prose_layout, text_edges, white_paper};
use body_paint::CSS_WHITESPACE;
use prose_layout::{
    is_zero_html_margin, mark_bounded_prose, mark_image_flow_paragraphs, mark_simple_paper_prose_gutter,
    mark_solid_backgrounds, BODY_MARGIN_ATTRIBUTES, READER_GUTTER,
};

const PROSE: &str = "data-email-reader-prose";
const NEUTRAL: &str = "data-email-reader-neutral";

pub(super) struct AnnotationError;

pub(super) fn annotate(
    dirty: &RcDom,
    cleaned: &RcDom,
    identify_reader_prose: bool,
    display_body_classes: &[&str],
) -> Result<(), AnnotationError> {
    let Some(root) = child_element(&dirty.document, "html") else { return Ok(()) };
    let Some(head) = child_element(&root, "head") else { return Ok(()) };
    let Some(clean_root) = child_element(&cleaned.document, "html") else { return Ok(()) };
    let Some(body) = child_element(&clean_root, "body") else { return Ok(()) };
    let Some(stylesheets) = stylesheet_nodes(&root) else { return Ok(()) };
    let Some(sheets) = body_paint::bounded_stylesheets(&stylesheets, &head) else { return Ok(()) };
    let sources: Vec<&str> = sheets.iter().map(|sheet| sheet.css.as_str()).collect();

    let layout_only = sources.iter().copied().all(body_paint::is_layout_only_stylesheet);
    let plain_head_styles = sheets.iter().all(|sheet| sheet.plain_head());
    let empty_head_styles = plain_head_styles && sources.iter().all(|source| source.chars().all(kotlin_space));
    let has_body_reset = identify_reader_prose
        && layout_only && plain_head_styles && !empty_head_styles
        && sheets.iter().all(|sheet| {
            sheet.css.chars().all(kotlin_space) || body_paint::is_zero_body_reset_stylesheet(sheet)
        });
    let prose_layout_available = sheets.is_empty() || empty_head_styles || has_body_reset;
    let can_use_prose_gutter = identify_reader_prose && BODY_MARGIN_ATTRIBUTES.iter().all(|name| {
        with_attr(&body, name, |value| value.is_none_or(is_zero_html_margin))
    });
    let root_has_style = has_attr(&root, "style");
    let paint_style = if identify_reader_prose && !layout_only {
        with_attr(&clean_root, "class", |value| {
            body_paint::body_paint_style(&sheets, root_has_style, value.unwrap_or(""))
        })
    } else {
        None
    };
    let no_quirks = dirty.quirks_mode.get() == QuirksMode::NoQuirks;

    if identify_reader_prose {
        paragraph_flow::mark(&body, &dirty.document, &head, &stylesheets, &sources);
    }
    if layout_only {
        let has_paper = mark_solid_backgrounds(
            &body,
            can_use_prose_gutter && prose_layout_available,
            identify_reader_prose && !root_has_style,
        );
        if can_use_prose_gutter && prose_layout_available && !has_paper
            && !has_attr(&body, PROSE) && !root_has_style
        {
            mark_image_flow_paragraphs(&body);
        }
        white_paper::mark(&dirty.document, &body, None, false, no_quirks);
        if has_paper {
            neutral_paper::mark(&body, empty_head_styles || has_body_reset, false);
        }
    } else if let Some(paint) = &paint_style {
        if paint.has_background && paint.only_neutral_unconditional_paint {
            neutral_paper::mark(&body, true, true);
        }
        if can_use_prose_gutter {
            mark_bounded_prose(&body, paint.has_paired_canvas());
        }
    } else if identify_reader_prose && plain_head_styles {
        if let [css] = sources.as_slice() {
            white_paper::mark(&dirty.document, &body, Some(css), can_use_prose_gutter, no_quirks);
        }
    }

    // Unqualified paragraph spacing can prove a gutter without proving sender paint.
    if can_use_prose_gutter && !prose_layout_available && paint_style.is_none() && !root_has_style
        && sheets.iter().all(|sheet| sheet.permits_prose_spacing())
    {
        mark_bounded_prose(&body, false);
    }
    let simple_paper_css = if identify_reader_prose && !layout_only && paint_style.is_none() && plain_head_styles {
        let mut nonempty = sources.iter().copied().filter(|css| !css.chars().all(|ch| CSS_WHITESPACE.contains(ch)));
        nonempty.next().filter(|_| nonempty.next().is_none())
    } else {
        None
    };
    if identify_reader_prose && !has_attr(&body, NEUTRAL)
        && ((sheets.is_empty() && has_attr(&body, "style")) || simple_paper_css.is_some())
        && matches!(&root.data, NodeData::Element { attrs, .. }
            if attrs.borrow().iter().all(|attr| matches!(attr.name.local.as_ref(), "lang" | "dir")))
        && white_paper::opts_into_dark_scheme(&dirty.document)
    {
        neutral_paper::mark_simple_prose(&body, simple_paper_css, |surface, declarations| {
            mark_simple_paper_prose_gutter(surface, declarations, !alloc::rc::Rc::ptr_eq(surface, &body));
        });
    }
    if identify_reader_prose && !layout_only && plain_head_styles && paint_style.is_none() {
        inline_card::mark(
            &dirty.document, &cleaned.document, &body, no_quirks, &sources, display_body_classes,
            |label| {
                if can_use_prose_gutter {
                    mark_bounded_prose(label, false);
                }
            },
        );
    }
    if (has_body_reset || paint_style.as_ref().is_some_and(|paint| paint.resets_padding)) && has_attr(&body, PROSE) {
        // The sender's proven body selector wins over the reader's zero-specificity default.
        let style = with_attr(&body, "style", |value| {
            let existing = value.unwrap_or("").trim_end_matches(kotlin_space).trim_end_matches(';');
            if existing.is_empty() {
                format!("padding-inline: {READER_GUTTER}")
            } else {
                format!("{existing}; padding-inline: {READER_GUTTER}")
            }
        });
        if let NodeData::Element { attrs, .. } = &body.data {
            let mut attrs = attrs.borrow_mut();
            if let Some(old) = attrs.iter_mut().find(|attr| attr.name.local.as_ref() == "style") {
                old.value = style.as_str().into();
            } else {
                attrs.push(Attribute { name: QualName::new(None, ns!(), "style".into()), value: style.as_str().into() });
            }
        }
    }
    if identify_reader_prose && !root_has_style {
        text_edges::mark(&body, &sources, display_body_classes).map_err(|()| AnnotationError)?;
    }
    Ok(())
}

fn kotlin_space(ch: char) -> bool {
    (ch.is_whitespace() && ch != '\u{85}') || matches!(ch, '\u{1c}'..='\u{1f}')
}

fn child_element(node: &Handle, tag: &str) -> Option<Handle> {
    node.children.borrow().iter().find(|child| {
        matches!(&child.data, NodeData::Element { name, .. } if name.local.as_ref() == tag)
    }).cloned()
}

fn with_attr<T>(node: &Handle, key: &str, action: impl FnOnce(Option<&str>) -> T) -> T {
    match &node.data {
        NodeData::Element { attrs, .. } => action(attrs.borrow().iter().find(|attr| {
            attr.name.local.as_ref() == key
        }).map(|attr| attr.value.as_ref())),
        _ => action(None),
    }
}

fn has_attr(node: &Handle, key: &str) -> bool {
    with_attr(node, key, |value| value.is_some())
}

fn stylesheet_nodes(root: &Handle) -> Option<Vec<Handle>> {
    // Walk iteratively: sender markup can be deeply nested.
    let mut sheets = Vec::new();
    let mut stack = vec![root.clone()];
    while let Some(node) = stack.pop() {
        if matches!(&node.data, NodeData::Element { name, .. } if name.local.as_ref() == "style") {
            if sheets.len() == body_paint::MAX_LAYOUT_STYLESHEETS {
                return None;
            }
            sheets.push(node);
        } else {
            // html5ever stores template descendants separately. They still
            // participated in Jsoup's global style proof before sanitization.
            if let NodeData::Element { template_contents, .. } = &node.data {
                if let Some(contents) = template_contents.borrow().as_ref() {
                    stack.push(contents.clone());
                }
            }
            stack.extend(node.children.borrow().iter().rev().cloned());
        }
    }
    Some(sheets)
}
