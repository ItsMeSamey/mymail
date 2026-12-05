use crate::node::Node;
use crate::span_grid::{Grid, MAX_CELLS, MAX_ROWS};
use style::properties::ComputedValues;
use style::values::generics::box_::GenericBaselineShift;
use style::values::generics::length::{GenericMargin, GenericSize};
use style::values::specified::box_::Visibility;
use style::values::specified::box_::{AlignmentBaseline, DisplayInside, DisplayOutside};
use style::values::specified::table::{BorderCollapse, TableLayout};

pub(crate) struct Plan {
    pub node: u16,
    grid: Grid,
    spacing: [f32; 2],
}

impl Plan {
    pub fn write(&self, bytes: &mut Vec<u8>) {
        bytes.extend_from_slice(&[self.grid.rows, self.grid.columns]);
        bytes.extend_from_slice(&((self.grid.places.len() / 3) as u16).to_be_bytes());
        for gap in self.spacing {
            bytes.extend_from_slice(&gap.to_be_bytes());
        }
        bytes.extend_from_slice(&self.grid.places);
    }

    pub fn for_body(body: Node<'_>, in_flow: bool) -> Option<Self> {
        if !in_flow || body.owner_doc().subtree().any(needs_rich_attributes) {
            return None;
        }
        let root = body.parent_node()?;
        let root_style = root.element_data()?.stylo.computed_styles()?;
        let root_display = root_style.get_box().get_display().inside();
        if root.attr("hidden").is_some()
            || !matches!(root_display, DisplayInside::Flow | DisplayInside::FlowRoot)
            || !box_supported(&root_style, root_display, 0., 0.)
        {
            return None;
        }
        let body_style = body.element_data()?.stylo.computed_styles()?;
        let display = body_style.get_box().get_display();
        if body.attr("hidden").is_some()
            || body.attr("background").is_some()
            || !box_supported(&body_style, DisplayInside::Flow, 64., 64.)
            || body_style.get_inherited_text().white_space_collapse
                != style::values::specified::text::WhiteSpaceCollapse::Collapse
            || display.outside() != DisplayOutside::Block
        {
            return None;
        }
        // Start with an ordinary standalone itinerary or offer table. Other
        // message shapes keep their complete rich document and consent state.
        let mut elements = contents(body);
        let table = elements.next()?;
        if elements.next().is_some() || tag(table) != Some("table") {
            return None;
        }
        if table.attr("hidden").is_some()
            || table
                .attr("cellpadding")
                .is_some_and(|v| v.parse::<u8>().is_err())
            || [
                "align",
                "background",
                "border",
                "frame",
                "rules",
                "width",
                "height",
            ]
            .iter()
            .any(|a| table.attr(a).is_some())
        {
            return None;
        }
        let style = table.element_data()?.stylo.computed_styles()?;
        if !box_supported(&style, DisplayInside::Table, 0., 0.)
            || style.get_table().table_layout != TableLayout::Auto
            || style.get_inherited_table().border_collapse != BorderCollapse::Separate
        {
            return None;
        }
        let spacing = &style.get_inherited_table().border_spacing.0;
        let gaps = [spacing.width.0.px(), spacing.height.0.px()];
        if gaps
            .iter()
            .any(|g| !g.is_finite() || !(0.0..=32.0).contains(g))
        {
            return None;
        }
        let mut row_ends = Vec::new();
        let mut group_ends = Vec::new();
        let mut spans = Vec::new();
        for group in contents(table) {
            // Headers and footers can be reordered or repeated in a print layout.
            if tag(group) != Some("tbody") || !structural_box(group, DisplayInside::TableRowGroup) {
                return None;
            }
            for row in contents(group) {
                if row_ends.len() == MAX_ROWS
                    || tag(row) != Some("tr")
                    || !structural_box(row, DisplayInside::TableRow)
                {
                    return None;
                }
                for cell in contents(row) {
                    if spans.len() == MAX_CELLS
                        || cell.attr("hidden").is_some()
                        || tag(cell) != Some("td")
                        || cell.attr("colspan").is_some_and(|s| s != "1")
                        || ["width", "height", "background", "nowrap"]
                            .iter()
                            .any(|a| cell.attr(a).is_some())
                    {
                        return None;
                    }
                    let style = cell.element_data()?.stylo.computed_styles()?;
                    if !box_supported(&style, DisplayInside::TableCell, 0., 64.)
                        || !middle(&style)
                        || style.get_inherited_text().white_space_collapse
                            != style::values::specified::text::WhiteSpaceCollapse::Collapse
                    {
                        return None;
                    }
                    let mut text = cell.dom_children();
                    if !text.any(|c| c.text().is_some_and(|s| !s.trim().is_empty()))
                        || cell.dom_children().any(|c| c.text().is_none())
                    {
                        return None;
                    }
                    spans.push(cell.attr("rowspan").map(crate::html::row_span).unwrap_or(1));
                }
                row_ends.push(spans.len());
            }
            group_ends.push(row_ends.len());
        }
        if !crate::span_css::supported(body) {
            return None;
        }
        Some(Self {
            node: table.id,
            grid: Grid::place(&row_ends, &group_ends, &spans)?,
            spacing: gaps,
        })
    }
}

