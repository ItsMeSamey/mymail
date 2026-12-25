//! Implicit TLS transport for an IMAP account. Protocol greeting and account
//! authentication are performed by the IMAP session owner after the handshake.
use native_tls::{Protocol, TlsConnector, TlsStream};
use std::io;
use std::net::{TcpStream, ToSocketAddrs};
use std::time::{Duration, Instant};

/// Connect with the native trust store and the original configured server name.
/// Each socket operation after the handshake uses the caller's I/O timeout.
pub(crate) fn connect(
    host: &str,
    port: u16,
    timeout: Duration,
) -> io::Result<TlsStream<TcpStream>> {
    if host.is_empty() || host.contains('\0') || port == 0 || timeout.is_zero() {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "Invalid IMAP endpoint",
        ));
    }
    let connector = TlsConnector::builder()
        .min_protocol_version(Some(Protocol::Tlsv12))
        .build()
        .map_err(|_| io::Error::other("Cannot initialize system TLS"))?;
    connect_verified(&connector, host, port, timeout)
}

fn connect_verified(
    connector: &TlsConnector,
    host: &str,
    port: u16,
    timeout: Duration,
) -> io::Result<TlsStream<TcpStream>> {
    let started = Instant::now();
    let mut error = io::Error::new(io::ErrorKind::AddrNotAvailable, "No IMAP server address");
    for address in (host, port).to_socket_addrs()? {
        let budget = || {
            timeout
                .checked_sub(started.elapsed())
                .filter(|left| !left.is_zero())
                .ok_or_else(|| io::Error::new(io::ErrorKind::TimedOut, "IMAP connection timed out"))
        };
        let stream = match TcpStream::connect_timeout(&address, budget()?) {
            Ok(stream) => stream,
            Err(e) => {
                error = e;
                continue;
            }
        };
        let left = budget()?;
        stream.set_read_timeout(Some(left))?;
        stream.set_write_timeout(Some(left))?;
        let tls = connector
            .connect(host, stream)
            .map_err(|_| io::Error::other("IMAP TLS handshake or server verification failed"))?;
        tls.get_ref().set_read_timeout(Some(timeout))?;
        tls.get_ref().set_write_timeout(Some(timeout))?;
        return Ok(tls);
    }
    Err(error)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn invalid_endpoint_fails_before_socket_or_trust_initialization() {
        for (host, port, secs) in [
            ("", 993, 1),
            ("local\0host", 993, 1),
            ("localhost", 0, 1),
            ("localhost", 993, 0),
        ] {
            assert_eq!(
                connect(host, port, Duration::from_secs(secs))
                    .unwrap_err()
                    .kind(),
                io::ErrorKind::InvalidInput
            );
        }
    }
}

#[cfg(all(test, target_os = "linux"))]
#[path = "tls_loopback_tests.rs"]
mod loopback_tests;
