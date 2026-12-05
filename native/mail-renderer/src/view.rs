use style::Atom;
use style::color::AbsoluteColor;
use style::properties::ComputedValues;
use style::values::computed::font::{FontStyle, GenericFontFamily, SingleFontFamily};
use style::values::generics::length::{GenericMargin, GenericSize};
use style::values::specified::box_::{DisplayInside, DisplayOutside, Visibility};
use style::values::specified::position::FlexDirection;
use style::values::specified::text::{TextAlignKeyword, TextDecorationLine, WhiteSpaceCollapse};

use crate::node::Node;

/// The projected tree is followed by the two document-local dictionaries.
/// Node counts and dictionary indices fit u16 under MAX_ELEMENTS.
pub(crate) fn encode(body: Node<'_>, in_flow_tables: bool) -> Vec<u8> {
    encode_table(body, in_flow_tables, None)
}

pub(crate) fn encode_table(
    body: Node<'_>,
    in_flow_tables: bool,
    table: Option<&crate::span_table::Plan>,
) -> Vec<u8> {
    let mut writer = Writer {
        table,
        bytes: vec![if table.is_some() { 3 } else { 2 }, 0, 0, 0, 0],
        in_flow_tables,
        images: Vec::new(),
        fonts: Vec::new(),
    };
    if !write_node(body, &mut writer, None, &mut None, None) {
        writer.bytes.push(0);
    }
    let offset = writer.bytes.len() as u32;
    writer.bytes[1..5].copy_from_slice(&offset.to_be_bytes());
    dictionary(&mut writer.bytes, writer.fonts, 5, |a| a.as_str());
    dictionary(&mut writer.bytes, writer.images, 1, |s| *s);
    writer.bytes
}

struct Writer<'a> {
    table: Option<&'a crate::span_table::Plan>,
    in_flow_tables: bool,
    bytes: Vec<u8>,
    fonts: Vec<(Atom, usize)>,
    images: Vec<(&'a str, usize)>,
}

fn string(bytes: &mut Vec<u8>, value: &str) {
    bytes.extend_from_slice(&(value.len() as u32).to_be_bytes());
    bytes.extend_from_slice(value.as_bytes());
}

// Only open-ended resource names need deduplication. Sort their patch locations
// once, so ordinary text and fixed HTML/CSS tokens never enter a string map.
fn dictionary<T>(
    bytes: &mut Vec<u8>,
    mut uses: Vec<(T, usize)>,
    first: u16,
    name: impl Fn(&T) -> &str,
) {
    uses.sort_unstable_by(|a, b| name(&a.0).cmp(name(&b.0)));
    let count_at = bytes.len();
    bytes.extend_from_slice(&[0; 2]);
    let mut next = first;
    for group in uses.chunk_by(|a, b| name(&a.0) == name(&b.0)) {
        string(bytes, name(&group[0].0));
        for &(_, offset) in group {
            bytes[offset..offset + 2].copy_from_slice(&next.to_be_bytes());
        }
        next += 1;
    }
    bytes[count_at..count_at + 2].copy_from_slice(&(next - first).to_be_bytes());
}

#[repr(u8)]
#[derive(Clone, Copy)]
enum Layout {
    Block,
    Inline,
    Contents,
    Row,
    RowReverse,
    ColumnReverse,
    Table,
    TableGroup,
    TableRow,
    TableCell,
}

#[repr(u8)]
#[derive(Clone, Copy, PartialEq)]
enum Tag {
    Generic,
    Link,
    Image,
    Break,
    Rule,
    ListItem,
}

