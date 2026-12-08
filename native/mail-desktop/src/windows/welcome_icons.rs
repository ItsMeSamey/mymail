//! Borrowed by the two native welcome push buttons; the owning View outlives their HWNDs.
use super::api::{Hwnd, Rect, SendMessageW};

const OPEN_FOLDER: i32 = 4; // SIID_FOLDEROPEN
const DOCUMENT: i32 = 0; // SIID_DOCNOASSOC: blank document, no associated program
const NO_GLYPH: isize = -1; // BCCL_NOGLYPH

#[repr(C)]
struct StockInfo { size: u32, icon: isize, index: i32, resource: i32, path: [u16; 260] }
#[repr(C)]
#[derive(Default)]
pub(super) struct ButtonImages {
    pub(super) list: isize, pub(super) margin: Rect, pub(super) align: u32,
}

const _: () = {
    assert!(size_of::<StockInfo>() == if cfg!(target_pointer_width = "64") { 544 } else { 536 });
    assert!(size_of::<ButtonImages>() == if cfg!(target_pointer_width = "64") { 32 } else { 24 });
};

#[link(name="shell32")]
unsafe extern "system" { fn SHGetStockIconInfo(id: i32, flags: u32, info: *mut StockInfo) -> i32; }
#[link(name="user32")]
unsafe extern "system" { fn DestroyIcon(icon: isize) -> i32; }
#[link(name="comctl32")]
unsafe extern "system" {
    fn ImageList_Create(width: i32, height: i32, flags: u32, initial: i32, grow: i32) -> isize;
    fn ImageList_ReplaceIcon(list: isize, index: i32, icon: isize) -> i32;
    fn ImageList_Destroy(list: isize) -> i32;
}

pub(super) fn icon_width(side: i32) -> i32 { side + 2 * (side / 4).max(1) }

struct IconList { raw: isize, side: i32, align: u32 }
impl IconList {
    fn stock(id: i32, side: i32) -> Option<Self> {
        let mut info = StockInfo { size: size_of::<StockInfo>() as u32, icon: 0, index: 0, resource: 0, path: [0; 260] };
        unsafe {
            let flags = 0x100 | u32::from(side <= 16); // SHGSI_ICON | SMALLICON (else LARGEICON)
            if SHGetStockIconInfo(id, flags, &mut info) < 0 || info.icon == 0 { return None; }
            let raw = ImageList_Create(side, side, 0x21, 1, 0); // ILC_COLOR32 | ILC_MASK
            let list = (raw != 0).then(|| Self { raw, side, align: 0 });
            let copied = list.is_some() && ImageList_ReplaceIcon(raw, -1, info.icon) == 0;
            DestroyIcon(info.icon); // Shell transfers HICON; image list has copied it.
            list.filter(|_| copied)
        }
    }
    fn occupied(&self) -> [i32; 2] {
        if self.align == 2 { [0, icon_width(self.side)] } else { [icon_width(self.side), self.side] }
    }
    fn gap(&self) -> i32 { (self.side / 4).max(1) }
}
impl Drop for IconList {
    fn drop(&mut self) { unsafe { ImageList_Destroy(self.raw); } }
}

#[derive(Default)]
pub(super) struct WelcomeIcons {
    state: Option<([Option<u32>; 2], i32)>,
    lists: [Option<IconList>; 2],
}
impl WelcomeIcons {
    pub(super) fn primary_replaced(&mut self) {
        self.state = None; // bind any existing optional list to the successor HWND on layout
    }
    pub(super) fn set(&mut self, buttons: [Hwnd; 2], wanted: [Option<u32>; 2], side: i32) -> [[i32; 2]; 2] {
        self.set_with(buttons, wanted, side, IconList::stock)
    }

    fn set_with(&mut self, buttons: [Hwnd; 2], wanted: [Option<u32>; 2], side: i32,
        mut load: impl FnMut(i32, i32) -> Option<IconList>) -> [[i32; 2]; 2] {
        let next = (wanted, side);
        if self.state != Some(next) {
            self.state = Some(next); // Failed optional Shell lookups aren't repeated on every WM_SIZE.
            for (i, stock) in [OPEN_FOLDER, DOCUMENT].into_iter().enumerate() {
                let old = &mut self.lists[i];
                let visible = wanted[i].is_some();
                let align = wanted[i].unwrap_or(0);
                if !visible && old.is_none() { continue; }
                let reuse = visible && old.as_ref().is_some_and(|img| img.side == side);
                let fresh = if visible && !reuse { load(stock, side) } else { None };
                // Shell extraction/allocation is optional. A failed DPI replacement
                // must not withdraw a still-usable installed image or reserve the wrong size.
                let image = if visible { fresh.as_ref().or(old.as_ref()) } else { None };
                if visible && image.is_none() { continue; }
                let gap = image.map_or(0, IconList::gap);
                let binding = ButtonImages {
                    list: image.map_or(NO_GLYPH, |img| img.raw),
                    margin: if align == 2 { Rect { top: gap, bottom: gap, ..Rect::default() } }
                        else { Rect { left: gap, right: gap, ..Rect::default() } }, align,
                };
                // Dispose the old list only after the live HWND no longer borrows it.
                if unsafe { SendMessageW(buttons[i], 0x1602, 0, (&binding as *const ButtonImages) as isize) } != 0 {
                    if !visible || fresh.is_some() { *old = fresh; }
                    if let Some(icon) = old.as_mut() { icon.align = align; }
                }
            }
        }
        self.lists.each_ref().map(|image| image.as_ref().map_or([0, 0], IconList::occupied))
    }
}

