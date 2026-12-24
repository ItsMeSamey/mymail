//! Map platform locale preferences to the shared translation catalog IDs.

/// No translated first-use account-file action exists in the selected Mail catalog.
pub(crate) const OPEN_ACCOUNT_FILE: &str = "Open existing mail database";
pub(crate) const ADD_IMAP: &str = "Set up read-only IMAP";
pub(crate) const IMAP_NOTICE: &str = "For TLS, fill in either a PREAUTH label or a username and app password. Save stores sign-in in the system password store. Only Check mail uses it. No sending.";
pub(crate) const IMAP_MANAGE: &str = "Manage IMAP sign-in";
pub(crate) const IMAP_CHANGE: &str = "Enter the same username and a new app password. Removing sign-in keeps local mail but requires a new profile to sign in again.";

mod stock {
    include!(concat!(env!("OUT_DIR"), "/stock_labels.rs"));
}

/// Stock resource slots from the same component checkout as the visible UI.
#[derive(Clone, Copy)]
pub(crate) enum StockLabel {
    CopyAddress, CopyNameAndAddress, MessageTo, UnknownRecipient,
    Inbox, Outbox, EmptyFolders, EmptyMessages, ReplyHeader, ReplyHeaderWithDate,
    ComposeTitle, ReplyTitle, ComposeMessageTo, FolderNotSynced, SenderAboveSubject, UnknownSender, PreviewLines,
    DateTimeFormat, DateContextual, DateFull, DateIso, EncryptedPreview, ShowCorrespondentNames,
    ComposerReplyTo, ExpandReplyTo,
    SortDate, SortEarliest, SortLatest,
    AutoSelectFolder, NoFolderSelected, FolderNotFound,
    SortBy, SortArrival,
    SortUnread, SortStarred, SortUnreadFirst, SortUnreadLast, SortStarredFirst, SortStarredLast,
    ChooseAccount,
    SortSubject, SortSubjectAlpha, SortSubjectReverseAlpha,
    PreviousPage, NextPage,
    SortAttachment, SortAttachmentsFirst, SortAttachmentsLast,
    SortSender, SortSenderAlpha, SortSenderReverseAlpha,
    QuoteStyle, QuotePrefix, QuoteHeader, QuoteSeparator, QuoteFrom, QuoteDate, QuoteTo, QuoteCc, QuoteSubject,
    ReaderTo, ReaderExtraPrefix, ReaderMe,
    Forward, ForwardTitle, SourceUnavailable, ReadReceipt, FolderUnreadCount, FolderStarredCount, CopyAction, CopyLinkAddress,
    ShowHeaders, HeaderLoadError, CopyLinkEmail, CopyLinkText,
}

impl StockLabel {
    pub(crate) fn label(self, ids: &[&str]) -> &'static str {
        StockSlot(self as usize).label(ids)
    }
}

#[derive(Clone, Copy)]
pub(crate) struct StockSlot(usize);

impl StockSlot {
    pub(crate) fn label(self, ids: &[&str]) -> &'static str {
        ids.iter().find_map(|id| stock::lookup(id, self.0)).unwrap_or(stock::DEFAULT[self.0])
    }
}

pub(crate) fn format_reader_to(template: &str, names: &str) -> String {
    let (before, after) = template.split_once("%s").expect("validated recipient template");
    let mut text = String::with_capacity(before.len() + names.len() + after.len());
    text.push_str(before);
    text.push_str(names);
    text.push_str(after);
    text
}

#[cfg(test)]
pub(crate) fn reader_to(ids: &[&str], names: &str) -> String {
    format_reader_to(StockLabel::ReaderTo.label(ids), names)
}

pub(crate) trait SortFieldLabels {
    fn label(self) -> StockLabel;
    fn direction_label(self, order: crate::store::DateOrder) -> StockSlot;
    fn direction_labels(self, ids: &[&str]) -> [&'static str; 2];
}

impl SortFieldLabels for crate::store::SortField {
    fn label(self) -> StockLabel {
        match self {
            Self::Date => StockLabel::SortDate,
            Self::Arrival => StockLabel::SortArrival,
            Self::Subject => StockLabel::SortSubject,
            Self::Sender => StockLabel::SortSender,
            Self::Unread => StockLabel::SortUnread,
            Self::Starred => StockLabel::SortStarred,
            Self::Attachment => StockLabel::SortAttachment,
        }
    }

