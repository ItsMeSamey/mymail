//! Resolve captions from ordered Windows display languages, not the regional
//! formatting locale. Only the SDK's static translations survive setup.
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use crate::store::{DateOrder, SortField};

#[cfg_attr(target_os = "windows", link(name = "kernel32"))]
unsafe extern "system" {
    fn GetUserPreferredUILanguages(
        flags: u32,
        count: *mut u32,
        names: *mut u16,
        units: *mut u32,
    ) -> i32;
}

// Android's field order, restricted to the native Inbox's supported slice.
#[derive(PartialEq, Eq)]
pub(super) struct SortOption {
    pub field: SortField,
    pub name: &'static str,
    pub mnemonic: char,
    directions: [&'static str; 2],
}
impl SortOption {
    pub(super) fn feedback(&self, order: DateOrder) -> &'static str {
        self.directions[usize::from(order == DateOrder::EarliestFirst)]
    }
    pub(super) fn directions(&self) -> [String; 2] {
        let keys = match self.field {
            SortField::Starred => ['f', 'u'],
            SortField::Unread => ['u', 'f'],
            SortField::Subject | SortField::Sender => ['p', 'v'],
            SortField::Attachment => ['w', 'o'],
            _ => ['l', 'e'],
        };
        std::array::from_fn(|i| mnemonic(self.directions[i], keys[i]))
    }
}

