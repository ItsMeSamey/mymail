//! Reader attachment presentation from a resolved reader snapshot, not MIME.
//! The host owns localization, image loading and live action revalidation.

use super::display::{attachment_size_display, filename_or_default, size_display, SizeDisplay};

#[derive(Clone, Copy, Debug)]
pub struct AttachmentLabels<'a> {
    pub unnamed: &'a str,
    pub encrypted: &'a str,
    pub unavailable: &'a str,
    pub locked_detail: &'a str,
    pub unlock: &'a str,
    pub save: &'a str,
    pub download: &'a str,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AttachmentIcon {
    File,
    Image,
    Lock,
    Unlock,
    Download,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AttachmentAction {
    Open,
    Save,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct IconAction<'a> {
    pub icon: AttachmentIcon,
    pub label: &'a str,
    pub action: AttachmentAction,
}

fn title<'a>(name: Option<&'a str>, encrypted: bool, labels: AttachmentLabels<'a>) -> &'a str {
    if encrypted && name.is_some() {
        labels.encrypted
    } else {
        filename_or_default(name, labels.unnamed)
    }
}

/// Derived from the resolved AttachmentUiItem, not its declared MIME type.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AttachmentCardKind {
    Image,
    File,
    Unavailable,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct AttachmentCardRow<'a> {
    pub title: &'a str,
    pub detail: &'a str,
    pub icon: AttachmentIcon,
    /// UI availability only; the original object's actions are checked at dispatch.
    pub can_open: bool,
    /// The independent image target uses the row title as its accessible name.
    pub preview_open_label: Option<&'a str>,
    pub accessory_action: Option<IconAction<'a>>,
    pub accessory_size: Option<&'a str>,
}

pub fn attachment_card_row<'a>(
    kind: AttachmentCardKind,
    name: Option<&'a str>,
    formatted_size: &'a str,
    encrypted: bool,
    labels: AttachmentLabels<'a>,
) -> AttachmentCardRow<'a> {
    let image = kind == AttachmentCardKind::Image;
    let available = kind != AttachmentCardKind::Unavailable;
    let title = title(name, encrypted && available, labels);
    AttachmentCardRow {
        title,
        detail: if available { formatted_size } else { labels.unavailable },
        icon: if image { AttachmentIcon::Image } else { AttachmentIcon::File },
        can_open: available,
        preview_open_label: image.then_some(title),
        accessory_action: available.then_some(if encrypted {
            IconAction {
                icon: AttachmentIcon::Lock,
                label: labels.encrypted,
                action: AttachmentAction::Open,
            }
        } else {
            IconAction {
                icon: AttachmentIcon::Download,
                label: labels.download,
                action: AttachmentAction::Save,
            }
        }),
        accessory_size: (!available && !formatted_size.chars().all(kotlin_whitespace))
            .then_some(formatted_size),
    }
}

fn kotlin_whitespace(ch: char) -> bool {
    // Character.isWhitespace || Character.isSpaceChar on Android/JVM.
    (ch.is_whitespace() && ch != '\u{0085}') || matches!(ch, '\u{001c}'..='\u{001f}')
}

/// Content that has not downloaded can still be actionable. The host supplies
/// the result of its nonempty-URI check, not an inferred download state.
pub fn has_reader_actions(is_unavailable: bool, has_uri: bool) -> bool {
    !is_unavailable && has_uri
}

/// Sheet affordances, not permission to act on a previously captured object.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SheetAction {
    Unavailable,
    Open,
    Unlock,
}

impl SheetAction {
    pub fn for_row(actionable: bool, locked: bool) -> Self {
        match (actionable, locked) {
            (false, _) => Self::Unavailable,
            (true, false) => Self::Open,
            (true, true) => Self::Unlock,
        }
    }

    pub fn directory_target(self, inline: bool) -> bool {
        self == Self::Open && !inline
    }
}

#[derive(Clone, Copy, Debug)]
pub struct ReaderAttachment<'a> {
    pub name: Option<&'a str>,
    pub size: i64,
    pub inline: bool,
    pub has_reader_actions: bool,
}

