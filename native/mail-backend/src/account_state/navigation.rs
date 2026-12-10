//! Account settings route and forwarding policy. The host registry owns URI
//! matching, account argument extraction, screen mounting, and stack changes.

macro_rules! account_routes {
    ($($variant:ident => $path:literal),+ $(,)?) => {
        #[derive(Clone, Copy, Debug, Eq, PartialEq)]
        pub enum AccountSettingsRoute { $($variant),+ }

        impl AccountSettingsRoute {
            pub const ALL: &'static [Self] = &[$(Self::$variant),+];

            pub const fn base_path(self) -> &'static str {
                match self {
                    $(Self::$variant => concat!("app://account/settings/", $path)),+
                }
            }

            /// Resolve the base path selected by the registry, not a full URI.
            /// The registry retains authority over decoding and path precedence.
            pub fn from_base_path(path: &str) -> Option<Self> {
                match path {
                    $(concat!("app://account/settings/", $path) => Some(Self::$variant),)+
                    _ => None,
                }
            }
        }
    };
}

account_routes! {
    GeneralSettings => "general",
    ReadingMailSettings => "reading_mail",
    SyncAndNotificationSettings => "sync_and_notifications",
    FetchingMailSettings => "fetching_mail",
    SendingMailSettings => "sending_mail",
    CompositionSettings => "sending_mail/composition",
    ManageIdentities => "sending_mail/manage_identities",
    AdvancedFetchingMailSettings => "fetching_mail/advanced",
    SearchSettings => "search",
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MountedPage {
    General,
    ReadingMail,
    Search,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ForwardDestination {
    /// Open the legacy account overview, then go back in the launcher.
    AccountOverview,
    /// Open composition for this account, then finish the launcher.
    Composition,
    /// Open identity management for this account, then finish the launcher.
    ManageIdentities,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RouteTarget {
    Mount(MountedPage),
    Forward(ForwardDestination),
}

impl AccountSettingsRoute {
    pub const fn target(self) -> RouteTarget {
        match self {
            Self::GeneralSettings => RouteTarget::Mount(MountedPage::General),
            Self::ReadingMailSettings => RouteTarget::Mount(MountedPage::ReadingMail),
            Self::SearchSettings => RouteTarget::Mount(MountedPage::Search),
            Self::SyncAndNotificationSettings
            | Self::FetchingMailSettings
            | Self::SendingMailSettings
            | Self::AdvancedFetchingMailSettings => {
                RouteTarget::Forward(ForwardDestination::AccountOverview)
            }
            Self::CompositionSettings => RouteTarget::Forward(ForwardDestination::Composition),
            Self::ManageIdentities => RouteTarget::Forward(ForwardDestination::ManageIdentities),
        }
    }
}

/// One forwarding request per command view. The account ID is the original
/// resolved route argument; this policy does not parse or revalidate it.
pub struct ForwardRequest<AccountId> {
    pending: Option<(ForwardDestination, AccountId)>,
}

impl<AccountId> ForwardRequest<AccountId> {
    pub fn new(destination: ForwardDestination, account_id: AccountId) -> Self {
        Self { pending: Some((destination, account_id)) }
    }

    /// Call from the view's posted resume callback, using current host facts
    /// rather than the facts at posting time. The request is consumed before
    /// navigation begins, even when the finishing launcher suppresses the action.
    pub fn admit_posted_resume(
        &mut self,
        attached: bool,
        resumed: bool,
        launcher_finishing: bool,
    ) -> Option<(ForwardDestination, AccountId)> {
        if !attached || !resumed {
            return None;
        }
        let request = self.pending.take();
        if launcher_finishing { None } else { request }
    }
}
