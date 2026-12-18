//! Per-profile Mail refresh requests and event-driven local delivery.
use super::maildir_watch::{self, Wake, Watch};
use crate::{profile_path::profile_key, sync::{FirstMaildirScan, Outcome, RegisteredMaildir}};
use std::env;
use std::fs::{self, DirBuilder, File, OpenOptions};
use std::io::{self, Read, Write};
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::{DirBuilderExt, FileTypeExt, MetadataExt, OpenOptionsExt};
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::{Path, PathBuf};
use std::time::Duration;

unsafe extern "C" { fn geteuid() -> u32; }
fn runtime_dir() -> io::Result<PathBuf> {
    env::var_os("XDG_RUNTIME_DIR").map(PathBuf::from).filter(|p| p.is_absolute())
        .map(|p| p.join("app.smallthings.email"))
        .ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "No Linux session runtime directory"))
}

fn endpoint(dir: &Path, profile: &Path) -> PathBuf {
    // UNIX socket names are short. Verify the full profile path on receipt.
    let id = profile.as_os_str().as_bytes().iter().fold(0xcbf29ce484222325u64,
        |hash, &byte| (hash ^ u64::from(byte)).wrapping_mul(0x100000001b3));
    dir.join(format!("{id:016x}.sock"))
}
struct Server { addr: PathBuf, listener: UnixListener, _lock: File }
impl Drop for Server { fn drop(&mut self) { let _ = fs::remove_file(&self.addr); } }
impl Server {
    fn bind(dir: &Path, profile: &Path) -> io::Result<Self> {
        match DirBuilder::new().mode(0o700).create(dir) {
            Ok(()) => (),
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => (),
            Err(e) => return Err(e),
        }
        let st = fs::symlink_metadata(dir)?;
        if !st.is_dir() || st.uid() != unsafe { geteuid() } || st.mode() & 0o077 != 0 {
            return Err(io::Error::new(io::ErrorKind::PermissionDenied, "Mail runtime directory must be private"));
        }
        let addr = endpoint(dir, profile);
        let lock = OpenOptions::new().create(true).truncate(false).write(true).mode(0o600)
            .open(addr.with_extension("lock"))?;
        super::file_lock::try_exclusive(&lock)?;
        match fs::symlink_metadata(&addr) {
            Ok(st) if st.file_type().is_socket() => fs::remove_file(&addr)?,
            Ok(_) => return Err(io::Error::new(io::ErrorKind::AlreadyExists, "Unexpected file at Mail socket path")),
            Err(e) if e.kind() == io::ErrorKind::NotFound => (),
            Err(e) => return Err(e),
        }
        let listener = UnixListener::bind(&addr)?;
        Ok(Self { addr, listener, _lock: lock })
    }
}

// Legacy CLI requests use only the path length. Setting the high bit makes
// an older service reject a typed request before it could run a generic pass.
const SELECTION: u16 = 0x8000;

fn read_selection(stream: &mut UnixStream, profile: &Path) -> io::Result<RegisteredMaildir> {
    let mut header = [0; 21];
    stream.read_exact(&mut header)?;
    let n = u32::from_be_bytes(header[17..].try_into().unwrap()) as usize;
    let invalid = || io::Error::new(io::ErrorKind::InvalidInput, "Maildir selection changed.");
    if n == 0 || n > 65536 || header[16] > 1 { return Err(invalid()); }
    let mut bytes = vec![0; n];
    stream.read_exact(&mut bytes)?;
    let source = PathBuf::from(std::ffi::OsStr::from_bytes(&bytes));
    if !source.is_absolute() || bytes.contains(&0) { return Err(invalid()); }
    let file = crate::store::open_file_witness(profile)?;
    let identity = file.metadata()?;
    if !identity.is_file() || header[..8] != identity.dev().to_be_bytes()
        || header[8..16] != identity.ino().to_be_bytes() { return Err(invalid()); }
    let selected = RegisteredMaildir {
        target: FirstMaildirScan { file: std::sync::Arc::new(file), source },
        fresh: header[16] != 0,
    };
    if !selected.is_current(profile) { return Err(invalid()); }
    Ok(selected)
}

