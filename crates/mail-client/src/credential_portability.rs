//! Provider-independent account records for user-directed backup and device sync.
use serde_json::{json, Value};
use ring::{aead, pbkdf2};
use std::num::NonZeroU32;
use ring::rand::{SecureRandom, SystemRandom};

const MAX_FILE: usize = 256 * 1024;
const MAX_ACCOUNTS: usize = 64;

fn field(value: &Value, name: &str) -> Result<(), &'static str> {
    let text = value[name].as_str().ok_or("Invalid credential record")?;
    if text.is_empty() || text.len() > 4096 || text.chars().any(char::is_control) {
        return Err("Invalid credential record");
    }
    Ok(())
}

/// Preserve the original provider registration and any account-specific fields.
/// Consumers decide whether a provider will accept an imported credential.
pub(crate) fn export(accounts: &[Value]) -> Result<Vec<u8>, &'static str> {
    if accounts.len() > MAX_ACCOUNTS { return Err("Too many accounts"); }
    for account in accounts {
        field(account, "host")?;
        field(account, "user")?;
        if account["refresh"].is_string() {
            field(account, "refresh")?;
            field(account, "clientId")?;
        } else {
            field(account, "password")?;
        }
    }
    let bytes = serde_json::to_vec(&json!({"format":"bettermail-credentials","version":1,"accounts":accounts}))
        .map_err(|_| "Invalid credential record")?;
    if bytes.len() > MAX_FILE { return Err("Credential file too large"); }
    Ok(bytes)
}

pub(crate) fn import(bytes: &[u8]) -> Result<Vec<Value>, &'static str> {
    if bytes.len() > MAX_FILE { return Err("Credential file too large"); }
    let root: Value = serde_json::from_slice(bytes).map_err(|_| "Invalid credential file")?;
    if root["format"] != "bettermail-credentials" || root["version"] != 1 {
        return Err("Unsupported credential file");
    }
    let accounts = root["accounts"].as_array().ok_or("Invalid credential file")?;
    export(accounts)?;
    Ok(accounts.clone())
}

pub(crate) fn decrypt(file: &[u8], passphrase: &str) -> Result<Vec<Value>, &'static str> {
    if passphrase.is_empty() || file.len() < 50 || file.len() > MAX_FILE + 49 || &file[..5] != b"BMCR1" {
        return Err("Invalid encrypted credential file");
    }
    let mut key = [0u8; 32];
    pbkdf2::derive(pbkdf2::PBKDF2_HMAC_SHA256, NonZeroU32::new(210_000).unwrap(),
        &file[5..21], passphrase.as_bytes(), &mut key);
    let cipher = aead::LessSafeKey::new(aead::UnboundKey::new(&aead::AES_256_GCM, &key)
        .map_err(|_| "Invalid encrypted credential file")?);
    key.fill(0);
    let mut nonce = [0u8; 12];
    nonce.copy_from_slice(&file[21..33]);
    let mut body = file[33..].to_vec();
    let plain = cipher.open_in_place(aead::Nonce::assume_unique_for_key(nonce),
        aead::Aad::from(&file[..33]), &mut body)
        .map_err(|_| "Wrong passphrase or damaged credential file")?;
    import(plain)
}

pub(crate) fn encrypt(accounts: &[Value], passphrase: &str) -> Result<Vec<u8>, &'static str> {
    if passphrase.is_empty() { return Err("Missing passphrase"); }
    let plain = export(accounts)?;
    let mut header = [0u8; 33];
    header[..5].copy_from_slice(b"BMCR1");
    SystemRandom::new().fill(&mut header[5..]).map_err(|_| "Could not encrypt credentials")?;
    let mut key = [0u8; 32];
    pbkdf2::derive(pbkdf2::PBKDF2_HMAC_SHA256, NonZeroU32::new(210_000).unwrap(),
        &header[5..21], passphrase.as_bytes(), &mut key);
    let cipher = aead::LessSafeKey::new(aead::UnboundKey::new(&aead::AES_256_GCM, &key)
        .map_err(|_| "Could not encrypt credentials")?);
    key.fill(0);
    let mut nonce = [0u8; 12];
    nonce.copy_from_slice(&header[21..33]);
    let mut body = plain;
    cipher.seal_in_place_append_tag(aead::Nonce::assume_unique_for_key(nonce),
        aead::Aad::from(&header), &mut body).map_err(|_| "Could not encrypt credentials")?;
    Ok([header.as_slice(), body.as_slice()].concat())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn portable_password_and_oauth_records() {
        let accounts = vec![
            json!({"host":"mail.example.org","user":"a@example.org","password":"secret","smtp":{"host":"send.example.org"}}),
            json!({"host":"imap.gmail.com","user":"b@example.org","clientId":"original-registration","refresh":"opaque-token"}),
        ];
        assert_eq!(import(&export(&accounts).unwrap()).unwrap(), accounts);
    }

    #[test]
    fn rejects_missing_auth_and_oversized_file() {
        assert!(export(&[json!({"host":"mail.example.org","user":"a@example.org"})]).is_err());
        assert!(import(&vec![b'a'; MAX_FILE + 1]).is_err());
    }

    #[test]
    fn encrypted_round_trip_and_wrong_passphrase() {
        let accounts = vec![json!({"host":"mail.example.org","user":"a@example.org","password":"secret"})];
        let file = encrypt(&accounts, "phrase").unwrap();
        assert_eq!(decrypt(&file, "phrase").unwrap(), accounts);
        assert!(decrypt(&file, "different").is_err());
    }
}