    fn direction_label(self, order: crate::store::DateOrder) -> StockSlot {
        let pair = match self {
            Self::Date | Self::Arrival => stock::SORT_TIME,
            Self::Subject => stock::SORT_SUBJECT,
            Self::Sender => stock::SORT_SENDER,
            Self::Unread => stock::SORT_UNREAD,
            Self::Starred => stock::SORT_STARRED,
            Self::Attachment => stock::SORT_ATTACHMENT,
        };
        // LatestFirst denotes the default group first (A–Z / flagged / unread), but the newest date first.
        let by_time = matches!(self, Self::Date | Self::Arrival);
        let descending = matches!(order, crate::store::DateOrder::LatestFirst) == by_time;
        StockSlot(pair[descending as usize])
    }

    fn direction_labels(self, ids: &[&str]) -> [&'static str; 2] {
        use crate::store::DateOrder::{EarliestFirst, LatestFirst};
        [LatestFirst, EarliestFirst].map(|order| self.direction_label(order).label(ids))
    }
}

pub(crate) trait InboxSortFeedback {
    /// Feedback for an accepted user action. A change to an inactive field's
    /// remembered direction doesn't reorder the visible Inbox.
    fn direction_feedback_after(self, previous: Self) -> Option<StockSlot>;
}

impl InboxSortFeedback for crate::store::InboxSort {
    fn direction_feedback_after(self, previous: Self) -> Option<StockSlot> {
        let active = (self.field(), self.order());
        (active != (previous.field(), previous.order())).then(|| active.0.direction_label(active.1))
    }
}

impl crate::calendar::InboxDateFormat {
    pub(crate) fn label(self, ids: &[&str]) -> &'static str {
        match self {
            Self::Contextual => StockLabel::DateContextual,
            Self::Full => StockLabel::DateFull,
            Self::Iso => StockLabel::DateIso,
        }.label(ids)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct FolderNames {
    pub(crate) inbox: &'static str,
    pub(crate) outbox: &'static str,
}

impl FolderNames {
    pub(crate) fn from_ids(ids: &[&str]) -> Self {
        Self { inbox: StockLabel::Inbox.label(ids), outbox: StockLabel::Outbox.label(ids) }
    }
}

/// Full counts describe an expanded folder option, never its name.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct FolderCountLabels {
    unread: &'static str,
    starred: &'static str,
}

impl FolderCountLabels {
    pub(crate) fn from_ids(ids: &[&str]) -> Self {
        Self { unread: StockLabel::FolderUnreadCount.label(ids), starred: StockLabel::FolderStarredCount.label(ids) }
    }

