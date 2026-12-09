//! Read-only RichEdit presentation. Only inert text and known style bits enter
//! the control: no author markup, active links, fields, or image URLs.
use mail_reader_document::{InlineStyle, ReaderDocument};
use smallthingz_native_ui::mail::windows::reader_stream::Encoder;
#[cfg(windows)]
#[path = "reader/actions.rs"]
mod actions;
#[path = "reader/gestures.rs"]
mod gestures;
#[path = "reader/links.rs"]
mod links;
#[cfg(windows)]
pub(super) use actions::{dispatch_input, dispatch_notify, dispatch_popup, POINTER_MENU};

#[cfg(all(windows,test))]
pub(super) use actions::{dispatch_input_with,dispatch_popup_with};
#[cfg(windows)]
pub(super) use control::ReaderControl;

#[cfg(windows)]
mod control {
    use super::super::{api::*, theme::Theme};
    use super::*;
    use std::{cell::Cell, ptr, sync::OnceLock};

    const EM_STREAMIN: u32 = 0x449;
    const EM_SETBKGNDCOLOR: u32 = 0x443;
    const EM_SETCHARFORMAT: u32 = 0x444;
    const EM_SETMARGINS: u32 = 0xd3;
    const EM_SETSEL: u32 = 0xb1;

    pub(crate) struct ReaderControl {
        hwnd: Hwnd,
        rich: bool,
        half_points: Cell<u8>,
        pub(super) links: actions::LinkState,
    }
    impl ReaderControl {
        pub(crate) fn new(parent: Hwnd, id: u16) -> Result<Self, String> {
            // Process-lifetime reference keeps control procedures valid throughout
            // HWND teardown. Never acquire a new module reference for another mail.
            static LOADED: OnceLock<bool> = OnceLock::new();
            let loaded = *LOADED.get_or_init(|| unsafe {
                LoadLibraryExW(wide("msftedit.dll").as_ptr(), 0, LOAD_LIBRARY_SEARCH_SYSTEM32) != 0
            });
            let child = |class: &str| unsafe {
                CreateWindowExW(
                    0,
                    wide(class).as_ptr(),
                    ptr::null(),
                    WS_CHILD
                        | WS_TABSTOP
                        | WS_VSCROLL
                        | ES_MULTILINE
                        | ES_AUTOVSCROLL
                        | ES_READONLY,
                    0,
                    0,
                    1,
                    1,
                    parent,
                    id as isize,
                    GetModuleHandleW(ptr::null()),
                    ptr::null_mut(),
                )
            };
            let rich_hwnd = if loaded { child("RICHEDIT50W") } else { 0 };
            let rich = rich_hwnd != 0;
            let hwnd = if rich { rich_hwnd } else { child("EDIT") };
            if hwnd == 0 {
                return Err(last_error("Create message reader"));
            }
            unsafe {
                SendMessageW(
                    hwnd,
                    WM_SETFONT,
                    GetStockObject(DEFAULT_GUI_FONT) as usize,
                    0,
                );
                if rich {
                    SendMessageW(hwnd, 0x452, 0, 0); // EM_SETUNDOLIMIT
                    SendMessageW(hwnd, 0x435, 0, i32::MAX as isize); // EM_EXLIMITTEXT
                    SendMessageW(hwnd, 0x45b, 0, 0); // EM_AUTOURLDETECT
                    let mask = SendMessageW(hwnd, 0x43b, 0, 0); // EM_GETEVENTMASK
                    SendMessageW(hwnd, 0x445, 0, mask | 0x04000000); // EM_SETEVENTMASK: ENM_LINK
                    SendMessageW(hwnd, 0x4cc, 32, 32); // SES_NOFOCUSLINKNOTIFY
                }
            }
            Ok(Self {
                hwnd,
                rich,
                half_points: Cell::new(22),
                links: actions::LinkState::default(),
            })
        }
        pub(crate) fn hwnd(&self) -> Hwnd {
            self.hwnd
        }
        pub(crate) fn fallback_font_target(&self) -> Option<Hwnd> {
            (!self.rich).then_some(self.hwnd)
        }
        fn colors_and_margins(&self, theme: &Theme, dpi: u32) {
            let gutter = ((u64::from(dpi) * 12 + 48) / 96).clamp(1, 0x7fff) as isize;
            unsafe {
                SendMessageW(self.hwnd, EM_SETMARGINS, 3, gutter | (gutter << 16));
                if self.rich {
                    SendMessageW(self.hwnd, EM_SETBKGNDCOLOR, 0, theme.background as isize);
                }
            }
        }
        pub(crate) fn set_presentation(&self, theme: &Theme, dpi: u32, text_scale: f32) {
            self.colors_and_margins(theme, dpi);
            let half_points = (22.0 * text_scale.clamp(1.0, 3.0)).round() as u8;
            self.half_points.set(half_points);
            if self.rich {
                // SCF_ALL applies just text size and color; retain the selection,
                // scroll, monospace faces and other inline attributes.
                let f = CharFormat {
                    size: size_of::<CharFormat>() as u32,
                    mask: 0xc0000000,
                    height: i32::from(half_points) * 10,
                    color: theme.text,
                    ..Default::default()
                };
                unsafe {
                    SendMessageW(
                        self.hwnd,
                        EM_SETCHARFORMAT,
                        4,
                        (&f as *const CharFormat) as isize,
                    );
                }
            }
        }
        pub(crate) fn set_document(&self, doc: &ReaderDocument, theme: &Theme, dpi: u32) {
            self.links.clear();
            self.show(&doc.text, doc.runs(), theme, dpi);
            if self.rich {
                let mut positions = links::native_links(doc);
                positions.retain(|range| {
                    let link = &doc.links[range.index];
                    link.web_target().is_some() || link.mailto_target().is_some()
                });
                if !positions.is_empty() {
                    let link = CharFormat {
                        size: size_of::<CharFormat>() as u32,
                        mask: 0x20,
                        effects: 0x20,
                        ..Default::default()
                    };
                    unsafe {
                        for range in &positions {
                            SendMessageW(
                                self.hwnd,
                                EM_SETSEL,
                                range.start as usize,
                                range.end as isize,
                            );
                            SendMessageW(
                                self.hwnd,
                                EM_SETCHARFORMAT,
                                1,
                                (&link as *const CharFormat) as isize,
                            );
                        }
                        SendMessageW(self.hwnd, EM_SETSEL, 0, 0);
                        SendMessageW(self.hwnd, 0xb7, 0, 0);
                    }
                }
                self.links.replace(positions);
            }
        }
        pub(crate) fn set_placeholder(&self, text: &str, theme: &Theme, dpi: u32) {
            self.links.clear();
            self.show(
                text,
                std::iter::once((text, InlineStyle::default())),
                theme,
                dpi,
            );
        }
        fn show<'a, I: Iterator<Item = (&'a str, InlineStyle)>>(
            &self,
            plain: &str,
            runs: I,
            theme: &Theme,
            dpi: u32,
        ) {
            self.colors_and_margins(theme, dpi);
            let imported = self.rich
                && unsafe {
                    let mut encoder = Encoder::new(runs, theme.text, self.half_points.get());
                    let mut stream = EditStream {
                        cookie: (&mut encoder as *mut Encoder<I>) as usize,
                        error: 0,
                        callback: read_rtf::<I>,
                    };
                    // EM_STREAMIN is synchronous: the OS retains neither pointer.
                    SendMessageW(self.hwnd, 0xcf, 0, 0); // EM_SETREADONLY, for this synchronous import only
                    let received = SendMessageW(
                        self.hwnd,
                        EM_STREAMIN,
                        2,
                        (&mut stream as *mut EditStream) as isize,
                    );
                    SendMessageW(self.hwnd, 0xcf, 1, 0);
                    stream.error == 0 && (received > 0 || plain.is_empty())
                };
            if !imported {
                let text = edit_text(plain);
                unsafe {
                    if self.rich {
                        // Keep RTF-looking plain mail inert even on the fallback path.
                        SendMessageW(self.hwnd, 0xcf, 0, 0);
                        SendMessageW(self.hwnd, EM_SETSEL, 0, -1);
                        SendMessageW(self.hwnd, 0xc2, 0, text.as_ptr() as isize);
                        SendMessageW(self.hwnd, 0xcf, 1, 0);
                    } else {
                        SetWindowTextW(self.hwnd, text.as_ptr());
                    }
                }
            }
            unsafe {
                SendMessageW(self.hwnd, EM_SETSEL, 0, 0);
                SendMessageW(self.hwnd, 0xb7, 0, 0);
            }
        }
    }

    #[repr(C)]
    #[derive(Default)]
    struct CharFormat {
        size: u32,
        mask: u32,
        effects: u32,
        height: i32,
        offset: i32,
        color: u32,
        charset: u8,
        pitch: u8,
        face: [u16; 32],
    }
    const _: () = assert!(size_of::<CharFormat>() == 92);

    // Richedit.h uses pshpack4, including on Win64.
    #[repr(C, packed(4))]
    struct EditStream {
        cookie: usize,
        error: u32,
        callback: unsafe extern "system" fn(usize, *mut u8, i32, *mut i32) -> u32,
    }
    const _: () = assert!(size_of::<EditStream>() == 2 * size_of::<usize>() + 4);
    unsafe extern "system" fn read_rtf<'a, I: Iterator<Item = (&'a str, InlineStyle)>>(
        cookie: usize,
        buffer: *mut u8,
        length: i32,
        count: *mut i32,
    ) -> u32 {
        if count.is_null() {
            return 1;
        }
        *count = 0;
        if length == 0 {
            return 0;
        }
        if cookie == 0 || buffer.is_null() || length < 0 {
            return 1;
        }
        let dest = std::slice::from_raw_parts_mut(buffer, length as usize);
        *count = (&mut *(cookie as *mut Encoder<I>)).read(dest) as i32;
        0
    }

    #[cfg(test)]
    #[test]
    fn native_reader_preserves_selection_fonts_readability_and_gutters_on_retheme() {
        use mail_reader_document::TextSpan;
        struct Parent(Hwnd);
        impl Drop for Parent {
            fn drop(&mut self) {
                unsafe {
                    DestroyWindow(self.0);
                }
            }
        }
        unsafe {
            let parent = Parent(CreateWindowExW(
                0,
                wide("STATIC").as_ptr(),
                ptr::null(),
                WS_OVERLAPPEDWINDOW,
                0,
                0,
                640,
                480,
                0,
                0,
                GetModuleHandleW(ptr::null()),
                ptr::null_mut(),
            ));
            assert_ne!(parent.0, 0);
            let reader = ReaderControl::new(parent.0, 1).unwrap();
            assert!(reader.rich, "system RichEdit did not initialize");
            let w = reader.hwnd();
            MoveWindow(w, 0, 0, 600, 400, 0);
            let palette = Theme {
                dark: true,
                high_contrast: false,
                background: 0,
                text: 0xfafafa,
                accent: 0,
                accent_text: 0,
            };
            let doc = ReaderDocument {
                text: "A🙂\r\nZ!".into(),
                spans: vec![TextSpan {
                    start: 7,
                    end: 8,
                    style: InlineStyle::BOLD | InlineStyle::MONOSPACE,
                }],
                ..Default::default()
            };
            reader.set_document(&doc, &palette, 96);
            assert_ne!(GetWindowLongPtrW(w, -16) & ES_READONLY as isize, 0);
            SendMessageW(w, EM_SETSEL, 4, 5); // UTF-16 surrogate pair; one native paragraph break.
            let selected = || {
                let mut text = [0u16; 16];
                let n = SendMessageW(w, 0x43e, 0, text.as_mut_ptr() as isize); // EM_GETSELTEXT
                String::from_utf16(&text[..n as usize]).unwrap()
            };
            let format = || {
                let mut fmt = CharFormat {
                    size: size_of::<CharFormat>() as u32,
                    ..Default::default()
                };
                SendMessageW(w, 0x43a, 1, (&mut fmt as *mut CharFormat) as isize); // EM_GETCHARFORMAT
                fmt
            };
            assert_eq!(selected(), "Z");
            assert_eq!(format().effects & 1, 1);
            let opposite = Theme {
                text: 0x123456,
                background: 0xffffff,
                dark: false,
                ..palette
            };
            reader.set_presentation(&opposite, 144, 1.5);
            assert_eq!(selected(), "Z");
            let f = format();
            assert_eq!(f.color, opposite.text);
            assert_eq!(f.height, 330);
            assert_eq!(f.effects & 1, 1);
            assert!(f
                .face
                .starts_with(&"Consolas".encode_utf16().collect::<Vec<_>>()));
            let margins = SendMessageW(w, 0xd4, 0, 0) as u32;
            assert_eq!((margins & 0xffff, margins >> 16), (18, 18));
            let authored =
                ReaderDocument::from_html("é🙂<a style='font-family:monospace' href='https://example.invalid/one'><del>go</del></a><code style='font-family:sans-serif'>!</code>")
                    .unwrap();
            reader.set_document(&authored, &palette, 96);
            SendMessageW(w, EM_SETSEL, 3, 5);
            assert_eq!(selected(), "go");
            let fixed = "Consolas\0".encode_utf16().collect::<Vec<_>>();
            assert!(format().face.starts_with(&fixed));
            const LINK_AND_STRIKE: u32 = 0x20 | 0x08; // CFE_LINK | CFE_STRIKEOUT
            assert_eq!(format().effects & LINK_AND_STRIKE, LINK_AND_STRIKE);
            SendMessageW(w, EM_SETSEL, 5, 6);
            assert_eq!(selected(), "!");
            assert!(!format().face.starts_with(&fixed));
            assert_eq!(format().effects & LINK_AND_STRIKE, 0);
            reader.set_placeholder("plain", &palette, 96);
            SendMessageW(w, EM_SETSEL, 3, 5);
            assert_eq!(format().effects & LINK_AND_STRIKE, 0);
        }
    }
}

