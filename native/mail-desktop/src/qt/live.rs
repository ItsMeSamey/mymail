use base64::{engine::general_purpose::STANDARD, Engine};
use mail_backend::pimalaya::live::Account;
use serde_json::{json, Value};
use std::{
    net::{TcpStream, ToSocketAddrs},
    path::Path,
    time::Duration,
};

pub(super) fn connect(options: &Value) -> Result<Account, &'static str> {
    let host = options["host"].as_str().ok_or("Missing host")?.trim();
    let user = options["user"].as_str().ok_or("Missing username")?.trim();
    let secret = options["password"].as_str().ok_or("Missing password")?;
    if host.is_empty()
        || user.is_empty()
        || secret.is_empty()
        || [host, user, secret]
            .iter()
            .any(|field| field.chars().any(char::is_control))
    {
        return Err("Check IMAP settings");
    }
    let addresses = (host, 993)
        .to_socket_addrs()
        .map_err(|_| "Cannot resolve IMAP server")?;
    let socket = addresses
        .take(6)
        .find_map(|addr| TcpStream::connect_timeout(&addr, Duration::from_secs(8)).ok())
        .ok_or("Cannot connect to IMAP server")?;
    let timeout = Some(Duration::from_secs(30));
    socket
        .set_read_timeout(timeout)
        .and_then(|_| socket.set_write_timeout(timeout))
        .map_err(|_| "Socket setup failed")?;
    let tls = native_tls::TlsConnector::new()
        .map_err(|_| "TLS unavailable")?
        .connect(host, socket)
        .map_err(|_| "IMAP TLS verification failed")?;
    Account::imaps(tls, user, secret)
}

pub(super) fn open(path: &str) -> Result<Account, &'static str> {
    Account::maildir(Path::new(path))
}

// Keep only the current selection. A stale menu must never identify a
// different file, even after switching accounts or opening the same row.
#[derive(Default)]
pub(super) struct Files {
    next: i64,
    parts: std::collections::BTreeMap<i64, std::sync::Arc<Vec<u8>>>,
}

impl Files {
    pub(super) fn clear(&mut self) {
        self.parts.clear();
    }

    fn add(&mut self, name: &str, data: std::sync::Arc<Vec<u8>>) -> Value {
        self.next += 1;
        let metadata = json!({"id":self.next,"name":suggested_name(name),"size":data.len()});
        self.parts.insert(self.next, data);
        metadata
    }

    fn fetch(&self, id: &Value) -> Result<Value, &'static str> {
        let data = id.as_i64().and_then(|key| self.parts.get(&key))
            .ok_or("Attachment unavailable. Reopen the message.")?;
        Ok(json!({"id":id,"data":STANDARD.encode(data.as_slice())}))
    }
}

pub(super) fn route(
    selection: &mut Files,
    account: &mut Account,
    action: &str,
    request: &Value,
) -> Result<Value, &'static str> {
    let index = || {
        request["id"]
            .as_u64()
            .and_then(|id| usize::try_from(id).ok())
            .ok_or("Invalid row")
    };
    let mut reply = Value::Null;
    let mut selected = None;
    let mut body = String::new();
    let mut rich = None;
    let mut status = "";
    let mut files = Vec::new();
    match action {
        "connect" | "maildir" => (),
        "attachment" => return selection.fetch(&request["id"]),
        "cancel" => return Ok(json!({"closed":true})),
        "compose" => return Ok(json!({"editor":{}})),
        "submit" => return super::submission::submit(&request["id"], &request["changes"]),
        "refresh" => account.refresh()?,
        "folder" => account.select(index()?)?,
        "newer" | "older" => account.turn(action == "older")?,
        "seen" | "star" if request["folder"].as_u64() == Some(account.folder as u64) => {
            let id = index()?;
            let row = account.rows.get(id).ok_or("Message unavailable")?;
            if request["key"].as_str() != Some(row.id.as_str()) {
                return Err("Message changed. Refresh the mailbox.");
            }
            let enabled = request["enabled"].as_bool().ok_or("Missing flag value")?;
            if action == "seen" {
                account.set_seen(id, enabled)?;
            } else {
                account.set_starred(id, enabled)?;
            }
            selected = Some(id);
        }
        "read" if request["folder"].as_u64() == Some(account.folder as u64) => {
            let id = index()?;
            let letter = account.read(id)?;
            // A read-only mailbox must still be readable.
            if account.set_seen(id, true).is_err() {
                status = "Could not mark message as read";
            }
            rich = super::reader::rich_body(&letter);
            selection.clear();
            for part in letter.attachments {
                files.push(selection.add(&part.name, part.data));
            }
            if let Some(to) = letter.reply_address {
                let subject = if letter.subject.get(..3).is_some_and(|s| s.eq_ignore_ascii_case("re:")) {
                    letter.subject.clone()
                } else {
                    format!("Re: {}", letter.subject)
                };
                reply = json!({"to":to, "subject":subject, "parent":letter.message_id});
            }
            selected = Some(id);
            if rich.is_none() { body = format!("{}\n{}\n\n{}", letter.subject, letter.sender, letter.text); }
        }
        _ => return Err("Unavailable for this mailbox"),
    }
    if selected.is_none() { selection.clear(); }
    let folders: Vec<_> = account
        .folders
        .iter()
        .enumerate()
        .map(|(id, f)| json!({"id":id,"name":f.name,"unread":f.unread}))
        .collect();
    let rows:Vec<_>=account.rows.iter().enumerate().map(|(id,row)|{
        let sender=row.from.first().map(|a|a.name.as_ref().filter(|s|!s.is_empty()).unwrap_or(&a.email));
        json!({"id":id,"key":row.id,"sender":sender,"subject":row.subject,"date":row.date.as_ref().map(|d|d.timestamp_millis()),
            "star":row.flags.iter().any(|f|f.is_flagged()),"read":row.flags.iter().any(|f|f.is_seen())})
    }).collect();
    Ok(
        json!({"live":true,"files":files,"reply":!reply.is_null(),"replyFields":reply,"folders":folders,"rows":rows,"folder":account.folder,"selected":selected,
        "body":body,"rich":rich,"older":account.older(),"newer":account.newer(),"status":if rows.is_empty() {"No messages"} else {status}}),
    )
}

// An attachment name is only a suggestion for a native Save As dialog.
fn suggested_name(raw: &str) -> String {
    let leaf = raw.rsplit(['/', '\\']).next().unwrap_or_default();
    let safe: String = leaf.chars().map(|c| {
        if c.is_alphanumeric() || " .-_()".contains(c) { c } else { '_' }
    }).collect();
    let name = safe.trim_matches([' ', '.']);
    if name.is_empty() || name.len() > 200 { "attachment.bin".into() } else { name.into() }
}

#[cfg(test)]
mod tests {
    #[test]
    fn only_selected_file_bytes_cross_the_bridge() {
        let mut files = super::Files::default();
        let old = files.add("a", vec![1].into());
        assert!(old.get("data").is_none());
        assert_eq!(files.fetch(&old["id"]).unwrap()["data"], "AQ==");
        files.clear();
        let new = files.add("a", vec![2].into());
        assert!(files.fetch(&old["id"]).is_err());
        assert_eq!(files.fetch(&new["id"]).unwrap()["data"], "Ag==");
    }

    #[test]
    fn attachment_names_never_choose_a_path() {
        assert_eq!(super::suggested_name(r"../../a\file.txt"), "file.txt");
        assert_eq!(super::suggested_name(".."), "attachment.bin");
        assert_eq!(super::suggested_name(".hidden\u{202e}txt"), "hidden_txt");
    }
}