    pub(crate) fn description(self, unread: Option<u64>, starred: Option<u64>,
        mut number: impl FnMut(u64) -> String) -> Option<String> {
        let mut out = String::new();
        for (count, template) in [(unread, self.unread), (starred, self.starred)] {
            let Some(count) = count.filter(|&n| n != 0) else { continue };
            let (before, after) = template.split_once("%1$d").expect("validated count placeholder");
            if !out.is_empty() { out.push_str(", "); }
            out.push_str(before);
            out.push_str(&number(count));
            out.push_str(after);
        }
        (!out.is_empty()).then_some(out)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct EmptyLabels {
    pub(crate) folders: &'static str,
    pub(crate) messages: &'static str,
    pub(crate) not_synced: &'static str,
}

impl EmptyLabels {
    pub(crate) fn from_ids(ids: &[&str]) -> Self {
        Self {
            folders: StockLabel::EmptyFolders.label(ids), messages: StockLabel::EmptyMessages.label(ids),
            not_synced: StockLabel::FolderNotSynced.label(ids),
        }
    }
}

pub(crate) fn sender_copy_label(copy: crate::reader_envelope::SenderCopy, ids: &[&str]) -> &'static str {
    use crate::reader_envelope::SenderCopy;
    match copy {
        SenderCopy::Address => StockLabel::CopyAddress,
        SenderCopy::NameAndAddress => StockLabel::CopyNameAndAddress,
    }.label(ids)
}

/// A static catalog entry; both sync's readability check and native projection
/// use the same string (including its byte length at the renderer's output cap).
pub(crate) fn reader_image_label() -> &'static str {
    #[cfg(not(feature = "legacy-ui"))]
    { "Image" }
    #[cfg(feature = "legacy-ui")]
    {
        static LABEL: std::sync::OnceLock<&'static str> = std::sync::OnceLock::new();
        LABEL.get_or_init(crate::host::reader_image_label)
    }
}

pub(crate) fn append_preference(ids: &mut Vec<String>, locale: &str) {
    let Some(id) = preferred_id(locale) else { return };
    // These regional catalogs have a language-only catalog in the SDK too.
    // Try both before looking up a caption in the next preferred language.
    let parent = match id.as_str() {
        "en-GB" => Some("en"),
        "pt-BR" | "pt-PT" => Some("pt"),
        "ta-IN" => Some("ta"),
        "nb-NO" => Some("nb"),
        _ => None,
    };
    if !ids.contains(&id) {
        ids.push(id);
    }
    if let Some(parent) = parent {
        if !ids.iter().any(|id| id == parent) {
            ids.push(parent.into());
        }
    }
}

fn preferred_id(locale: &str) -> Option<String> {
    let (tag, modifier) = locale.split_once('@').unwrap_or((locale, ""));
    let mut parts = tag.split('.').next()?.split(['_', '-']);
    let lang = parts.next()?.to_ascii_lowercase();
    if matches!(lang.as_str(), "c" | "posix") {
        return Some("en".into());
    }
    // A POSIX keyword such as @collation=stroke does not select a writing system.
    let mut script = if modifier.contains('=') { String::new() } else { modifier.to_ascii_lowercase() };
    let mut region = String::new();
    let mut language_only = true;
    for part in parts.take_while(|part| part.len() != 1) {
        language_only = false;
        if part.len() == 4 {
            script = part.to_ascii_lowercase();
        } else if part.len() == 2 {
            region = part.to_ascii_uppercase();
        }
    }
    let id = match lang.as_str() {
        "zh" => match (script.as_str(), region.as_str()) {
            ("", "") if language_only => "zh-CN",
            ("hant", _) | ("", "TW" | "HK" | "MO") => "zh-TW",
            ("hans", _) | ("", "CN" | "SG" | "MY") => "zh-CN",
            _ => return None,
        },
        "sr" if !matches!(script.as_str(), "" | "cyrillic" | "cyrl") => return None,
        "pt" if region == "BR" => "pt-BR",
        "pt" => "pt-PT",
        "ta" => "ta-IN",
        "nb" if region == "NO" => "nb-NO",
        "en" if region == "GB" => "en-GB",
        _ => return Some(lang),
    };
    Some(id.into())
}

#[cfg(test)]
mod tests {
    use super::{append_preference, preferred_id, InboxSortFeedback as _, SortFieldLabels as _};

    #[test]
    fn header_action_and_load_error_follow_separate_stock_fallbacks() {
        use super::StockLabel::{HeaderLoadError, ShowHeaders};
        let ids = &["hi", "fr"];
        assert_eq!(ShowHeaders.label(ids), "हैडर दिखाएं");
        assert_eq!(HeaderLoadError.label(ids), "Une erreur est survenue lors du chargement des données");
        assert_eq!(ShowHeaders.label(&[]), "Show headers");
    }

    #[test]
    fn link_copy_uses_its_own_localized_caption() {
        use super::StockLabel::{CopyAction, CopyLinkAddress, CopyLinkEmail};
        let ids = &["ast", "fr"];
        assert_eq!(CopyAction.label(ids), "Copiar");
        assert_eq!(CopyLinkEmail.label(ids), "Copier l’adresse dans le presse-papiers");
        assert_eq!(CopyLinkEmail.label(&[]), "Copy address to clipboard");
        assert_eq!(CopyLinkAddress.label(ids), "Copier le lien dans le presse-papiers");
        assert_eq!(CopyLinkAddress.label(&["ka"]), "ბმულის კოპირება ასლთსათავსში");
        assert_eq!(CopyLinkAddress.label(&["ast"]), "Copy link to clipboard");
    }

