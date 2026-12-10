//! Account notification preference edits. The channel owner handles OS reads,
//! channel recreation/versioning, and notification delivery.

use alloc::{borrow::ToOwned, string::String};

use super::model::{NotificationSettings, NotificationVibration, VibratePattern};
use crate::notification::summary::NotificationLight;

#[derive(Clone, PartialEq, Eq)]
pub struct ChannelSnapshot {
    pub version: i32,
    pub stored: NotificationSettings,
    pub effective: NotificationSettings,
}

/// Rebind a channel read without producing a write. Pending and in-flight
/// channel changes keep their displayed settings until they are finished.
pub fn bind_channel(
    same_account: bool,
    channel_change_pending_or_applying: bool,
    stored: &NotificationSettings,
    version: i32,
    observed: Option<NotificationSettings>,
) -> ChannelBinding {
    if !same_account || channel_change_pending_or_applying {
        return ChannelBinding::KeepCurrent;
    }
    match observed {
        Some(effective) => ChannelBinding::UseSnapshot(ChannelSnapshot {
            version,
            stored: stored.clone(),
            effective,
        }),
        None => ChannelBinding::UseStored,
    }
}

#[derive(Clone, PartialEq, Eq)]
pub enum ChannelBinding {
    KeepCurrent,
    UseStored,
    UseSnapshot(ChannelSnapshot),
}

#[derive(Clone, PartialEq, Eq)]
pub enum Edit {
    NotifyNewMail(bool),
    NotifySelfNewMail(bool),
    Ringtone(Option<String>),
    Vibration(NotificationVibration),
    Light(NotificationLight),
    AccountColor(i32),
}

impl Edit {
    pub fn from_boolean_preference(key: &str, value: bool) -> Option<Self> {
        match key {
            "account_notify" => Some(Self::NotifyNewMail(value)),
            "account_notify_self" => Some(Self::NotifySelfNewMail(value)),
            _ => None,
        }
    }

    pub fn from_int_preference(key: &str, value: i32) -> Option<Self> {
        (key == "chip_color").then_some(Self::AccountColor(value))
    }

    pub fn from_string_preference(key: &str, value: Option<&str>) -> Option<Self> {
        let value = value?;
        match key {
            "account_ringtone" => Some(Self::Ringtone((!value.is_empty()).then(|| value.to_owned()))),
            "notification_light" => Some(Self::Light(parse_light(value)?)),
            "account_combined_vibration" => Some(Self::Vibration(parse_vibration(value)?)),
            _ => None,
        }
    }

    /// Decide using the displayed account. Apply the returned patch to the
    /// latest account only when the owner saves, never replace the whole row.
    pub fn stage(
        self,
        displayed: &NotificationSettings,
        displayed_color: i32,
        channel: Option<&ChannelSnapshot>,
    ) -> Option<PendingEdit> {
        let channel_effect = match &self {
            Self::Ringtone(ringtone) => {
                if displayed.ring_enabled == ringtone.is_some() && &displayed.ringtone == ringtone {
                    return None;
                }
                true
            }
            Self::Light(light) => {
                if displayed.light == *light {
                    return None;
                }
                true
            }
            // The combined vibration preference always queues its edit.
            Self::Vibration(_) => true,
            Self::AccountColor(color) => {
                if displayed_color == *color {
                    return None;
                }
                displayed.light == NotificationLight::AccountColor
            }
            Self::NotifyNewMail(_) | Self::NotifySelfNewMail(_) => false,
        };
        let snapshot = match &self {
            Self::Ringtone(_) | Self::Light(_) | Self::Vibration(_) => channel.cloned(),
            _ => None,
        };
        Some(PendingEdit { edit: self, snapshot, channel_effect })
    }
}

#[derive(Clone, PartialEq, Eq)]
pub struct PendingEdit {
    edit: Edit,
    snapshot: Option<ChannelSnapshot>,
    channel_effect: bool,
}

pub struct Fields<'a> {
    pub settings: &'a mut NotificationSettings,
    pub color: &'a mut i32,
    pub notify_new_mail: &'a mut bool,
    pub notify_self_new_mail: &'a mut bool,
    pub channel_version: i32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AfterSave {
    RecreateMessagesChannel,
    RestoreNewMailNotifications,
}

impl PendingEdit {
    pub fn apply(&self, fields: Fields<'_>) {
        match &self.edit {
            Edit::NotifyNewMail(value) => *fields.notify_new_mail = *value,
            Edit::NotifySelfNewMail(value) => *fields.notify_self_new_mail = *value,
            Edit::AccountColor(value) => *fields.color = *value,
            edit => {
                if let Some(snapshot) = &self.snapshot {
                    if fields.channel_version == snapshot.version && *fields.settings == snapshot.stored {
                        *fields.settings = snapshot.effective.clone();
                    }
                }
                match edit {
                    Edit::Ringtone(value) => {
                        fields.settings.ring_enabled = value.is_some();
                        fields.settings.ringtone.clone_from(value);
                    }
                    Edit::Vibration(value) => fields.settings.vibration = *value,
                    Edit::Light(value) => fields.settings.light = *value,
                    _ => unreachable!("non-channel account edit"),
                }
            }
        }
    }

    /// The owner runs these once for the saved batch, in order. A failed
    /// persistence must not trigger either action, or retire the pending edits.
    pub fn after_save_for_batch(saved: &[Self]) -> &'static [AfterSave] {
        if saved.iter().any(|edit| edit.channel_effect) {
            &[AfterSave::RecreateMessagesChannel, AfterSave::RestoreNewMailNotifications]
        } else {
            &[]
        }
    }
}