fn write_node<'a>(
    node: Node<'a>,
    writer: &mut Writer<'a>,
    parent: Option<&Projection>,
    previous: &mut Option<SiblingStyle>,
    table_spacing: Option<u8>,
) -> bool {
    if let Some(text) = node.text() {
        writer.bytes.push(1);
        string(&mut writer.bytes, text);
        return true;
    }
    let Some(element) = node.element_data() else {
        return false;
    };
    let tag = element.name.as_ref();
    if matches!(tag, "head" | "style") || node.attr("hidden").is_some() {
        return false;
    }
    let Some(style) = element.stylo.computed_styles() else {
        return false;
    };
    let display = style.get_box().get_display();
    if display.is_none() || style.get_inherited_box().visibility != Visibility::Visible {
        return false;
    }
    let kind = match display.inside() {
        DisplayInside::Contents => Layout::Contents,
        DisplayInside::Flex => match style.get_position().flex_direction {
            FlexDirection::Row => Layout::Row,
            FlexDirection::RowReverse => Layout::RowReverse,
            FlexDirection::Column => Layout::Block,
            FlexDirection::ColumnReverse => Layout::ColumnReverse,
        },
        DisplayInside::Table => Layout::Table,
        DisplayInside::TableRowGroup
        | DisplayInside::TableHeaderGroup
        | DisplayInside::TableFooterGroup => Layout::TableGroup,
        DisplayInside::TableRow => Layout::TableRow,
        DisplayInside::TableCell => Layout::TableCell,
        DisplayInside::TableColumn | DisplayInside::TableColumnGroup => return false,
        _ if display.outside() == DisplayOutside::Inline => Layout::Inline,
        _ => Layout::Block,
    };

    let colspan = if matches!(tag, "td" | "th") {
        node.attr("colspan")
            .and_then(|s| s.parse::<u32>().ok())
            .unwrap_or(1)
            .clamp(1, 32) as u8
    } else {
        1
    };
    let tag = match tag {
        "a" => Tag::Link,
        "img" => Tag::Image,
        "br" => Tag::Break,
        "hr" => Tag::Rule,
        "li" => Tag::ListItem,
        _ => Tag::Generic,
    };
    // 0 and 1 are the hidden root and a text record. The high bit identifies elements.
    let span_table = writer.table.filter(|plan| node.id == plan.node);
    let wire_kind = if span_table.is_some() { 10 } else { kind as u8 };
    writer.bytes.push(0x80 | ((tag as u8) << 4) | wire_kind);
    let lang = node.attr("lang").filter(|s| !s.is_empty() && s.len() <= 80);
    let src = (tag == Tag::Image)
        .then(|| node.attr("src"))
        .flatten()
        .filter(|s| allows_url(s, &["cid", "https", "http"]) || inline_raster(s));
    let alt = (tag == Tag::Image)
        .then(|| node.attr("alt"))
        .flatten()
        .filter(|s| !s.is_empty());
    let href = (tag == Tag::Link)
        .then(|| node.attr("href"))
        .flatten()
        .filter(|s| allows_url(s, &["https", "http", "mailto", "tel"]));
    // An optional element attribute. Existing documents remain readable. CSS determines the
    // atomic outer box; a padded ordinary inline link still belongs to its line's text run.
    let link_radius = if href.is_some() && display.outside() == DisplayOutside::Inline
        && display.inside() == DisplayInside::FlowRoot
    {
        uniform_link_radius(&style)
    } else {
        None
    };
    // Propagate the computed horizontal border spacing only through automatic, unconstrained
    // column layouts. Block image tracks still require collapsed or unspaced borders.
    let table_spacing = if matches!(kind, Layout::Table) {
        use style::values::specified::table::{BorderCollapse, TableLayout};
        let inherited = style.get_inherited_table();
        let spacing = if inherited.border_collapse == BorderCollapse::Collapse {
            0.0
        } else {
            inherited.border_spacing.0.width.0.px()
        };
        (style.get_table().table_layout == TableLayout::Auto
            && spacing.fract() == 0.0 && (0.0..=31.0).contains(&spacing)
            && !node.dom_children().any(|child| child.element_data().is_some_and(|el|
                matches!(el.name.as_ref(), "col" | "colgroup")))).then_some(spacing as u8)
    } else {
        table_spacing
    };
    let margin = style.get_margin();
    let image_alignment = if writer.in_flow_tables && matches!(element.name.as_ref(), "table") && matches!(kind, Layout::Table)
        && display.outside() == DisplayOutside::Block
        && (matches!(margin.margin_left, GenericMargin::Auto) || matches!(margin.margin_right, GenericMargin::Auto))
    {
        // A definite table with an authored automatic horizontal margin is a block box
        // in its parent flow. Its own internal table alignment is independent.
        definite_block_alignment(node, &style, false).map(|placement| 64 | (placement & 3))
    } else if tag != Tag::Image {
        None
    } else if display.outside() == DisplayOutside::Block && display.inside() == DisplayInside::Flow {
        definite_block_alignment(node, &style, table_spacing == Some(0))
    } else if display.outside() == DisplayOutside::Inline && matches!(kind, Layout::Inline)
        && alt.is_some() && src.is_some()
    {
        table_spacing.filter(|_| inline_track_cell(node, &style)).map(|spacing| 32 + spacing)
    } else {
        None
    };
    let attrs = u8::from(lang.is_some())
        | (u8::from(src.is_some()) << 1)
        | (u8::from(alt.is_some()) << 2)
        | (u8::from(href.is_some()) << 3)
        | (u8::from(colspan != 1) << 4)
        | (u8::from(link_radius.is_some()) << 6)
        | (u8::from(image_alignment.is_some()) << 7);
    let attrs_at = writer.bytes.len();
    writer.bytes.push(attrs);
    if let Some(plan) = span_table {
        plan.write(&mut writer.bytes);
    }
    if let Some(lang) = lang {
        string(&mut writer.bytes, lang);
    }
    if let Some(src) = src {
        writer.images.push((src, writer.bytes.len()));
        writer.bytes.extend_from_slice(&[0; 2]);
    }
    if let Some(alt) = alt {
        string(&mut writer.bytes, alt);
    }
    if let Some(href) = href {
        string(&mut writer.bytes, href);
    }
    if colspan != 1 {
        writer.bytes.push(colspan);
    }
    if let Some(radius) = link_radius {
        writer.bytes.extend_from_slice(&radius.to_be_bytes());
    }
    if let Some(alignment) = image_alignment {
        writer.bytes.push(alignment);
    }
    // Computed styles are immutable and retained by the frozen tree for this traversal.
    let source = std::ptr::from_ref::<ComputedValues>(&style);
    let reuse = if previous.as_ref().is_some_and(|p| p.source == source) {
        true
    } else {
        let mut values = project(&style);
        // The Android tree begins with body, so its HTML parent's paint has no view of its own.
        if parent.is_none() && values.words[1] >> 24 != 255
            && let Some(paper) = original_reader_paper(node)
        {
            values.words[1] = composite_over(values.words[1], paper);
        }
        let same = previous.as_ref().is_some_and(|last| last.values == values);
        *previous = Some(SiblingStyle { source, values });
        same
    };
    let values = &previous.as_ref().expect("current element style").values;
    if reuse {
        writer.bytes[attrs_at] |= 32;
    } else {
        values.write(writer, parent);
    }
    let count_at = writer.bytes.len();
    writer.bytes.extend_from_slice(&[0; 2]);
    let mut count = 0u16;
    let mut last_child = None;
    for child in node.dom_children() {
        count += u16::from(write_node(child, writer, Some(values), &mut last_child, table_spacing));
    }
    writer.bytes[count_at..count_at + 2].copy_from_slice(&count.to_be_bytes());
    true
}