    #[test]
    fn app_captions_fill_individual_missing_slots() {
        use super::StockLabel::{CopyAction, ReplyHeader, QuoteHeader};
        assert_eq!(CopyAction.label(&["ast", "fr"]), "Copiar");
        assert_eq!(ReplyHeader.label(&["ast", "bs"]), "%a je napisao:");
        assert_eq!(super::reader_to(&["bs"], "Lou"), "za Lou");
        let mut ids = Vec::new();
        for locale in ["nb_NO.UTF-8", "fr"] { append_preference(&mut ids, locale); }
        let ids: Vec<_> = ids.iter().map(String::as_str).collect();
        assert_eq!(ids, ["nb-NO", "nb", "fr"]);
        assert_eq!(QuoteHeader.label(&ids), "Toptekst (som Outlook)");
        assert_eq!(CopyAction.label(&ids), "Kopier");
    }

    #[test]
    fn compact_reader_uses_the_localized_template_without_reformatting_names() {
        use super::StockLabel::{ReaderExtraPrefix, ReaderMe};
        let name = "%s, 지우";
        assert_eq!(super::reader_to(&["pt", "ko"], name), "%s, 지우에게");
        assert_eq!(super::reader_to(&["en"], name), "to %s, 지우");
        assert_eq!(ReaderExtraPrefix.label(&["gd"]), "⁊");
        assert_eq!(ReaderMe.label(&["xx", "he"]), "אני");
        assert_eq!(super::reader_to(&["fr"], "Lou"), "à Lou");
    }

    #[test]
    fn quote_choices_and_header_fields_use_the_original_mail_strings() {
        use super::StockLabel::*;
        let slots = [QuoteStyle, QuotePrefix, QuoteHeader, QuoteSeparator, QuoteFrom, QuoteDate, QuoteTo, QuoteCc, QuoteSubject];
        assert_eq!(slots.map(|s| s.label(&[])), ["Reply quoting style", "Prefix (like Gmail)", "Header (like Outlook)",
            "-------- Original Message --------", "From:", "Sent:", "To:", "Cc:", "Subject:"]);
        // Missing Portuguese keys yield to the next requested catalog. Keep its punctuation, not an English colon.
        assert_eq!(slots.map(|s| s.label(&["pt", "fr"])), ["Style de réponse avec citation", "En préfixe (comme Gmail)",
            "En en-tête (comme Outlook)", "-------- Courriel initial --------", "De :", "Envoyé :", "À :", "Cc :", "Objet :"]);
        assert_eq!(QuoteHeader.label(&["ca"]), "Capçalera (com a l'Outlook)");
        assert_eq!(QuoteFrom.label(&["pt", "ar"]), "مِن :");
    }

    #[test]
    fn read_receipt_is_the_localized_message_action_not_the_removed_account_setting() {
        use super::StockLabel::ReadReceipt;
        assert_eq!(ReadReceipt.label(&["pt", "fr"]), "Accusé de lecture");
        assert_eq!(ReadReceipt.label(&["en", "fr"]), "Read receipt");
        assert_eq!(ReadReceipt.label(&["ar"]), "اشعار قراءة");
    }

    #[cfg(feature = "legacy-ui")]
    #[test]
    fn compose_and_reply_editor_titles_are_not_the_menu_commands() {
        use super::StockLabel::{ComposeTitle, ReplyTitle};
        use smallthingz_native_ui::mail::draft_labels::DraftLabel;
        let ids = &["x-missing", "ru"];
        assert_eq!(DraftLabel::Compose.label(ids), "Создать");
        assert_eq!((ComposeTitle.label(ids), ReplyTitle.label(ids)), ("Новое", "Ответ"));
        assert_eq!((ComposeTitle.label(&[]), ReplyTitle.label(&[])), ("Compose", "Reply"));
    }

    #[test]
    fn participant_compose_action_falls_back_per_key_not_per_editor_title() {
        use super::StockLabel::{ComposeMessageTo, ComposeTitle};
        let ids = &["hr", "fr"];
        assert_eq!(ComposeTitle.label(ids), "Sastavi"); // Croatian supplies the editor title only.
        assert_eq!(ComposeMessageTo.label(ids), "Rédiger un courriel pour");
        assert_eq!(ComposeMessageTo.label(&["hr"]), "Compose message to");
        assert_eq!(ComposeMessageTo.label(&["en", "fr"]), "Compose message to");
    }

