//! Data for the account's folder settings. The caller runs queries and applies
//! guarded writes; dropdown browsing and presentation belong to the shared UI.

use alloc::{string::String, vec::Vec};
use core::{cmp::Ordering, fmt};
use mail_pii::{PiiSafe, PiiSafeValue};

use super::session::InstanceId;
use crate::folder_roles::{Role, SELECTABLE};

impl PiiSafeValue for Role {
    const HAS_PII: bool = false;

    fn fmt_pii(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        // Role is a closed, fieldless enum of protocol categories.
        fmt::Debug::fmt(self, formatter)
    }
}

#[derive(Clone, PiiSafe, PartialEq, Eq)]
#[pii(has_pii)]
pub struct RemoteFolder {
    pub id: i64,
    #[pii(mask)]
    pub server_id: String,
    #[pii(mask)]
    pub name: String,
    pub role: Role,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Field {
    Initial,
    Special(Role),
}

impl Field {
    pub fn preference_key(self) -> Option<&'static str> {
        match self {
            Self::Initial => Some("auto_select_folder"),
            Self::Special(Role::Archive) => Some("archive_folder"),
            Self::Special(Role::Drafts) => Some("drafts_folder"),
            Self::Special(Role::Sent) => Some("sent_folder"),
            Self::Special(Role::Spam) => Some("spam_folder"),
            Self::Special(Role::Trash) => Some("trash_folder"),
            _ => None,
        }
    }
}

#[derive(Clone, PiiSafe, PartialEq, Eq)]
#[pii(has_pii)]
pub struct FolderCatalog {
    #[pii(hide)]
    rows: Vec<RemoteFolder>,
    #[pii(hide)]
    automatic: [Option<usize>; SELECTABLE.len()],
}

impl FolderCatalog {
    pub fn new(mut rows: Vec<RemoteFolder>) -> Self {
        // Sort stably: when display names compare equal, the input order
        // determines the first automatic suggestion for a role.
        rows.sort_by(|a, b| {
            (b.role == Role::Inbox)
                .cmp(&(a.role == Role::Inbox))
                .then_with(|| compare_names(&a.name, &b.name))
        });
        let automatic = SELECTABLE.map(|role| rows.iter().position(|row| row.role == role));
        Self { rows, automatic }
    }

    pub fn rows(&self) -> &[RemoteFolder] {
        &self.rows
    }

    pub fn automatic(&self, role: Role) -> Option<&RemoteFolder> {
        let index = SELECTABLE.iter().position(|candidate| *candidate == role)?;
        self.automatic[index].map(|row| &self.rows[row])
    }

    fn offers(&self, field: Field, choice: Choice) -> bool {
        match choice {
            Choice::Manual(None) => field.preference_key().is_some(),
            Choice::Manual(Some(id)) => {
                field.preference_key().is_some() && self.rows.iter().any(|row| row.id == id)
            }
            Choice::Automatic(id) => match field {
                Field::Special(role) if SELECTABLE.contains(&role) => {
                    self.automatic(role).map(|row| row.id) == id
                }
                _ => false,
            },
        }
    }
}