#[derive(PartialEq, Eq)]
pub(super) struct Catalogs {
    pane: [&'static str; PaneLabel::ALL.len()],
    pub(super) folder_counts: crate::catalog::FolderCountLabels,
    pub(super) count_numbers: super::folder_descriptions::Numbers,
    pub(super) folder_names: crate::catalog::FolderNames,
    pub(super) empty: crate::catalog::EmptyLabels,
    storage: &'static str,
    pub(super) compose: &'static str,
    pub(super) sender_actions: [&'static str; 3],
    drafts: &'static str,
    pub(super) copy_link: &'static str,
    pub(super) copy_email_link: &'static str,
    pub(super) copy_link_text: &'static str,
    pub(super) copy_action: &'static str,
    pub(super) headers: [&'static str; 2],
    pub(super) details_ok: &'static str,
    pub(super) no_subject: &'static str,
    pub(super) message_to: &'static str,
    pub(super) reader_to: &'static str,
    pub(super) reader_extra: &'static str,
    pub(super) reader_me: &'static str,
    pub(super) unknown_recipient: &'static str,
    pub(super) unknown_sender: &'static str,
    pub(super) encrypted_preview: &'static str,
    pub(super) sender_above_subject: &'static str,
    pub(super) show_names: &'static str,
    pub(super) preview_lines: &'static str,
    pub(super) date_format: &'static str,
    pub(super) quote_style: [&'static str; 3],
    pub(super) auto_folder: &'static str,
    pub(super) no_folder: &'static str,
    pub(super) missing_folder: &'static str,
    pub(super) choose_account: &'static str,
    page_labels: [&'static str; 2],
    pub(super) sort_by: &'static str,
    pub(super) sort_options: [SortOption; 7],
    date_modes: [&'static str; 3],
    pub(super) reply: &'static str,
    pub(super) forward: &'static str,
    pub(super) source_unavailable: &'static str,
}

/// Ordered catalog snapshot for a newly opened native surface. Rendering and
/// accessibility reuse the result instead of querying the OS for each label.
pub(super) fn preferred_ids() -> Vec<String> {
    const MUI_LANGUAGE_NAME: u32 = 8;
    const ERROR_INSUFFICIENT_BUFFER: i32 = 122;
    // A preference change between size query and copy may grow the list.
    for _ in 0..2 {
        let (mut count, mut units) = (0, 0);
        let ok = unsafe {
            GetUserPreferredUILanguages(
                MUI_LANGUAGE_NAME,
                &mut count,
                std::ptr::null_mut(),
                &mut units,
            )
        };
        if ok == 0 || !(2..=65_536).contains(&units) {
            break;
        }
        let mut buffer = vec![0u16; units as usize];
        let ok = unsafe {
            GetUserPreferredUILanguages(
                MUI_LANGUAGE_NAME,
                &mut count,
                buffer.as_mut_ptr(),
                &mut units,
            )
        };
        if ok != 0 {
            if let Some(list) = buffer.get(..units as usize) {
                return ordered_ids(list, count);
            }
            break;
        }
        if std::io::Error::last_os_error().raw_os_error() != Some(ERROR_INSUFFICIENT_BUFFER) {
            break;
        }
    }
    Vec::new()
}

fn ordered_ids(list: &[u16], count: u32) -> Vec<String> {
    let Some(tags) = list.strip_suffix(&[0, 0]) else {
        return Vec::new();
    };
    let mut ids = Vec::new();
    let mut seen = 0;
    for tag in tags.split(|c| *c == 0) {
        if tag.is_empty() {
            return Vec::new();
        }
        seen += 1;
        if let Ok(locale) = String::from_utf16(tag) {
            crate::catalog::append_preference(&mut ids, &locale);
        }
    }
    if seen != count {
        return Vec::new();
    }
    ids
}

impl Catalogs {
    pub(super) fn sender_context(&self, show_names: bool) -> crate::store::SenderContext {
        crate::store::SenderContext { show_names, unknown_sender: self.unknown_sender }
    }

    pub(super) fn current() -> Self {
        Self::from_ids(&preferred_ids())
    }

    fn from_ids(ids: &[String]) -> Self {
        let refs: Vec<_> = ids.iter().map(String::as_str).collect();
        Self::resolve(&refs)
    }

    pub(super) fn resolve(ids: &[&str]) -> Self {
        use crate::reader_envelope::SenderCopy;
        use smallthingz_native_ui::mail::{draft_labels::DraftLabel, storage_labels::StorageLabel};
        Self {
            pane: PaneLabel::ALL.map(|label| label.label(ids)),
            folder_counts: crate::catalog::FolderCountLabels::from_ids(ids),
            count_numbers: super::folder_descriptions::Numbers::from_ids(ids),
            folder_names: crate::catalog::FolderNames::from_ids(ids),
            empty: crate::catalog::EmptyLabels::from_ids(ids),
            storage: StorageLabel::Title.label(ids),
            compose: DraftLabel::Compose.label(ids),
            sender_actions: [
                crate::catalog::StockLabel::ComposeMessageTo.label(ids),
                crate::catalog::sender_copy_label(SenderCopy::Address, ids),
                crate::catalog::sender_copy_label(SenderCopy::NameAndAddress, ids),
            ],
            drafts: DraftLabel::LocalDrafts.label(ids),
            copy_link: crate::catalog::StockLabel::CopyLinkAddress.label(ids),
            copy_email_link: crate::catalog::StockLabel::CopyLinkEmail.label(ids),
            copy_link_text: crate::catalog::StockLabel::CopyLinkText.label(ids),
            copy_action: crate::catalog::StockLabel::CopyAction.label(ids),
            details_ok: smallthingz_native_ui::common_action::CommonAction::Ok.label(ids),
            headers: [crate::catalog::StockLabel::ShowHeaders, crate::catalog::StockLabel::HeaderLoadError]
                .map(|label| label.label(ids)),
            no_subject: DraftLabel::NoSubject.label(ids),
            message_to: crate::catalog::StockLabel::MessageTo.label(ids),
            reader_to: crate::catalog::StockLabel::ReaderTo.label(ids),
            reader_extra: crate::catalog::StockLabel::ReaderExtraPrefix.label(ids),
            reader_me: crate::catalog::StockLabel::ReaderMe.label(ids),
            unknown_recipient: crate::catalog::StockLabel::UnknownRecipient.label(ids),
            unknown_sender: crate::catalog::StockLabel::UnknownSender.label(ids),
            encrypted_preview: crate::catalog::StockLabel::EncryptedPreview.label(ids),
            sender_above_subject: crate::catalog::StockLabel::SenderAboveSubject.label(ids),
            show_names: crate::catalog::StockLabel::ShowCorrespondentNames.label(ids),
            preview_lines: crate::catalog::StockLabel::PreviewLines.label(ids),
            date_format: crate::catalog::StockLabel::DateTimeFormat.label(ids),
            quote_style: { use crate::catalog::StockLabel::*; [QuoteStyle,QuotePrefix,QuoteHeader].map(|label| label.label(ids)) },
            auto_folder: crate::catalog::StockLabel::AutoSelectFolder.label(ids),
            no_folder: crate::catalog::StockLabel::NoFolderSelected.label(ids),
            missing_folder: crate::catalog::StockLabel::FolderNotFound.label(ids),
            choose_account: crate::catalog::StockLabel::ChooseAccount.label(ids),
            page_labels: [crate::catalog::StockLabel::PreviousPage, crate::catalog::StockLabel::NextPage].map(|key|key.label(ids)),
            sort_by: crate::catalog::StockLabel::SortBy.label(ids),
            sort_options: [(SortField::Date, 'd'), (SortField::Arrival, 'a'), (SortField::Subject, 'b'), (SortField::Sender, 'n'),
                (SortField::Starred, 's'),
                (SortField::Unread, 'r'), (SortField::Attachment, 't')]
                .map(|(field, mnemonic)| SortOption { field, mnemonic, name: field.label().label(ids),
                    directions: [DateOrder::LatestFirst, DateOrder::EarliestFirst].map(|o| field.direction_label(o).label(ids)) }),
            date_modes: crate::calendar::InboxDateFormat::ALL.map(|mode| mode.label(ids)),
            reply: smallthingz_native_ui::reader_actions::direct_reply::label(ids),
            forward: crate::catalog::StockLabel::Forward.label(ids),
            source_unavailable: crate::catalog::StockLabel::SourceUnavailable.label(ids),
        }
    }

    pub(super) fn storage_title(&self) -> &'static str { self.storage }

    pub(super) fn date_menu(&self) -> [String; 3] {
        let [contextual, full, iso] = self.date_modes;
        [mnemonic(contextual, 'c'), mnemonic(full, 'f'), mnemonic(iso, 'i')]
    }

    pub(super) fn page_menu(&self) -> [String; 2] {
        [mnemonic(self.page_labels[0], 'p'), mnemonic(self.page_labels[1], 'x')]
    }

    pub(super) fn draft_menu(&self) -> [String; 2] {
        [
            format!("{}…\tCtrl+N", menu_caption(self.compose, 'c')),
            format!("{}…\tCtrl+Shift+D", menu_caption(self.drafts, 'l')),
        ]
    }

    pub(super) fn refresh_menu(&self) -> String {
        mnemonic(self.pane(PaneLabel::SyncNow), 'r')
    }

    pub(super) fn pane(&self, label: PaneLabel) -> &'static str {
        self.pane[label.index()]
    }
}

// Preserve one distinct access key per control, also in non-Latin scripts.
// Never interpret a literal ampersand from the translation as a second key.
pub(super) fn mnemonic(value: &str, shortcut: char) -> String {
    if value.chars().any(|c| c.eq_ignore_ascii_case(&shortcut)) {
        menu_caption(value, shortcut)
    } else {
        format!("{} (&{})", value.replace('&', "&&"), shortcut.to_ascii_uppercase())
    }
}

/// Win32 menu accelerators aren't part of translated text. Prefer the historic
/// mnemonic where it exists; otherwise select the first letter in this locale.
pub(super) fn menu_caption(text: &str, preferred: char) -> String {
    let index = text
        .char_indices()
        .find(|(_, ch)| ch.eq_ignore_ascii_case(&preferred))
        .or_else(|| text.char_indices().find(|(_, ch)| ch.is_alphanumeric()))
        .map(|(i, _)| i);
    let mut out = String::with_capacity(text.len() + 1);
    for (i, ch) in text.char_indices() {
        if index == Some(i) || ch == '&' {
            out.push('&');
        }
        out.push(ch);
    }
    out
}

/// Registration and liveness are independent; a health result does not grant
/// permission to start. The checkbox and retry enablement use registration.
pub(super) fn worker_menu(state: Option<&super::service::State>) -> (PaneLabel, PaneLabel) {
    use PaneLabel::*;
    match state {
        Some(s) if s.failed => (SyncFailure, Retry),
        Some(s) if s.more => (MoreAvailable, ContinueSync),
        Some(s) => (
            match (s.enabled, s.running) {
                (true, true) => OnRunning,
                (true, false) => OnStopped,
                (false, true) => OffRunning,
                (false, false) => Off,
            },
            SyncNow,
        ),
        None => (ReadFailure, Retry),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use PaneLabel::{Folders, Messages};

    fn resolve(tags: &[&str]) -> Catalogs {
        let mut list = Vec::new();
        for tag in tags {
            list.extend(tag.encode_utf16());
            list.push(0);
        }
        list.push(0);
        Catalogs::from_ids(&ordered_ids(&list, tags.len() as u32))
    }

    #[test]
    fn translated_compose_and_local_drafts_keep_distinct_shortcuts() {
        let [compose, drafts] = Catalogs::resolve(&["fr"]).draft_menu();
        assert_eq!(compose, "&Rédiger…\tCtrl+N");
        assert_eq!(drafts, "&Local drafts…\tCtrl+Shift+D");
    }

    #[test]
    fn preferred_display_language_then_script_compatible_fallback() {
        assert_eq!(resolve(&["fr-CA", "de-DE"]).pane(Folders), "Dossiers");
        assert_eq!(resolve(&["de-DE", "fr-CA"]).pane(Messages), "Nachrichten");
        assert_eq!(resolve(&["zh-Hant-HK"]).pane(Folders), "信件匣");
        assert_eq!(resolve(&["zh-Hans-TW"]).pane(Folders), "文件夹");
        assert_eq!(resolve(&["sr-Latn-RS", "fr-FR"]).pane(Folders), "Dossiers");
        assert_eq!(resolve(&["en-GB", "de-DE"]).pane(PaneLabel::Read), "Read");
        assert_eq!(resolve(&["de-DE", "en-GB"]).pane(PaneLabel::Read), "Gelesen");
    }

    #[test]
    fn refresh_command_keeps_its_access_key_when_the_display_language_changes() {
        assert_eq!(resolve(&["en-US"]).refresh_menu(), "Check mail (&R)");
        assert_eq!(resolve(&["es-ES"]).refresh_menu(), "Comp&robar correo");
        assert_eq!(resolve(&["zz"]).refresh_menu(), "Check mail (&R)");
    }

    #[test]
    fn windows_menu_keeps_a_real_mnemonic_and_literal_ampersands() {
        assert_eq!(menu_caption("Settings", 's'), "&Settings");
        assert_eq!(
            menu_caption("Run Email in the background", 'b'),
            "Run Email in the &background"
        );
        assert_eq!(menu_caption("Read & write", 'w'), "Read && &write");
        assert_eq!(menu_caption("設定", 's'), "&設定");
    }

    #[test]
    fn settings_distinguish_registration_liveness_and_transfer_state() {
        use super::super::service::State;
        use PaneLabel::*;
        for (enabled, running, label) in [
            (true, true, OnRunning),
            (false, true, OffRunning),
            (true, false, OnStopped),
            (false, false, Off),
        ] {
            let state = State {
                enabled,
                running,
                failed: false,
                more: false,
            };
            assert_eq!(worker_menu(Some(&state)), (label, SyncNow));
        }
        let mut s = State {
            enabled: true,
            running: true,
            failed: false,
            more: true,
        };
        assert_eq!(worker_menu(Some(&s)), (MoreAvailable, ContinueSync));
        s.failed = true;
        assert_eq!(worker_menu(Some(&s)), (SyncFailure, Retry));
        assert_eq!(worker_menu(None), (ReadFailure, Retry));
    }

    #[test]
    fn every_sdk_key_has_the_same_caption_as_direct_lookup() {
        let actual = resolve(&["de-DE", "en-US"]);
        assert_eq!(actual.pane(PaneLabel::Unread), "Ungelesen");
        assert_eq!(actual.pane(PaneLabel::Read), "Gelesen");
        for key in PaneLabel::ALL {
            assert_eq!(actual.pane(key), key.label(&["de", "en"]));
        }
    }

    #[test]
    fn invalid_utf16_entry_does_not_shadow_the_next_choice() {
        let mut list = vec![0xd800, 0];
        list.extend("fr-CA".encode_utf16());
        list.extend([0, 0]);
        assert_eq!(
            Catalogs::from_ids(&ordered_ids(&list, 2)).pane(Folders),
            "Dossiers"
        );
        // An invalid OS buffer, unlike an invalid individual tag, should not
        // produce a partial preference list.
        for (data, count) in [
            (&list[..list.len() - 1], 2),
            (&list[..], 1),
            (&[0, 0][..], 0),
        ] {
            assert_eq!(
                Catalogs::from_ids(&ordered_ids(data, count)).pane(Folders),
                "Folders"
            );
        }
    }
}