    #[test]
    fn outbound_reply_to_and_disclosure_fall_back_independently() {
        use super::StockLabel::{ComposerReplyTo, ExpandReplyTo};
        assert_eq!((ComposerReplyTo.label(&[]), ExpandReplyTo.label(&[])), ("Reply to", "Expand"));
        let ids = &["pt", "fr"];
        assert_eq!((ComposerReplyTo.label(ids), ExpandReplyTo.label(ids)), ("Répondre à", "Expandir"));
    }

    #[test]
    fn correspondent_setting_uses_the_first_available_stock_translation() {
        use super::StockLabel::ShowCorrespondentNames;
        assert_eq!(ShowCorrespondentNames.label(&["pt", "ar", "fr"]), "أظهر أسماء مُراسِليك");
        assert_eq!(ShowCorrespondentNames.label(&["fr"]), "Afficher le nom des correspondants");
        assert_eq!(ShowCorrespondentNames.label(&["pt", "ta"]), "Show correspondent names");
    }

    #[test]
    fn sender_order_setting_and_missing_sender_fall_back_independently() {
        use super::StockLabel::{SenderAboveSubject, UnknownSender};
        for (ids, option, missing) in [
            (&["hr", "fr"][..], "Korespodent iznad subjekta", "<L’expéditeur est inconnu>"),
            (&["he"], "שם השולח מעל הנושא", "<שולח לא מוכר>"),
            (&["en", "fr"], "Correspondent above subject", "<Unknown Sender>"),
            (&[], "Correspondent above subject", "<Unknown Sender>"),
        ] {
            assert_eq!((SenderAboveSubject.label(ids), UnknownSender.label(ids)), (option, missing));
        }
    }

    #[test]
    fn choose_account_uses_the_localized_stock_picker_title() {
        use super::StockLabel::ChooseAccount;
        assert_eq!(ChooseAccount.label(&["pt", "ar"]), "إختر حساب");
        assert_eq!(ChooseAccount.label(&["en", "de"]), "Choose Account");
        assert_eq!(ChooseAccount.label(&["he"]), "בחר חשבון");
    }

    #[test]
    fn auto_select_folder_and_none_fall_back_per_key() {
        use super::StockLabel::{AutoSelectFolder, NoFolderSelected};
        let labels = |ids: &[&str]| [AutoSelectFolder, NoFolderSelected].map(|key| key.label(ids));
        assert_eq!(labels(&["ar", "fr"]), ["تحديد المجلد تلقائيًا", "بدون"]);
        assert_eq!(labels(&["pt", "ta"]), ["Auto-select folder", "None"]);
        assert_eq!(super::StockLabel::FolderNotFound.label(&["pt", "ar"]), "المجلد غير موجود");
        assert_eq!(super::StockLabel::FolderNotFound.label(&[]), "Folder not found");
    }

    #[test]
    fn nonchronological_pages_name_pages_not_older_mail() {
        use super::StockLabel::{NextPage, PreviousPage};
        assert_eq!([PreviousPage, NextPage].map(|label| label.label(&["ar", "fr"])), ["Previous", "Next"]);
    }

    #[test]
    fn android_direction_pairs_follow_desktop_group_order_without_changing_the_resource_key() {
        use crate::store::{DateOrder::*, SortField::*};
        use super::StockLabel::*;
        for (field, normal, reversed) in [
            (Date, SortLatest, SortEarliest), (Arrival, SortLatest, SortEarliest),
            (Subject, SortSubjectAlpha, SortSubjectReverseAlpha), (Sender, SortSenderAlpha, SortSenderReverseAlpha),
            (Unread, SortUnreadFirst, SortUnreadLast), (Starred, SortStarredFirst, SortStarredLast),
            (Attachment, SortAttachmentsFirst, SortAttachmentsLast),
        ] {
            assert_eq!(field.direction_label(LatestFirst).0, normal as usize);
            assert_eq!(field.direction_label(EarliestFirst).0, reversed as usize);
        }
    }