// Compare simple case equivalents rather than applying full expansions that
// would incorrectly equate distinct persisted names (e.g. "ß" and "ss").
fn compare_names(a: &str, b: &str) -> Ordering {
    fn fold(c: char) -> char {
        if c.is_ascii() {
            return c.to_ascii_lowercase();
        }
        if matches!(c, 'İ' | 'ı') {
            return 'i';
        }
        let mut upper = c.to_uppercase();
        let first = upper.next().unwrap_or(c);
        let mut lower = (if upper.next().is_none() { first } else { c }).to_lowercase();
        let first = lower.next().unwrap_or(c);
        if lower.next().is_none() { first } else { c }
    }
    a.chars().map(fold).cmp(b.chars().map(fold))
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Choice {
    Manual(Option<i64>),
    Automatic(Option<i64>),
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Assignment {
    pub choice: Choice,
    pub imported_server_id: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Query<AccountId> {
    pub account: AccountId,
    pub refresh: i64,
    instance: InstanceId,
    generation: u64,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Load {
    Loading,
    Failed,
    Loaded(FolderCatalog),
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Selection<AccountId> {
    pub query: Query<AccountId>,
    pub field: Field,
    pub displayed: Assignment,
    pub replacement: Choice,
}

impl<AccountId: Eq> Selection<AccountId> {
    /// Check again against the persistence owner's current snapshot, inside
    /// the update, rather than relying on the last UI observation. An already
    /// admitted selection survives retirement or reopening of its editor.
    pub fn replacement_for(
        &self,
        account: &AccountId,
        refresh: i64,
        assignment: &Assignment,
    ) -> Option<Assignment> {
        (&self.query.account == account
            && self.query.refresh == refresh
            && self.displayed == *assignment)
            .then_some(Assignment { choice: self.replacement, imported_server_id: None })
    }
}

#[derive(Debug)]
pub struct FolderSettings<AccountId> {
    instance: InstanceId,
    generation: u64,
    query: Option<Query<AccountId>>,
    load: Load,
}

impl<AccountId: Clone + Eq> FolderSettings<AccountId> {
    /// The host must use a distinct instance ID for each replacement session.
    pub fn new(instance: InstanceId) -> Self {
        Self { instance, generation: 0, query: None, load: Load::Loading }
    }

    pub fn load(&self) -> &Load {
        &self.load
    }

    /// Reopening always queries again, including for the same account.
    pub fn open(&mut self, account: AccountId, refresh: i64) -> Query<AccountId> {
        self.generation = self.generation.checked_add(1).expect("folder query generation exhausted");
        let query = Query { account, refresh, instance: self.instance, generation: self.generation };
        self.query = Some(query.clone());
        self.load = Load::Loading;
        query
    }

    pub fn observe_refresh(&mut self, account: &AccountId, refresh: i64) -> Option<Query<AccountId>> {
        let displayed = self.query.as_ref()?;
        if &displayed.account == account && displayed.refresh != refresh {
            Some(self.open(account.clone(), refresh))
        } else {
            None
        }
    }

    pub fn retry(&mut self, account: &AccountId) -> Option<Query<AccountId>> {
        let displayed = self.query.as_ref()?;
        if &displayed.account == account && self.load == Load::Failed {
            Some(self.open(account.clone(), displayed.refresh))
        } else {
            None
        }
    }

    /// Ignore duplicate completions and superseded queries.
    pub fn complete(
        &mut self,
        query: &Query<AccountId>,
        result: Result<Vec<RemoteFolder>, ()>,
    ) -> bool {
        if self.query.as_ref() != Some(query) || self.load != Load::Loading {
            return false;
        }
        self.load = match result {
            Ok(rows) => Load::Loaded(FolderCatalog::new(rows)),
            Err(()) => Load::Failed,
        };
        true
    }

    pub fn retire(&mut self) {
        self.query = None;
        self.load = Load::Loading;
    }

    /// Convert an activation of a current, visible field into a declarative
    /// compare-and-set write. The host must verify field visibility and its
    /// current dropdown binding before forwarding an activation here.
    pub fn select(
        &self,
        query: &Query<AccountId>,
        field: Field,
        displayed: &Assignment,
        replacement: Choice,
    ) -> Option<Selection<AccountId>> {
        let Load::Loaded(catalog) = &self.load else { return None };
        if self.query.as_ref() != Some(query)
            || !catalog.offers(field, replacement)
            || (displayed.choice == replacement && displayed.imported_server_id.is_none())
        {
            return None;
        }
        Some(Selection {
            query: query.clone(),
            field,
            displayed: displayed.clone(),
            replacement,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn folder_diagnostics_mask_labels_and_hide_catalog_contents() {
        let folder = RemoteFolder {
            id: 7,
            server_id: "synthetic-server-id".into(),
            name: "synthetic-folder-name".into(),
            role: Role::Archive,
        };
        let masked = "RemoteFolder(id = 7, server_id = <sensitive>, name = <sensitive>, role = Archive)";
        assert_eq!(alloc::format!("{folder:?}"), masked);
        assert_eq!(alloc::format!("{folder}"), masked);

        let catalog = FolderCatalog::new(alloc::vec![folder]);
        assert_eq!(alloc::format!("{catalog:?}"), "FolderCatalog(+2 hidden properties)");
        assert_eq!(
            alloc::format!("{:?}", Load::Loaded(catalog)),
            "Loaded(FolderCatalog(+2 hidden properties))",
        );
    }

    fn row(id: i64, name: &str, role: Role) -> RemoteFolder {
        RemoteFolder { id, server_id: name.into(), name: name.into(), role }
    }

    #[test]
    fn retry_and_reopen_invalidate_callbacks_even_for_same_account() {
        let mut settings = FolderSettings::new(InstanceId(1));
        let first = settings.open("owner", 1);
        assert!(settings.complete(&first, Err(())));
        assert!(settings.retry(&"other").is_none());
        let retry = settings.retry(&"owner").unwrap();
        assert!(settings.retry(&"owner").is_none());
        assert!(!settings.complete(&first, Ok(Vec::new())));
        let reopened = settings.open("owner", 1);
        assert!(!settings.complete(&retry, Ok(Vec::new())));
        assert!(settings.complete(&reopened, Ok(Vec::new())));
        assert!(!settings.complete(&reopened, Err(())));
    }

    #[test]
    fn replaced_sessions_cannot_accept_callbacks_with_matching_local_generation() {
        let mut old = FolderSettings::new(InstanceId(1));
        let mut replacement = FolderSettings::new(InstanceId(2));
        let stale = old.open("owner", 1);
        let active = replacement.open("owner", 1);
        assert!(!replacement.complete(&stale, Ok(Vec::new())));
        assert!(replacement.complete(&active, Ok(Vec::new())));
    }

    #[test]
    fn catalog_keeps_inbox_first_and_first_sorted_role_candidate() {
        let catalog = FolderCatalog::new(alloc::vec![
            row(1, "Zebra", Role::Trash),
            row(2, "archive", Role::Archive),
            row(3, "Inbox", Role::Inbox),
            row(4, "Deleted Items", Role::Trash),
            row(5, "deleted items", Role::Trash),
        ]);
        let ids: Vec<_> = catalog.rows().iter().map(|row| row.id).collect();
        assert_eq!(ids.as_slice(), &[3, 2, 4, 5, 1]);
        assert_eq!(catalog.automatic(Role::Trash).map(|row| row.id), Some(4));
        assert_eq!(catalog.automatic(Role::Drafts), None);
    }

    #[test]
    fn stale_assignment_or_refresh_prevents_writing_and_import_can_be_cleared() {
        let mut settings = FolderSettings::new(InstanceId(1));
        let query = settings.open("owner", 10);
        let previous = Assignment {
            choice: Choice::Manual(None),
            imported_server_id: Some("pending".into()),
        };
        assert!(settings.complete(&query, Ok(alloc::vec![row(42, "Deleted Items", Role::Trash)])));
        let field = Field::Special(Role::Trash);
        assert!(settings.select(&query, field, &previous, Choice::Automatic(None)).is_none());
        let effect = settings.select(&query, field, &previous, Choice::Manual(None)).unwrap();
        let cleared = Assignment { choice: Choice::Manual(None), imported_server_id: None };
        assert_eq!(effect.replacement_for(&"owner", 10, &previous), Some(cleared.clone()));
        assert_eq!(effect.replacement_for(&"owner", 11, &previous), None);
        assert_eq!(effect.replacement_for(&"owner", 10, &cleared), None);
        let reopened = settings.open("owner", 10);
        assert!(settings.complete(&reopened, Ok(Vec::new())));
        assert_eq!(
            effect.replacement_for(&"owner", 10, &previous),
            Some(cleared),
        );
        assert!(settings.select(&query, field, &previous, Choice::Manual(None)).is_none());
        settings.observe_refresh(&"owner", 11);
        assert!(settings.select(&query, field, &previous, Choice::Manual(None)).is_none());
    }
}
