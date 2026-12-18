//! A setup or management dialog returns a typed action, not a connection.
//! Only an explicit Save or Forget dispatches a finite worker. No user name or
//! password is returned to the UI or stored in the registration.
use super::{AccountSwitchSource, MaildirPickerOrigin, SOURCE_CHANGED};
use crate::{App, sync};
use std::path::PathBuf;

pub(crate) enum Entry {
    Preauth(sync::ImapSetup),
    Password(Change),
}
pub(crate) enum Change {
    Create(sync::ImapSetup, sync::Credentials),
    Replace(sync::Credentials),
    Forget,
}

impl Entry {
    pub(crate) fn parse(server: &str, port: &str, label: &str, mailbox: &str,
        user: &str, password: &str, manage: bool) -> Result<Self, &'static str> {
        if manage {
            return Ok(Self::Password(Change::Replace(sync::Credentials::new(user, password)?)));
        }
        if user.is_empty() && password.is_empty() {
            return sync::ImapSetup::parse(server, port, label, mailbox).map(Self::Preauth);
        }
        if !label.is_empty() { return Err("Clear the PREAUTH label to use an app password."); }
        let login = sync::Credentials::new(user, password)?;
        let setup = sync::ImapSetup::parse(server, port, "IMAP", mailbox)?;
        Ok(Self::Password(Change::Create(setup, login)))
    }
}

pub(crate) struct Job {
    visit: u64,
    path: PathBuf,
    change: Change,
    target: Option<sync::ManualRefresh>,
}

pub(crate) enum Applied { New(App), Message(&'static str), Retired }
pub(crate) struct Receipt {
    visit: u64,
    path: PathBuf,
    result: Result<Effect, String>,
}
enum Effect {
    New(AccountSwitchSource),
    Updated(sync::ManualRefresh, &'static str),
}

impl App {
    pub(crate) fn manages_imap_password(&self) -> bool {
        self.store.is_some() && self.source_file.is_some()
            && self.refresh_source.as_ref().is_some_and(sync::RefreshSource::manages_password)
    }

    pub(crate) fn sign_in_job(&self, origin: &MaildirPickerOrigin, change: Change) -> Result<Job, String> {
        if !self.maildir_picker_current(origin)? { return Err(SOURCE_CHANGED.into()); }
        let target = match &change {
            Change::Create(..) if self.offers_imap_setup() => None,
            Change::Replace(_) | Change::Forget if self.manages_imap_password() => Some(self.manual_request()?),
            _ => return Err(SOURCE_CHANGED.into()),
        };
        Ok(Job { visit: self.reader_generation, path: self.profile.clone(), change, target })
    }

    pub(crate) fn finish_sign_in(&self, receipt: Receipt) -> Result<Applied, String> {
        if receipt.visit != self.reader_generation || receipt.path != self.profile {
            return Ok(Applied::Retired);
        }
        match receipt.result? {
            Effect::New(target) if self.offers_imap_setup() =>
                self.stage_created_mirror(target.file, target.source).map(Applied::New),
            Effect::Updated(target, note)
                if self.manages_imap_password() && self.switch_source_current(&AccountSwitchSource {
                    file: target.file.clone(), source: target.source.clone(),
                }) => Ok(Applied::Message(note)),
            _ => Err(SOURCE_CHANGED.into()),
        }
    }
}

impl Job {
    pub(crate) fn run(self) -> Receipt {
        let Self { visit, path, change, target } = self;
        let result = match (change, target) {
            (Change::Create(setup, login), None) => setup.create_with_password(&path, &login)
                .map(|(file, source)| Effect::New(AccountSwitchSource { file, source })),
            (Change::Replace(value), Some(target)) => target.change_password(&path, Some(&value))
                .map(|()| Effect::Updated(target, "App password updated.")),
            (Change::Forget, Some(target)) => target.change_password(&path, None)
                .map(|()| Effect::Updated(target, "Sign-in removed. The local mirror remains readable.")),
            _ => Err(SOURCE_CHANGED.into()),
        };
        Receipt { visit, path, result }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn setup_never_publishes_a_password_account_when_the_store_is_unavailable() {
        let f = crate::tests::Fixture::new();
        let path = f.path();
        let app = App::open(&path);
        let origin = app.maildir_picker_origin().unwrap();
        let parse = |label, user, password| Entry::parse("mail.example.invalid", "993", label, "INBOX", user, password, false);
        assert!(parse("Label", "u", "p").is_err());
        assert!(parse("", "u", "").is_err());
        assert!(matches!(parse("Label", "", ""), Ok(Entry::Preauth(_))));
        let Entry::Password(change) = parse("", "u", "p").unwrap() else { panic!("wrong mode") };
        let job = app.sign_in_job(&origin, change).unwrap();
        assert!(app.finish_sign_in(job.run()).is_err()); // platform vault is replaced in unit builds
        assert!(!path.exists());
    }
}
