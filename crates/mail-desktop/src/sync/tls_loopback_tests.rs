use super::*;
use native_tls::{Certificate, Identity, TlsAcceptor};
use std::fs;
use std::io::{Read, Write};
use std::net::TcpListener;
use std::os::unix::fs::DirBuilderExt;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::thread;

struct Fixture(PathBuf);
impl Fixture {
    fn new() -> Self {
        for next in 0u32.. {
            let path = std::env::temp_dir().join(format!("mail-tls-{}-{next}", std::process::id()));
            match fs::DirBuilder::new().mode(0o700).create(&path) {
                Ok(()) => return Self(path),
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
                Err(e) => panic!("Cannot create local TLS fixture: {e}"),
            }
        }
        unreachable!()
    }
}
impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn openssl(dir: &Path, args: &[&str]) {
    let result = Command::new("openssl")
        .args(args)
        .current_dir(dir)
        .output()
        .expect("Linux TLS tests require the OpenSSL CLI");
    assert!(
        result.status.success(),
        "OpenSSL fixture command failed: {}",
        String::from_utf8_lossy(&result.stderr)
    );
}

// All keys are generated at test time, never read from a user profile, and are
// deleted with the fixture. Only the test connector trusts this disposable CA.
#[test]
fn server_chain_and_hostname_are_both_verified() {
    let fixture = Fixture::new();
    let dir = &fixture.0;
    openssl(
        dir,
        &[
            "req",
            "-x509",
            "-newkey",
            "ec",
            "-pkeyopt",
            "ec_paramgen_curve:P-256",
            "-nodes",
            "-days",
            "1",
            "-subj",
            "/CN=Mail Loopback Test CA",
            "-addext",
            "basicConstraints=critical,CA:TRUE",
            "-keyout",
            "ca.key",
            "-out",
            "ca.crt",
        ],
    );
    openssl(
        dir,
        &[
            "req",
            "-newkey",
            "ec",
            "-pkeyopt",
            "ec_paramgen_curve:P-256",
            "-nodes",
            "-subj",
            "/CN=localhost",
            "-keyout",
            "server.key",
            "-out",
            "server.csr",
        ],
    );
    fs::write(dir.join("extensions"), b"subjectAltName=DNS:localhost\nbasicConstraints=critical,CA:FALSE\nextendedKeyUsage=serverAuth\n").unwrap();
    openssl(
        dir,
        &[
            "x509",
            "-req",
            "-in",
            "server.csr",
            "-CA",
            "ca.crt",
            "-CAkey",
            "ca.key",
            "-CAcreateserial",
            "-days",
            "1",
            "-extfile",
            "extensions",
            "-out",
            "server.crt",
        ],
    );
    openssl(
        dir,
        &[
            "pkcs12",
            "-export",
            "-inkey",
            "server.key",
            "-in",
            "server.crt",
            "-certfile",
            "ca.crt",
            "-out",
            "server.p12",
            "-passout",
            "pass:",
        ],
    );

    let identity = Identity::from_pkcs12(&fs::read(dir.join("server.p12")).unwrap(), "").unwrap();
    let server = TlsAcceptor::new(identity).unwrap();
    let ca = Certificate::from_pem(&fs::read(dir.join("ca.crt")).unwrap()).unwrap();
    let trusted = TlsConnector::builder()
        .add_root_certificate(ca)
        .build()
        .unwrap();
    let timeout = Duration::from_secs(4);
    for (host, trust_fixture, expect_ok) in [
        ("localhost", true, true),
        ("127.0.0.1", true, false),
        ("localhost", false, false),
    ] {
        let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let acceptor = server.clone();
        let sender = thread::spawn(move || {
            let socket = listener.accept().unwrap().0;
            socket.set_read_timeout(Some(timeout)).unwrap();
            socket.set_write_timeout(Some(timeout)).unwrap();
            if let Ok(mut tls) = acceptor.accept(socket) {
                let _ = tls.write_all(b"ok");
            }
        });
        let result = if trust_fixture {
            connect_verified(&trusted, host, port, timeout)
        } else {
            connect(host, port, timeout)
        };
        if expect_ok {
            let mut bytes = [0; 2];
            result.unwrap().read_exact(&mut bytes).unwrap();
            assert_eq!(&bytes, b"ok");
        } else {
            assert_eq!(
                result.unwrap_err().to_string(),
                "IMAP TLS handshake or server verification failed"
            );
        }
        sender.join().unwrap();
    }
}
