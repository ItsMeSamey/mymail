//! Resolve captions from ordered Windows display languages, not the regional
//! formatting locale. Only the SDK's static translations survive setup.
use smallthingz_native_ui::mail::pane_labels::PaneLabel;

#[cfg_attr(target_os = "windows", link(name = "kernel32"))]
unsafe extern "system" {
    fn GetUserPreferredUILanguages(flags: u32, count: *mut u32, names: *mut u16, units: *mut u32) -> i32;
}

pub(super) struct Catalogs([&'static str; 6]);

impl Catalogs {
    pub(super) fn current() -> Self {
        const MUI_LANGUAGE_NAME: u32 = 8;
        const ERROR_INSUFFICIENT_BUFFER: i32 = 122;
        // A preference change between size query and copy may grow the list.
        for _ in 0..2 {
            let (mut count, mut units) = (0, 0);
            let ok = unsafe {
                GetUserPreferredUILanguages(MUI_LANGUAGE_NAME, &mut count, std::ptr::null_mut(), &mut units)
            };
            if ok == 0 || !(2..=65_536).contains(&units) { break; }
            let mut buffer = vec![0u16; units as usize];
            let ok = unsafe {
                GetUserPreferredUILanguages(MUI_LANGUAGE_NAME, &mut count, buffer.as_mut_ptr(), &mut units)
            };
            if ok != 0 {
                if let Some(list) = buffer.get(..units as usize) { return Self::from_list(list, count); }
                break;
            }
            if std::io::Error::last_os_error().raw_os_error() != Some(ERROR_INSUFFICIENT_BUFFER) { break; }
        }
        Self::resolve(&[])
    }

    fn from_list(list: &[u16], count: u32) -> Self {
        let Some(tags) = list.strip_suffix(&[0, 0]) else { return Self::resolve(&[]); };
        let mut ids = Vec::new();
        let mut seen = 0;
        for tag in tags.split(|c| *c == 0) {
            if tag.is_empty() { return Self::resolve(&[]); }
            seen += 1;
            if let Some(id) = String::from_utf16(tag).ok().as_deref().and_then(crate::catalog::preferred_id) {
                if !ids.contains(&id) { ids.push(id); }
            }
        }
        if seen != count { return Self::resolve(&[]); }
        let refs: Vec<_> = ids.iter().map(String::as_str).collect();
        Self::resolve(&refs)
    }

    fn resolve(ids: &[&str]) -> Self {
        use PaneLabel::*;
        Self([ResizeFolders, ResizeMessages, Folders, Messages, BackToList, SelectMessage]
            .map(|label| label.label(ids)))
    }

    pub(super) fn pane(&self, label: PaneLabel) -> &'static str { self.0[label as usize] }
}

#[cfg(test)]
mod tests {
    use super::*;
    use PaneLabel::{Folders, Messages};

    fn resolve(tags: &[&str]) -> Catalogs {
        let mut list = Vec::new();
        for tag in tags { list.extend(tag.encode_utf16()); list.push(0); }
        list.push(0);
        Catalogs::from_list(&list, tags.len() as u32)
    }

    #[test]
    fn preferred_display_language_then_script_compatible_fallback() {
        assert_eq!(resolve(&["fr-CA", "de-DE"]).pane(Folders), "Dossiers");
        assert_eq!(resolve(&["de-DE", "fr-CA"]).pane(Messages), "Nachrichten");
        assert_eq!(resolve(&["zh-Hant-HK"]).pane(Folders), "信件匣");
        assert_eq!(resolve(&["zh-Hans-TW"]).pane(Folders), "文件夹");
        assert_eq!(resolve(&["sr-Latn-RS", "fr-FR"]).pane(Folders), "Dossiers");
    }

    #[test]
    fn invalid_utf16_entry_does_not_shadow_the_next_choice() {
        let mut list = vec![0xd800, 0];
        list.extend("fr-CA".encode_utf16()); list.extend([0, 0]);
        assert_eq!(Catalogs::from_list(&list, 2).pane(Folders), "Dossiers");
        // An invalid OS buffer, unlike an invalid individual tag, should not
        // produce a partial preference list.
        for (data, count) in [(&list[..list.len()-1], 2), (&list[..], 1), (&[0, 0][..], 0)] {
            assert_eq!(Catalogs::from_list(data, count).pane(Folders), "Folders");
        }
    }
}