fn needs_rich_attributes(node: Node<'_>) -> bool {
    node.attrs().is_some_and(|attrs| {
        attrs.iter().any(|a| {
            let name: &str = a.name.as_ref();
            name.starts_with("aria-")
                || matches!(
                    name,
                    "role"
                        | "headers"
                        | "scope"
                        | "axis"
                        | "abbr"
                        | "summary"
                        | "tabindex"
                        | "title"
                )
                || (name == "dir"
                    && !a.value.eq_ignore_ascii_case("ltr")
                    && !a.value.eq_ignore_ascii_case("rtl"))
                || (name == "lang" && a.value.len() > 80)
        })
    })
}

fn tag<'a>(node: Node<'a>) -> Option<&'a str> {
    Some(node.element_data()?.name.as_ref())
}

// Only HTML inter-element whitespace is ignorable in a table.
fn contents(node: Node<'_>) -> impl Iterator<Item = Node<'_>> {
    node.dom_children().filter(|n| {
        n.text().is_none_or(|s| {
            !s.bytes()
                .all(|b| matches!(b, b' ' | b'\n' | b'\t' | b'\r' | 0x0c))
        })
    })
}

fn structural_box(node: Node<'_>, display: DisplayInside) -> bool {
    let Some(s) = node
        .element_data()
        .and_then(|el| el.stylo.computed_styles())
    else {
        return false;
    };
    let bg = s
        .get_background()
        .background_color
        .resolve_to_absolute(&s.get_inherited_text().color);
    ["hidden", "width", "height", "background"]
        .iter()
        .all(|a| node.attr(a).is_none())
        && crate::view::argb(bg) as u32 >> 24 == 0
        && box_supported(&s, display, 0., 0.)
}

fn middle(style: &ComputedValues) -> bool {
    let b = style.get_box();
    match (&b.baseline_shift, b.alignment_baseline) {
        (GenericBaselineShift::Length(offset), AlignmentBaseline::Middle) => {
            offset.to_length().is_some_and(|v| v.px() == 0.)
        }
        _ => false,
    }
}

fn box_supported(
    style: &ComputedValues,
    display: DisplayInside,
    max_margin: f32,
    max_padding: f32,
) -> bool {
    let pos = style.get_position();
    let padding = style.get_padding();
    let margin = style.get_margin();
    let borders = [
        style.get_border_top_style(),
        style.get_border_bottom_style(),
        style.get_border_left_style(),
        style.get_border_right_style(),
    ];
    let margins = [
        &margin.margin_top,
        &margin.margin_bottom,
        &margin.margin_left,
        &margin.margin_right,
    ];
    let paddings = [
        &padding.padding_top,
        &padding.padding_bottom,
        &padding.padding_left,
        &padding.padding_right,
    ];
    !style.writing_mode.is_vertical()
        && style.get_inherited_box().visibility == Visibility::Visible
        && style.get_box().get_display().inside() == display
        && matches!(pos.width, GenericSize::Auto)
        && matches!(pos.height, GenericSize::Auto)
        && borders.iter().all(|b| b.none_or_hidden())
        && margins.iter().all(|m| {
            matches!(m, GenericMargin::LengthPercentage(v)
                if v.to_length().is_some_and(|l| (0.0..=max_margin).contains(&l.px())))
        })
        && paddings.iter().all(|p| {
            p.0.to_length()
                .is_some_and(|v| (0.0..=max_padding).contains(&v.px()))
        })
}