fn parse_light(value: &str) -> Option<NotificationLight> {
    use NotificationLight::*;
    Some(match value {
        "Disabled" => Disabled,
        "AccountColor" => AccountColor,
        "SystemDefaultColor" => SystemDefaultColor,
        "White" => White,
        "Red" => Red,
        "Green" => Green,
        "Blue" => Blue,
        "Yellow" => Yellow,
        "Cyan" => Cyan,
        "Magenta" => Magenta,
        _ => return None,
    })
}

fn parse_vibration(value: &str) -> Option<NotificationVibration> {
    use VibratePattern::*;
    let mut parts = value.split('|');
    let enabled = parts.next()?.eq_ignore_ascii_case("true");
    let pattern = match parts.next()? {
        "Default" => Default,
        "Pattern1" => Pattern1,
        "Pattern2" => Pattern2,
        "Pattern3" => Pattern3,
        "Pattern4" => Pattern4,
        "Pattern5" => Pattern5,
        _ => return None,
    };
    let repeat_count = parts.next()?.parse().ok()?;
    Some(NotificationVibration { enabled, pattern, repeat_count })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn settings() -> NotificationSettings {
        NotificationSettings {
            ring_enabled: true,
            ringtone: Some("content://settings/system/notification_sound".to_owned()),
            light: NotificationLight::Disabled,
            vibration: NotificationVibration {
                enabled: false,
                pattern: VibratePattern::Default,
                repeat_count: 5,
            },
        }
    }

    fn apply(patch: &PendingEdit, settings: &mut NotificationSettings, version: i32) -> bool {
        let mut notify_new_mail = false;
        patch.apply(Fields {
            settings,
            color: &mut 0,
            notify_new_mail: &mut notify_new_mail,
            notify_self_new_mail: &mut false,
            channel_version: version,
        });
        notify_new_mail
    }

    #[test]
    fn ringtone_save_requests_recreation_and_unrelated_save_keeps_channel_state() {
        let mut stored = settings();
        let new_uri = "content://media/internal/audio/media/42";
        let pending = Edit::from_string_preference("account_ringtone", Some(new_uri))
            .unwrap()
            .stage(&stored, 0, None)
            .unwrap();
        apply(&pending, &mut stored, 0);
        assert_eq!(stored.ringtone.as_deref(), Some(new_uri));
        assert_eq!(
            PendingEdit::after_save_for_batch(&[pending]),
            &[AfterSave::RecreateMessagesChannel, AfterSave::RestoreNewMailNotifications],
        );

        // The channel owner published version 1 after this edit was staged.
        let notify = Edit::NotifyNewMail(true).stage(&settings(), 0, None).unwrap();
        assert!(apply(&notify, &mut stored, 1));
        assert_eq!(stored.ringtone.as_deref(), Some(new_uri));
        assert!(PendingEdit::after_save_for_batch(&[notify]).is_empty());
    }

    #[test]
    fn preserves_observed_os_values_only_when_snapshot_still_matches() {
        let stored = settings();
        let effective = NotificationSettings { light: NotificationLight::Red, ..stored.clone() };
        let ChannelBinding::UseSnapshot(snapshot) =
            bind_channel(true, false, &stored, 2, Some(effective.clone()))
        else {
            panic!("expected channel snapshot");
        };
        let pending = Edit::from_string_preference("account_ringtone", Some(""))
            .unwrap()
            .stage(&effective, 0, Some(&snapshot))
            .unwrap();
        let mut matching = stored.clone();
        apply(&pending, &mut matching, 2);
        assert!(!matching.ring_enabled);
        assert_eq!(matching.ringtone, None);
        assert_eq!(matching.light, NotificationLight::Red);

        let mut newer_version = stored.clone();
        apply(&pending, &mut newer_version, 3);
        assert_eq!(newer_version.light, NotificationLight::Disabled);

        let mut changed = NotificationSettings { light: NotificationLight::Blue, ..stored };
        apply(&pending, &mut changed, 2);
        assert_eq!(changed.light, NotificationLight::Blue);
    }

    #[test]
    fn binding_does_not_displace_pending_edits_or_another_account() {
        let stored = settings();
        assert!(matches!(bind_channel(false, false, &stored, 0, None), ChannelBinding::KeepCurrent));
        assert!(matches!(bind_channel(true, true, &stored, 0, None), ChannelBinding::KeepCurrent));
        assert!(matches!(bind_channel(true, false, &stored, 0, None), ChannelBinding::UseStored));
    }

    #[test]
    fn color_only_recreates_account_colored_channel_and_batch_deduplicates() {
        let mut displayed = settings();
        let color = Edit::AccountColor(20).stage(&displayed, 10, None).unwrap();
        assert!(PendingEdit::after_save_for_batch(&[color]).is_empty());
        displayed.light = NotificationLight::AccountColor;
        let color = Edit::AccountColor(20).stage(&displayed, 10, None).unwrap();
        let vibration = Edit::from_string_preference(
            "account_combined_vibration", Some("true|Pattern1|3"),
        )
        .unwrap()
        .stage(&displayed, 10, None)
        .unwrap();
        assert_eq!(PendingEdit::after_save_for_batch(&[color, vibration]).len(), 2);
        assert!(Edit::AccountColor(10).stage(&displayed, 10, None).is_none());
    }
}
