use base64::{engine::general_purpose::STANDARD, Engine};
use mail_backend::pimalaya::live::Account;
use serde_json::{json, Value};
use std::{path::Path, time::Duration};

pub(crate) fn connect(options: &Value) -> Result<Account, &'static str> {
    let host = options["host"].as_str().ok_or("Missing host")?.trim();
    let user = options["user"].as_str().ok_or("Missing username")?.trim();
    let secret = options["password"].as_str().ok_or("Missing password")?;
    login(host, user, secret, false)
}

pub(crate) fn login(
    host: &str,
    user: &str,
    secret: &str,
    oauth: bool,
) -> Result<Account, &'static str> {
    if host.is_empty()
        || user.is_empty()
        || secret.is_empty()
        || [host, user, secret]
            .iter()
            .any(|field| field.chars().any(char::is_control))
    {
        return Err("Check IMAP settings");
    }
    let tls = super::tls::connect(host, 993, Duration::from_secs(30))
        .map_err(|_| "IMAP connection or TLS verification failed")?;
    Account::imaps(tls, user, secret, oauth)
}

pub(crate) fn open(path: &str) -> Result<Account, &'static str> {
    Account::maildir(Path::new(path))
}

// Keep only the current selection. A stale menu must never identify a
// different file, even after switching accounts or opening the same row.
#[derive(Default)]
pub(crate) struct Files {
    next: i64,
    parts: std::collections::BTreeMap<i64, std::sync::Arc<Vec<u8>>>,
}

impl Files {
    pub(crate) fn clear(&mut self) {
        self.parts.clear();
    }

    pub(crate) fn add(&mut self, name: &str, data: std::sync::Arc<Vec<u8>>) -> Value {
        self.next += 1;
        let metadata = json!({"id":self.next,"name":suggested_name(name),"size":data.len()});
        self.parts.insert(self.next, data);
        metadata
    }

    pub(crate) fn fetch(&self, id: &Value) -> Result<Value, &'static str> {
        let data = id
            .as_i64()
            .and_then(|key| self.parts.get(&key))
            .ok_or("Attachment unavailable. Reopen the message.")?;
        Ok(json!({"id":id,"data":STANDARD.encode(data.as_slice())}))
    }
}

pub(crate) fn route(
    selection: &mut Files,
    cache: &crate::cache::Cache,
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
    let mut opened = None;
    let mut selected = None;

    let mut status = "";

    match action {
        "connect" | "maildir" | "oauth-poll" | "restore" | "resume" => (),
        "attachment" => return selection.fetch(&request["id"]),
        "cancel" => return Ok(json!({"closed":true})),
        "compose" => return Ok(json!({"editor":{}})),
        "submit" => return super::submission::submit(&request["id"], &request["changes"]),
        "refresh" => account.refresh()?,
        "warm" => account.warm(),
        "batch" if request["folder"].as_u64() == Some(account.folder as u64) => {
            let keys = request["id"]
                .as_array()
                .ok_or("Missing selection")?
                .iter()
                .map(|v| v.as_str().ok_or("Invalid selection"))
                .collect::<Result<Vec<_>, _>>()?;
            let operation = request["path"].as_str().ok_or("Missing action")?;
            account.batch(
                &keys,
                operation,
                request["changes"]["destination"]
                    .as_u64()
                    .and_then(|n| usize::try_from(n).ok()),
            )?;
            if operation == "copy" {
                status = if keys.len() == 1 { "Message copied" } else { "Messages copied" };
            }
        }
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
            if request
                .get("key")
                .is_some_and(|key| account.rows.get(id).is_none_or(|r| *key != r.id))
            {
                return Err("Message changed. Refresh the mailbox.");
            }
            opened = Some(match cache.live_read(account, id) {
                Some(letter) => letter,
                None => account.read(id)?,
            });
            // A read-only mailbox must still be readable.
            if account.queue_seen(id).is_err() {
                status = "Could not mark message as read";
            }
            selected = Some(id);
        }
        _ => return Err("Unavailable for this mailbox"),
    }
    if selected.is_none() {
        selection.clear();
    }
    let folders: Vec<_> = account
        .folders
        .iter()
        .enumerate()
        .map(|(id, f)| json!({"id":id,"key":f.id,"name":f.name,"unread":f.unread}))
        .collect();
    let rows:Vec<_>=account.rows.iter().enumerate().map(|(id,row)|{
        let sender=row.from.first().map(|a|a.name.as_ref().filter(|s|!s.is_empty()).unwrap_or(&a.email));
        json!({"id":id,"key":row.id,"thread":account.thread(id),"preview":account.preview(id),"sender":sender,"address":row.from.first().map(|a|&a.email),"subject":row.subject,"date":row.date.as_ref().map(|d|d.timestamp_millis()),
            "star":row.flags.iter().any(|f|f.is_flagged()),"read":account.pending(id) || row.flags.iter().any(|f|f.is_seen())})
    }).collect();
    let mut view = json!({"live":true,"trash":account.trash().is_some(),"files":[],"reply":false,"replyFields":null,"folders":folders,"rows":rows,"folder":account.folder,"selected":selected,
        "body":"","rich":null,"older":account.older(),"newer":account.newer(),"status":if rows.is_empty() {"No messages"} else {status}});
    if let Some(letter) = opened {
        display(selection, &mut view, letter, cache.mailbox_address());
        if let Some(raw) = selected.and_then(|id| account.original(id)) {
            view["original"] = selection.add("message.eml", raw);
        }
    }
    Ok(view)
}