    #[test]
    fn sort_feedback_uses_the_accepted_visible_pair_not_an_inactive_preference() {
        use crate::store::{DateOrder::EarliestFirst, InboxSort, SortField::{Arrival, Date, Subject}};
        let date = InboxSort::default();
        let hidden = date.choose(Subject).with_order(EarliestFirst).choose(Date);
        assert_ne!(date, hidden);
        assert!(hidden.direction_feedback_after(date).is_none());
        let reverse = hidden.with_order(EarliestFirst);
        assert_eq!(reverse.direction_feedback_after(hidden).unwrap().label(&["en"]),
            Date.direction_label(EarliestFirst).label(&["en"]));
        let arrival = date.choose(Arrival);
        // Arrival and Date share caption text; changing the criterion is still a real action.
        assert_eq!(arrival.direction_feedback_after(date).unwrap().label(&["en"]),
            Date.direction_label(date.order()).label(&["en"]));
        assert!(arrival.direction_feedback_after(arrival).is_none());
    }

    #[test]
    fn folder_descriptions_omit_unknown_and_zero_and_keep_the_full_count() {
        let labels = super::FolderCountLabels::from_ids(&["fr", "en"]);
        let num = |v: u64| v.to_string();
        assert!(labels.description(None, Some(0), |_| panic!("no count")).is_none());
        assert_eq!(labels.description(Some(4), None, num).as_deref(), Some("4 unread"));
        assert_eq!(labels.description(Some(0), Some(1001), num).as_deref(), Some("1001 starred"));
        assert_eq!(labels.description(Some(i32::MAX as u64 + 1), None, num).as_deref(), Some("2147483648 unread"));
        assert_eq!(labels.description(Some(1000), Some(1001), |n| (if n == 1000 { "١٠٠٠" } else { "١٠٠١" }).into()).as_deref(),
            Some("١٠٠٠ unread, ١٠٠١ starred"));
    }

    #[test]
    fn subject_sort_names_use_stock_directions_and_locale_fallback() {
        use crate::store::{DateOrder::{EarliestFirst, LatestFirst}, SortField::Subject};
        let labels = |ids: &[&str]| [Subject.label(), Subject.direction_label(LatestFirst),
            Subject.direction_label(EarliestFirst)].map(|label| label.label(ids));
        assert_eq!(labels(&["ta"]), ["Subject", "Subject alphabetical", "Subject reverse alphabetical"]);
        assert_eq!(labels(&["pt", "ar"]), ["العنوان", "حسب المواضيع أبجديا", "حسب الأبجدية العكسية للمواضيع"]);
        assert_eq!(labels(&["fr"]), ["Objet", "Objet de A à Z", "Objet de Z à A"]);
    }

    #[test]
    fn sender_sort_uses_the_stock_direction_labels_for_each_locale() {
        use crate::store::{DateOrder::{EarliestFirst, LatestFirst}, SortField::Sender};
        let labels = |ids: &[&str]| [Sender.label(), Sender.direction_label(LatestFirst),
            Sender.direction_label(EarliestFirst)].map(|label| label.label(ids));
        assert_eq!(labels(&["ta"]), ["Sender", "Sender alphabetical", "Sender reverse alphabetical"]);
        assert_eq!(labels(&["pt", "ar"]), ["المُرسِل", "حسب المرسلون أبجديا", "المرسل عكس الترتيب الأبجدي"]);
        assert_eq!(labels(&["fr"]), ["Expéditeur", "Expéditeur de A à Z", "Expéditeur de Z à A"]);
    }

    #[test]
    fn attachment_sort_names_match_the_actual_group_direction() {
        use crate::store::{DateOrder::{EarliestFirst, LatestFirst}, SortField::Attachment};
        let captions = |ids: &[&str]| [Attachment.label(), Attachment.direction_label(LatestFirst),
            Attachment.direction_label(EarliestFirst)].map(|label| label.label(ids));
        assert_eq!(captions(&["ta"]), ["Attachments", "Messages with attachments first", "Messages without attachments first"]);
        assert_eq!(captions(&["pt", "fr"]), ["Fichiers joints", "Courriels avec des fichiers joints en premier",
            "Courriels sans fichiers joints en premier"]);
    }

