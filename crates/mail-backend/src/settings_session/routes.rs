//! Stable General Settings routes and admission policy.
//!
//! Port of GeneralSettingsRoots.kt and GeneralSettingsActivity search admission.
//! Resource IDs, fragment transactions, and provider-owned destinations belong to the host.
macro_rules! sections {
    ($($name:ident => $key:literal),+ $(,)?) => {
        #[derive(Clone, Copy, Debug, Eq, PartialEq)]
        pub enum Section { $($name),+ }

        impl Section {
            pub const ALL: &'static [Self] = &[$(Self::$name),+];

            pub const fn key(self) -> &'static str {
                match self { $(Self::$name => $key),+ }
            }

            pub fn from_key(key: &str) -> Option<Self> {
                match key { $($key => Some(Self::$name),)+ _ => None }
            }
        }
    };
}

sections! {
    MessageList => "messagelist_preferences",
    Fonts => "font_size",
    Interactions => "interaction_preferences",
    Storage => "storage_preferences",
    Debugging => "debug_preferences",
}

pub const CONNECTED_APPS: &str = "mcp_connected_apps";
pub const DEBUG_KEYS: &[&str] = &[
    Section::Debugging.key(),
    "debug_logging",
    "sync_debug_logging",
    "sensitive_logging",
    "debug_secret_debug_screen",
];

pub const ALIASES: &[(&str, Section)] = &[
    ("display_preferences", Section::MessageList),
    ("notification_preferences", Section::Interactions),
    ("privacy_preferences", Section::Interactions),
];

pub const MOVED_TARGETS: &[(&str, &str, Section)] = &[
    ("display_preferences", "messageview_autofit_width", Section::Interactions),
];

/// Canonicalize legacy identities without dropping unknown nested keys or the home route.
pub fn resolve<'a>(root: Option<&'a str>, preference: Option<&str>) -> Option<&'a str> {
    let root = root?;
    if let Some((_, _, section)) = MOVED_TARGETS
        .iter()
        .find(|&&(source, key, _)| source == root && preference == Some(key))
    {
        return Some(section.key());
    }

    Some(
        ALIASES
            .iter()
            .find(|&&(source, _)| source == root)
            .map_or(root, |(_, section)| section.key()),
    )
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Destination<'a> {
    Home,
    Section(Section),
    /// Canonical identity of an unclassified nested screen; the current Android
    /// preference inflater falls back to the General Settings document for these.
    Nested(&'a str),
    ConnectedApps,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RoutePolicy {
    pub debug_build: bool,
    pub fonts_disabled: bool,
}

impl RoutePolicy {
    /// Gate entries and screens consistently. Callers must also exclude descendants
    /// of an unavailable parent while walking the resource tree.
    pub fn is_searchable(self, key: &str) -> bool {
        (self.debug_build || !DEBUG_KEYS.contains(&key))
            && (!self.fonts_disabled || key != Section::Fonts.key())
    }

    /// Resolve a direct or restored root before instantiating its preferences.
    /// The existing font flag hides the link and search results, not saved roots.
    pub fn open_root<'a>(self, root: Option<&'a str>) -> Option<Destination<'a>> {
        let root = resolve(root, None);
        match root {
            Some(root) if !self.debug_build && DEBUG_KEYS.contains(&root) => None,
            _ => Some(destination(root)),
        }
    }

    /// Resolve search targets after the host confirms membership in the current index.
    /// Stale keys never acquire a platform destination by canonicalization alone.
    pub fn open_search_target<'a>(
        self,
        root: Option<&'a str>,
        key: &str,
    ) -> Option<Destination<'a>> {
        if !self.is_searchable(key) {
            return None;
        }
        let root = resolve(root, Some(key));
        if root.is_some_and(|root| !self.is_searchable(root)) {
            return None;
        }
        if key == CONNECTED_APPS {
            return Some(Destination::ConnectedApps);
        }
        Some(destination(root))
    }
}

fn destination(root: Option<&str>) -> Destination<'_> {
    match root {
        None => Destination::Home,
        Some(root) => match Section::from_key(root) {
            Some(section) => Destination::Section(section),
            None => Destination::Nested(root),
        },
    }
}
