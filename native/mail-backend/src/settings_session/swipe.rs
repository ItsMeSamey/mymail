//! Interaction swipe choices. UI identities differ from the retained preference enum names.
//! Sources: GeneralSettingsDataStore, InteractionSettings, and SwipeAction.
#[repr(u8)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Action {
    None, ToggleSelection, ToggleRead, ToggleStar, Archive, ArchiveDisabled,
    ArchiveSetupArchiveFolder, Delete, Spam, Move,
}

impl Action {
    pub const fn storage_value(self) -> &'static str {
        match self {
            Self::None => "None", Self::ToggleSelection => "ToggleSelection",
            Self::ToggleRead => "ToggleRead", Self::ToggleStar => "ToggleStar",
            Self::Archive => "Archive", Self::ArchiveDisabled => "ArchiveDisabled",
            Self::ArchiveSetupArchiveFolder => "ArchiveSetupArchiveFolder",
            Self::Delete => "Delete", Self::Spam => "Spam", Self::Move => "Move",
        }
    }

    pub fn from_storage(value: &str) -> Option<Self> {
        match value {
            "None" => Some(Self::None), "ToggleSelection" => Some(Self::ToggleSelection),
            "ToggleRead" => Some(Self::ToggleRead), "ToggleStar" => Some(Self::ToggleStar),
            "Archive" => Some(Self::Archive), "ArchiveDisabled" => Some(Self::ArchiveDisabled),
            "ArchiveSetupArchiveFolder" => Some(Self::ArchiveSetupArchiveFolder),
            "Delete" => Some(Self::Delete), "Spam" => Some(Self::Spam), "Move" => Some(Self::Move),
            _ => None,
        }
    }

    pub const fn removes_item(self) -> bool {
        matches!(self, Self::Archive | Self::Delete | Self::Spam | Self::Move)
    }

    /// Only resolve the configured Archive command, not its persisted aliases.
    pub const fn for_account(self, pop3: bool, folder: bool, offer_setup: bool) -> Self {
        match self {
            Self::Archive if pop3 => Self::ArchiveDisabled,
            Self::Archive if !folder && offer_setup => Self::ArchiveSetupArchiveFolder,
            Self::Archive if !folder => Self::ArchiveDisabled,
            _ => self,
        }
    }

    /// A later row bind can change what a toggle would do. Reject that gesture
    /// instead of dispatching the inverse of the command the user started.
    /// Selection is transient while swiping and only affects the label.
    pub fn gesture(self, live: Self, start: Flags, now: Flags, selected: bool) -> Option<Gesture> {
        let toggled = |flags: Flags| match self {
            Self::ToggleRead => flags.read,
            Self::ToggleStar => flags.starred,
            _ => false,
        };
        let icon = toggled(now);
        if self == Self::None || self != live || toggled(start) != icon {
            return None;
        }
        let selects = self == Self::ToggleSelection;
        Some(Gesture {
            toggled_icon: icon,
            toggled_label: icon || (selects && selected),
            animate_out: self.removes_item(),
            consume_selection: self.removes_item() || selects,
        })
    }
}

#[derive(Clone, Copy)]
pub struct Flags {
    pub read: bool,
    pub starred: bool,
}

pub struct Gesture {
    pub toggled_icon: bool,
    pub toggled_label: bool,
    pub animate_out: bool,
    pub consume_selection: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Choice {
    pub value: &'static str,
    pub action: Action,
    pub aliases: &'static [Action],
}

const fn choice(value: &'static str, action: Action) -> Choice {
    Choice { value, action, aliases: &[] }
}

/// Order matches arrays_general_settings_values.xml; labels remain localized host assets.
pub const CHOICES: &[Choice] = &[
    choice("none", Action::None),
    choice("toggle_selection", Action::ToggleSelection),
    choice("toggle_read", Action::ToggleRead),
    choice("toggle_star", Action::ToggleStar),
    Choice { value: "archive", action: Action::Archive,
        aliases: &[Action::ArchiveDisabled, Action::ArchiveSetupArchiveFolder] },
    choice("delete", Action::Delete),
    choice("spam", Action::Spam),
    choice("move", Action::Move),
];

pub fn parse(value: &str) -> Option<Action> {
    CHOICES.iter().find(|choice| choice.value == value).map(|choice| choice.action)
}

pub const fn selected_value(action: Action) -> &'static str {
    match action {
        Action::None => "none", Action::ToggleSelection => "toggle_selection",
        Action::ToggleRead => "toggle_read", Action::ToggleStar => "toggle_star",
        Action::Archive | Action::ArchiveDisabled | Action::ArchiveSetupArchiveFolder => "archive",
        Action::Delete => "delete", Action::Spam => "spam", Action::Move => "move",
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Side { Left, Right }

impl Side {
    pub const fn storage_key(self) -> &'static str {
        match self { Self::Left => "swipeLeftAction", Self::Right => "swipeRightAction" }
    }
    pub const fn preference_key(self) -> &'static str {
        match self { Self::Left => "swipe_action_left", Self::Right => "swipe_action_right" }
    }
    pub fn from_preference_key(key: &str) -> Option<Self> {
        match key { "swipe_action_left" => Some(Self::Left), "swipe_action_right" => Some(Self::Right), _ => None }
    }
    pub const fn default_action(self) -> Action {
        match self { Self::Left => Action::ToggleRead, Self::Right => Action::ToggleSelection }
    }
    pub fn read(self, stored: Option<&str>) -> Action {
        stored.and_then(Action::from_storage).unwrap_or_else(|| self.default_action())
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Change {
    pub side: Side,
    /// Canonical action to persist after admission.
    pub action: Action,
}

impl Change {
    pub const fn storage_key(self) -> &'static str { self.side.storage_key() }
    pub const fn storage_value(self) -> &'static str { self.action.storage_value() }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CommitError { InvalidChoice, StaleChoice }

/// Admit against the owner's fresh snapshot, never against an optimistic UI cache.
/// The persistence owner must additionally compare its raw storage snapshot atomically.
/// Always rebind from the owner after this call, including stale or no-op outcomes.
pub fn commit_choice(
    side: Side, current: Action, expected_ui_value: &str, requested_ui_value: &str,
) -> Result<Option<Change>, CommitError> {
    let requested = parse(requested_ui_value).ok_or(CommitError::InvalidChoice)?;
    if selected_value(current) != expected_ui_value { return Err(CommitError::StaleChoice); }
    if current == requested { return Ok(None); }
    Ok(Some(Change { side, action: requested }))
}