    #[test]
    fn flag_sort_captions_name_the_group_that_comes_first() {
        use crate::store::{DateOrder::{EarliestFirst, LatestFirst}, SortField::{Starred, Unread}};
        let captions = |field: crate::store::SortField, ids: &[&str]| {
            [field.label(), field.direction_label(LatestFirst), field.direction_label(EarliestFirst)].map(|label| label.label(ids))
        };
        assert_eq!(captions(Unread, &["ta"]), ["Read/unread", "Unread messages first", "Read messages first"]);
        assert_eq!(captions(Starred, &["pt"]), ["Star", "Starred messages first", "Unstarred messages first"]);
        assert_eq!(captions(Unread, &["pt", "ar"]), ["مقروء/غير مقروء", "الرسائل غير المقروءة أولا", "الرسائل المقروءة أولا"]);
        assert_eq!(captions(Starred, &["pt", "fr"]), ["Étoile", "Courriels étoilés en premier", "Courriels sans étoile en premier"]);
    }

    #[test]
    fn arrival_sort_uses_stock_menu_labels_and_ordered_locales() {
        use super::StockLabel::{SortArrival, SortBy, SortDate};
        let labels = |ids: &[&str]| [SortBy, SortDate, SortArrival].map(|key| key.label(ids));
        assert_eq!(labels(&["pt", "ar"]), ["رتب مستخدمًا…", "التاريخ", "وصول"]);
        assert_eq!(labels(&["ta"]), ["Sort by…", "Date", "Arrival"]);
    }

    #[test]
    fn date_sort_menu_and_directions_use_stock_action_labels_not_date_format_choices() {
        use super::StockLabel::{SortDate, SortEarliest, SortLatest};
        let labels = |ids: &[&str]| [SortDate, SortEarliest, SortLatest].map(|key| key.label(ids));
        assert_eq!(labels(&["pt", "ar"]), ["التاريخ", "الرسائل القديمة أولًا", "الرسائل الجديدة أولًا"]);
        assert_eq!(labels(&["ta"]), ["Date", "Earliest messages first", "Latest messages first"]);
    }

    #[test]
    fn inbox_date_choices_use_ordered_stock_captions_not_translated_storage_keys() {
        use crate::calendar::InboxDateFormat;
        for (ids, title, choices) in [
            (&["br", "fr"][..], "Format de la date et de l’heure", ["Contextuel", "Leun", "ISO"]),
            (&["he"], "תבנית תאריך/שעה", ["תלוי הקשר", "מלא", "ISO"]),
            (&["en", "de"], "Date/Time Format", ["Contextual", "Full", "ISO"]),
        ] {
            assert_eq!(super::StockLabel::DateTimeFormat.label(ids), title);
            assert_eq!(InboxDateFormat::ALL.map(|mode| mode.label(ids)), choices);
        }
    }

    #[test]
    fn preview_lines_uses_the_stock_preference_caption() {
        use super::StockLabel::PreviewLines;
        assert_eq!(PreviewLines.label(&["missing", "fr"]), "Lignes dʼaperçu");
        assert_eq!(PreviewLines.label(&["he", "fr"]), "קווי תצוגה מקדימה");
        assert_eq!(PreviewLines.label(&[]), "Preview lines");
    }