fn original_reader_paper(body: Node<'_>) -> Option<u32> {
    let root = body.parent_node()?;
    root.attr("data-email-reader")?;
    let head = root.first_element_child()?;
    let first_style = head.dom_children().find(|element|
        element.is_element_with_tag_name(&markup5ever::local_name!("style")))?;
    if !first_style.dom_children().next()?.text()?.starts_with("/*mail-original-paper-v1*/") {
        return None;
    }
    let style = root.element_data()?.stylo.computed_styles()?;
    let color = style.get_background().background_color.resolve_to_absolute(&style.get_inherited_text().color);
    Some(argb(color) as u32)
}

fn composite_over(front: u32, back: u32) -> u32 {
    let alpha = front >> 24;
    if alpha == 0 { return back; }
    let back_weight = (back >> 24) * (255 - alpha);
    if back_weight == 0 { return front; }
    let front_weight = alpha * 255;
    let weight = front_weight + back_weight;
    let channel = |shift: u32| {
        let f = (front >> shift) & 255;
        let b = (back >> shift) & 255;
        (f * front_weight + b * back_weight + weight / 2) / weight
    };
    (((weight + 127) / 255) << 24) | (channel(16) << 16) | (channel(8) << 8) | channel(0)
}

// A live inline image switches between its localized alternative text and decoded span.
// Native column sizing uses that live content; percentage, spanning and decorated cells
// require a more general CSS table algorithm.
fn inline_track_cell(node: Node<'_>, image: &ComputedValues) -> bool {
    let Some(parent) = node.parent_node() else { return false };
    let Some(cell) = parent.element_data().and_then(|el| el.stylo.computed_styles()) else { return false };
    let definite_or_auto = |size: &style::values::computed::Size| match size {
        GenericSize::Auto => true,
        GenericSize::LengthPercentage(length) => length.0.to_length().is_some_and(|value| value.px() > 0.0),
        _ => false,
    };
    if !definite_or_auto(&image.get_position().width) || !definite_or_auto(&image.get_position().height)
        || cell.get_box().get_display().inside() != DisplayInside::TableCell
        || image.writing_mode.is_vertical() || cell.writing_mode.is_vertical()
        || !matches!(cell.get_position().width, GenericSize::Auto)
        || !matches!(cell.get_position().min_width, GenericSize::Auto)
        || !matches!(cell.get_position().max_width, style::values::generics::length::GenericMaxSize::None)
        || parent.attr("rowspan").is_some_and(|s| s.trim() != "1") {
        return false;
    }
    for style in [image, &*cell] {
        let padding = style.get_padding();
        let margin = style.get_margin();
        if [&padding.padding_left, &padding.padding_right].iter().any(|side|
                !side.0.to_length().is_some_and(|length| length.px() == 0.0))
            || [&margin.margin_left, &margin.margin_right].iter().any(|side|
                !matches!(side, GenericMargin::LengthPercentage(length)
                    if length.to_length().is_some_and(|value| value.px() == 0.0)))
            || !style.get_border_left_style().none_or_hidden() || !style.get_border_right_style().none_or_hidden() {
            return false;
        }
    }
    true
}

