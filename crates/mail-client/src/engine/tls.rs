//! IMAPS with the same trust roots and hostname verification on every platform.
use rustls::{pki_types::ServerName, ClientConfig, ClientConnection, RootCertStore, StreamOwned};
use std::{
    io,
    net::{TcpStream, ToSocketAddrs},
    sync::{Arc, OnceLock},
    time::{Duration, Instant},
};

pub fn connect(
    host: &str,
    port: u16,
    timeout: Duration,
) -> io::Result<StreamOwned<ClientConnection, TcpStream>> {
    static CONFIG: OnceLock<Arc<ClientConfig>> = OnceLock::new();
    let name = ServerName::try_from(host.to_owned()).map_err(io::Error::other)?;
    let config = CONFIG.get_or_init(|| {
        let roots = RootCertStore::from_iter(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
        Arc::new(
            ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
                .with_safe_default_protocol_versions()
                .expect("ring supports default TLS versions")
                .with_root_certificates(roots)
                .with_no_client_auth(),
        )
    });
    let started = Instant::now();
    let remaining = || {
        timeout
            .checked_sub(started.elapsed())
            .ok_or(io::ErrorKind::TimedOut)
    };
    for address in (host, port).to_socket_addrs()? {
        let Ok(mut socket) = TcpStream::connect_timeout(&address, remaining()?) else {
            continue;
        };
        let mut connection =
            ClientConnection::new(config.clone(), name).map_err(io::Error::other)?;
        while connection.is_handshaking() {
            socket.set_read_timeout(Some(remaining()?))?;
            socket.set_write_timeout(Some(remaining()?))?;
            connection.complete_io(&mut socket)?;
        }
        socket.set_read_timeout(Some(timeout))?;
        socket.set_write_timeout(Some(timeout))?;
        return Ok(StreamOwned::new(connection, socket));
    }
    Err(io::ErrorKind::NotConnected.into())
}
