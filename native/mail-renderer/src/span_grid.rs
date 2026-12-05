//! Unwrapped auto-width tables with single-column cells. The host supplies
//! actual cell intrinsic sizes. A spanning cell which would have to enlarge its
//! rows, or a table which needs to wrap, stays with the extended renderer.
pub(crate) const MAX_ROWS: usize = 64;
pub(crate) const MAX_COLUMNS: usize = 32;
pub(crate) const MAX_CELLS: usize = 256;

pub(crate) struct Grid {
    pub rows: u8,
    pub columns: u8,
    pub places: Vec<u8>,
}

impl Grid {
    pub fn place(row_ends: &[usize], group_ends: &[usize], spans: &[usize]) -> Option<Self> {
        if row_ends.is_empty()
            || row_ends.len() > MAX_ROWS
            || spans.len() > MAX_CELLS
            || row_ends.last() != Some(&spans.len())
            || group_ends.last() != Some(&row_ends.len())
        {
            return None;
        }
        let mut occupied_until = [0usize; MAX_COLUMNS];
        let mut columns = 0;
        let mut places = Vec::with_capacity(3 * spans.len());
        let mut first_row = 0;
        let mut first_cell = 0;
        let mut spanning = false;
        for &end in group_ends {
            if end <= first_row || end > row_ends.len() {
                return None;
            }
            for row in first_row..end {
                let last = row_ends[row];
                if last <= first_cell {
                    return None;
                }
                let mut col = 0;
                for &requested in spans.get(first_cell..last)? {
                    while *occupied_until.get(col)? > row {
                        col += 1;
                    }
                    let rows = if requested == 0 { end - row } else { requested };
                    // Spans that create implied rows need the full row-height algorithm.
                    if rows > end - row {
                        return None;
                    }
                    spanning |= rows > 1;
                    occupied_until[col] = row + rows;
                    places.extend_from_slice(&[row as u8, col as u8, rows as u8]);
                    col += 1;
                }
                first_cell = last;
                columns = columns.max(col);
            }
            first_row = end;
        }
        spanning.then_some(Self {
            rows: row_ends.len() as u8,
            columns: columns as u8,
            places,
        })
    }
}

/// Compute an intrinsic V3 table layout in the host's measurement units.
/// `places` contains (row, column, row span) byte triples and `sizes` contains
/// (width, height) pairs in source order. Returns the table width and height
/// followed by each cell's (x, y, width, height). A result of `None` needs
/// the rich table path, including wrapped or height-constrained content.
pub fn layout(
    rows: usize,
    columns: usize,
    places: &[u8],
    sizes: &[f32],
    gaps: [f32; 2],
    available: f32,
    rtl: bool,
) -> Option<Vec<f32>> {
    let cells = places.len() / 3;
    if !(1..=MAX_ROWS).contains(&rows)
        || !(1..=MAX_COLUMNS).contains(&columns)
        || !(1..=MAX_CELLS).contains(&cells)
        || places.len() != 3 * cells
        || sizes.len() != 2 * cells
        || !gaps
            .iter()
            .chain(sizes)
            .chain([&available])
            .all(|v| v.is_finite() && (0.0..=65535.0).contains(v))
    {
        return None;
    }
    let mut widths = [0f32; MAX_COLUMNS];
    let mut heights = [0f32; MAX_ROWS];
    let mut occupied_until = [0usize; MAX_COLUMNS];
    let mut last_origin = None;
    for (place, size) in places.chunks_exact(3).zip(sizes.chunks_exact(2)) {
        let row = place[0] as usize;
        let col = place[1] as usize;
        let span = place[2] as usize;
        if col >= columns
            || row >= rows
            || span == 0
            || row + span > rows
            || occupied_until[col] > row
            || last_origin.is_some_and(|previous| previous >= (row, col))
        {
            return None;
        }
        occupied_until[col] = row + span;
        last_origin = Some((row, col));
        widths[col] = widths[col].max(size[0]);
        if span == 1 {
            heights[row] = heights[row].max(size[1]);
        }
    }
    if heights[..rows].contains(&0.) {
        return None;
    }
    let mut xs = [gaps[0]; MAX_COLUMNS + 1];
    let mut ys = [gaps[1]; MAX_ROWS + 1];
    for col in 0..columns {
        xs[col + 1] = xs[col] + widths[col] + gaps[0];
    }
    for row in 0..rows {
        ys[row + 1] = ys[row] + heights[row] + gaps[1];
    }
    let width = xs[columns];
    if width > available {
        return None;
    }
    let mut boxes = Vec::with_capacity(2 + cells * 4);
    boxes.extend_from_slice(&[width, ys[rows]]);
    for (place, size) in places.chunks_exact(3).zip(sizes.chunks_exact(2)) {
        let [row, col, span] = [place[0] as usize, place[1] as usize, place[2] as usize];
        let height = ys[row + span] - ys[row] - gaps[1];
        if size[1] > height {
            return None;
        }
        let w = widths[col];
        let x = if rtl { width - xs[col] - w } else { xs[col] };
        boxes.extend_from_slice(&[x, ys[row], w, height]);
    }
    Some(boxes)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vertically_spanning_rows_share_one_intrinsic_column() {
        let grid = Grid::place(&[2, 3], &[2], &[2, 1, 1]).unwrap();
        assert_eq!(grid.places, [0, 0, 2, 0, 1, 1, 1, 1, 1]);
        let sizes = [60., 24., 75., 24., 45., 24.];
        for (rtl, left, right) in [(false, 2., 64.), (true, 79., 2.)] {
            let boxes = layout(2, 2, &grid.places, &sizes, [2., 2.], 360., rtl).unwrap();
            assert_eq!(
                boxes,
                [
                    141., 54., left, 2., 60., 50., right, 2., 75., 24., right, 28., 75., 24.
                ]
            );
        }
        assert!(layout(2, 2, &grid.places, &sizes, [2., 2.], 140., false).is_none());
        assert!(
            layout(
                2,
                2,
                &grid.places,
                &[60., 51., 75., 24., 45., 24.],
                [2., 2.],
                360.,
                false
            )
            .is_none()
        );
    }
    #[test]
    fn zero_stops_at_group_and_other_spans_cannot_create_implied_rows() {
        let g = Grid::place(&[2, 3, 5], &[2, 3], &[0, 1, 1, 1, 1]).unwrap();
        assert_eq!(g.places, [0, 0, 2, 0, 1, 1, 1, 1, 1, 2, 0, 1, 2, 1, 1]);
        assert!(Grid::place(&[2, 3], &[1, 2], &[2, 1, 1]).is_none());
        assert!(
            layout(
                2,
                2,
                &[0, 0, 2, 0, 1, 1, 1, 0, 1],
                &[5.; 6],
                [0.; 2],
                20.,
                false
            )
            .is_none()
        );
    }
}
