//! The only durable login record lives in the signed-in desktop user's OS
//! vault. Use one named item, never a search by server, email or display label.
//! This namespace separates app entries, not other processes in the same OS user.
use super::{imap_admission::{AdmissionError, Response}, imap_mirror::Mailbox};
use std::fs::File;

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
use linux as platform;
#[cfg(windows)]
mod windows;
#[cfg(windows)]
use windows as platform;

const RESERVED: &str = "app.smallthings.email:desktop-auth:";
pub(super) const PENDING: &str = "app.smallthings.email:desktop-auth:staging";
pub(super) fn identifier(instance: i64) -> String {
    format!("{RESERVED}1:manual:{instance:016x}")
}

pub(super) fn reserved(label: &str) -> bool {
    let prefix = RESERVED.trim_end_matches(':');
    label.trim_start().get(..prefix.len()).is_some_and(|s| s.eq_ignore_ascii_case(prefix))
}

pub(super) fn uses_password(mailbox: &Mailbox, instance: i64) -> Result<bool, String> {
    if !reserved(&mailbox.account) { return Ok(false); }
    if mailbox.account != identifier(instance) { return Err("Unsupported IMAP sign-in configuration.".into()); }
    Ok(true)
}

pub(super) const UNAVAILABLE: &str = "Cannot use the system password store.";
pub(super) const MISSING: &str = "No saved sign-in for this profile. Create a new profile to sign in.";
pub(super) const INPUT: &str = "Enter a username and an app password.";
const REPLACED: &str = "Create a new profile for a different user.";
const MAX_BLOB: usize = 2049;

pub(crate) struct Credentials(Vec<u8>);
impl Credentials {
    // The separator and trailing NUL never occur in either field. Neither the
    // account identifier nor the OS item's name/description embeds a username.
    pub(crate) fn new(user: &str, password: &str) -> Result<Self, &'static str> {
        if [user, password].into_iter().any(|v| v.is_empty() || v.len() > 1024 || v.chars().any(char::is_control))
            || user.trim() != user { return Err(INPUT); }
        let mut value = Vec::with_capacity(user.len() + password.len() + 2);
        value.extend_from_slice(user.as_bytes());
        value.push(1);
        value.extend_from_slice(password.as_bytes());
        value.push(0);
        Ok(Self(value))
    }

    fn from_blob(bytes: &[u8]) -> Result<Self, &'static str> {
        if bytes.len() > MAX_BLOB { return Err(UNAVAILABLE); }
        let (user, password) = std::str::from_utf8(bytes).ok().and_then(|s| s.split_once('\x01')).ok_or(UNAVAILABLE)?;
        Self::new(user, password).map_err(|_| UNAVAILABLE)
    }

    fn fields(&self) -> Result<(&str, &str), &'static str> {
        let bytes = self.0.strip_suffix(&[0]).ok_or(UNAVAILABLE)?;
        std::str::from_utf8(bytes).ok().and_then(|s| s.split_once('\x01')).ok_or(UNAVAILABLE)
    }
}
impl Drop for Credentials {
    fn drop(&mut self) {
        for byte in &mut self.0 { unsafe { std::ptr::write_volatile(byte, 0); } }
    }
}

pub(super) struct Key(String);

impl Key {
    pub(super) fn for_profile(file: &File, mailbox: &Mailbox, instance: i64) -> Result<Self, String> {
        if !uses_password(mailbox, instance)? { return Err(UNAVAILABLE.into()); }
        let id = crate::draft::preference_file_tag(file).map_err(|_| UNAVAILABLE)?;
        let mut frame = Vec::new();
        frame.extend_from_slice(&mailbox.port.to_be_bytes());
        frame.extend_from_slice(&instance.to_be_bytes());
        for part in [&id, &mailbox.host, &mailbox.account, &mailbox.mailbox] {
            frame.extend_from_slice(&(part.len() as u64).to_be_bytes());
            frame.extend_from_slice(part.as_bytes());
        }
        let hash = platform::digest(&frame)?;
        Ok(Self(format!("app.smallthings.email/imap/manual-v1/{hash}")))
    }