// Gravity codes shared with ViewTree. Only definite horizontal block images have this
// placement. Ordinary CSS text alignment positions inline content inside its own line.
fn definite_block_alignment(node: Node<'_>, style: &ComputedValues, share_tracks: bool) -> Option<u8> {
    let parent = node.parent_node()?;
    let containing = parent.element_data()?.stylo.computed_styles()?;
    if style.writing_mode.is_vertical() || containing.writing_mode.is_vertical()
        || !matches!(containing.get_box().get_display().inside(),
            DisplayInside::Flow | DisplayInside::FlowRoot | DisplayInside::TableCell)
    {
        return None;
    }
    let GenericSize::LengthPercentage(width) = &style.get_position().width else {
        return None;
    };
    let width = width.0.to_length()?.px();
    if !(width > 0.0 && width <= 65535.0) { return None; }
    let margin = style.get_margin();
    let margin_auto = |m: &style::values::computed::Margin| match m {
        GenericMargin::Auto => Some(true),
        GenericMargin::LengthPercentage(value) => value.to_length().map(|_| false),
        _ => None,
    };
    let left = margin_auto(&margin.margin_left)?;
    let right = margin_auto(&margin.margin_right)?;
    let rtl = containing.get_inherited_box().direction == style::computed_values::direction::T::Rtl;
    let horizontal = match (left, right) {
        (true, true) => 1,
        (true, false) => 3,
        (false, true) => 2,
        (false, false) => match containing.get_inherited_text().text_align {
            TextAlignKeyword::MozCenter => 1,
            TextAlignKeyword::MozLeft => 2,
            TextAlignKeyword::MozRight => 3,
            _ if rtl => 3,
            _ => 2,
        }
    };
    let c = containing.get_box();
    let vertical = if c.get_display().inside() == DisplayInside::TableCell {
        use style::values::generics::box_::{BaselineShiftKeyword, GenericBaselineShift};
        use style::values::specified::box_::AlignmentBaseline;
        match (&c.baseline_shift, c.alignment_baseline) {
            (GenericBaselineShift::Keyword(BaselineShiftKeyword::Bottom), _) => 2,
            (GenericBaselineShift::Length(offset), AlignmentBaseline::Middle)
                if offset.to_length().is_some_and(|length| length.px() == 0.0) => 1,
            _ => 0,
        }
    } else { 0 };
    // A non-100% percentage width currently projects as "unspecified" in Android.
    // Preserve the cascade's definite distinction before deciding a cell is auto-sized.
    let auto_cell = share_tracks && c.get_display().inside() == DisplayInside::TableCell
        && matches!(containing.get_position().width, GenericSize::Auto)
        && parent.attr("rowspan").is_none_or(|value| value.trim() == "1");
    Some(horizontal | (vertical << 2) | (u8::from(auto_cell) << 4))
}

