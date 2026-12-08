//! Per-profile Mail refresh requests and event-driven local delivery.
use super::maildir_watch::{self, Wake, Watch};
use crate::{profile_path::profile_key, sync::Outcome};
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

fn handle(mut stream: UnixStream, profile: &Path, run: &mut impl FnMut() -> Result<Outcome, String>) -> io::Result<()> {
    stream.set_read_timeout(Some(Duration::from_secs(2)))?;
    let mut header = [0; 2];
    stream.read_exact(&mut header)?;
    let len = usize::from(u16::from_be_bytes(header));
    if len == 0 || len > 4096 || len != profile.as_os_str().len() { return stream.write_all(&[2]); }
    let mut bytes = vec![0; len];
    stream.read_exact(&mut bytes)?;
    if bytes != profile.as_os_str().as_bytes() {return stream.write_all(&[2]);}
    let (kind, counts) = match run() {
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
fn observe(source: Option<&Path>) -> Option<Watch> {
    source.and_then(|source| match Watch::arm(source) {
        Ok(watch) => Some(watch),
        Err(_) => { eprintln!("Email: Maildir observation unavailable"); None }
    })
}

pub fn serve(profile: &Path, mut run: impl FnMut() -> Result<Outcome, String>) -> Result<(), String> {
    let profile = profile_key(profile).map_err(|e| e.to_string())?;
    let dir = runtime_dir().map_err(|e| e.to_string())?;
    let server = Server::bind(&dir, &profile).map_err(|e| e.to_string())?;
    let mut source = crate::sync::source_path(&profile).ok().flatten();
    let mut watch = observe(source.as_deref());
    if crate::sync::run_automatic(&profile).is_err() { eprintln!("Email: initial background refresh failed"); }
    loop {
        match maildir_watch::wait(&server.listener, watch.as_mut()).map_err(|e| e.to_string())? {
            Wake::Request(stream) => {
                let _ = handle(stream, &profile, &mut || {
                    // Re-arm only after accepting this profile's request. A rejected
                    // request cannot discard pending notifications.
                    if let Ok(current) = crate::sync::source_path(&profile) { source = current; }
                    watch = observe(source.as_deref());
                    run()
                });
            }
            Wake::Maildir => {
                // A full snapshot subsumes queued rename pairs and bursts. Arm a
                // fresh queue *before* the snapshot so changes during it aren't lost.
                watch = observe(source.as_deref());
                if let Some(source) = &source {
                    // The existing writer revalidates the registered source before scanning.
                    // Directory input must never trigger remote sync on a replaced profile.
                    if crate::sync::sync_watched_maildir(&profile, source).is_err() {
                        eprintln!("Email: background Maildir refresh failed");
                    }
                }
            }
        }
    }
}
fn request_at(dir: &Path, profile: &Path) -> io::Result<Option<Outcome>> {
    let data = profile.as_os_str().as_bytes();
    if data.is_empty() || data.len() > 4096 {
        return Err(io::Error::new(io::ErrorKind::InvalidInput,"Invalid profile path length"));
    }
    let mut s = match UnixStream::connect(endpoint(dir, profile)) {
        Ok(stream) => stream,
        Err(e) if matches!(e.kind(), io::ErrorKind::NotFound | io::ErrorKind::ConnectionRefused) => return Ok(None),
        Err(e) => return Err(e),
    };
    s.write_all(&(data.len() as u16).to_be_bytes())?;
    s.write_all(data)?;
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
    match runtime_dir() {
        Ok(dir) => request_at(&dir, &profile_key(profile)?),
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
                    handle(stream.unwrap(), &profile, &mut || {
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