    pub(super) fn install(&self, value: &Credentials) -> Result<(), &'static str> {
        self.install_with(&Platform, value)
    }

    fn install_with(&self, vault: &impl Store, value: &Credentials) -> Result<(), &'static str> {
        if vault.get(self)?.is_some() { return Err(UNAVAILABLE); }
        vault.put(self, value)
    }

    pub(super) fn discard_new(&self) -> Result<(), &'static str> { Platform.remove(self) }

    pub(super) fn change(&self, next: Option<&Credentials>, current: impl Fn() -> bool) -> Result<(), &'static str> {
        self.change_if_current(&Platform, next, current)
    }

    fn change_if_current(&self, vault: &impl Store, next: Option<&Credentials>, current: impl Fn() -> bool) -> Result<(), &'static str> {
        let saved = vault.get(self)?.ok_or(MISSING)?;
        if !current() { return Err(crate::store::SOURCE_CHANGED); }
        if let Some(next) = next {
            if saved.fields()?.0 != next.fields()?.0 { return Err(REPLACED); }
            vault.put(self, next)
        } else {
            vault.remove(self)
        }
    }

    pub(super) fn response(&self) -> Result<Response, AdmissionError> {
        let saved = Platform.get(self).map_err(|_| AdmissionError::VaultUnavailable)?
            .ok_or(AdmissionError::NoEntry)?;
        let (user, password) = saved.fields().map_err(|_| AdmissionError::NeedsSignIn)?;
        Response::app_password(user, password)
    }
}

trait Store {
    fn get(&self, key: &Key) -> Result<Option<Credentials>, &'static str>;
    fn put(&self, key: &Key, value: &Credentials) -> Result<(), &'static str>;
    fn remove(&self, key: &Key) -> Result<(), &'static str>;
}
struct Platform;

// Desktop unit tests must never open a user's vault, even when a bad input
// unexpectedly gets past account admission.
#[cfg(test)]
impl Store for Platform {
    fn get(&self, _: &Key) -> Result<Option<Credentials>, &'static str> { Err(UNAVAILABLE) }
    fn put(&self, _: &Key, _: &Credentials) -> Result<(), &'static str> { Err(UNAVAILABLE) }
    fn remove(&self, _: &Key) -> Result<(), &'static str> { Err(UNAVAILABLE) }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;

    #[derive(Default)]
    struct Synthetic(RefCell<Option<Credentials>>);
    impl Store for Synthetic {
        fn get(&self, _: &Key) -> Result<Option<Credentials>, &'static str> {
            self.0.borrow().as_ref().map(|stored| Credentials::from_blob(&stored.0[..stored.0.len() - 1])).transpose()
        }
        fn put(&self, _: &Key, value: &Credentials) -> Result<(), &'static str> {
            *self.0.borrow_mut() = Some(Credentials::from_blob(&value.0[..value.0.len() - 1])?);
            Ok(())
        }
        fn remove(&self, _: &Key) -> Result<(), &'static str> { self.0.take(); Ok(()) }
    }

    #[test]
    fn only_same_user_can_rotate_and_loss_requires_new_setup() {
        let store = Synthetic::default();
        let key = Key(String::new());
        let value = Credentials::new("fixture", "synthetic").unwrap();
        let another = Credentials::new("Fixture", "other").unwrap();
        assert!(key.change_if_current(&store, Some(&value), || true).is_err());
        key.install_with(&store, &value).unwrap();
        assert!(key.install_with(&store, &another).is_err());
        assert!(key.change_if_current(&store, None, || false).is_err());
        assert!(key.change_if_current(&store, Some(&another), || true).is_err());
        key.change_if_current(&store, Some(&Credentials::new("fixture", "changed").unwrap()), || true).unwrap();
        key.change_if_current(&store, None, || true).unwrap();
        assert!(key.change_if_current(&store, Some(&value), || true).is_err());
        for b in [b"a\x01b\x01c".as_slice(), b"bad", b"\0\x01b", b"u\x01"] {
            assert!(Credentials::from_blob(b).is_err());
        }
    }

    #[test]
    fn namespace_requires_exact_file_instance_endpoint_and_folder() {
        let f = crate::tests::Fixture::new();
        let a = File::create(f.path()).unwrap();
        let b = File::create(f.path().with_extension("other")).unwrap();
        let mut m = Mailbox { host: "example.invalid".into(), port: 993,
            account: identifier(7), mailbox: "INBOX".into() };
        let key = |file: &File, mailbox: &Mailbox| Key::for_profile(file, mailbox, 7).unwrap().0;
        let original = key(&a, &m);
        assert!(key(&b, &m) != original);
        assert!(Key::for_profile(&a, &m, 8).is_err());
        m.port = 994;
        assert!(key(&a, &m) != original);
        m.port = 993;
        m.mailbox = "Other".into();
        assert!(key(&a, &m) != original);
        m.mailbox = "INBOX".into();
        m.host = "other.invalid".into();
        assert!(key(&a, &m) != original);
        m.account = format!("{RESERVED}future");
        assert!(uses_password(&m, 7).is_err());
        m.account = " APP.SMALLTHINGS.EMAIL:DESKTOP-AUTH".into();
        assert!(uses_password(&m, 7).is_err());
        m.account = "Legacy".into();
        assert!(!uses_password(&m, 7).unwrap());
    }
}
