//! Native LISTBOX supplies scrolling, accessible names and selection. Visible
//! items are drawn according to the shared inbox presentation.
mod date;
pub(super) use date::{detail as detail_date, Dates};
mod draw;
pub(super) use draw::paint_icon_path;

use super::{api::*, locale::Catalogs, surface::Surfaces};
use crate::store::{InboxAppearance, InboxPresentation, MessageRow};
use smallthingz_native_ui::mail::inbox_row as sdk;
use std::ptr;

pub(super) const STYLE: u32 = 0x10 | 0x40; // LBS_OWNERDRAWFIXED | LBS_HASSTRINGS
const WM_SETREDRAW: u32 = 0x000b;
#[repr(C)]
struct DrawItem {
    kind: u32,
    control: u32,
    index: u32,
    action: u32,
    state: u32,
    window: Hwnd,
    dc: isize,
    rect: Rect,
    data: usize,
}
#[repr(C)]
struct MeasureItem {
    kind: u32,
    control: u32,
    index: u32,
    width: u32,
    height: u32,
    data: usize,
}
// Keep mutable calendar labels separate from the immutable headline and summary strings.
#[derive(Default)]
pub(super) struct Rows {
    text: Vec<u16>,
    dates: Vec<u16>,
    rows: Vec<Row>,
    painter: draw::Painter,
    labels: StateLabels,
    no_subject_label: &'static str,
    to_label: &'static str,
    unknown_recipient: &'static str,
    unknown_sender: &'static str,
    encrypted_preview: &'static str,
    pub(super) appearance: InboxAppearance,
}
struct StateLabels([&'static str; 3]);
impl Default for StateLabels {
    fn default() -> Self {
        Self(["Read", "Unread", "Starred"])
    }
}
#[derive(Clone, Copy)]
struct Row {
    headline_end: u32,
    lead_end: u32,
    summary_end: u32,
    date_end: u32,
    plan: u32,
    lines: i32,
}
#[derive(Default)]
pub(super) struct PaintRow<'a> {
    pub(super) headline: &'a [u16],
    pub(super) summary: &'a [u16],
    pub(super) lead_units: usize,
    pub(super) date: &'a [u16],
    pub(super) plan: u32,
    pub(super) lines: i32,
}
fn append_inline(out: &mut Vec<u16>, s: &str) {
    let start = out.len();
    let mut space = false;
    for c in s.trim().chars() {
        if c.is_control() || matches!(c, '\u{2028}' | '\u{2029}') {
            space = out.len() != start;
        } else {
            if space && !c.is_whitespace() {
                out.push(32);
            }
            space = false;
            out.extend_from_slice(c.encode_utf16(&mut [0; 2]));
        }
    }
}
fn mark(text: &[u16]) -> Result<u32, String> {
    u32::try_from(text.len()).map_err(|_| "Too much text in this page of mail.".into())
}
fn join(out: &mut Vec<u16>, field: &[u16]) {
    if !field.is_empty() {
        if !out.is_empty() {
            out.extend([44, 32]);
        }
        out.extend_from_slice(field);
    }
}
fn accessible(
    out: &mut Vec<u16>,
    fields: [&[u16]; 4],
    read: Option<bool>,
    star: Option<bool>,
    labels: &StateLabels,
) {
    out.clear();
    for field in fields { join(out, field); }
    for state in [
        read.map(|v| if v { labels.0[0] } else { labels.0[1] }),
        star.filter(|v| *v).map(|_| labels.0[2]),
    ]
    .into_iter()
    .flatten()
    {
        if !out.is_empty() {
            out.extend([44, 32]);
        }
        out.extend(state.encode_utf16());
    }
    out.push(0);
}
pub(super) unsafe fn measure_item(lp: isize, id: u16) -> bool {
    let Some(item) = (unsafe { (lp as *mut MeasureItem).as_mut() }) else {
        return false;
    };
    if item.kind != 2 || item.control != u32::from(id) {
        return false;
    }
    // Before the HWND exists; superseded by its actual measured font metrics.
    item.height = 48;
    true
}
impl Rows {
    pub(super) fn set_labels(&mut self, labels: &Catalogs) {
        use smallthingz_native_ui::mail::pane_labels::PaneLabel::{Read, Unread, Starred};
        self.labels = StateLabels([labels.pane(Read), labels.pane(Unread), labels.pane(Starred)]);
        self.no_subject_label = labels.no_subject;
        self.to_label = labels.message_to;
        self.unknown_recipient = labels.unknown_recipient;
        self.unknown_sender = labels.unknown_sender;
        self.encrypted_preview = labels.encrypted_preview;
    }
    fn presentation<'a>(&self, row: &'a MessageRow) -> InboxPresentation<'a> {
        row.inbox_presentation_with(self.no_subject_label, self.to_label, self.unknown_recipient,
            self.unknown_sender, self.encrypted_preview, false, self.appearance)
    }
    pub(super) fn font_changed(&mut self, list: Hwnd) {
        self.painter
            .refresh(list, unsafe { GetDpiForWindow(list) }.max(96));
    }
    pub(super) unsafe fn populate(
        &mut self,
        list: Hwnd,
        messages: &[MessageRow],
        selected: Option<i64>,
    ) -> Result<(), String> {
        super::feed::unbind(list);
        let visible = unsafe { GetWindowLongPtrW(list, -16) } as u32 & WS_VISIBLE != 0;
        if visible {
            unsafe {
                SendMessageW(list, WM_SETREDRAW, 0, 0);
            }
        }
        unsafe {
            SendMessageW(list, LB_RESETCONTENT, 0, 0);
        }
        self.text.clear();
        self.dates.clear();
        self.rows.clear();
        self.rows.reserve(messages.len());
        if !messages.is_empty() {
            unsafe {
                SendMessageW(list, 0x1a8, messages.len(), 0);
            }
        } // LB_INITSTORAGE
        let mut dates = date::Dates::now();
        let mut max_lines = 1;
        let result = (|| {
            let mut name = Vec::new();
            for (i, m) in messages.iter().enumerate() {
                let meta = &m.2;
                let presentation = self.presentation(m);
                // Keep original subject whitespace wherever the stock plan places it.
                // Correspondents use the same single-line paint/AX normalization in either role.
                let correspondent_first = presentation.plan & sdk::SENDER_TITLE != 0;
                if correspondent_first { append_inline(&mut self.text, presentation.headline()); }
                else { self.text.extend(presentation.headline().encode_utf16()); }
                let headline_end = mark(&self.text)?;
                if correspondent_first { self.text.extend(presentation.summary_lead().encode_utf16()); }
                else { append_inline(&mut self.text, presentation.summary_lead()); }
                let lead_end = mark(&self.text)?;
                self.text.extend(presentation.separator.encode_utf16());
                append_inline(&mut self.text, presentation.excerpt);
                let summary_end = mark(&self.text)?;
                if summary_end > headline_end { max_lines = max_lines.max(presentation.lines); }
                if let Some(ms) = meta.timestamp_ms {
                    dates.append(ms, self.appearance.date_format, &mut self.dates);
                }
                let date_end = mark(&self.dates)?;
                self.rows.push(Row {
                    headline_end,
                    lead_end,
                    summary_end,
                    date_end,
                    plan: presentation.plan,
                    lines: presentation.lines,
                });
                self.name(&mut name, i, m, &presentation, self.date_text(i));
                if unsafe { SendMessageW(list, LB_ADDSTRING, 0, name.as_ptr() as isize) }
                    != i as isize
                {
                    return Err("Unable to display all messages.".into());
                }
                if selected == Some(m.0) {
                    unsafe {
                        SendMessageW(list, LB_SETCURSEL, i, 0);
                    }
                }
            }
            if !messages.is_empty() { super::feed::bind(list)?; }
            Ok(())
        })();
        if result.is_err() {
            max_lines = 1;
            self.text.clear();
            self.dates.clear();
            self.rows.clear();
            unsafe {
                SendMessageW(list, LB_RESETCONTENT, 0, 0);
            }
        }
        self.painter.set_summary_lines(list, max_lines);
        if visible {
            unsafe {
                SendMessageW(list, WM_SETREDRAW, 1, 0);
            }
        }
        unsafe {
            InvalidateRect(list, ptr::null(), 1);
        }
        result
    }
    fn date_text(&self, index: usize) -> &[u16] {
        let start = index.checked_sub(1).map_or(0, |n| self.rows[n].date_end as usize);
        &self.dates[start..self.rows[index].date_end as usize]
    }

    fn name(&self, out: &mut Vec<u16>, index: usize, message: &MessageRow,
        presentation: &InboxPresentation<'_>, date: &[u16]) {
        let paint = self.paint_row(index);
        let (lead, excerpt) = presentation.spoken_summary();
        let excerpt_start = paint.lead_units + presentation.separator.encode_utf16().count();
        accessible(out, [
            paint.headline,
            if lead.is_empty() { &[] } else { &paint.summary[..paint.lead_units] },
            if excerpt.is_empty() { &[] } else { &paint.summary[excerpt_start..] },
            date,
        ], message.2.read, message.2.starred, &self.labels);
    }

    pub(super) unsafe fn refresh_dates(&mut self, list: Hwnd, messages: &[MessageRow], dates: &mut Dates) -> Result<(), String> {
        if self.rows.len() != messages.len() { return Ok(()); }
        let mut replacements = Vec::new();
        // Stage only changed labels. Unchanged rows reuse the same free tail,
        // and a partial native update still commits only its successful prefix.
        let mut staged = Vec::new();
        for (index, message) in messages.iter().enumerate() {
            let Some(ms) = message.2.timestamp_ms else { continue };
            let start = staged.len();
            dates.append(ms, self.appearance.date_format, &mut staged);
            if self.date_text(index) == &staged[start..] {
                staged.truncate(start);
            } else {
                replacements.push((index, start..staged.len()));
            }
        }
        if replacements.is_empty() { return Ok(()); }
        let capacity = replacements.iter().try_fold(self.dates.len(), |n, (i, d)|
            n.checked_add(d.len().saturating_sub(self.date_text(*i).len())));
        let capacity = capacity.filter(|&n| u32::try_from(n).is_ok())
            .ok_or_else(|| "Unable to display all message dates.".to_owned())?;
        let selected = SendMessageW(list, LB_GETCURSEL, 0, 0);
        let top = SendMessageW(list, LB_GETTOPINDEX, 0, 0);
        let visible = GetWindowLongPtrW(list, -16) as u32 & WS_VISIBLE != 0;
        if visible { SendMessageW(list, WM_SETREDRAW, 0, 0); }
        let mut name = Vec::new();
        let mut updated = 0;
        for (index, range) in &replacements {
            let msg = &messages[*index];
            self.name(&mut name, *index, msg, &self.presentation(msg), &staged[range.clone()]);
            // LISTBOX has no replace-string operation. Insert first so an allocation
            // failure leaves the original accessible text and painting intact.
            let inserted = SendMessageW(list, 0x0181, *index, name.as_ptr() as isize); // LB_INSERTSTRING
            if inserted < 0 { break; }
            if inserted as usize != *index || SendMessageW(list, 0x0182, *index + 1, 0) < 0 {
                SendMessageW(list, 0x0182, inserted as usize, 0); // LB_DELETESTRING
                break;
            }
            updated += 1;
        }
        let complete = updated == replacements.len();
        if updated != 0 {
            let mut packed = Vec::with_capacity(capacity);
            let mut start = 0;
            let mut changed = replacements.into_iter().take(updated).peekable();
            for (index, row) in self.rows.iter_mut().enumerate() {
                let end = row.date_end as usize;
                if let Some((_, range)) = changed.next_if(|(i, _)| *i == index) {
                    packed.extend_from_slice(&staged[range]);
                } else {
                    packed.extend_from_slice(&self.dates[start..end]);
                }
                row.date_end = packed.len() as u32;
                start = end;
            }
            self.dates = packed;
        }
        SendMessageW(list, LB_SETCURSEL, selected as usize, 0);
        if top >= 0 { SendMessageW(list, LB_SETTOPINDEX, top as usize, 0); }
        if visible { SendMessageW(list, WM_SETREDRAW, 1, 0); InvalidateRect(list, ptr::null(), 1); }
        if complete { Ok(()) } else { Err("Unable to update all message dates.".into()) }
    }

    pub(super) fn paint_row(&self, index: usize) -> PaintRow<'_> {
        let Some(row) = self.rows.get(index) else { return PaintRow::default() };
        let start = index.checked_sub(1).map_or(0, |prev| self.rows[prev].summary_end as usize);
        PaintRow {
            headline: &self.text[start..row.headline_end as usize],
            summary: &self.text[row.headline_end as usize..row.summary_end as usize],
            lead_units: (row.lead_end - row.headline_end) as usize,
            date: self.date_text(index),
            plan: row.plan,
            lines: row.lines,
        }
    }

    pub(super) unsafe fn draw_item(
        &self,
        lp: isize,
        id: u16,
        rtl: bool,
        surfaces: &Surfaces,
    ) -> bool {
        let Some(item) = (unsafe { (lp as *const DrawItem).as_ref() }) else {
            return false;
        };
        if item.kind != 2 || item.control != u32::from(id) {
            return false;
        }
        self.painter.paint(
            item.dc, item.rect, item.state, rtl, self.paint_row(item.index as usize), surfaces,
        );
        true
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    fn text(s: &str) -> Vec<u16> {
        s.encode_utf16().collect()
    }
    #[test]
    fn accessible_names_contain_only_available_fields() {
        let mut out = Vec::new();
        accessible(
            &mut out,
            [&text("Launch"), &[], &[], &[]],
            None,
            None,
            &StateLabels::default(),
        );
        assert_eq!(out, text("Launch\0"));
        accessible(
            &mut out,
            [&text("Launch"), &text("Renée"), &text("Ready"), &text("4/2/2026")],
            Some(false),
            Some(true),
            &StateLabels::default(),
        );
        assert_eq!(out, text("Launch, Renée, Ready, 4/2/2026, Unread, Starred\0"));
        accessible(
            &mut out,
            [&[], &text("team@example.test"), &[], &[]],
            Some(true),
            Some(false),
            &StateLabels::default(),
        );
        assert_eq!(out, text("team@example.test, Read\0"));
        let labels = StateLabels(["Lu", "Non lu", "Suivi"]);
        accessible(
            &mut out,
            [&text("Rapport"), &[], &[], &[]],
            Some(false),
            Some(true),
            &labels,
        );
        assert_eq!(out, text("Rapport, Non lu, Suivi\0"));
    }
    #[test]
    fn translated_paint_caption_keeps_absence_distinct_from_a_literal_subject() {
        let labels = Catalogs::resolve(&["fr"]);
        let mut rows = Rows::default();
        rows.set_labels(&labels);
        let literal = text("(No subject)");
        let fallback = text(labels.no_subject);
        for (raw, painted, missing) in [
            (&[][..], fallback.as_slice(), true),
            (literal.as_slice(), literal.as_slice(), false),
        ] {
            let row = MessageRow(1, String::from_utf16(raw).unwrap(), Default::default());
            let projection = rows.presentation(&row);
            assert_eq!(text(projection.headline()), painted);
            let plan = projection.plan;
            assert_eq!(plan & sdk::NO_SUBJECT != 0, missing);
            assert_eq!(plan & (sdk::BOLD | sdk::FILLED_STAR), 0);
        }
    }
    #[test]
    fn unknown_read_is_neutral_and_only_real_star_is_filled() {
        let plan = |read, starred| {
            let row = MessageRow(1, "A".into(), crate::store::RowMeta { read, starred, ..Default::default() });
            row.inbox_presentation("", "", "", false).plan
        };
        assert_eq!(plan(None, None) & (sdk::BOLD | sdk::FILLED_STAR), 0);
        assert_eq!(
            plan(Some(false), Some(true)) & (sdk::BOLD | sdk::FILLED_STAR),
            sdk::BOLD | sdk::FILLED_STAR
        );
    }
    #[test]
    fn mailbox_text_stays_single_line() {
        let mut out = Vec::new();
        append_inline(&mut out, " \r\nHello\0\n🌎\u{2028}team  ");
        assert_eq!(out, text("Hello 🌎 team"));
    }
}