fn handle(mut stream: UnixStream, profile: &Path, run: &mut impl FnMut(Option<RegisteredMaildir>) -> Result<Outcome, String>) -> io::Result<()> {
    stream.set_read_timeout(Some(Duration::from_secs(2)))?;
    let mut header = [0; 2];
    stream.read_exact(&mut header)?;
    let word = u16::from_be_bytes(header);
    let len = usize::from(word & !SELECTION);
    if len == 0 || len > 4096 || len != profile.as_os_str().len() { return stream.write_all(&[2]); }
    let mut bytes = vec![0; len];
    stream.read_exact(&mut bytes)?;
    if bytes != profile.as_os_str().as_bytes() {return stream.write_all(&[2]);}
    let selection = if word & SELECTION != 0 {
        match read_selection(&mut stream, profile) {
            Ok(selected) => Some(selected),
            Err(_) => return stream.write_all(&[2]),
        }
    } else { None };
    let (kind, counts) = match run(selection) {
        Err(_) => return stream.write_all(&[1]),
        Ok(Outcome::NotConfigured) => return stream.write_all(&[4]),
        Ok(Outcome::Synced { added, updated, removed }) => (3, [added, updated, removed]),
        Ok(Outcome::MoreAvailable { added, updated, removed }) => (5, [added, updated, removed]),
    };
    let mut reply = [0; 25];
    reply[0] = kind;
    for (dst, count) in reply[1..].chunks_exact_mut(8).zip(counts) {
        dst.copy_from_slice(&(count as u64).to_be_bytes());
    }
    stream.write_all(&reply)
}
fn observe(selected: Option<&RegisteredMaildir>) -> Option<Watch> {
    selected.and_then(|r| match Watch::arm(&r.target.source) {
        Ok(watch) => Some(watch),
        Err(_) => { eprintln!("Email: Maildir observation unavailable"); None }
    })
}

pub fn serve(profile: &Path, mut run: impl FnMut() -> Result<Outcome, String>) -> Result<(), String> {
    let profile = profile_key(profile).map_err(|e| e.to_string())?;
    let dir = runtime_dir().map_err(|e| e.to_string())?;
    let server = Server::bind(&dir, &profile).map_err(|e| e.to_string())?;
    let captured = RegisteredMaildir::watched(&profile);
    let failed = captured.is_err();
    let mut source = captured.ok().flatten();
    let mut watch = observe(source.as_ref());
    let startup_failed = failed || match &source {
        Some(selected) => selected.sync_watched(&profile).is_err(),
        None => crate::sync::run_automatic(&profile).is_err(),
    };
    if startup_failed { eprintln!("Email: initial background refresh failed"); }
    loop {
        match maildir_watch::wait(&server.listener, watch.as_mut()).map_err(|e| e.to_string())? {
            Wake::Request(stream) => {
                let _ = handle(stream, &profile, &mut |selected| {
                    if let Some(selected) = selected {
                        // Only a validated Maildir may replace the watcher. Arm
                        // before scanning so deliveries racing the scan survive.
                        watch = observe(Some(&selected));
                        let result = selected.scan(&profile);
                        source = Some(selected);
                        return result;
                    }
                    // Re-arm only after accepting this profile's request. A rejected
                    // request cannot discard pending notifications.
                    source = RegisteredMaildir::watched(&profile).ok().flatten();
                    watch = observe(source.as_ref());
                    run()
                });
            }
            Wake::Maildir => {
                // A full snapshot subsumes queued rename pairs and bursts. Arm a
                // fresh queue *before* the snapshot so changes during it aren't lost.
                watch = observe(source.as_ref());
                if let Some(source) = &source {
                    // The existing writer revalidates the registered source before scanning.
                    // Directory input must never trigger remote sync on a replaced profile.
                    if source.sync_watched(&profile).is_err() {
                        eprintln!("Email: background Maildir refresh failed");
                    }
                }
            }
        }
    }
}
#[cfg(test)]
fn request_at(dir: &Path, profile: &Path) -> io::Result<Option<Outcome>> {
    dispatch_at(dir, profile, None)
}
fn dispatch_at(dir: &Path, profile: &Path, selected: Option<&RegisteredMaildir>) -> io::Result<Option<Outcome>> {
    let data = profile.as_os_str().as_bytes();
    if data.is_empty() || data.len() > 4096 {
        return Err(io::Error::new(io::ErrorKind::InvalidInput,"Invalid profile path length"));
    }
    let mut s = match UnixStream::connect(endpoint(dir, profile)) {
        Ok(stream) => stream,
        Err(e) if matches!(e.kind(), io::ErrorKind::NotFound | io::ErrorKind::ConnectionRefused) => return Ok(None),
        Err(e) => return Err(e),
    };
    let flags = if selected.is_some() { SELECTION } else { 0 };
    s.write_all(&((data.len() as u16) | flags).to_be_bytes())?;
    s.write_all(data)?;
    if let Some(selection) = selected {
        let meta = selection.target.file.metadata()?;
        let source = selection.target.source.as_os_str().as_bytes();
        if source.is_empty() || source.len() > 65536 {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, "Invalid Maildir path length."));
        }
        s.write_all(&meta.dev().to_be_bytes())?;
        s.write_all(&meta.ino().to_be_bytes())?;
        s.write_all(&[u8::from(selection.fresh)])?;
        s.write_all(&(source.len() as u32).to_be_bytes())?;
        s.write_all(source)?;
    }
    let mut result = [0];
    s.read_exact(&mut result)?;
    match result[0] {
        tag @ (3 | 5) => {
            let mut data = [0; 24];
            s.read_exact(&mut data)?;
            let mut counts = [0; 3];
            for (count, bytes) in counts.iter_mut().zip(data.chunks_exact(8)) {
                *count = usize::try_from(u64::from_be_bytes(bytes.try_into().unwrap()))
                    .map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "Invalid message count"))?;
            }
            let [added, updated, removed] = counts;
            Ok(Some(if tag == 3 { Outcome::Synced { added, updated, removed } }
                    else { Outcome::MoreAvailable { added, updated, removed } }))
        }
        4 => Ok(Some(Outcome::NotConfigured)),
        1 => Err(io::Error::other("Background refresh failed")),
        _ => Err(io::Error::other("Background worker did not accept this profile")),
    }
}