fn edit_text(input: &str) -> Vec<u16> {
    let mut result = Vec::with_capacity(input.len().saturating_add(1));
    let mut cr = false;
    for u in input.encode_utf16() {
        if u == 10 && cr {
            cr = false;
            continue;
        }
        cr = u == 13;
        match u {
            10 | 13 => result.extend([13, 10]),
            0 => result.push(0xfffd),
            _ => result.push(u),
        }
    }
    result.push(0);
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    fn collect(doc: &ReaderDocument, chunk: usize) -> String {
        let mut e = Encoder::new(doc.runs(), 0x523412, 22);
        let mut out = Vec::new();
        let mut buf = vec![0; chunk];
        loop {
            let got = e.read(&mut buf);
            if got == 0 {
                break;
            }
            out.extend_from_slice(&buf[..got]);
        }
        String::from_utf8(out).unwrap()
    }
    #[test]
    fn edit_fallback_normalizes_newlines_and_preserves_surrogates() {
        assert_eq!(
            edit_text("A🙂\r\nX\nY\rZ\0"),
            "A🙂\r\nX\r\nY\r\nZ�\0".encode_utf16().collect::<Vec<_>>()
        );
    }
    #[test]
    fn authored_destinations_are_metadata_not_executable_rtf_fields() {
        let doc = ReaderDocument::from_html(concat!(
            "é🙂<a href='https://example.invalid/first'>one</a>",
            "<a href='https://example.invalid/next'>two</a>",
            "<a href='mailto:test@example.invalid'>plain</a>"
        ))
        .unwrap();
        let ranges = super::links::native_links(&doc);
        assert_eq!(ranges.len(), 3);
        for (cp, target) in [
            (3, "https://example.invalid/first"),
            (6, "https://example.invalid/next"),
        ] {
            let link = super::gestures::keyboard_link(&ranges, cp, cp).unwrap();
            assert_eq!(doc.links[link.index].web_target(), Some(target));
        }
        let mail = super::gestures::at(&ranges, 9).unwrap();
        assert!(doc.links[mail.index].web_target().is_none());
        assert_eq!(doc.links[mail.index].mailto_target(), Some("mailto:test@example.invalid"));
        let text = collect(&doc, 7);
        assert!(!text.contains(r"\field") && !text.contains("example.invalid"));
    }
}
