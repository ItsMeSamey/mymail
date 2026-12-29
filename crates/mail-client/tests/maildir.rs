// Exercise the same newline-delimited bridge launched by Qt, using only synthetic mail.
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use std::{
    fs,
    io::{BufRead, BufReader, Write},
    path::PathBuf,
    process::{Command, Stdio},
};

const MESSAGE: &str = r#"From: Maya Chen <maya@example.org>
To: Me <me@example.org>
Subject: Tickets
Message-ID: <fixture@example.org>
MIME-Version: 1.0
Content-Type: multipart/mixed; boundary=outer

--outer
Content-Type: multipart/alternative; boundary=inner

--inner
Content-Type: text/plain

Fallback body
--inner
Content-Type: text/html; charset=UTF-8

<table><tr><th>Train</th><th>Time</th></tr><tr><td>Coast</td><td>09:35</td></tr></table>
<a href="https://example.org">View booking</a><script>badScript()</script>
--inner--
--outer
Content-Type: text/plain; name=ticket.txt
Content-Disposition: attachment; filename=ticket.txt

Ticket 42
--outer--
"#;

struct Maildir(PathBuf);
impl Drop for Maildir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn open_flag_refile_and_reopen() {
    let root = std::env::temp_dir().join(format!("bettermail-{}", std::process::id()));
    fs::create_dir(&root).unwrap();
    let _cleanup = Maildir(root.clone());
    for name in ["", "Archive", "Trash"] {
        for part in ["new", "cur", "tmp"] {
            fs::create_dir_all(root.join(name).join(part)).unwrap();
        }
    }
    for i in 0..2 {
        fs::write(
            root.join(format!("new/180000000{i}.1.local")),
            MESSAGE
                .replace("fixture@", &format!("m{i}@"))
                .replace('\n', "\r\n"),
        )
        .unwrap();
    }