    #[test]
    fn sender_copy_uses_the_requested_caption_and_ordered_locale_fallback() {
        use crate::reader_envelope::SenderCopy::{Address, NameAndAddress};
        assert_eq!(super::sender_copy_label(Address, &["hr", "fr"]), "Copier l’adresse courriel");
        assert_eq!(super::sender_copy_label(Address, &["ca"]), "Copia l'adreça de correu");
        assert_eq!(super::sender_copy_label(Address, &["he"]), r#"העתק כתובת דוא"ל"#);
        assert_eq!(super::sender_copy_label(NameAndAddress, &["hr"]), "Copy name and email address");
        assert_eq!(super::sender_copy_label(Address, &["en", "fr"]), "Copy email address");
    }

    #[test]
    fn missing_empty_state_translations_use_the_english_resource() {
        let english = super::EmptyLabels { folders: "No folders", messages: "No messages", not_synced: "Not synced yet" };
        for ids in [&["x-test-missing"][..], &["x-test-missing", "en"], &["en", "fr"], &[]] {
            assert_eq!(super::EmptyLabels::from_ids(ids), english);
        }
    }

    #[test]
    fn folder_names_follow_selected_catalogs_and_fallback_order() {
        for (ids, inbox, outbox) in [
            (&["fr"][..], "Boîte de réception", "Boîte d’envoi"),
            (&["de"], "Posteingang", "Postausgang"),
            (&["he"], "דואר נכנס", "דואר יוצא"),
            (&["zz"], "Inbox", "Outbox"),
            (&["pt", "fr"], "Boîte de réception", "Boîte d’envoi"),
            (&["en", "de"], "Inbox", "Outbox"),
        ] {
            assert_eq!(super::FolderNames::from_ids(ids), super::FolderNames { inbox, outbox });
        }
    }

    #[test]
    fn outgoing_row_captions_use_stock_punctuation_and_per_resource_fallback() {
        use super::StockLabel::{MessageTo, UnknownRecipient};
        for (ids, prefix, empty) in [
            (&["fr"][..], "À :", "<Le destinataire est inconnu>"),
            (&["hr", "de"], "Za:", "<Unbekannter Empfänger>"),
            (&["en", "de"], "To:", "<Unknown Recipient>"),
            (&["zh_CN"], "收件人：", "<未知收件人>"),
            (&["he"], "אל:", "<נמען לא מוכר>"),
            (&[], "To:", "<Unknown Recipient>"),
        ] {
            assert_eq!((MessageTo.label(ids), UnknownRecipient.label(ids)), (prefix, empty));
        }
    }

    #[cfg(feature = "legacy-ui")]
    #[test]
    fn regional_catalog_inherits_missing_captions_before_the_next_language() {
        use smallthingz_native_ui::mail::draft_labels::DraftLabel;

        let mut ids = Vec::new();
        for locale in ["ta_IN.UTF-8", "ta", "de_DE.UTF-8"] {
            append_preference(&mut ids, locale);
        }
        let ids: Vec<_> = ids.iter().map(String::as_str).collect();
        assert_eq!(ids, ["ta-IN", "ta", "de"]);
        assert_eq!(DraftLabel::Back.label(&ids), "பின்");
        assert_eq!(DraftLabel::Compose.label(&ids), "எழுது");
    }

    #[cfg(feature = "legacy-ui")]
    #[test]
    fn neutral_chinese_keeps_the_system_language_on_inbox_and_compose() {
        use smallthingz_native_ui::mail::{draft_labels::DraftLabel, pane_labels::PaneLabel};

        for (locale, folder, compose) in [
            ("zh", "文件夹", "撰写"),
            ("zh.UTF-8@collation=pinyin", "文件夹", "撰写"),
            ("zh-u-nu-hanidec", "文件夹", "撰写"),
            ("zh_HK.UTF-8@collation=stroke", "信件匣", "新郵件"),
            ("zh-Hant-CN", "信件匣", "新郵件"),
            ("zh-Latn-CN", "Ordner", "Verfassen"),
            ("zh-yue", "Ordner", "Verfassen"),
        ] {
            let mut ids = Vec::new();
            for tag in [locale, "de", "en"] { append_preference(&mut ids, tag); }
            let ids: Vec<_> = ids.iter().map(String::as_str).collect();
            assert_eq!((PaneLabel::Folders.label(&ids), DraftLabel::Compose.label(&ids)), (folder, compose), "{locale}");
        }
    }

    #[test]
    fn normalizes_glib_and_scripted_tags() {
        for (tag, id) in [
            ("zh_HK.UTF-8", "zh-TW"), ("zh-Hans-TW", "zh-CN"),
            ("zh-Hant-SG", "zh-TW"), ("pt_BR.UTF-8", "pt-BR"),
            ("pt-BR-u-nu-latn", "pt-BR"), ("zh-TW-u-nu-latn", "zh-TW"),
            ("de_AT", "de"), ("C.UTF-8", "en"),
        ] {
            assert_eq!(preferred_id(tag).as_deref(), Some(id));
        }
        assert_eq!(preferred_id("sr_RS.UTF-8@latin"), None);
        assert_eq!(preferred_id("zh-Latn-CN"), None);
    }
}
