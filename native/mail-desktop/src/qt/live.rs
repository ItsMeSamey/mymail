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

pub(super) fn route(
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
    match action {
        "connect" | "maildir" => (),
        "cancel" => return Ok(json!({"closed":true})),
        "compose" => return Ok(json!({"editor":{}})),
        "submit" => return super::submission::submit(&request["id"], &request["changes"]),
        "refresh" => account.refresh()?,
        "folder" => account.select(index()?)?,
        "newer" | "older" => account.turn(action == "older")?,
        "read" if request["folder"].as_u64() == Some(account.folder as u64) => {
            let id = index()?;
            let letter = account.read(id)?;
            if let Some(to) = letter.reply_address {
                let subject = if letter.subject.get(..3).is_some_and(|s| s.eq_ignore_ascii_case("re:")) {
                    letter.subject.clone()
                } else {
                    format!("Re: {}", letter.subject)
                };
                reply = json!({"to":to, "subject":subject, "parent":letter.message_id});
            }
            selected = Some(id);
            body = format!("{}\n{}\n\n{}", letter.subject, letter.sender, letter.text);
        }
        _ => return Err("Unavailable for this mailbox"),
    }
    let folders: Vec<_> = account
        .folders
        .iter()
        .enumerate()
        .map(|(id, f)| json!({"id":id,"name":f.name,"unread":f.unread}))
        .collect();
    let rows:Vec<_>=account.rows.iter().enumerate().map(|(id,row)|{
        let sender=row.from.first().map(|a|a.name.as_ref().filter(|s|!s.is_empty()).unwrap_or(&a.email));
        json!({"id":id,"sender":sender,"subject":row.subject,"date":row.date.as_ref().map(|d|d.timestamp_millis()),
            "star":row.flags.iter().any(|f|f.is_flagged()),"read":row.flags.iter().any(|f|f.is_seen())})
    }).collect();
    Ok(
        json!({"live":true,"reply":!reply.is_null(),"replyFields":reply,"folders":folders,"rows":rows,"folder":account.folder,"selected":selected,
        "body":body,"older":account.older(),"newer":account.newer(),"status":if rows.is_empty() {"No messages"} else {""}}),
    )
}