// Android's single-radius drawable can reproduce precisely these four circular length corners.
fn uniform_link_radius(style: &ComputedValues) -> Option<f32> {
    let pos = style.get_position();
    if !matches!(pos.width, GenericSize::Auto) || !matches!(pos.height, GenericSize::Auto)
        || [style.get_border_top_style(), style.get_border_right_style(), style.get_border_bottom_style(),
            style.get_border_left_style()].iter().any(|side| !side.none_or_hidden())
    {
        return None;
    }
    let padding = style.get_padding();
    for side in [&padding.padding_left, &padding.padding_right, &padding.padding_top, &padding.padding_bottom] {
        side.0.to_length()?;
    }
    let margin = style.get_margin();
    for side in [&margin.margin_left, &margin.margin_right, &margin.margin_top, &margin.margin_bottom] {
        if let GenericMargin::LengthPercentage(length) = side {
            length.to_length()?;
        } else if !matches!(side, GenericMargin::Auto) {
            return None;
        }
    }
    let b = style.get_border();
    let corners = [
        &b.border_top_left_radius, &b.border_top_right_radius,
        &b.border_bottom_right_radius, &b.border_bottom_left_radius,
    ];
    let radius = corners[0].0.width.0.to_length()?.px();
    if !radius.is_finite() || !(0.0..=65535.0).contains(&radius) {
        return None;
    }
    for corner in corners {
        if corner.0.width.0.to_length()?.px() != radius || corner.0.height.0.to_length()?.px() != radius {
            return None;
        }
    }
    Some(radius)
}

fn inline_raster(raw: &str) -> bool {
    raw.split_once(',').is_some_and(|(header, data)| {
        matches!(
            header.to_ascii_lowercase().as_str(),
            "data:image/png;base64"
                | "data:image/jpeg;base64"
                | "data:image/gif;base64"
                | "data:image/webp;base64"
                | "data:image/bmp;base64"
                | "data:image/avif;base64"
        ) && !data.is_empty()
            && data
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || b"+/=\r\n".contains(&byte))
    })
}

