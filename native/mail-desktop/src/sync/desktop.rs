//! One-shot desktop refresh. Keep admission, ownership and presentation distinct:
//! a worker result is not permission to follow a new occupant of a profile path.
use super::{FirstMaildirScan, ManualRefresh, Outcome, RefreshError, RefreshSource, RegisteredMaildir};
use crate::store::SOURCE_CHANGED;
use std::{fs::File, path::{Path, PathBuf}, sync::Arc};

pub(crate) enum Request {
    Choose(PathBuf, Option<Arc<File>>, Option<RefreshSource>),
    Retry(FirstMaildirScan),
    Check(ManualRefresh),
}

pub(crate) struct Owner {
    pub file: Arc<File>,
    pub source: RefreshSource,
    pub created: bool,
    pub profile: PathBuf,
}

pub(crate) struct Receipt<T> {
    pub owner: Option<Owner>,
    pub retry: bool,
    pub result: Result<T, RefreshError>,
}

impl Owner {
    fn maildir(profile: &Path, target: &FirstMaildirScan, created: bool) -> Self {
        Self {
            file: target.file.clone(),
            source: RefreshSource::Maildir(target.source.as_os_str().into()),
            created,
            profile: profile.to_owned(),
        }
    }
}

impl Request {
    pub(crate) fn choose(app: &crate::App, source: PathBuf) -> Result<Self, String> {
        if app.profile_missing != app.source_file.is_none() { return Err(SOURCE_CHANGED.into()); }
        Ok(Self::Choose(source, app.source_file.clone(), app.refresh_source.clone()))
    }

    // No service receives a retry or Check mail command. Only the chooser
    // delegate can rebind an already-enabled OS watcher.
    pub(crate) fn run<T>(
        self,
        profile: &Path,
        choose: impl FnOnce(&Path, &RegisteredMaildir) -> Result<T, String>,
        present: impl FnOnce(Outcome) -> Result<T, String>,
    ) -> Receipt<T> {
        let retry = matches!(&self, Self::Retry(_));
        let mut owner = None;
        let mut maildir_registered = false;
        let result = (|| match self {
            Self::Choose(path, file, prior) => {
                let source = super::maildir_destination(profile, &path)?;
                if prior.is_some_and(|registered| !matches!(registered, RefreshSource::Maildir(path)
                    if path.as_ref() == source.as_os_str())) {
                    return Err("The profile does not match the selected Maildir.".into());
                }
                let chosen = RegisteredMaildir::from_picker(profile, source, file)?;
                owner = Some(Owner::maildir(profile, &chosen.target, chosen.fresh));
                let scanned = choose(profile, &chosen);
                maildir_registered = chosen.is_current(profile);
                if !maildir_registered { return Err(SOURCE_CHANGED.into()); }
                scanned
            }
            Self::Retry(target) => {
                owner = Some(Owner::maildir(profile, &target, false));
                super::retry_first_maildir_scan(profile, &target).and_then(present)
            }
            Self::Check(target) => {
                let outcome = target.run(profile)?;
                owner = Some(Owner { file: target.file, source: target.source, created: false, profile: profile.to_owned() });
                present(outcome)
            }
        })().map_err(|message| RefreshError { message, maildir_registered });
        Receipt { owner, retry, result }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{App, tests::Fixture};
    use std::fs;

    fn maildir(profile: &Path) -> PathBuf {
        let path = profile.with_file_name("local");
        for name in ["cur", "new", "tmp"] { fs::create_dir_all(path.join(name)).unwrap(); }
        path
    }

    fn run(profile: &Path, request: Request) -> Receipt<Outcome> {
        request.run(profile, |p, selected| selected.scan(p), Ok)
    }

    #[test]
    fn welcome_and_existing_file_never_trade_authority() {
        let fixture = Fixture::new();
        let path = fixture.path();
        let source = maildir(&path);
        let mut app = App::open(&path);
        let late = Request::choose(&app, source.clone()).unwrap();
        let first = run(&path, Request::choose(&app, source.clone()).unwrap());
        assert!(first.result.is_ok());
        assert_eq!(app.publish_refresh(first.owner.as_ref()).unwrap(), crate::FeedChange::OtherMailbox);
        assert!(run(&path, late).result.is_err());
        assert!(app.publish_refresh(first.owner.as_ref()).is_err());
        let held = app.source_file.clone().unwrap();
        let check = run(&path, Request::Check(app.manual_request().unwrap()));
        assert!(check.result.is_ok());
        fs::rename(&path, path.with_extension("old")).unwrap();
        assert!(run(&path, Request::choose(&app, source.clone()).unwrap()).result.is_err());
        assert!(!path.exists());
        super::super::configure_maildir(&path, &source).unwrap();
        assert!(app.publish_refresh(check.owner.as_ref()).is_err());
        assert!(Arc::ptr_eq(app.source_file.as_ref().unwrap(), &held));
        assert!(run(&path, Request::choose(&app, source).unwrap()).result.is_err());
    }

    #[test]
    fn failed_first_scan_retains_retry_only_for_its_own_registration() {
        let fixture = Fixture::new();
        let path = fixture.path();
        let mut app = App::open(&path);
        let source = maildir(&path);
        let first = Request::choose(&app, source).unwrap().run(&path, |_, _| Err("offline".into()), Ok);
        assert!(first.result.err().unwrap().maildir_registered);
        app.publish_refresh(first.owner.as_ref()).unwrap();
        let target = app.first_scan_target().unwrap();
        let done = run(&path, Request::Retry(target));
        assert!(done.retry && done.result.is_ok());
        fixture.exec(c"UPDATE mirror SET source=CAST(source || '/.' AS BLOB)");
        assert!(app.publish_refresh(done.owner.as_ref()).is_err());
        assert!(app.maildir_first_scan_pending());
    }
}
