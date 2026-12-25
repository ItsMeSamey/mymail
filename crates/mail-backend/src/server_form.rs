//! Offline server form rules. A submit returns all field statuses together.
//! Secret values and account state stay with the caller.
use crate::mailbox::{blank, legal_host};

const IMAP: u32 = 1;
const POP3: u32 = 2;
const SMTP: u32 = 3;
const NO_AUTH: u32 = 0;
const CLEARTEXT_PASSWORD: u32 = 1;
const ENCRYPTED_PASSWORD: u32 = 2;

#[no_mangle]
pub extern "C" fn mail_server_default_ports_v1(protocol: u32) -> u32 {
    // Low word is the plaintext/STARTTLS port, high word is implicit TLS.
    let (plain, tls) = match protocol {
        IMAP => (143, 993),
        POP3 => (110, 995),
        SMTP => (587, 465),
        _ => return 0,
    };
    plain | (tls << 16)
}

const PORT_PRESENT: u32 = 1;
const USERNAME_BLANK: u32 = 2;
const PASSWORD_BLANK: u32 = 4;
const PASSWORD_LINE_BREAK: u32 = 8;
const PREFIX_EMPTY: u32 = 16;
const PREFIX_BLANK: u32 = 32;
const PREFIX_UNCHANGED: u32 = 64;
const JAVA_I_FOLD: u32 = 128;
const USERNAME_LINE_BREAK: u32 = 256;

// Two bits per field in editor order. Zero is valid in every slot.
fn validate(protocol: u32, auth: u32, server: &[u16], port: i64, facts: u32) -> u32 {
    let server_error = if blank(server) {
        1
    } else if !legal_host(server, facts & JAVA_I_FOLD != 0) {
        2
    } else {
        0
    };
    let port_error = if facts & PORT_PRESENT == 0 {
        1
    } else if !(1..=65535).contains(&port) {
        2
    } else {
        0
    };
    let username_error = if protocol == SMTP && auth == NO_AUTH {
        0
    } else if facts & USERNAME_BLANK != 0 {
        1
    } else if facts & USERNAME_LINE_BREAK != 0 {
        2
    } else {
        0
    };
    let password_error = if !matches!(auth, CLEARTEXT_PASSWORD | ENCRYPTED_PASSWORD) {
        0
    } else if facts & PASSWORD_LINE_BREAK != 0 {
        2
    } else {
        u32::from(facts & PASSWORD_BLANK != 0)
    };
    // An untouched stored manual namespace is grandfathered. Other incoming
    // prefixes are checked even when the row is currently hidden.
    let prefix_error = protocol != SMTP
        && facts & (PREFIX_UNCHANGED | PREFIX_EMPTY) == 0
        && facts & PREFIX_BLANK != 0;
    server_error | (port_error << 2) | (username_error << 4)
        | (password_error << 6) | (u32::from(prefix_error) << 8)
}

/// # Safety
/// The JNI caller borrows a non-null UTF-16 buffer for the duration of this call.
#[no_mangle]
pub unsafe extern "C" fn mail_server_form_v1(
    protocol: u32, auth: u32, server: *const u16, len: usize, port: i64, facts: u32,
) -> u32 {
    validate(protocol, auth, unsafe { core::slice::from_raw_parts(server, len) }, port, facts)
}
