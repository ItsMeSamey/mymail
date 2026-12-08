//! Native LISTBOX supplies scrolling, accessible names and selection. Visible
//! items are drawn according to the shared inbox presentation.
mod date;
mod draw;

use super::{api::*, locale::Catalogs, surface::Surfaces, theme::Theme};
use crate::store::MessageRow;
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
// All page text shares one allocation; a row starts where the previous one ends.
#[derive(Default)]
pub(super) struct Rows {
    text: Vec<u16>,
    rows: Vec<Row>,
    painter: draw::Painter,
    labels: StateLabels,
    no_subject: Vec<u16>,
}
struct StateLabels([&'static str; 3]);
impl Default for StateLabels {
    fn default() -> Self {
        Self(["Read", "Unread", "Starred"])
    }
}
#[derive(Clone, Copy)]
struct Row {
    subject_end: u32,
    sender_end: u32,
    date_end: u32,
    flags: u32,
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
fn flags(title: &[u16], read: Option<bool>, star: Option<bool>) -> u32 {
    // Unknown has neutral visual weight, never a narrated assertion.
    let mut bits = if read == Some(false) { 0 } else { sdk::READ };
    if !title.is_empty() {
        bits |= sdk::HAS_SUBJECT;
    }
    if star == Some(true) {
        bits |= sdk::STARRED;
    }
    bits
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
    title: &[u16],
    sender: &[u16],
    date: &[u16],
    read: Option<bool>,
    star: Option<bool>,
    labels: &StateLabels,
) {
    out.clear();
    join(out, title);
    join(out, sender);
    join(out, date);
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
        self.no_subject.clear();
        self.no_subject.extend(labels.no_subject.encode_utf16());
    }
    fn display_subject<'a>(&'a self, title: &'a [u16]) -> &'a [u16] {
        if title.is_empty() { &self.no_subject } else { title }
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
        self.rows.clear();
        self.rows.reserve(messages.len());
        if !messages.is_empty() {
            unsafe {
                SendMessageW(list, 0x1a8, messages.len(), 0);
            }
        } // LB_INITSTORAGE
        let result = (|| {
            let mut name = Vec::new();
            for (i, m) in messages.iter().enumerate() {
                let meta = &m.2;
                let start = self.text.len();
                append_inline(&mut self.text, &m.1);
                let subject_end = mark(&self.text)?;
                append_inline(
                    &mut self.text,
                    if meta.sender.trim().is_empty() {
                        &meta.address
                    } else {
                        &meta.sender
                    },
                );
                if self.display_subject(&self.text[start..subject_end as usize]) == &self.text[subject_end as usize..] {
                    self.text.truncate(subject_end as usize);
                }
                let sender_end = mark(&self.text)?;
                if let Some(ms) = meta.timestamp_ms {
                    self.text.extend(date::local(ms));
                }
                let date_end = mark(&self.text)?;
                let title = &self.text[start..subject_end as usize];
                accessible(
                    &mut name,
                    self.display_subject(title),
                    &self.text[subject_end as usize..sender_end as usize],
                    &self.text[sender_end as usize..],
                    meta.read,
                    meta.starred,
                    &self.labels,
                );
                let flags = flags(title, meta.read, meta.starred);
                if unsafe { SendMessageW(list, LB_ADDSTRING, 0, name.as_ptr() as isize) }
                    != i as isize
                {
                    return Err("Unable to display all messages.".into());
                }
                self.rows.push(Row {
                    subject_end,
                    sender_end,
                    date_end,
                    flags,
                });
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
            self.text.clear();
            self.rows.clear();
            unsafe {
                SendMessageW(list, LB_RESETCONTENT, 0, 0);
            }
        }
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
    pub(super) fn date_text(&self, index: usize) -> &[u16] {
        self.rows.get(index).map_or(&[], |r| &self.text[r.sender_end as usize..r.date_end as usize])
    }

    pub(super) unsafe fn draw_item(
        &self,
        lp: isize,
        id: u16,
        theme: &Theme,
        rtl: bool,
        surfaces: &Surfaces,
    ) -> bool {
        let Some(item) = (unsafe { (lp as *const DrawItem).as_ref() }) else {
            return false;
        };
        if item.kind != 2 || item.control != u32::from(id) {
            return false;
        }
        let index = item.index as usize;
        let (title, sender, date, mut bits) = match self.rows.get(index) {
            Some(r) => {
                let start = index
                    .checked_sub(1)
                    .map_or(0, |prev| self.rows[prev].date_end as usize);
                (
                    self.display_subject(&self.text[start..r.subject_end as usize]),
                    &self.text[r.subject_end as usize..r.sender_end as usize],
                    &self.text[r.sender_end as usize..r.date_end as usize],
                    r.flags,
                )
            }
            None => (&[][..], &[][..], &[][..], sdk::READ),
        };
        if item.state & 1 != 0 {
            bits |= sdk::SELECTED;
        }
        let plan = sdk::stui_mail_inbox_row_v1_project(bits, 1, 0) as u32;
        self.painter.paint(
            item.dc, item.rect, item.state, plan, rtl, theme, title, sender, date, surfaces,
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
            &text("Launch"),
            &[],
            &[],
            None,
            None,
            &StateLabels::default(),
        );
        assert_eq!(out, text("Launch\0"));
        accessible(
            &mut out,
            &text("Launch"),
            &text("Renée"),
            &text("4/2/2026"),
            Some(false),
            Some(true),
            &StateLabels::default(),
        );
        assert_eq!(out, text("Launch, Renée, 4/2/2026, Unread, Starred\0"));
        accessible(
            &mut out,
            &[],
            &text("team@example.test"),
            &[],
            Some(true),
            Some(false),
            &StateLabels::default(),
        );
        assert_eq!(out, text("team@example.test, Read\0"));
        let labels = StateLabels(["Lu", "Non lu", "Suivi"]);
        accessible(
            &mut out,
            &text("Rapport"),
            &[],
            &[],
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
            assert_eq!(rows.display_subject(raw), painted);
            let plan = sdk::stui_mail_inbox_row_v1_project(flags(raw, None, None), 1, 0) as u32;
            assert_eq!(plan & sdk::NO_SUBJECT != 0, missing);
            assert_eq!(plan & (sdk::BOLD | sdk::FILLED_STAR), 0);
        }
    }
    #[test]
    fn unknown_read_is_neutral_and_only_real_star_is_filled() {
        let plan = |r, s| sdk::stui_mail_inbox_row_v1_project(flags(&[65], r, s), 1, 0) as u32;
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
