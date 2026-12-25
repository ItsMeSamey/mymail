//! Legacy stored-account fallback policy. The host supplies raw values and the
//! effective notification feature flag; this module does not access storage.

use super::model::LegacyAccount;

/// Kotlin Storage.getBoolean uses the fallback only for an absent key.
pub fn stored_boolean(raw: Option<&str>, fallback: bool) -> bool {
    raw.map_or(fallback, |value| value.eq_ignore_ascii_case("true"))
}

/// Stored-record inputs, not new-account defaults or versioned backup defaults.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct StoredAccountDefaults<'a> {
    pub notify_new_mail: Option<&'a str>,
    pub notify_self_new_mail: Option<&'a str>,
    pub hide_user_agent: Option<&'a str>,
    pub hide_time_zone: Option<&'a str>,
    pub global_hide_user_agent: Option<&'a str>,
    pub global_hide_time_zone: Option<&'a str>,
    pub finished_setup: Option<&'a str>,
    pub open_pgp_hide_sign_only: Option<&'a str>,
    pub open_pgp_encrypt_subject: Option<&'a str>,
    pub open_pgp_encrypt_all_drafts: Option<&'a str>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PrivacyPreference {
    pub effective: bool,
    /// Value for legacy privacy initialization, only if the account key is absent.
    pub initialize: Option<bool>,
}

impl PrivacyPreference {
    fn resolve(account: Option<&str>, global: Option<&str>) -> Self {
        let inherited = stored_boolean(global, false);
        Self {
            effective: stored_boolean(account, inherited),
            initialize: account.is_none().then_some(inherited),
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RestoredAccountDefaults {
    pub notify_new_mail: bool,
    pub notify_self_new_mail: bool,
    pub hide_user_agent: PrivacyPreference,
    pub hide_time_zone: PrivacyPreference,
    pub finished_setup: bool,
    pub open_pgp_hide_sign_only: bool,
    pub open_pgp_encrypt_subject: bool,
    pub open_pgp_encrypt_all_drafts: bool,
}

impl StoredAccountDefaults<'_> {
    /// The feature provider's enabled result is true; disabled or unavailable is false.
    pub fn resolve(self, notification_default_enabled: bool) -> RestoredAccountDefaults {
        let (notify_new_mail, notify_self_new_mail) = if self.notify_new_mail.is_some() {
            (
                stored_boolean(self.notify_new_mail, false),
                stored_boolean(self.notify_self_new_mail, true),
            )
        } else {
            // A record can have notifySelfNewMail without notifyNewMail, but
            // the legacy defaults provider ignores it in that case.
            (notification_default_enabled, notification_default_enabled)
        };
        RestoredAccountDefaults {
            notify_new_mail,
            notify_self_new_mail,
            hide_user_agent: PrivacyPreference::resolve(self.hide_user_agent, self.global_hide_user_agent),
            hide_time_zone: PrivacyPreference::resolve(self.hide_time_zone, self.global_hide_time_zone),
            finished_setup: stored_boolean(self.finished_setup, true),
            open_pgp_hide_sign_only: stored_boolean(self.open_pgp_hide_sign_only, true),
            open_pgp_encrypt_subject: stored_boolean(self.open_pgp_encrypt_subject, true),
            open_pgp_encrypt_all_drafts: stored_boolean(self.open_pgp_encrypt_all_drafts, true),
        }
    }
}

impl RestoredAccountDefaults {
    pub fn apply_to(self, account: &mut LegacyAccount) {
        account.is_notify_new_mail = self.notify_new_mail;
        account.is_notify_self_new_mail = self.notify_self_new_mail;
        account.is_hide_user_agent = self.hide_user_agent.effective;
        account.is_hide_time_zone = self.hide_time_zone.effective;
        account.is_finished_setup = self.finished_setup;
        account.is_open_pgp_hide_sign_only = self.open_pgp_hide_sign_only;
        account.is_open_pgp_encrypt_subject = self.open_pgp_encrypt_subject;
        account.is_open_pgp_encrypt_all_drafts = self.open_pgp_encrypt_all_drafts;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn missing_and_malformed_booleans_are_distinct() {
        assert!(stored_boolean(None, true));
        assert!(!stored_boolean(None, false));
        assert!(stored_boolean(Some("TrUe"), false));
        for value in ["", "1", "false", " true", "true "] {
            assert!(!stored_boolean(Some(value), true));
        }
    }

    #[test]
    fn only_new_mail_key_presence_controls_feature_flag_fallback() {
        let alone = StoredAccountDefaults {
            notify_self_new_mail: Some("false"),
            ..Default::default()
        };
        let on = alone.resolve(true);
        assert_eq!((on.notify_new_mail, on.notify_self_new_mail), (true, true));
        let off = alone.resolve(false);
        assert_eq!((off.notify_new_mail, off.notify_self_new_mail), (false, false));

        let invalid = StoredAccountDefaults {
            notify_new_mail: Some(""),
            ..Default::default()
        }
        .resolve(true);
        assert_eq!((invalid.notify_new_mail, invalid.notify_self_new_mail), (false, true));
    }

    #[test]
    fn privacy_inherits_only_when_the_account_key_is_missing() {
        let restored = StoredAccountDefaults {
            global_hide_user_agent: Some("true"),
            global_hide_time_zone: Some("true"),
            hide_time_zone: Some("invalid"),
            ..Default::default()
        }
        .resolve(false);
        assert_eq!(restored.hide_user_agent, PrivacyPreference { effective: true, initialize: Some(true) });
        assert_eq!(restored.hide_time_zone, PrivacyPreference { effective: false, initialize: None });
    }

    #[test]
    fn restored_setup_and_open_pgp_fallbacks_are_true_but_malformed_values_are_false() {
        let absent = StoredAccountDefaults::default().resolve(false);
        assert!(absent.finished_setup);
        assert!(absent.open_pgp_hide_sign_only && absent.open_pgp_encrypt_subject && absent.open_pgp_encrypt_all_drafts);

        let present = StoredAccountDefaults {
            finished_setup: Some(""),
            open_pgp_hide_sign_only: Some("false"),
            open_pgp_encrypt_subject: Some("malformed"),
            open_pgp_encrypt_all_drafts: Some("TRUE"),
            ..Default::default()
        }
        .resolve(false);
        assert!(!present.finished_setup);
        assert!(!present.open_pgp_hide_sign_only && !present.open_pgp_encrypt_subject && present.open_pgp_encrypt_all_drafts);
    }
}
