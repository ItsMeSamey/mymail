use super::{exclusive, try_exclusive};
use crate::tests::Fixture;
use std::{
    env,
    fs::File,
    io::{self, Read, Write},
    os::{linux::net::SocketAddrExt, unix::net::{SocketAddr, UnixDatagram}},
    path::PathBuf,
    process::{Child, Command, Stdio},
    time::Duration,
};

struct Reap(Child);
impl Drop for Reap {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}

#[test]
fn lock_survives_contention_across_exec() {
    // Use a Linux abstract address so long TMPDIR paths cannot exceed sun_path.
    let address = |path: &std::path::Path| {
        let name = path.parent().unwrap().file_name().unwrap().as_encoded_bytes();
        SocketAddr::from_abstract_name(name).unwrap()
    };
    const CHILD_PATH: &str = "MAIL_TEST_FLOCK_CHILD_PATH";
    if let Some(path) = env::var_os(CHILD_PATH) {
        let path = PathBuf::from(path);
        let contender = File::options().read(true).write(true).open(&path).unwrap();
        let signal = UnixDatagram::unbound().unwrap();
        signal.connect_addr(&address(&path)).unwrap();
        assert_eq!(try_exclusive(&contender).unwrap_err().kind(), io::ErrorKind::WouldBlock);
        signal.send(b"C").unwrap();
        exclusive(&contender).unwrap();
        signal.send(b"A").unwrap();
        // Keep ownership until the parent has checked it on a fresh descriptor.
        let mut ack = [0];
        io::stdin().read_exact(&mut ack).unwrap();
        assert_eq!(&ack, b"R");
        return;
    }

    let fixture = Fixture::new();
    let path = fixture.path().with_extension("lock");
    let owner = File::create_new(&path).unwrap();
    try_exclusive(&owner).unwrap();
    let signal = UnixDatagram::bind_addr(&address(&path)).unwrap();
    signal.set_read_timeout(Some(Duration::from_secs(10))).unwrap();

    let module = module_path!().split_once("::").unwrap().1;
    let mut child = Reap(Command::new(env::current_exe().unwrap())
        .args(["--exact", &format!("{module}::lock_survives_contention_across_exec")])
        .env(CHILD_PATH, &path).stdin(Stdio::piped()).spawn().unwrap());
    let mut event = [0];
    assert_eq!(signal.recv(&mut event).unwrap(), 1);
    assert_eq!(&event, b"C");
    drop(owner);
    assert_eq!(signal.recv(&mut event).unwrap(), 1);
    assert_eq!(&event, b"A");
    let observer = File::options().read(true).write(true).open(&path).unwrap();
    assert_eq!(try_exclusive(&observer).unwrap_err().kind(), io::ErrorKind::WouldBlock);
    child.0.stdin.take().unwrap().write_all(b"R").unwrap();
    assert!(child.0.wait().unwrap().success());
    try_exclusive(&observer).unwrap();
}


#[test]
fn directory_lock_lasts_until_the_last_shared_descriptor_is_closed() {
    let fixture = Fixture::new();
    let path = fixture.path();
    let dir = path.parent().unwrap();
    let current = File::open(dir).unwrap();
    let duplicate = current.try_clone().unwrap();
    let other = File::open(dir).unwrap();
    exclusive(&current).unwrap();
    drop(current);
    let failure = try_exclusive(&other).unwrap_err();
    assert_eq!(failure.kind(), io::ErrorKind::WouldBlock);
    assert_eq!(failure.raw_os_error(), Some(libc::EWOULDBLOCK));
    drop(duplicate);
    try_exclusive(&other).unwrap();
}