    let mut core = Command::new(env!("CARGO_BIN_EXE_mymail"))
        .arg("--core")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut input = core.stdin.take().unwrap();
    let mut output = BufReader::new(core.stdout.take().unwrap()).lines();
    let mut call = |request: Value| -> Value {
        writeln!(input, "{request}").unwrap();
        serde_json::from_str(&output.next().unwrap().unwrap()).unwrap()
    };
    let open = json!({"action":"maildir","path":root});
    let mailbox = call(open.clone());
    let folders = mailbox["folders"].as_array().unwrap();
    let folder = |name: &str| {
        let entry = folders.iter().find(|f| f["name"] == name).unwrap();
        entry["id"].as_u64().unwrap()
    };
    let (inbox, archive, trash) = (folder("Inbox"), folder("Archive"), folder("Trash"));
    let keys = |page: &Value| {
        let rows = page["rows"].as_array().unwrap();
        rows.iter().map(|r| r["key"].clone()).collect::<Vec<_>>()
    };
    let ids = keys(&mailbox);
    assert_eq!(ids.len(), 2);
    for row in mailbox["rows"].as_array().unwrap() {
        assert_eq!(row["preview"], "Fallback body");
        assert_eq!(row["read"], false);
        assert!(root.join("new").join(row["key"].as_str().unwrap()).is_file());
    }
    assert_eq!(fs::read_dir(root.join("cur")).unwrap().count(), 0);
    let read = json!({"action":"read","folder":inbox,"id":0});
    let original_bytes = fs::read(root.join("new").join(ids[0].as_str().unwrap())).unwrap();
    let message = call(read.clone());
    assert_eq!(message["original"]["name"], "message.eml");
    assert_eq!(message["original"]["size"], original_bytes.len());
    let original = json!({"action":"attachment","id":message["original"]["id"]});
    assert_eq!(call(original.clone())["data"], STANDARD.encode(&original_bytes));
    assert_eq!(message["replyFields"]["to"], "maya@example.org");
    let html = message["rich"].as_str().unwrap();
    assert!(
        html.contains("<table") && html.contains("09:35") && html.contains("https://example.org")
    );
    assert!(!html.contains("badScript") && !html.contains("Fallback body"));
    let source = |kind: &str| json!({"action":"message-source","path":kind,"id":message["original"]["id"]});
    let plain = call(source("plain"));
    assert_eq!(plain["id"], message["original"]["id"]);
    assert!(plain["body"].as_str().unwrap().contains("Fallback body"));
    let headers = call(source("headers"));
    assert!(headers["headers"].as_array().unwrap().iter().any(|row| row["name"] == "Subject" && row["value"] == "Tickets"));
    assert!(!headers.to_string().contains("Fallback body"));
    assert!(call(json!({"action":"message-source","path":"plain","id":message["files"][0]["id"]}))["error"].is_string());
    let file = &message["files"][0];
    assert_eq!(file["name"], "ticket.txt");
    let attachment = json!({"action":"attachment","id":file["id"]});
    let file = call(attachment.clone());
    let bytes = STANDARD.decode(file["data"].as_str().unwrap()).unwrap();
    assert_eq!(bytes.trim_ascii(), b"Ticket 42");
    let same_flag = call(json!({"action":"star","folder":inbox,"id":0,"key":ids[0],"enabled":true}));
    assert!(same_flag["error"].is_null());
    assert_eq!(call(source("headers"))["id"],message["original"]["id"]);
    let different_flag = call(json!({"action":"star","folder":inbox,"id":1,"key":ids[1],"enabled":false}));
    assert!(different_flag["error"].is_null());
    assert!(call(source("headers"))["error"].is_string());
    assert!(call(attachment.clone())["error"].is_string());
    // Reopening the same cached letter must invalidate the previous attachment handle.
    let mut samples = Vec::new();
    for _ in 0..if std::env::var_os("BETTERMAIL_BENCH").is_some() {
        500
    } else {
        1
    } {
        let start = std::time::Instant::now();
        let again = call(read.clone());
        samples.push(start.elapsed());
        assert_eq!(again["rich"], html);
        assert_ne!(again["files"][0]["id"], attachment["id"]);
    }
    if samples.len() > 1 {
        samples.sort_unstable();
        eprintln!(
            "Warm bridge reads, median {:?}, p95 {:?}",
            samples[249], samples[474]
        );
    }
    assert!(call(source("headers"))["error"].is_string());
    assert!(call(original)["error"].is_string());
    assert!(call(attachment.clone())["error"].is_string());
    call(json!({"action":"star","folder":inbox,"id":0,"key":ids[0],"enabled":true}));
    let reopened = call(open.clone());
    assert!(call(attachment)["error"].is_string());
    assert_eq!(keys(&reopened).len(), 2);
    for row in reopened["rows"].as_array().unwrap() {
        assert_eq!(row["preview"], "Fallback body");
        assert_eq!(row["read"], row["key"] == ids[0]);
        assert_eq!(row["star"], row["key"] == ids[0]);
    }
    let refile = |src, dest, keys: &[Value]| json!({"action":"batch","path":"move","folder":src,"id":keys,"changes":{"destination":dest}});
    assert!(call(refile(inbox, inbox, &ids))["error"].is_string());
    assert!(call(refile(inbox, archive, &[json!("stale")]))["error"].is_string());
    assert_eq!(call(refile(inbox, archive, &ids))["rows"], json!([]));
    let select = |id| json!({"action":"folder","id":id});
    let moved = keys(&call(select(archive)));
    assert_eq!(moved.len(), 2);
    assert_eq!(keys(&call(refile(archive, inbox, &moved[..1]))).len(), 1);
    let mut other = mail_client::Client::default();
    let mut peer = |q: Value| serde_json::from_str::<Value>(&other.request(&q.to_string())).unwrap();
    peer(open);
    assert_eq!(keys(&peer(select(archive))).len(), 1);
    assert_eq!(
        call(json!({"action":"batch","path":"trash","folder":archive,"id":&moved[1..]}))["rows"],
        json!([])
    );
    assert_eq!(peer(json!({"action":"refresh"}))["rows"], json!([]));
    assert_eq!(keys(&peer(select(trash))).len(), 1);
    for id in [inbox, trash] {
        assert_eq!(keys(&call(select(id))).len(), 1);
        assert!(call(json!({"action":"read","folder":id,"id":0}))["rich"].is_string());
    }
    drop(input);
    assert!(core.wait().unwrap().success());
}

#[test]
fn refresh_after_another_client_empties_the_last_page() {
    let root = std::env::temp_dir().join(format!("bettermail-sync-{}", std::process::id()));
    fs::create_dir(&root).unwrap();
    let _cleanup = Maildir(root.clone());
    for folder in ["", "Trash"] {
        for part in ["new", "cur", "tmp"] {
            fs::create_dir_all(root.join(folder).join(part)).unwrap();
        }
    }
    for i in 0..51 {
        fs::write(root.join(format!("new/18000000{i:02}.1.local")), MESSAGE).unwrap();
    }
    let client = || {
        let mut core = mail_client::Client::default();
        move |request: Value| -> Value {
            serde_json::from_str(&core.request(&request.to_string())).unwrap()
        }
    };
    let (mut phone, mut desktop) = (client(), client());
    let open = json!({"action":"maildir","path":root});
    phone(open.clone());
    desktop(open);
    let older = json!({"action":"older"});
    let last = phone(older.clone());
    assert_eq!(last["rows"].as_array().unwrap().len(), 1);
    assert_eq!(last["rows"], desktop(older.clone())["rows"]);
    let removed = &last["rows"][0]["key"];
    let result =
        phone(json!({"action":"batch","path":"trash","folder":last["folder"],"id":[removed]}));
    assert_eq!(result["rows"], json!([]));
    let refreshed = desktop(json!({"action":"refresh"}));
    assert_eq!(refreshed["number"], 1);
    let rows = refreshed["rows"].as_array().unwrap();
    assert_eq!(rows.len(), 50);
    assert!(rows.iter().all(|row| row["key"] != *removed));
    assert!(desktop(older)["error"].is_string());
}
