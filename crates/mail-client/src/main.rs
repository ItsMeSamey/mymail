use std::io::{self, BufRead, Write};

fn main() -> io::Result<()> {
    let mut client = mail_client::Client::default();
    let mut out = io::stdout().lock();
    for line in io::stdin().lock().lines() {
        writeln!(out, "{}", client.request(&line?))?;
        out.flush()?;
        if !client.finish_read() {
            writeln!(
                out,
                "{}",
                serde_json::json!({"warning":"Could not mark message as read"})
            )?;
            out.flush()?;
        }
    }
    Ok(())
}
