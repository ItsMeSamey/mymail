//! Provider-independent account records for user-directed backup and device sync.
use serde_json::{json, Value};
use ring::{aead, pbkdf2};
use std::num::NonZeroU32;
use ring::rand::{SecureRandom, SystemRandom};

const MAX_FILE: usize = 256 * 1024;
const MAX_ACCOUNTS: usize = 64;

fn field(value: &Value, name: &str) -> Result<(), &'static str> {
    let text = value[name].as_str().ok_or("Invalid credential record")?;
    if (name != "password" && text.trim().is_empty()) || text.is_empty() || text.len() > 4096 || text.chars().any(char::is_control) {
        return Err("Invalid credential record");
    }
    Ok(())
}

/// Preserve the original provider registration and any account-specific fields.
/// Consumers decide whether a provider will accept an imported credential.
pub(crate) fn export(accounts: &[Value]) -> Result<Vec<u8>, &'static str> {
    if accounts.len() > MAX_ACCOUNTS { return Err("Too many accounts"); }
    let mut seen = std::collections::HashSet::new();
    for account in accounts {
        field(account, "host")?;
        field(account, "user")?;
        if account.get("pending").is_some() || !seen.insert((account["host"].as_str(), account["user"].as_str())) {
            return Err("Invalid or duplicate credential record");
        }
        if account.get("refresh").is_some() {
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
    import(&open(file, passphrase)?)
}

fn open(file: &[u8], passphrase: &str) -> Result<Vec<u8>, &'static str> {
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
    Ok(plain.to_vec())
}

pub(crate) fn encrypt(accounts: &[Value], passphrase: &str) -> Result<Vec<u8>, &'static str> {
    if passphrase.is_empty() { return Err("Missing passphrase"); }
    seal(export(accounts)?, passphrase)
}

fn seal(plain: Vec<u8>, passphrase: &str) -> Result<Vec<u8>, &'static str> {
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

// Each platform owns one encrypted snapshot. Resolve each account separately.
// Legacy rows have revision zero. Android wins equal revisions, including removals.
#[cfg(all(unix, not(target_os = "android")))]
pub(crate) mod sync {
    use super::*;
    pub const ANDROID: &str = "vault-v1";
    pub const DESKTOP: &str = "vault-desktop-v1";
    const REV: &str = "_bmRevision";
    const BAD: &str = "Invalid Centeral credential snapshot";

    fn revision(row: &Value) -> Result<i64, &'static str> {
        match row.get(REV) {
            None => Ok(0),
            Some(n) => n.as_i64().filter(|v| (1..i64::MAX).contains(v)).ok_or(BAD),
        }
    }

    fn same(a: &Value, b: &Value) -> bool {
        a["host"] == b["host"] && a["user"] == b["user"]
    }

    pub struct Snapshot {
        rows: Vec<Value>,
        desktop: Vec<Value>,
    }

    impl Snapshot {
        pub fn read(android: Option<&[u8]>, desktop: Option<&[u8]>, phrase: &str) -> Result<Self, &'static str> {
            let mut rows = Vec::new();
            if let Some(file) = android {
                let raw = open(file, phrase)?;
                rows = import(&raw)?;
                let doc: Value = serde_json::from_slice(&raw).map_err(|_| BAD)?;
                if let Some(removed) = doc.get("removed") {
                    for row in removed.as_array().ok_or(BAD)? {
                        field(row, "host")?;
                        field(row, "user")?;
                        if rows.iter().any(|other| same(row, other)) || revision(row)? == 0 || row.get("password").is_some() || row.get("refresh").is_some() {
                            return Err(BAD);
                        }
                        rows.push(row.clone());
                    }
                }
            }
            let desktop = desktop.map(|file| decrypt(file, phrase)).transpose()?.unwrap_or_default();
            for row in &rows { revision(row)?; }
            for row in &desktop {
                let rev = revision(row)?;
                match rows.iter_mut().find(|r| same(r, row)) {
                    Some(old) if rev > revision(old)? => *old = row.clone(),
                    None => rows.push(row.clone()),
                    _ => (),
                }
            }
            Ok(Self { rows, desktop })
        }

        pub fn accounts(self) -> Vec<Value> {
            self.rows.into_iter().filter_map(|mut row| {
                row.as_object_mut()?.remove(REV);
                (row.get("password").is_some() || row.get("refresh").is_some()).then_some(row)
            }).collect()
        }

        pub fn check_origin(&self, row: &Value, origin: Option<&Value>) -> Result<(), &'static str> {
            if self.rows.is_empty() { return Err("No Centeral vault yet. Sync explicitly first."); }
            if let Some(old) = self.rows.iter().find(|r| same(r, row)) {
                let mut current = old.clone();
                current.as_object_mut().ok_or(BAD)?.remove(REV);
                if current != *row && (current.get("password").is_none() && current.get("refresh").is_none()
                    || origin.is_some_and(|previous| previous != &current)) {
                    return Err("Credentials changed on another device. Import from Centeral first.");
                }
            }
            Ok(())
        }

        pub fn update(mut self, mut row: Value, phrase: &str) -> Result<Option<Vec<u8>>, &'static str> {
            row.as_object_mut().ok_or(BAD)?.remove(REV);
            let mut rev = 0;
            if let Some(old) = self.rows.iter().find(|r| same(r, &row)) {
                rev = revision(old)?;
                let mut current = old.clone();
                current.as_object_mut().ok_or(BAD)?.remove(REV);
                if current == row { return Ok(None); }
            }
            if rev >= i64::MAX - 1 { return Err(BAD); }
            row[REV] = json!(rev + 1);
            self.desktop.retain(|r| !same(r, &row));
            self.desktop.push(row);
            encrypt(&self.desktop, phrase).map(Some)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(all(unix, not(target_os = "android")))]
    #[test]
    fn independent_writers_and_removals_converge() {
        use sync::Snapshot;
        let row = |user: &str, password: &str| json!({"host":"mail.invalid","user":user,"password":password});
        let initial = encrypt(&[row("a","old"), row("b","old")], "phrase").unwrap();
        let desktop = Snapshot::read(Some(&initial), None, "phrase").unwrap()
            .update(row("b","desktop"), "phrase").unwrap().unwrap();
        let mut phone = row("a","phone");
        phone["_bmRevision"] = json!(1);
        let android = encrypt(&[phone.clone(),row("b","old")],"phrase").unwrap();
        let merged = Snapshot::read(Some(&android), Some(&desktop), "phrase").unwrap();
        assert_eq!(merged.accounts(), vec![row("a","phone"), row("b","desktop")]);
        let merged = Snapshot::read(Some(&android), Some(&desktop), "phrase").unwrap();
        assert!(merged.update(row("b","desktop"), "phrase").unwrap().is_none());
        let mut doc: Value = serde_json::from_slice(&export(&[phone]).unwrap()).unwrap();
        doc["removed"] = json!([{"host":"mail.invalid","user":"b","_bmRevision":2}]);
        let removed = seal(doc.to_string().into_bytes(), "phrase").unwrap();
        let merged = Snapshot::read(Some(&removed), Some(&desktop), "phrase").unwrap();
        assert!(merged.check_origin(&row("b","desktop"), None).is_err());
        assert!(merged.check_origin(&row("a","old"), Some(&row("a","old"))).is_err());
        assert_eq!(merged.accounts(), vec![row("a","phone")]);
    }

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
