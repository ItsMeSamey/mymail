use std::io::{self, BufRead, Write};

enum Failure {
    Input(io::Error),
    Output(io::Error),
}

fn run() -> Result<(), Failure> {
    let mut client = crate::Client::default();
    let mut out = io::stdout().lock();
    for line in io::stdin().lock().lines() {
        let line = line.map_err(Failure::Input)?;
        writeln!(out, "{}", client.request(&line)).map_err(Failure::Output)?;
        out.flush().map_err(Failure::Output)?;
        if let Err(cause) = client.finish_read_result() {
            writeln!(
                out,
                "{}",
                serde_json::json!({"warning":format!("Mark message as read: {cause}")})
            )
            .map_err(Failure::Output)?;
            out.flush().map_err(Failure::Output)?;
        }
    }
    Ok(())
}

// The executable dispatches here before loading any Qt code.
pub fn run_cli() -> std::ffi::c_int {
    match run() {
        Ok(()) => 0,
        Err(Failure::Input(error)) => {
            eprintln!("Mailbox protocol input failed: {error}");
            if error.kind() == io::ErrorKind::InvalidData {
                65
            } else {
                66
            }
        }
        Err(Failure::Output(error)) => {
            eprintln!("Mailbox protocol output failed: {error}");
            if error.kind() == io::ErrorKind::BrokenPipe {
                67
            } else {
                68
            }
        }
    }
}
