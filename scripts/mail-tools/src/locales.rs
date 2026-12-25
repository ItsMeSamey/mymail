use crate::{repo_root, Exit, Result};
use regex::Regex;
use std::collections::HashSet;
use std::fs;

pub fn run(args: &[String]) -> Result<()> {
    let mut print_filters = false;
    let mut positional = false;
    for arg in args {
        match (positional, arg.as_str()) {
            (false, "--") => positional = true,
            (false, "--print-filters") => print_filters = true,
            (false, "-h" | "--help") => {
                println!("Check Mail's packaged Android locales or print their Gradle filter list.\n\nUsage: mail-tools locales [--print-filters]");
                return Ok(());
            }
            _ => return Err(Exit { code: 2, message: format!("Unrecognized argument: {arg}") }.into()),
        }
    }
    let root = repo_root();
    let filename = "arrays_general_settings_values.xml";
    let values = fs::read_to_string(root.join("android/app/src/main/res/values").join(filename))?;
    let document = roxmltree::Document::parse(&values)?;
    let array = document
        .root_element()
        .children()
        .find(|node| {
            node.has_tag_name("string-array")
                && node.tag_name().namespace().is_none()
                && node.attribute("name") == Some("supported_languages")
        })
        .ok_or_else(|| format!("Missing supported_languages in {filename}"))?;
    let supported: Vec<_> = array
        .children()
        .filter(|node| node.has_tag_name("item") && node.tag_name().namespace().is_none())
        .map(|item| {
            item.children()
                .take_while(|child| !child.is_element())
                .filter(|child| child.is_text())
                .filter_map(|child| child.text())
                .collect::<String>()
        })
        .collect();
    if supported.first().map(String::as_str) != Some("")
        || supported.iter().collect::<HashSet<_>>().len() != supported.len()
    {
        return Err("supported_languages must start with the system default and have unique values".into());
    }
    let mut filters: Vec<_> = supported[1..].iter().map(|code| code.replace('_', "-r")).collect();
    if print_filters {
        println!("localeFilters += listOf(");
        for code in filters {
            println!("    \"{code}\",");
        }
        println!(")");
        return Ok(());
    }

    let build = fs::read_to_string(root.join("android/app/build.gradle.kts"))?;
    let declaration = Regex::new(r"\blocaleFilters\s*\+=\s*listOf\(([^)]*)\)")?;
    let mut declarations = declaration.captures_iter(&build);
    let list = declarations.next().filter(|_| declarations.next().is_none())
        .ok_or("Expected one localeFilters list in android/app/build.gradle.kts")?;
    let quoted = Regex::new(r#""([^"]+)""#)?;
    let mut actual: Vec<_> = quoted
        .captures_iter(list.get(1).expect("localeFilters capture").as_str())
        .map(|capture| capture[1].to_owned())
        .collect();
    actual.sort_unstable();
    filters.sort_unstable();
    if actual != filters {
        return Err("Packaged locales differ from supported_languages. Regenerate with --print-filters".into());
    }
    println!("Verified {} packaged locales", filters.len());
    Ok(())
}
