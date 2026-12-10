//! Account OpenPGP settings policy. Provider discovery, picker results,
//! notices and account persistence belong to the host adapter.
use alloc::string::{String, ToString};

use super::model::{LegacyAccount, NO_OPENPGP_KEY};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CryptoPresentation<'a> {
    pub provider_name: Option<&'a str>,
    pub missing_provider_notice: bool,
    pub show_key_picker: bool,
    pub show_key_settings: bool,
}

/// `provider_name` must resolve the account's current provider package.
pub fn presentation<'a>(account: &LegacyAccount, provider_name: Option<&'a str>) -> CryptoPresentation<'a> {
    let provider_name = account.open_pgp_provider.as_ref().and(provider_name);
    CryptoPresentation {
        provider_name,
        missing_provider_notice: account.open_pgp_provider.is_some() && provider_name.is_none(),
        show_key_picker: provider_name.is_some(),
        show_key_settings: provider_name.is_some() && account.has_open_pgp_key(),
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum CryptoEdit {
    Disable,
    SetProvider(Option<String>),
    /// Bound to the provider from which the picker result originated.
    SetKey { provider: String, key: i64 },
    PreferEncryptMutual(bool),
    HideSignOnly(bool),
    EncryptSubject(bool),
    EncryptAllDrafts(bool),
}

impl CryptoEdit {
    /// Apply to the latest model in the owning account's update transaction.
    /// Returns false for a key callback from a provider no longer selected.
    pub fn apply(self, account: &mut LegacyAccount) -> bool {
        match self {
            Self::Disable => {
                account.open_pgp_provider = None;
                account.open_pgp_key = NO_OPENPGP_KEY;
            }
            Self::SetProvider(provider) => account.open_pgp_provider = provider,
            Self::SetKey { provider, key } => {
                if account.open_pgp_provider.as_deref() != Some(provider.as_str()) {
                    return false;
                }
                account.open_pgp_key = key;
            }
            Self::PreferEncryptMutual(value) => account.autocrypt_prefer_encrypt_mutual = value,
            Self::HideSignOnly(value) => account.is_open_pgp_hide_sign_only = value,
            Self::EncryptSubject(value) => account.is_open_pgp_encrypt_subject = value,
            Self::EncryptAllDrafts(value) => account.is_open_pgp_encrypt_all_drafts = value,
        }
        true
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum ToggleEffect {
    Edit(CryptoEdit),
    OpenProviderChooser,
}

/// Pass the host-discovered, eligible packages only. The chooser owns the
/// no-provider installation prompt as well as the multiple-provider screen.
pub fn toggle(enabled: bool, eligible_packages: &[&str]) -> ToggleEffect {
    match (enabled, eligible_packages) {
        (false, _) => ToggleEffect::Edit(CryptoEdit::Disable),
        (true, [package]) => ToggleEffect::Edit(CryptoEdit::SetProvider(Some((*package).to_string()))),
        (true, _) => ToggleEffect::OpenProviderChooser,
    }
}

/// Recheck chooser results against the host's current eligible catalog.
/// An explicit `None` row clears only the package, as in the legacy chooser;
/// toggle-off uses Disable, and a dismissed chooser must not call this API.
pub fn choose_provider(selected: Option<&str>, eligible_packages: &[&str]) -> Option<CryptoEdit> {
    match selected {
        None => Some(CryptoEdit::SetProvider(None)),
        Some(package) if eligible_packages.contains(&package) =>
            Some(CryptoEdit::SetProvider(Some(package.to_string()))),
        Some(_) => None,
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct TransferRoute<'a> {
    pub account_id: &'a str,
}

/// Resolve against the current account and provider availability before launch.
pub fn transfer_route<'a>(account: &'a LegacyAccount, provider_available: bool) -> Option<TransferRoute<'a>> {
    (provider_available && account.is_open_pgp_provider_configured() && account.has_open_pgp_key())
        .then_some(TransferRoute { account_id: account.id.as_str() })
}
