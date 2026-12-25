//! Render store and long-form notes and update the Android changelog.
use crate::{changelog as changelog, repo_root, Exit, Result};
use minijinja::Environment;
use serde_json::{json, Map, Value};
use std::{env, fs, io::{ErrorKind, Write}, path::Path};

fn html_escape(text: &str) -> String {
    let mut escaped = String::with_capacity(text.len());
    for char in text.chars() {
        match char {
            '&' => escaped.push_str("&amp;"),
            '<' => escaped.push_str("&lt;"),
            '>' => escaped.push_str("&gt;"),
            '\'' => escaped.push_str("&#39;"),
            '"' => escaped.push_str("&#34;"),
            c => escaped.push(c),
        }
    }
    escaped
}

fn capitalize(tag: &str) -> String {
    let lower = tag.to_lowercase();
    let mut chars = lower.chars();
    chars.next().map(|c| c.to_uppercase().chain(chars).collect()).unwrap_or_default()
}

fn push(groups: &mut Map<String, Value>, tag: String, note: Value) {
    groups.entry(tag).or_insert_with(|| json!([])).as_array_mut().unwrap().push(note);
}

fn python_scalar(value: &Value) -> String {
    match value {
        Value::String(text) => text.clone(),
        Value::Bool(true) => "True".into(),
        Value::Bool(false) => "False".into(),
        Value::Null => "None".into(),
        Value::Number(_) => value.to_string(),
        _ => python_repr(value),
    }
}

fn build_context(version: &str, code: i64, contents: &Value) -> Result<(Value, Value)> {
    let mut outputs = None;
    for release in changelog::array(&contents["release"]["releases"])?.iter().rev() {
        let name = changelog::text(&release["version"])?;
        let group = changelog::release_note_group(name);
        let mut short = Map::new();
        let mut long = Map::new();
        for note in changelog::array(&contents["notes"])? {
            if !changelog::matches_group(note, group) || !changelog::note_applies(note, "email") {
                continue;
            }
            if let Some(text) = note.get("note") {
                let tag = capitalize(changelog::text(&note["tag"])?);
                let body = changelog::text(text)?.trim();
                let issues = note.get("issues").and_then(Value::as_array).map(|values| {
                    values.iter().map(|v| html_escape(&python_scalar(v))).collect::<Vec<_>>()
                }).unwrap_or_default();
                push(&mut long, html_escape(&tag), json!({"text": html_escape(body), "issues": issues}));
            }
            if let Some(text) = note.get("short_note") {
                let tag = capitalize(changelog::text(&note["tag"])?);
                push(&mut short, tag, json!(changelog::text(text)?.trim()));
            }
        }
        if name == version {
            let date = release.get("release_date").ok_or("Release date missing")?;
            let short = json!({
                "application": "email", "version": name, "versioncode": code,
                "date": date, "short_notes": short, "notes": long,
            });
            let long = json!({
                "application": "email", "version": html_escape(name), "versioncode": code,
                "date": html_escape(&python_scalar(date)), "notes": long,
            });
            outputs = Some((short, long));
        }
    }
    outputs.ok_or_else(|| format!("Version '{version}' not found").into())
}

fn render_template(file: &Path, context: &Value) -> Result<String> {
    // Keep the checked-in Jinja templates; adapt Python dict iteration to the
    // equivalent MiniJinja filter. The long-form context is MarkupSafe-escaped.
    let source = fs::read_to_string(file)?.replace(".items()", "|items");
    let mut engine = Environment::new();
    engine.add_template("notes", &source)?;
    let rendered = engine.get_template("notes")?.render(context)?;
    Ok(rendered.trim_start().to_owned())
}

fn python_repr(value: &Value) -> String {
    match value {
        Value::String(text) => {
            let quote = if text.contains('\'') && !text.contains('"') { '"' } else { '\'' };
            let mut escaped = String::with_capacity(text.len() + 2);
            escaped.push(quote);
            for c in text.chars() {
                match c {
                    '\\' => escaped.push_str("\\\\"),
                    '\n' => escaped.push_str("\\n"),
                    '\r' => escaped.push_str("\\r"),
                    '\t' => escaped.push_str("\\t"),
                    ch if ch == quote => { escaped.push('\\'); escaped.push(ch); }
                    ch if ch.is_control() || (ch != ' ' && ch.is_whitespace()) => {
                        use std::fmt::Write as _;
                        let code = ch as u32;
                        if code <= 0xff {
                            write!(escaped, "\\x{code:02x}").unwrap();
                        } else if code <= 0xffff {
                            write!(escaped, "\\u{code:04x}").unwrap();
                        } else {
                            write!(escaped, "\\U{code:08x}").unwrap();
                        }
                    }
                    ch => escaped.push(ch),
                }
            }
            escaped.push(quote);
            escaped
        }
        Value::Array(values) => format!("[{}]", values.iter().map(python_repr).collect::<Vec<_>>().join(", ")),
        Value::Object(values) => format!("{{{}}}", values.iter().map(|(key, value)| {
            format!("{}: {}", python_repr(&json!(key)), python_repr(value))
        }).collect::<Vec<_>>().join(", ")),
        _ => python_scalar(value),
    }
}