pub(crate) fn display(
    selection: &mut Files,
    view: &mut Value,
    letter: mail_backend::mail_file::Letter,
    owner: &str,
) {
    let mut reply = Value::Null;
    let mut body = String::new();
    let mut files = Vec::new();
    let rich = super::reader::rich_body(&letter);
    selection.clear();
    for part in letter.attachments {
        files.push(selection.add(&part.name, part.data));
    }
    if let Some(to) = letter
        .reply_address
        .filter(|s| s.parse::<lettre::Address>().is_ok())
    {
        let subject = if letter
            .subject
            .get(..3)
            .is_some_and(|s| s.eq_ignore_ascii_case("re:"))
        {
            letter.subject.clone()
        } else {
            format!("Re: {}", letter.subject)
        };
        reply = json!({"to":to, "subject":subject, "parent":letter.message_id});
        let mut seen = std::collections::HashSet::from([owner.to_lowercase(), to.to_lowercase()]);
        let cc: Vec<_> = letter.participants.iter()
            .filter(|(role, _, _)| matches!(*role, "to" | "cc"))
            .map(|(_, _, email)| email.as_str())
            .filter(|email| email.parse::<lettre::Address>().is_ok() && seen.insert(email.to_lowercase()))
            .collect();
        if !cc.is_empty() {
            let mut all = reply.clone();
            all["cc"] = Value::String(cc.join(", "));
            view["replyAllFields"] = all;
        }
    }

    if rich.is_none() {
        body = format!("{}\n{}\n\n{}", letter.subject, letter.sender, letter.text);
    }

    let mut headers = json!({});
    for (role, name, address) in letter.participants.iter() {
        if headers[*role].is_null() {
            headers[*role] = Value::Array(Vec::new());
        }
        if let Some(list) = headers[*role].as_array_mut() {
            list.push(json!({"name": name, "address": address}));
        }
    }
    view["headers"] = headers;
    view["files"] = json!(files);
    view["body"] = Value::String(body);
    view["rich"] = rich.map_or(Value::Null, Value::String);
    view["reply"] = json!(!reply.is_null());
    view["replyFields"] = reply;
}

// An attachment name is only a suggestion for a native Save As dialog.
fn suggested_name(raw: &str) -> String {
    let leaf = raw.rsplit(['/', '\\']).next().unwrap_or_default();
    let safe: String = leaf
        .chars()
        .map(|c| {
            if c.is_alphanumeric() || " .-_()".contains(c) {
                c
            } else {
                '_'
            }
        })
        .collect();
    let name = safe.trim_matches([' ', '.']);
    if name.is_empty() || name.len() > 200 {
        "attachment.bin".into()
    } else {
        name.into()
    }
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

#[test]
fn recipient_roles_stay_separate_from_the_reply_target() {
    let letter = mail_backend::mail_file::read(b"From: Casey <casey@example.org>\r\nTo: Pat <pat@example.org>\r\nCc: other@example.org, me@example.org\r\nReply-To: replies@example.org\r\nSubject: Roles\r\n\r\nHello").unwrap();
    let mut view = json!({});
    display(&mut Files::default(), &mut view, letter, "Me@example.org");
    assert_eq!(view["replyAllFields"]["cc"], "pat@example.org, other@example.org");
    assert_eq!(view["headers"]["from"][0]["name"], "Casey");
    assert_eq!(view["headers"]["to"][0]["address"], "pat@example.org");
    assert_eq!(view["headers"]["cc"][1]["address"], "me@example.org");
    assert!(view["headers"].get("bcc").is_none());
    assert_eq!(view["replyFields"]["to"], "replies@example.org");
}
