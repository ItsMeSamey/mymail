// Passive display only. Never follow a URL or apply an invitation to a calendar.
use mail_parser::{Message, MimeHeaders};

pub fn fallback(raw: &[u8], text: String) -> String {
    if !text.trim().is_empty() {
        return text;
    }
    mail_parser::MessageParser::default()
        .parse(raw)
        .and_then(|msg| summary(&msg))
        .unwrap_or(text)
}

pub fn summary(message: &Message<'_>) -> Option<String> {
    message
        .parts
        .iter()
        .filter(|p| !p.is_encoding_problem && p.is_content_type("text", "calendar"))
        .find_map(|part| {
            let bytes = part.contents();
            if bytes.len() > 512 * 1024 {
                return None;
            }
            event(std::str::from_utf8(bytes).ok()?)
        })
}

fn when(params: &str, value: &str) -> String {
    let zone = params
        .split(';')
        .find_map(|p| p.strip_prefix("TZID="))
        .unwrap_or("")
        .trim_matches('"');
    let time = value.trim_end_matches('Z');
    if !time.is_ascii()
        || !matches!(time.len(), 8 | 15)
        || !time.bytes().enumerate().all(|(i, b)| {
            if i == 8 {
                b == b'T'
            } else {
                b.is_ascii_digit()
            }
        })
    {
        return value.into();
    }
    let mut label = format!("{}-{}-{}", &time[..4], &time[4..6], &time[6..8]);
    if time.len() == 15 {
        label.push_str(&format!(" {}:{}", &time[9..11], &time[11..13]));
        if value.ends_with('Z') {
            label.push_str(" UTC");
        } else if !zone.is_empty() {
            label.push(' ');
            label.push_str(zone);
        }
    }
    label
}

fn event(source: &str) -> Option<String> {
    let unfolded = source
        .replace("\r\n", "\n")
        .replace("\n ", "")
        .replace("\n\t", "");
    let mut active = false;
    let mut cancelled = false;
    let mut lines = Vec::new();
    let mut title = String::new();
    for line in unfolded.lines() {
        let Some((key, value)) = line.split_once(':') else {
            continue;
        };
        let key = key.split(';').next()?.to_ascii_uppercase();
        if !active {
            if key == "METHOD" && value.eq_ignore_ascii_case("CANCEL") {
                cancelled = true;
            }
            active = key == "BEGIN" && value.eq_ignore_ascii_case("VEVENT");
            continue;
        }
        if key == "END" && value.eq_ignore_ascii_case("VEVENT") {
            if lines.is_empty() && title.is_empty() {
                return None;
            }
            let status = if cancelled {
                "Meeting cancelled"
            } else {
                "Calendar event"
            };
            lines.insert(
                0,
                if title.is_empty() {
                    status.into()
                } else {
                    format!("{status} · {title}")
                },
            );
            return Some(lines.join("\n"));
        }
        if lines.len() >= 8 {
            continue;
        }
        let value = crate::mail_file::line(value.trim())
            .replace("\\,", ",")
            .replace("\\;", ";");
        if value.is_empty() {
            continue;
        }
        match key.as_str() {
            "STATUS" if value.eq_ignore_ascii_case("CANCELLED") => cancelled = true,
            "SUMMARY" => title = value,
            "DTSTART" | "DTEND" => {
                let label = if key == "DTSTART" { "Starts" } else { "Ends" };
                let params = line.split_once(':')?.0;
                lines.push(format!(
                    "{label} {}",
                    crate::mail_file::line(&when(params, &value))
                ));
            }
            "LOCATION" => lines.push(value),
            _ => {}
        }
    }
    None
}

#[test]
fn empty_plain_cancellation_is_readable_in_list_and_reader() {
    let raw = b"Subject: Cancelled\r\nMIME-Version: 1.0\r\nContent-Type: multipart/alternative; boundary=test\r\n\r\n--test\r\nContent-Type: text/plain\r\n\r\n\r\n--test\r\nContent-Type: text/calendar; method=CANCEL\r\n\r\nBEGIN:VCALENDAR\r\nMETHOD:CANCEL\r\nBEGIN:VTIMEZONE\r\nDTSTART:19800101T010000\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT\r\nSUMMARY:Stand\r\n up\r\nDTSTART;TZID=Asia/Kolkata:20270102T110000\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n--test--\r\n";
    let text = crate::mail_file::read(raw).unwrap().text;
    assert_eq!(
        text,
        "Meeting cancelled · Standup\nStarts 2027-01-02 11:00 Asia/Kolkata"
    );
    assert_eq!(crate::mail_file::plain_projection(raw).unwrap(), text);
    let preview = crate::pimalaya::live::cached_preview(raw, raw.len() as u64, None).unwrap();
    assert!(preview.contains("Standup") && preview.contains("11:00"));
    assert!(event("BEGIN:VEVENT\nSUMMARY:Partial").is_none());
    assert_eq!(fallback(raw, "Original".into()), "Original");
}
