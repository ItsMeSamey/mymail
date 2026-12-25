use super::*;

#[test]
fn single_abi_is_limited_to_debug_libraries() {
    for target in ["bindings", "jni"] {
        let args = [target, "--arm64-only", "--out", "unused"].map(String::from);
        assert_eq!(run(&args).unwrap_err().to_string(), "--arm64-only requires debug-jni");
    }
}

fn write_xml(path: &Path, entries: &str) -> Result<()> {
    fs::create_dir_all(path.parent().expect("catalog directory"))?;
    fs::write(path, format!("<resources>{entries}</resources>"))?;
    Ok(())
}

#[test]
fn overlay_matches_resource_type_and_exact_qualifier() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let ui = tmp.path().join("ui");
    let mail = tmp.path().join("mail");
    let out = tmp.path().join("out");
    let mut common = Catalogs::new();
    let mut product = Catalogs::new();
    let entries = concat!(
        "<string name=\"count\">catalog</string>",
        "<plurals name=\"count\"><item quantity=\"other\">%1$d <b>items</b>!</item></plurals>",
    );
    for locale in ["en", "pt", "pt-BR"] {
        let product_path = ui.join("app/mail/translations").join(locale).join("strings.xml");
        let common_path = ui.join("translations").join(locale).join("strings.xml");
        write_xml(&product_path, entries)?;
        write_xml(&common_path, "")?;
        product.insert(locale.into(), product_path);
        common.insert(locale.into(), common_path);
    }
    write_xml(
        &mail.join("android/app/src/main/res/values-pt/overlay.xml"),
        "<item type=\"string\" name=\"count\">local</item>",
    )?;
    generate_product_resources(&common, &product, &mail, &out)?;
    for (qualifier, expected) in [("values-pt", None), ("values-pt-rBR", Some("catalog"))] {
        let xml = fs::read_to_string(out.join(qualifier).join("mail_product.xml"))?;
        let doc = Document::parse(&xml)?;
        let root = doc.root_element();
        let value = root.children()
            .find(|node| plain_string(*node) && node.attribute("name") == Some("count"))
            .and_then(|node| node.text());
        assert_eq!(value, expected, "{qualifier}");
        let item = root.children()
            .find(|node| node.has_tag_name("plurals") && node.attribute("name") == Some("count"))
            .and_then(|node| node.children()
                .find(|item| item.has_tag_name("item") && item.attribute("quantity") == Some("other")))
            .expect("catalog plural retained despite string overlay");
        let bold = item.children().find(|node| node.has_tag_name("b")).expect("mixed markup");
        assert_eq!(item.text(), Some("%1$d "));
        assert_eq!(bold.text(), Some("items"));
        assert_eq!(bold.tail(), Some("!"));
    }
    Ok(())
}

fn git(repo: &Path, args: &[&str]) -> Result<String> {
    let output = Command::new("git").arg("-C").arg(repo)
        .env("GIT_CONFIG_NOSYSTEM", "1").env("GIT_CONFIG_GLOBAL", "/dev/null")
        .env("GIT_NO_LAZY_FETCH", "1").env("GIT_ALLOW_PROTOCOL", "")
        .env_remove("GIT_DIR").env_remove("GIT_WORK_TREE").env_remove("GIT_INDEX_FILE")
        .args(["-c", "core.hooksPath=/dev/null", "-c", "gc.auto=0"])
        .args(args).output()?;
    if !output.status.success() {
        return Err(format!("git {args:?}: {}", String::from_utf8_lossy(&output.stderr)).into());
    }
    Ok(String::from_utf8(output.stdout)?.trim().to_owned())
}

fn outputs(root: &Path) -> Result<BTreeMap<PathBuf, Vec<u8>>> {
    let mut found = BTreeMap::new();
    for directory in directory_entries(root)? {
        for path in directory_entries(&directory)? {
            if path.extension() == Some(OsStr::new("xml")) {
                found.insert(path.strip_prefix(root)?.to_owned(), fs::read(&path)?);
            }
        }
    }
    Ok(found)
}