/// Both lists come from the same current message. Retain the original objects
/// for action binding, and revalidate the reader owner on dispatch.
#[derive(Clone, Copy, Debug)]
pub struct ReaderAttachments<'a> {
    pub ordinary: &'a [ReaderAttachment<'a>],
    pub extra: &'a [ReaderAttachment<'a>],
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AttachmentIndex {
    Ordinary(usize),
    Extra(usize),
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum SheetRowDetail<'a> {
    Text(&'a str),
    Size(SizeDisplay),
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct AttachmentSheetRow<'a> {
    pub source: AttachmentIndex,
    pub title: &'a str,
    pub detail: Option<SheetRowDetail<'a>>,
    pub icon: AttachmentIcon,
    pub can_open: bool,
    pub unlock: Option<IconAction<'a>>,
    pub save: Option<IconAction<'a>>,
    pub accessory_size: Option<SizeDisplay>,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum AttachmentSummary<'a> {
    /// The summary resource gets the original nullable filename, not a row title.
    Single { filename: Option<&'a str>, total_size: SizeDisplay },
    Multiple { count: usize, total_size: SizeDisplay },
}

impl<'a> ReaderAttachments<'a> {
    fn non_inline(self) -> impl Iterator<Item = (AttachmentIndex, &'a ReaderAttachment<'a>)> {
        self.ordinary
            .iter()
            .enumerate()
            .map(|(index, item)| (AttachmentIndex::Ordinary(index), item))
            .chain(
                self.extra
                    .iter()
                    .enumerate()
                    .map(|(index, item)| (AttachmentIndex::Extra(index), item)),
            )
            .filter(|(_, item)| !item.inline)
    }

    /// Fullscreen reader menu count, including locked and unavailable rows.
    pub fn count(self) -> usize {
        self.non_inline().count()
    }

    /// Input for the localized summary and View/View All actions. No non-inline
    /// attachments means the header hides the summary.
    pub fn summary(self) -> Option<AttachmentSummary<'a>> {
        let mut attachments = self.non_inline();
        let (_, first) = attachments.next()?;
        let mut count = 1;
        let mut total = first.size.max(0);
        for (_, item) in attachments {
            count += 1;
            // Preserve the original Long sum, including overflow semantics.
            total = total.wrapping_add(item.size.max(0));
        }
        let total_size = size_display(total);
        Some(if count == 1 {
            AttachmentSummary::Single { filename: first.name, total_size }
        } else {
            AttachmentSummary::Multiple { count, total_size }
        })
    }

    /// Ordinary rows followed by locked extra rows; indices refer to their
    /// original unfiltered lists, not to their visual row positions.
    pub fn sheet_rows(
        self,
        labels: AttachmentLabels<'a>,
    ) -> impl Iterator<Item = AttachmentSheetRow<'a>> {
        self.non_inline().map(move |(source, item)| {
            let locked = matches!(source, AttachmentIndex::Extra(_));
            let action = SheetAction::for_row(item.has_reader_actions, locked);
            let can_open = action != SheetAction::Unavailable;
            let size = attachment_size_display(item.size);
            let detail = if !can_open {
                Some(SheetRowDetail::Text(labels.unavailable))
            } else if locked {
                Some(SheetRowDetail::Text(labels.locked_detail))
            } else {
                size.map(SheetRowDetail::Size)
            };
            AttachmentSheetRow {
                source,
                title: title(item.name, action == SheetAction::Unlock, labels),
                detail,
                icon: if locked { AttachmentIcon::Lock } else { AttachmentIcon::File },
                can_open,
                unlock: (action == SheetAction::Unlock).then_some(IconAction {
                    icon: AttachmentIcon::Unlock,
                    label: labels.unlock,
                    action: AttachmentAction::Open,
                }),
                save: can_open.then_some(IconAction {
                    icon: AttachmentIcon::Download,
                    label: labels.save,
                    action: AttachmentAction::Save,
                }),
                accessory_size: if can_open { None } else { size },
            }
        })
    }

    /// Footer visibility only; the save owner rechecks its live targets.
    pub fn show_save_all(self) -> bool {
        self.ordinary.iter().any(|item| {
            SheetAction::for_row(item.has_reader_actions, false).directory_target(item.inline)
        })
    }
}
