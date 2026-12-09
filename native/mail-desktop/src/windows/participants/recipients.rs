//! Passive native recipient labels. Mail owns the accepted envelope and the
//! shared reader-header policy chooses which measured names fit.
use super::date::{text_width, with_text_dc};
use crate::reader_envelope::CompactRecipients;
use crate::windows::{api::{wide, Hwnd, SetWindowTextW}, locale::Catalogs};
use smallthingz_native_ui::{mail::adaptive_layout::Rect as Area, reader_header};
use std::ffi::c_void;

const LIMIT: usize = 5;
const EMPTY: [u16; 1] = [0];

struct Candidate {
    text: Vec<u16>,
    extra: Vec<u16>,
    width: i32,
    extra_width: i32,
}

pub(in crate::windows) struct Line {
    pub(in crate::windows) name: Hwnd,
    pub(in crate::windows) count: Hwnd,
    names: Vec<String>,
    total: i32,
    labels: (&'static str, &'static str),
    candidates: Vec<Candidate>,
    shown: Option<(usize, bool)>,
}

impl Line {
    pub(in crate::windows) fn new(name: Hwnd, count: Hwnd) -> Self {
        Self { name, count, names: Vec::new(), total: 0, labels: ("", ""), candidates: Vec::new(), shown: None }
    }

    fn clear_shown(&mut self) {
        if self.shown.take().is_some() {
            unsafe { SetWindowTextW(self.name, EMPTY.as_ptr()); SetWindowTextW(self.count, EMPTY.as_ptr()); }
        }
    }

    pub(in crate::windows) fn bind(&mut self, recipients: Option<&CompactRecipients>, show_names: bool, labels: &Catalogs) {
        let labels_pair = (labels.reader_to, labels.reader_extra);
        let mut names = [""; LIMIT];
        let mut n = 0;
        let total = recipients.map_or(0, |r| {
            for name in r.names(show_names, labels.reader_me).take(LIMIT) { names[n] = name; n += 1; }
            i32::try_from(r.total()).unwrap_or(i32::MAX)
        });
        if self.total == total && self.labels == labels_pair && self.names.iter().map(String::as_str).eq(names[..n].iter().copied()) {
            return;
        }
        self.labels = labels_pair;
        self.total = total;
        self.names.clear();
        self.candidates.clear();
        self.clear_shown();
        let mut joined = String::new();
        for (i, &name) in names[..n].iter().enumerate() {
            self.names.push(name.to_owned());
            if i != 0 { joined.push_str(", "); }
            joined.push_str(name);
            let text = wide(&crate::catalog::format_reader_to(labels.reader_to, &joined));
            let remaining = total - (i as i32 + 1);
            let extra = if remaining > 0 { wide(&format!("{}{remaining}", labels.reader_extra)) } else { vec![0] };
            self.candidates.push(Candidate { text, extra, width: i32::MAX, extra_width: i32::MAX });
        }
        self.remeasure();
    }

    pub(in crate::windows) fn remeasure(&mut self) {
        if self.candidates.is_empty() { return; }
        with_text_dc(self.name, |dc| {
            for c in &mut self.candidates {
                c.width = text_width(dc, &c.text[..c.text.len()-1]).unwrap_or(i32::MAX);
                c.extra_width = if c.extra.len() == 1 { 0 } else {
                    text_width(dc, &c.extra[..c.extra.len()-1]).unwrap_or(i32::MAX)
                };
            }
        });
    }

    pub(in crate::windows) fn present(&mut self, area: Area, gap: i32, rtl: bool) -> [Area; 2] {
        if self.candidates.is_empty() || area.width <= 0 || area.height <= 0 {
            // Hiding a STATIC does not clear its caption. Keep the envelope
            // and measured candidates so the same visit can reappear on resize.
            self.clear_shown();
            return [Area::default(); 2];
        }
        extern "C" fn measure(ptr: *mut c_void, extra: bool, count: i32) -> i32 {
            // The SDK invokes this synchronously, borrowing only this Line.
            let line = unsafe { &*ptr.cast::<Line>() };
            let index = if extra { line.total - count } else { count };
            usize::try_from(index - 1).ok().and_then(|i| line.candidates.get(i))
                .map_or(i32::MAX, |c| if extra { c.extra_width } else { c.width })
        }
        let selected = reader_header::stui_reader_recipient_selection(self.candidates.len() as i32, LIMIT as i32,
            self.total, area.width, gap, (self as *mut Self).cast(), measure);
        let i = (selected >> 32) as usize - 1;
        let c = &self.candidates[i];
        // Don't crop a numeric count into a different number in a nearly-zero pane.
        let badge = selected as u32 != 0 && c.extra_width > 0 && c.extra_width <= area.width;
        let badge_width = if badge { c.extra_width } else { 0 };
        let slot = reader_header::stui_reader_recipient_slot(area.width, badge_width, gap);
        let name_width = c.width.min((slot >> 32) as i32);
        let positions = reader_header::stui_reader_recipient_positions(area.width, name_width, badge_width, slot as i32, rtl);
        if self.shown != Some((i, badge)) {
            unsafe {
                SetWindowTextW(self.name, c.text.as_ptr());
                SetWindowTextW(self.count, if badge { c.extra.as_ptr() } else { EMPTY.as_ptr() });
            }
            self.shown = Some((i, badge));
        }
        [Area { x: area.x + (positions >> 32) as i32, width: name_width, ..area },
         Area { x: area.x + positions as i32, width: badge_width, ..area }]
    }

    pub(in crate::windows) fn has_names(&self) -> bool { !self.candidates.is_empty() }
}