fn allows_url(raw: &str, schemes: &[&str]) -> bool {
    raw.len() <= 8192
        && !raw.bytes().any(|b| b.is_ascii_control() || b == b' ')
        && raw.split_once(':').is_some_and(|(scheme, _)| {
            schemes
                .iter()
                .any(|allowed| scheme.eq_ignore_ascii_case(allowed))
        })
        && url::Url::parse(raw).is_ok_and(|url| schemes.contains(&url.scheme()))
}

#[derive(PartialEq)]
enum Family {
    Generic(u16),
    Named(Atom),
}

struct SiblingStyle {
    source: *const ComputedValues,
    values: Projection,
}

#[derive(PartialEq)]
struct Projection {
    words: [u32; 17],
    format: u16,
    font: Family,
}

impl Projection {
    fn write(&self, writer: &mut Writer, parent: Option<&Self>) {
        const FORMAT: u32 = 1 << 17;
        const FONT: u32 = 1 << 18;
        let mut mask = (FONT << 1) - 1;
        if let Some(p) = parent {
            mask =
                u32::from(self.format != p.format) * FORMAT | u32::from(self.font != p.font) * FONT;
            for (i, (a, b)) in self.words.iter().zip(&p.words).enumerate() {
                mask |= u32::from(a != b) << i;
            }
        }
        let mut value = mask;
        while value >= 128 {
            writer.bytes.push(value as u8 | 0x80);
            value >>= 7;
        }
        writer.bytes.push(value as u8);
        if mask & FONT != 0 {
            let id = match &self.font {
                Family::Generic(id) => *id,
                Family::Named(atom) => {
                    writer.fonts.push((atom.clone(), writer.bytes.len()));
                    0
                }
            };
            writer.bytes.extend_from_slice(&id.to_be_bytes());
        }
        if mask & FORMAT != 0 {
            writer.bytes.extend_from_slice(&self.format.to_be_bytes());
        }
        let mut changed = mask & (FORMAT - 1);
        while changed != 0 {
            let index = changed.trailing_zeros() as usize;
            writer
                .bytes
                .extend_from_slice(&self.words[index].to_be_bytes());
            changed &= changed - 1;
        }
    }
}