fn existing(path: &str) -> Box<dyn std::error::Error> {
    Exit {
        code: 1,
        message: format!("Error: Release notes already exist: {path}. Use --overwrite to replace them, or --print to preview without writing."),
    }.into()
}

fn resolve(cwd: &Path, path: &str) -> std::path::PathBuf {
    cwd.join(path)
}

fn render(root: &Path, cwd: &Path, args: &changelog::Args) -> Result<()> {
    let id = &args.positional[0];
    let version = &args.positional[1];
    let code_text = args.positional.get(2).map(String::as_str).unwrap_or("0");
    let longform = args.positional.get(3).map(String::as_str).unwrap_or("github_notes");
    let contents = changelog::load_release_notes(version, &args.repository, &args.branch)?;
    let code = code_text.trim().parse()?;
    let (short, long) = build_context(version, code, &contents)?;
    let store = format!("./app-metadata/{id}/en-US/changelogs/{code_text}.txt");
    let jobs = [
        ("changelog", "changelog.txt", store.as_str(), &short, Some(500)),
        ("changelog_long", "changelog_long.txt", longform, &long, None),
    ];
    if !args.print_only && !args.overwrite {
        for (_, _, outfile, _, _) in jobs {
            if resolve(cwd, outfile).exists() {
                return Err(existing(outfile));
            }
        }
    }
    let templates = root.join("scripts/release-templates");
    for (name, template, outfile, context, max) in jobs {
        let rendered = render_template(&templates.join(template), context)?;
        if args.print_only {
            println!("\n==={outfile}===\n{rendered}");
        }
        if let Some(max) = max {
            let length = rendered.chars().count();
            if length > max {
                println!("Error: Maximum length of {max} exceeded, {name} is {length} characters");
                return Err(Exit { code: 1, message: String::new() }.into());
            }
        }
        if !args.print_only {
            let out = resolve(cwd, outfile);
            if let Some(parent) = out.parent() {
                fs::create_dir_all(parent)?;
            }
            let file = fs::OpenOptions::new()
                .write(true).create_new(!args.overwrite)
                .create(args.overwrite).truncate(args.overwrite).open(out);
            match file {
                Ok(mut file) => file.write_all(rendered.as_bytes())?,
                Err(error) if error.kind() == ErrorKind::AlreadyExists => return Err(existing(outfile)),
                Err(error) => return Err(error.into()),
            }
        }
    }
    let output = cwd.join(changelog::OUTPUT);
    let (release, index, resource) = changelog::prepare(root, &output, version, code, &contents)?;
    if args.print_only {
        println!("\n==={}/{resource}.json===\n{}", changelog::OUTPUT, python_repr(&release));
        println!("\n==={}/changelog_index.json===\n{}", changelog::OUTPUT, python_repr(&index));
    } else {
        changelog::write_files(&output, &release, &index, &resource)?;
    }
    Ok(())
}

pub fn run(args: &[String]) -> Result<()> {
    if let Some(args) = changelog::parse(args, true)? {
        render(&repo_root(), &env::current_dir()?, &args)?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn templates_preserve_group_order_and_escape_long_form_only() {
        let contents = json!({
            "release": {"releases": [{"version": "25.0b2", "release_date": "2026-10-08"}]},
            "notes": [
                {"group": 2, "tag": "new", "note": " \"<a>\" & it's done ", "short_note": " <short> ", "issues": [123, 456]},
                {"group": 2, "tag": "fixed", "note": "Fix", "short_note": "Fixed"},
                {"group": 1, "tag": "new", "note": "Excluded", "short_note": "Excluded"},
                {"group": 2, "tag": "new", "note": "Compat", "compat_only": true},
            ]
        });
        let (short, long) = build_context("25.0b2", 61, &contents).unwrap();
        let templates = repo_root().join("scripts/release-templates");
        let short = render_template(&templates.join("changelog.txt"), &short).unwrap();
        let long = render_template(&templates.join("changelog_long.txt"), &long).unwrap();
        assert!(short.starts_with("Email version 25.0b2\n"));
        assert!(short.contains("- <short>"));
        assert!(short.find("New:").unwrap() < short.find("Fixed:").unwrap());
        assert!(long.starts_with("New:"));
        assert!(long.contains("- &#34;&lt;a&gt;&#34; &amp; it&#39;s done (#123, #456)"));
        assert!(long.contains("Fixed:\n- Fix"));
        assert!(!long.contains("Excluded") && !long.contains("Compat"));
    }
}