#[test]
fn sparse_catalogs_match_full_output_and_missing_blob_preserves_output() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let base = tmp.path();
    let ui = base.join("ui");
    fs::create_dir(&ui)?;
    git(&ui, &["init", "-q"])?;
    for locale in ["en", "fr"] {
        for (directory, names) in [
            ("app/mail/translations", &["archive_action"][..]),
            ("translations", &SHARED_LABELS[..]),
        ] {
            let catalog = ui.join(directory).join(locale).join("strings.xml");
            let entries = names.iter().map(|name| format!("<string name=\"{name}\">{locale}-{name}</string>"))
                .collect::<String>();
            write_xml(&catalog, &entries)?;
        }
    }
    git(&ui, &["add", "."])?;
    git(&ui, &["-c", "user.name=Test", "-c", "user.email=test@example.invalid", "commit", "-qm", "catalogs"])?;
    let full = base.join("out");
    generate_resources(&ui, base, &full)?;
    let expected = outputs(&full)?;
    let french_product = &expected[Path::new("values-fr/mail_product.xml")];
    let french_common = &expected[Path::new("values-fr/shared_labels.xml")];
    assert!(std::str::from_utf8(french_product)?.contains("fr-archive_action"));
    assert!(std::str::from_utf8(french_common)?.contains("fr-native_theme_title"));
    git(&ui, &["sparse-checkout", "set", "translations/en", "app/mail/translations/en"])?;
    let skipped = "translations/fr/strings.xml";
    assert!(!ui.join(skipped).exists());
    let sparse = base.join("sparse-output");
    generate_resources(&ui, base, &sparse)?;
    assert_eq!(outputs(&sparse)?, expected);
    assert!(!ui.join(skipped).exists());

    let blob = git(&ui, &["rev-parse", &format!("HEAD:{skipped}")])?;
    fs::remove_file(ui.join(".git/objects").join(&blob[..2]).join(&blob[2..]))?;
    for path in expected.keys() {
        fs::write(sparse.join(path), b"previous output")?;
    }
    let previous = outputs(&sparse)?;
    let error = generate_resources(&ui, base, &sparse).expect_err("missing catalog blob");
    assert!(error.to_string().contains("complete checkout"), "{error}");
    assert_eq!(outputs(&sparse)?, previous);
    Ok(())
}

#[test]
fn malformed_default_product_catalog_does_not_replace_preexisting_catalogs() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let base = tmp.path();
    let common_path = base.join("common.xml");
    let product_path = base.join("product.xml");
    write_xml(&common_path, "")?;
    fs::write(&product_path, "<resources><string></resources>")?;
    let common = Catalogs::from([("en".into(), common_path)]);
    let product = Catalogs::from([("en".into(), product_path)]);
    let out = base.join("out");
    write_xml(&out.join("values/mail_product_english.xml"), "old default")?;
    write_xml(&out.join("values-fr/mail_product.xml"), "old locale")?;
    let previous = outputs(&out)?;
    generate_product_resources(&common, &product, base, &out).expect_err("malformed default");
    assert_eq!(outputs(&out)?, previous);
    Ok(())
}

fn qualifier(case: &Value) -> Result<&str> {
    Path::new(field(case, "path")?).parent().and_then(Path::file_name)
        .and_then(OsStr::to_str).ok_or_else(|| "Regression case lacks a resource qualifier".into())
}

fn collect_strings(path: &Path, values: &mut BTreeMap<String, String>) -> Result<()> {
    let xml = fs::read_to_string(path)?;
    let doc = Document::parse(&xml)?;
    for node in doc.root_element().children().filter(|node| plain_string(*node)) {
        let name = node.attribute("name").ok_or("String resource without a name")?;
        let text = node.descendants().filter(Node::is_text).filter_map(|part| part.text())
            .collect::<String>();
        values.insert(name.into(), text);
    }
    Ok(())
}

#[test]
#[ignore = "requires a complete local checkout of the exact SDK pin selected by MAIL_PORTABLE_UI_SOURCE"]
fn pinned_archive_locale_regressions() -> Result<()> {
    let script = runtime_dir();
    let root = script.parent().and_then(Path::parent).ok_or("Cannot locate Mail repository")?;
    let data: Value = serde_json::from_slice(&fs::read(
        root.join("docs/verification/upstream-11893-regression.json")
    )?)?;
    let input = std::env::var_os("MAIL_PORTABLE_UI_SOURCE");
    let ui = source::resolve(input.as_deref().map(Path::new), true, "source.json")?;
    let generated = tempfile::tempdir()?;
    generate_resources(&ui, root, generated.path())?;

    let incorrect = array(&data, "incorrect_values")?;
    let preserved = array(&data, "preserved_values")?;
    let mut qualifiers = BTreeSet::from(["values"]);
    for case in incorrect.iter().chain(preserved) {
        qualifiers.insert(qualifier(case)?);
    }
    let actual_resources = root.join("android/app/src/main/res");
    let mut labels = BTreeMap::new();
    for qualifier in qualifiers {
        let mut values = BTreeMap::new();
        for root in [actual_resources.as_path(), generated.path()] {
            for path in directory_entries(&root.join(qualifier))? {
                if path.extension() == Some(OsStr::new("xml")) {
                    collect_strings(&path, &mut values)?;
                }
            }
        }
        labels.insert(qualifier, values);
    }
    let defaults = &labels["values"];
    for case in incorrect {
        let qualifier = qualifier(case)?;
        let name = field(case, "name")?;
        assert_ne!(
            labels[qualifier].get(name).map(String::as_str),
            Some(field(case, "incorrect_value")?),
            "{qualifier}/{name} contains a wrong-language override",
        );
        assert!(
            defaults.get(name).is_some_and(|label| !label.trim().is_empty()),
            "missing or empty default for {name}",
        );
    }
    for case in preserved {
        let qualifier = qualifier(case)?;
        let name = field(case, "name")?;
        assert_eq!(
            labels[qualifier].get(name).map(String::as_str),
            Some(field(case, "value")?),
            "{qualifier}/{name} changed",
        );
    }
    Ok(())
}