#[cfg(test)]
pub(super) mod fixture {
    use super::*;
    use super::super::api::DeleteObject;

    pub(in crate::windows) fn binding(button: Hwnd) -> Option<ButtonImages> {
        let mut actual = ButtonImages::default();
        let ok = unsafe { SendMessageW(button, 0x1603, 0, (&mut actual as *mut ButtonImages) as isize) };
        (ok != 0 && actual.list != 0 && actual.list != NO_GLYPH).then_some(actual)
    }

    pub(in crate::windows) fn check_failed_resize(owner: &mut WelcomeIcons, buttons: [Hwnd; 2], side: i32) {
        let original = buttons.map(|h| binding(h).unwrap().list);
        let larger = side * 2;
        let top = [Some(2); 2];
        let mut attempts = 0;
        let extents = owner.set_with(buttons, top, larger, |_, target| {
            attempts += 1;
            assert_eq!(target, larger);
            None // inject only a failed stock icon load; the buttons and bindings are real
        });
        assert_eq!(attempts, 2);
        assert_eq!(extents, [[0, icon_width(side)]; 2]); // original size, new alignment
        for (h, list) in buttons.into_iter().zip(original) {
            let kept = binding(h).unwrap();
            assert_eq!((kept.list, kept.align), (list, 2));
        }
        assert_eq!(owner.set_with(buttons, top, larger, |_,_| panic!("retry on ordinary resize")), extents);
        owner.set_with(buttons, [Some(2), None], larger, |_,_| None);
        assert_eq!(binding(buttons[0]).unwrap().list, original[0]);
        assert!(binding(buttons[1]).is_none()); // only explicit withdrawal detaches
    }

    #[repr(C)]
    #[derive(Default)]
    struct IconInfo { icon: i32, x: u32, y: u32, mask: isize, color: isize }
    #[link(name="user32")]
    unsafe extern "system" { fn GetIconInfo(icon: isize, info: *mut IconInfo) -> i32; }
    #[link(name="gdi32")]
    unsafe extern "system" { fn GetBitmapBits(bitmap: isize, bytes: i32, out: *mut u8) -> i32; }
    #[link(name="comctl32")]
    unsafe extern "system" {
        fn ImageList_GetIcon(list: isize, index: i32, flags: u32) -> isize;
        fn ImageList_GetIconSize(list: isize, width: *mut i32, height: *mut i32) -> i32;
        fn ImageList_GetImageCount(list: isize) -> i32;
    }
    fn pixels(list: isize, side: i32) -> Vec<u8> {
        unsafe {
            let (mut width, mut height) = (0, 0);
            assert_eq!(ImageList_GetImageCount(list), 1);
            assert_ne!(ImageList_GetIconSize(list, &mut width, &mut height), 0);
            assert_eq!((width, height), (side, side));
            let icon = ImageList_GetIcon(list, 0, 1); // ILD_TRANSPARENT
            assert_ne!(icon, 0);
            let mut info = IconInfo::default();
            let ok = GetIconInfo(icon, &mut info);
            DestroyIcon(icon);
            assert_ne!(ok, 0);
            let mut bytes = vec![0; (4 * width * height) as usize];
            let n = GetBitmapBits(info.color, bytes.len() as i32, bytes.as_mut_ptr());
            DeleteObject(info.mask);
            DeleteObject(info.color);
            assert!(n > 0);
            bytes.truncate(n as usize);
            bytes
        }
    }
    pub(in crate::windows) fn check_stock(button: Hwnd, stock: i32, side: i32, align: u32) -> Vec<u8> {
        let actual = binding(button).expect("native welcome icon");
        assert_eq!(actual.align, align);
        let rendered = pixels(actual.list, side);
        let expected = IconList::stock(stock, side).expect("system stock icon");
        assert_eq!(rendered, pixels(expected.raw, side));
        rendered
    }
}