/// None means no process accepted the request. A lost reply after dispatch is an error.
pub fn request_sync(profile: &Path) -> io::Result<Option<Outcome>> {
    request(profile, None)
}

pub(crate) fn request_selection(profile: &Path, selected: &RegisteredMaildir) -> io::Result<Option<Outcome>> {
    request(profile, Some(selected))
}

fn request(profile: &Path, selected: Option<&RegisteredMaildir>) -> io::Result<Option<Outcome>> {
    match runtime_dir() {
        Ok(dir) => dispatch_at(&dir, &profile_key(profile)?, selected),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn service_refresh_is_serial_exclusive_and_recovers_after_failure() {
        let dir = env::temp_dir().join(format!("mail-worker-unit-{}", std::process::id()));
        let profile = dir.join("test.db");
        let server = Server::bind(&dir, &profile).unwrap();
        assert!(Server::bind(&dir, &profile).is_err());
        assert_eq!(request_at(&dir, &dir.join("other.db")).unwrap(), None);
        std::thread::scope(|scope| {
            let calls = scope.spawn(|| {
                let mut n = 0;
                for stream in server.listener.incoming().take(4) {
                    handle(stream.unwrap(), &profile, &mut |selected| {
                        assert!(selected.is_none());
                        n += 1;
                        match n {
                            1 => Err("temporary".into()),
                            2 => Ok(Outcome::NotConfigured),
                            3 => Ok(Outcome::Synced { added: 3, updated: 5, removed: 17 }),
                            _ => Ok(Outcome::MoreAvailable { added: 31, updated: 2, removed: 0 }),
                        }
                    }).unwrap();
                }
                n
            });
            assert!(request_at(&dir, &profile).is_err());
            assert_eq!(request_at(&dir, &profile).unwrap(), Some(Outcome::NotConfigured));
            assert_eq!(request_at(&dir, &profile).unwrap(), Some(Outcome::Synced { added: 3, updated: 5, removed: 17 }));
            assert_eq!(request_at(&dir, &profile).unwrap(), Some(Outcome::MoreAvailable { added: 31, updated: 2, removed: 0 }));
            assert_eq!(calls.join().unwrap(), 4);
        });
        drop(server);
        assert_eq!(request_at(&dir, &profile).unwrap(), None);
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn chooser_holds_the_original_file_and_exact_maildir_registration() {
        let fixture = crate::tests::Fixture::new();
        let profile = fixture.path();
        let dir = profile.parent().unwrap().join("session");
        let source = profile.with_file_name("mail");
        for part in ["cur", "new", "tmp"] { fs::create_dir_all(source.join(part)).unwrap(); }
        crate::sync::refresh_selected(&profile, Some(&source), |selected| {
            let selected = selected.unwrap();
            let server = Server::bind(&dir, &profile).unwrap();
            std::thread::scope(|scope| {
                let worker = scope.spawn(|| {
                    let mut calls = 0;
                    for stream in server.listener.incoming().take(3) {
                        handle(stream.unwrap(), &profile, &mut |request| {
                            let selection = request.expect("never dispatch a generic path scan");
                            assert!(selection.fresh);
                            calls += 1;
                            selection.scan(&profile)
                        }).unwrap();
                    }
                    calls
                });
                assert!(matches!(dispatch_at(&dir, &profile, Some(selected)), Ok(Some(Outcome::Synced { .. }))));
                fixture.exec(c"UPDATE mirror SET source=CAST(source || '/.' AS BLOB)");
                assert!(dispatch_at(&dir, &profile, Some(selected)).is_err());
                fixture.exec(c"UPDATE mirror SET source=substr(source,1,length(source)-2)");
                fs::rename(&profile, profile.with_extension("old")).unwrap();
                crate::sync::configure_maildir(&profile, &source).unwrap();
                assert!(dispatch_at(&dir, &profile, Some(selected)).is_err());
                assert_eq!(worker.join().unwrap(), 1);
            });
            Ok(())
        }).err().expect("replacement cannot be published");
    }

    #[test]
    fn profile_identity_survives_database_creation_via_symlinked_directory() {
        let dir = env::temp_dir().join(format!("mail-worker-alias-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        fs::create_dir(dir.join("db")).unwrap();
        std::os::unix::fs::symlink(dir.join("db"), dir.join("alias")).unwrap();
        let alias = dir.join("alias/profile.db");
        let before = profile_key(&alias).unwrap();
        File::create(&alias).unwrap();
        assert_eq!(before, profile_key(&alias).unwrap());
        assert_eq!(before, profile_key(&dir.join("db/profile.db")).unwrap());
        fs::remove_dir_all(dir).unwrap();
    }
}
