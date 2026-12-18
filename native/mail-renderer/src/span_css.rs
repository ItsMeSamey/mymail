//! The compact cascade intentionally omits web-platform properties. A document
//! that previously used the rich table renderer must not silently lose a layout
//! constraint merely because Stylo's Mail profile discarded its declaration.
use crate::node::Node;
use cssparser::{Delimiter, ParseError, Parser, Token};
use std::collections::HashSet;

type Result = std::result::Result<(), ParseError<()>>;

struct SelectorHints<'a> {
    classes: HashSet<String>,
    data: HashSet<(&'a str, &'a str)>,
}

pub(crate) fn supported(body: Node<'_>) -> bool {
    let mut hints = SelectorHints {
        classes: HashSet::new(),
        data: HashSet::new(),
    };
    for node in body.owner_doc().subtree() {
        hints.classes.extend(
            node.classes()
                .iter()
                .map(|a| a.as_str().to_ascii_lowercase()),
        );
        if let Some(attrs) = node.attrs() {
            for attr in attrs {
                let key: &str = attr.name.as_ref();
                if key.starts_with("data-") {
                    hints.data.insert((key, attr.value.as_ref()));
                }
            }
        }
    }
    for node in body.owner_doc().subtree() {
        if let Some(style) = node.attr("style") {
            if declarations(&mut Parser::new(style)).is_err() {
                return false;
            }
        }
        if node.element_data().is_some_and(|el| &*el.name == "style")
            && node
                .attr("type")
                .is_none_or(|t| t.is_empty() || t.eq_ignore_ascii_case("text/css"))
        {
            let css: String = node.dom_children().filter_map(|c| c.text()).collect();
            if stylesheet(&mut Parser::new(&css), &hints, 0, false).is_err() {
                return false;
            }
        }
    }
    true
}

fn stylesheet(
    p: &mut Parser<'_>,
    hints: &SelectorHints<'_>,
    depth: usize,
    disjoint_only: bool,
) -> Result {
    if depth > 8 {
        return Err(ParseError::custom(()));
    }
    while !p.is_exhausted() {
        let start = p.position();
        let mut nested = None;
        let mut first = true;
        loop {
            // cssparser consumes a bracket or function body lazily on the next
            // token. Advance it before slicing the complete selector prelude.
            p.skip_whitespace();
            let end = p.position();
            match p.next()? {
                Token::AtKeyword(k) if first && k.eq_ignore_ascii_case("media") => {
                    nested = Some(disjoint_only)
                }
                Token::AtKeyword(k) if first && k.eq_ignore_ascii_case("supports") => {
                    nested = Some(true)
                }
                Token::AtKeyword(_) | Token::Semicolon => return Err(ParseError::custom(())),
                Token::CurlyBracketBlock => {
                    if let Some(disjoint) = nested {
                        p.parse_nested_block(|inner| {
                            stylesheet(inner, hints, depth + 1, disjoint)
                        })?;
                    } else if !unmatched(p.slice(start..end), hints) {
                        if disjoint_only {
                            return Err(ParseError::custom(()));
                        }
                        p.parse_nested_block(declarations)?;
                    }
                    break;
                }
                _ => {}
            }
            first = false;
        }
    }
    Ok(())
}

// If a completely parsed selector cannot match, its declarations (or its
// generated pseudo-element) cannot affect this document. In a conditional
// whose browser support might differ, every rule must pass this check.
fn unmatched(selector: &str, hints: &SelectorHints<'_>) -> bool {
    let mut p = Parser::new(selector);
    if p.try_parse(|p| p.expect_square_bracket_block()).is_ok() {
        let result: std::result::Result<bool, ParseError<()>> = p.parse_nested_block(|entry| {
            let name = entry.expect_ident_cloned()?.to_ascii_lowercase();
            entry.expect_delim('=')?;
            let value = entry.expect_ident_or_string()?;
            let absent =
                name.starts_with("data-") && !hints.data.contains(&(name.as_str(), value.as_ref()));
            entry.expect_exhausted()?;
            Ok(absent)
        });
        return result == Ok(true) && p.is_exhausted();
    }
    if p.expect_delim('.').is_err() {
        return false;
    }
    let Ok(class) = p.expect_ident_cloned() else {
        return false;
    };
    if !p.is_exhausted() {
        if p.expect_colon().is_err() {
            return false;
        }
        let _ = p.try_parse(|p| p.expect_colon());
        let Ok(pseudo) = p.expect_ident() else {
            return false;
        };
        if !pseudo.eq_ignore_ascii_case("after") && !pseudo.eq_ignore_ascii_case("before") {
            return false;
        }
    }
    p.is_exhausted() && !hints.classes.contains(&class.to_ascii_lowercase())
}

fn declarations<'i>(p: &mut Parser<'i>) -> Result {
    while !p.is_exhausted() {
        if p.try_parse(|p| p.expect_semicolon()).is_ok() {
            continue;
        }
        let name = p.expect_ident_cloned()?.to_ascii_lowercase();
        p.expect_colon()?;
        p.parse_until_before(Delimiter::Semicolon, |value| {
            match name.as_str() {
                "background" => {
                    // A CSS variable or shorthand image can introduce a gradient.
                    // Only plain colors may use the shorthand on this path.
                    match value.next()? {
                        Token::Hash(_) | Token::IDHash(_) | Token::Ident(_) => (),
                        _ => return Err(ParseError::custom(())),
                    }
                    optional_important(value)?;
                }
                "user-select" | "-webkit-user-select" => {
                    let mode = value.expect_ident()?;
                    if !mode.eq_ignore_ascii_case("auto") && !mode.eq_ignore_ascii_case("text") {
                        return Err(ParseError::custom(()));
                    }
                    optional_important(value)?;
                }
                key if key.starts_with("--")
                    || matches!(
                        key,
                        "background-color"
                            | "color"
                            | "color-scheme"
                            | "display"
                            | "visibility"
                            | "direction"
                            | "writing-mode"
                            | "font-family"
                            | "font-size"
                            | "font-weight"
                            | "font-style"
                            | "line-height"
                            | "text-align"
                            | "white-space"
                            | "word-wrap"
                            | "overflow-wrap"
                            | "box-sizing"
                            | "vertical-align"
                            | "table-layout"
                            | "border-spacing"
                            | "border-collapse"
                            | "width"
                            | "height"
                            | "margin"
                            | "margin-left"
                            | "margin-right"
                            | "margin-top"
                            | "margin-bottom"
                            | "margin-block"
                            | "margin-inline"
                            | "margin-inline-start"
                            | "margin-inline-end"
                            | "padding"
                            | "padding-left"
                            | "padding-right"
                            | "padding-top"
                            | "padding-bottom"
                            | "padding-inline"
                            | "padding-block"
                            | "padding-inline-start"
                            | "padding-inline-end"
                            | "border"
                            | "border-width"
                            | "border-color"
                            | "border-style"
                            | "border-left-width"
                            | "border-left-color"
                            | "border-left-style"
                    ) =>
                {
                    while value.next().is_ok() {}
                }
                _ => return Err(ParseError::custom(())),
            }
            Ok(())
        })?;
    }
    Ok(())
}

fn optional_important<'i>(p: &mut Parser<'i>) -> Result {
    if !p.is_exhausted() {
        p.expect_delim('!')?;
        p.expect_ident_matching("important")?;
    }
    p.expect_exhausted()?;
    Ok(())
}