fn project(style: &ComputedValues) -> Projection {
    let font = style.get_font();
    let text = style.get_inherited_text();
    let font_size = font.font_size.used_size.0.px();
    let current_color = text.color;
    let bg = style
        .get_background()
        .background_color
        .resolve_to_absolute(&current_color);
    let decoration = style.get_text().text_decoration_line;
    let padding = style.get_padding();
    let margin = style.get_margin();
    let border = style.get_border();
    let position = style.get_position();
    let border_top = border.border_top_width.0.to_f32_px();
    let (border_width, border_color) = if border_top > 0.0
        && !style.get_border_top_style().none_or_hidden()
        && !style.get_border_right_style().none_or_hidden()
        && !style.get_border_bottom_style().none_or_hidden()
        && !style.get_border_left_style().none_or_hidden()
        && [
            &border.border_right_width,
            &border.border_bottom_width,
            &border.border_left_width,
        ]
        .iter()
        .all(|side| side.0.to_f32_px() == border_top)
    {
        let color = argb(border.border_top_color.resolve_to_absolute(&current_color));
        if [
            &border.border_right_color,
            &border.border_bottom_color,
            &border.border_left_color,
        ]
        .iter()
        .all(|side| argb(side.resolve_to_absolute(&current_color)) == color)
        {
            (border_top, color)
        } else {
            (0.0, 0)
        }
    } else {
        (0.0, 0)
    };
    let size = |size: &style::values::computed::Size, fill: bool| match size {
        GenericSize::LengthPercentage(value) => {
            let length = &value.0;
            length.to_length().map(|n| n.px()).or_else(|| {
                (fill && matches!(length.unpack(), style::values::computed::length_percentage::Unpacked::Percentage(p) if p.0 == 1.0))
                    .then_some(-1.0)
            })
        }
        _ => None,
    };
    let margin_px = |side: &style::values::computed::Margin| match side {
        GenericMargin::LengthPercentage(length) => length.to_length().map_or(0.0, |n| n.px()),
        _ => 0.0,
    };
    let pad_px = |side: &style::values::computed::NonNegativeLengthPercentage| {
        side.0.to_length().map_or(0.0, |n| n.px())
    };
    use style::values::computed::font::LineHeight;
    let line_height = match font.line_height {
        LineHeight::Normal => None,
        LineHeight::Number(n) => Some(n.0 * font_size),
        LineHeight::Length(n) => Some(n.0.px()),
    };

    let family = match font.font_family.families.iter().next() {
        Some(SingleFontFamily::FamilyName(name)) => Family::Named(name.name.clone()),
        Some(SingleFontFamily::Generic(GenericFontFamily::Serif)) => Family::Generic(1),
        Some(SingleFontFamily::Generic(GenericFontFamily::Monospace)) => Family::Generic(2),
        Some(SingleFontFamily::Generic(GenericFontFamily::Cursive)) => Family::Generic(3),
        Some(SingleFontFamily::Generic(GenericFontFamily::Fantasy)) => Family::Generic(4),
        _ => Family::Generic(0),
    };
    let flags = u8::from(font.font_style != FontStyle::NORMAL)
        | (u8::from(decoration.contains(TextDecorationLine::UNDERLINE)) << 1)
        | (u8::from(decoration.contains(TextDecorationLine::LINE_THROUGH)) << 2)
        | (u8::from(
            style.get_inherited_box().direction == style::computed_values::direction::T::Rtl,
        ) << 3);
    let align = match text.text_align {
        TextAlignKeyword::Center | TextAlignKeyword::MozCenter => 1,
        TextAlignKeyword::Left | TextAlignKeyword::MozLeft => 2,
        TextAlignKeyword::Right | TextAlignKeyword::MozRight => 3,
        TextAlignKeyword::Justify => 4,
        TextAlignKeyword::End => 5,
        _ => 0,
    };
    let space = match text.white_space_collapse {
        WhiteSpaceCollapse::Preserve | WhiteSpaceCollapse::BreakSpaces => 1,
        WhiteSpaceCollapse::PreserveBreaks => 2,
        WhiteSpaceCollapse::PreserveSpaces => 3,
        _ => 0,
    };
    let values = [
        font_size,
        font.font_weight.value(),
        line_height.unwrap_or(f32::NAN),
        margin_px(&margin.margin_left),
        margin_px(&margin.margin_top),
        margin_px(&margin.margin_right),
        margin_px(&margin.margin_bottom),
        pad_px(&padding.padding_left),
        pad_px(&padding.padding_top),
        pad_px(&padding.padding_right),
        pad_px(&padding.padding_bottom),
        size(&position.width, true).unwrap_or(f32::NAN),
        size(&position.height, false).unwrap_or(f32::NAN),
        border_width,
    ];
    let mut words = [0; 17];
    words[..3].copy_from_slice(&[
        argb(current_color) as u32,
        argb(bg) as u32,
        border_color as u32,
    ]);
    for (out, value) in words[3..].iter_mut().zip(values) {
        *out = if value.is_finite() { value } else { f32::NAN }.to_bits();
    }
    Projection {
        words,
        format: u16::from(flags) | (align << 4) | (space << 7),
        font: family,
    }
}

pub(crate) fn argb(color: AbsoluteColor) -> i32 {
    let srgb = color.into_srgb_legacy();
    let [r, g, b, a] = srgb
        .raw_components()
        .map(|n| (n.clamp(0.0, 1.0) * 255.0).round() as u32);
    ((a << 24) | (r << 16) | (g << 8) | b) as i32
}
