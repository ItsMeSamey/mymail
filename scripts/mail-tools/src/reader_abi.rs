use crate::Result;
use regex::Regex;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{collections::{BTreeMap, HashSet}, fs, io::{Cursor, Read}, process::Command};

const TRACE: &str = "Landroidx/tracing/Trace;";
const LAMBDA: &str = "Lkotlin/jvm/internal/Lambda;";
const AJR: &str = "Landroidx/test/runner/AndroidJUnitRunner;";
const TRACER: &str = "Landroidx/test/platform/tracing/AndroidXTracer;";
const DIR: &str = "Landroidx/test/platform/io/TestDirCalculator;";
const LAZIES: [&str; 2] = [
    "Landroidx/test/platform/io/TestDirCalculator$inputDir$2;",
    "Landroidx/test/platform/io/TestDirCalculator$outputDir$2;",
];
const FACADE: &str = "Lkotlin/LazyKt;";
const FUNCTION: &str = "Lkotlin/jvm/functions/Function0;";
const LAZY: &str = "Lkotlin/Lazy;";
type Method<'a> = (&'a str, &'a str, &'a str);
const BEGIN: Method<'static> = (TRACE, "beginSection", "(Ljava/lang/String;)V");
const END: Method<'static> = (TRACE, "endSection", "()V");
const ENABLE: Method<'static> = (TRACE, "forceEnableAppTracing", "()V");
const CTOR: Method<'static> = (LAMBDA, "<init>", "(I)V");
const CREATE: Method<'static> = (FACADE, "lazy", "(Lkotlin/jvm/functions/Function0;)Lkotlin/Lazy;");
const GET: Method<'static> = (LAZY, "getValue", "()Ljava/lang/Object;");
const CALL: Method<'static> = (FUNCTION, "invoke", "()Ljava/lang/Object;");
const DIR_CTOR: Method<'static> = (DIR, "<init>", "()V");
type MethodKey = (String, String, String);
type Instruction<'a> = (&'a str, Method<'a>);

fn key(m: Method<'_>) -> MethodKey { (m.0.into(), m.1.into(), m.2.into()) }

#[derive(Clone, Default)]
struct Owner { flags: u32, superclass: Option<String>, interfaces: Vec<String> }
#[derive(Clone, Default)]
struct Tables { owners: BTreeMap<String, Owner>, defs: BTreeMap<MethodKey, (u32, u32)> }

struct Dex<'a>(&'a [u8]);
impl Dex<'_> {
    fn number<const N: usize>(&self, pos: usize) -> Result<[u8; N]> {
        self.0.get(pos..pos.checked_add(N).ok_or("DEX offset overflow")?)
            .ok_or_else(|| "Truncated DEX table".into()).map(|slice| slice.try_into().expect("fixed width"))
    }
    fn word(&self, pos: usize) -> Result<u32> { Ok(u32::from_le_bytes(self.number(pos)?)) }
    fn offset(&self, pos: usize) -> Result<usize> { Ok(self.word(pos)? as usize) }
    fn short(&self, pos: usize) -> Result<usize> { Ok(u16::from_le_bytes(self.number(pos)?) as usize) }
    fn leb(&self, pos: &mut usize) -> Result<u32> {
        let mut value = 0;
        for shift in (0..35).step_by(7) {
            let [byte] = self.number(*pos)?;
            *pos += 1;
            if shift == 28 && byte > 15 { break; }
            value |= u32::from(byte & 127) << shift;
            if byte < 128 { return Ok(value); }
        }
        Err("Invalid DEX ULEB128 integer".into())
    }
    fn span(&self, start: usize, count: usize, width: usize) -> Result<impl Iterator<Item = usize>> {
        let end = count.checked_mul(width).and_then(|len| start.checked_add(len)).ok_or("DEX span overflow")?;
        if end > self.0.len() { return Err("Truncated DEX table span".into()); }
        Ok((start..end).step_by(width))
    }
    fn table(&self, header: usize, width: usize) -> Result<impl Iterator<Item = usize>> {
        self.span(self.offset(header + 4)?, self.offset(header)?, width)
    }
    fn type_indices(&self, pos: usize) -> Result<impl Iterator<Item = Result<usize>> + '_> {
        let span = if pos == 0 { self.span(0, 0, 2)? } else {
            self.span(pos.checked_add(4).ok_or("DEX type-list offset overflow")?, self.offset(pos)?, 2)?
        };
        Ok(span.map(move |at| self.short(at)))
    }
    fn string(&self, mut pos: usize) -> Result<String> {
        self.leb(&mut pos)?;
        let rest = self.0.get(pos..).ok_or("Truncated DEX string")?;
        let size = rest.iter().position(|b| *b == 0).ok_or("Unterminated DEX string")?;
        let data = &rest[..size];
        // DEX strings use modified UTF-8 (two-byte NUL, supplementary UTF-16 pairs).
        if let Ok(text) = std::str::from_utf8(data) { return Ok(text.into()); }
        let mut utf16 = Vec::new();
        let mut i = 0;
        while i < data.len() {
            let byte = data[i];
            let (width, value) = match byte {
                0..=0x7f => (1, u16::from(byte)),
                0xc0..=0xdf => (2, u16::from(byte & 0x1f)),
                0xe0..=0xef => (3, u16::from(byte & 0xf)),
                _ => return Err("Invalid DEX MUTF-8 lead byte".into()),
            };
            let continuation = data.get(i+1..i+width).ok_or("Truncated DEX MUTF-8 sequence")?;
            let mut value = value;
            for next in continuation {
                if *next & 0xc0 != 0x80 { return Err("Invalid DEX MUTF-8 continuation".into()); }
                value = (value << 6) | u16::from(*next & 0x3f);
            }
            utf16.push(value);
            i += width;
        }
        // Unpaired UTF-16 code units are legal in unrelated string constants.
        Ok(String::from_utf16_lossy(&utf16))
    }
}

fn at<T>(items: &[T], index: usize) -> Result<&T> {
    items.get(index).ok_or_else(|| "DEX table index outside valid range".into())
}

fn dex_members(data: &[u8], tables: &mut Tables) -> Result<()> {
    let dex = Dex(data);
    let strings = dex.table(56, 4)?.map(|p| dex.string(dex.offset(p)?)).collect::<Result<Vec<_>>>()?;
    let types = dex.table(64, 4)?.map(|p| Ok(at(&strings, dex.offset(p)?)?.as_str())).collect::<Result<Vec<_>>>()?;
    let mut protos = Vec::new();
    for pos in dex.table(72, 12)? {
        let mut proto = String::from("(");
        for argument in dex.type_indices(dex.offset(pos + 8)?)? {
            proto.push_str(at(&types, argument?)?);
        }
        proto.push(')');
        proto.push_str(at(&types, dex.offset(pos + 4)?)?);
        protos.push(proto);
    }
    let mut methods = Vec::new();
    for pos in dex.table(88, 8)? {
        methods.push((*at(&types,dex.short(pos)?)?, at(&strings,dex.offset(pos+4)?)?.as_str(),
            at(&protos,dex.short(pos+2)?)?.as_str()));
    }
    for pos in dex.table(96, 32)? {
        let owner = *at(&types, dex.offset(pos)?)?;
        let superclass = dex.word(pos + 8)?;
        let superclass = if superclass == u32::MAX { None } else { Some((*at(&types, superclass as usize)?).into()) };
        let interfaces = dex.type_indices(dex.offset(pos + 12)?)?
            .map(|index| Ok((*at(&types, index?)?).into())).collect::<Result<_>>()?;
        tables.owners.insert(owner.into(), Owner { flags: dex.word(pos+4)?, superclass, interfaces });
        let mut cursor = dex.offset(pos + 24)?;
        if cursor == 0 { continue; }
        let mut counts = [0; 4];
        for count in &mut counts { *count = dex.leb(&mut cursor)?; }
        for _ in 0..u64::from(counts[0]) + u64::from(counts[1]) {
            dex.leb(&mut cursor)?;
            dex.leb(&mut cursor)?;
        }
        for count in &counts[2..] {
            let mut index = 0usize;
            for _ in 0..*count {
                index = index.checked_add(dex.leb(&mut cursor)? as usize).ok_or("DEX method index overflow")?;
                let flags = dex.leb(&mut cursor)?;
                let code = dex.leb(&mut cursor)?;
                tables.defs.insert(key(*at(&methods, index)?), (flags, code));
            }
        }
    }
    Ok(())
}

fn scan(apk: &[u8]) -> Result<Tables> {
    let mut archive = crate::archive::records(Cursor::new(apk))?;
    let mut tables = Tables::default();
    let files = archive.files()?;
    while let Some(record) = files.next().transpose()? {
        let name = crate::archive::central_name(files.reader_mut(), record.central_header_start())?;
        let mut entry = record.with_reader(files.reader_mut(), zip::ZipReadOptions::new())?;
        if name.ends_with(".dex") {
            let mut data = Vec::new();
            entry.read_to_end(&mut data)?;
            dex_members(&data, &mut tables)?;
        }
    }
    Ok(tables)
}

fn required_sites() -> Vec<(Method<'static>, Vec<Instruction<'static>>)> {
    let mut sites = Vec::new();
    for (name, proto) in [("onCreate", "(Landroid/os/Bundle;)V"), ("onStart", "()V"), ("sendStatus", "(ILandroid/os/Bundle;)V")] {
        sites.push(((AJR, name, proto), vec![("invoke-static", BEGIN), ("invoke-static", END)]));
    }
    sites.push(((TRACER, "enableTracing", "()Landroidx/test/platform/tracing/AndroidXTracer;"), vec![("invoke-static", ENABLE)]));
    for owner in LAZIES {
        sites.push(((owner, "<init>", "(Landroidx/test/platform/io/TestDirCalculator;)V"), vec![("invoke-direct", CTOR)]));
    }
    sites.push((DIR_CTOR, vec![("invoke-static", CREATE)]));
    for name in ["getInputDir", "getOutputDir"] {
        sites.push(((DIR, name, "()Ljava/io/File;"), vec![("invoke-interface", GET)]));
    }
    sites
}

type Sites<'a> = BTreeMap<Method<'a>, BTreeMap<Instruction<'a>, usize>>;

fn parse(text: &str) -> Result<Sites<'_>> {
    let class = Regex::new(r"^  Class descriptor  : '(L[^']+;)'$")?;
    let name = Regex::new(r"^      name          : '([^']+)'$")?;
    let proto = Regex::new(r"^      type          : '(\([^']+)'$")?;
    let instruction = Regex::new(concat!(
        r"^\s*[A-Fa-f0-9]+:\s+([0-9A-Fa-f]{4}) [0-9A-Fa-f ]+\|[0-9A-Fa-f]+:\s+",
        r"(invoke-(?:static|direct|interface)(?:/range)?)\s+\{[^}]*\}, ",
        r"(L[^;]+;)\.([^: ]+):(\([^ ]+) // method@[0-9A-Fa-f]+$",
    ))?;
    let mut sites = Sites::new();
    let (mut owner, mut method, mut caller) = (None, None, None);
    for line in text.split('\n') {
        if let Some(c) = class.captures(line) {
            owner = c.get(1).map(|part| part.as_str());
            method = None;
            caller = None;
        } else if let Some(c) = name.captures(line) {
            method = c.get(1).map(|part| part.as_str());
            caller = None;
        } else if let (Some(owner), Some(method), Some(c)) = (owner, method, proto.captures(line)) {
            caller = Some((owner, method, c.get(1).unwrap().as_str()));
        } else if let (Some(caller), Some(c)) = (caller, instruction.captures(line)) {
            let group = |index| c.get(index).unwrap().as_str();
            let opcode = group(2);
            let expected = match opcode {
                "invoke-static" => "71", "invoke-static/range" => "77",
                "invoke-direct" => "70", "invoke-direct/range" => "76",
                "invoke-interface" => "72", "invoke-interface/range" => "78",
                _ => unreachable!(),
            };
            if !group(1)[..2].eq_ignore_ascii_case(expected) {
                return Err("opcode bytes differ from disassembly".into());
            }
            let base = opcode.split('/').next().unwrap();
            *sites.entry(caller).or_default().entry((base, (group(3), group(4), group(5)))).or_default() += 1;
        }
    }
    Ok(sites)
}

fn issues(target: &Tables, runner: &Tables, sites: &Sites<'_>) -> Vec<Value> {
    let mut errors = Vec::new();
    for owner in [TRACE, LAMBDA] {
        let flags = target.owners.get(owner).map_or(0, |entry| entry.flags);
        if flags & 1 == 0 || flags & 512 != 0 || (owner == LAMBDA && flags & 16 != 0) || runner.owners.contains_key(owner) {
            errors.push(json!(["target class", owner]));
        }
    }
    for method in [BEGIN, END, ENABLE, CTOR] {
        let (flags, code) = target.defs.get(&key(method)).copied().unwrap_or_default();
        if code == 0 || flags & 1 == 0 || (flags & 8 != 0) != (method != CTOR) {
            errors.push(json!(["target method", method]));
        }
    }
    for owner in LAZIES {
        if runner.owners.get(owner).and_then(|o| o.superclass.as_deref()) != Some(LAMBDA) || target.owners.contains_key(owner) {
            errors.push(json!(["runner superclass", owner]));
        }
    }

    // Resolve the first actual declaration, including inherited public static methods.
    let mut current = Some(FACADE);
    let mut visited = HashSet::new();
    let mut resolved = false;
    while let Some(owner) = current {
        let Some(entry) = target.owners.get(owner) else { break; };
        if !visited.insert(owner) || runner.owners.contains_key(owner)
            || (owner == FACADE && entry.flags & 1 == 0) || entry.flags & 0x200 != 0 { break; }
        if let Some(&(flags, code)) = target.defs.get(&key((owner, CREATE.1, CREATE.2))) {
            resolved = flags & 9 == 9 && code != 0;
            break;
        }
        current = entry.superclass.as_deref();
    }
    if !resolved { errors.push(json!(["unresolved public static lazy factory", CREATE])); }
    for (interface, method) in [(LAZY, GET), (FUNCTION, CALL)] {
        let flags = target.owners.get(interface).map_or(0, |owner| owner.flags);
        let method_flags = target.defs.get(&key(method)).map_or(0, |def| def.0);
        if flags & 0x201 != 0x201 || method_flags & 1 == 0 || method_flags & 8 != 0 || runner.owners.contains_key(interface) {
            errors.push(json!(["target interface or method", method]));
        }
    }
    for owner in LAZIES {
        let (flags, code) = runner.defs.get(&key((owner, CALL.1, CALL.2))).copied().unwrap_or_default();
        if !runner.owners.get(owner).is_some_and(|o| o.interfaces.iter().any(|i| i == FUNCTION))
            || flags & 1 == 0 || flags & 8 != 0 || code == 0 {
            errors.push(json!(["runner Function0 implementation", owner]));
        }
    }
    if sites.get(&DIR_CTOR).and_then(|entries| entries.get(&("invoke-static", CREATE))).copied() != Some(2) {
        errors.push(json!(["two test-directory delegate constructions required", DIR_CTOR]));
    }
    for (caller, mut expected) in required_sites() {
        if target.owners.contains_key(caller.0) || runner.defs.get(&key(caller)).map_or(0, |def| def.1) == 0 {
            errors.push(json!(["runner caller", caller]));
        }
        expected.sort_unstable();
        for pair in expected {
            if !sites.get(&caller).is_some_and(|entries| entries.contains_key(&pair)) {
                errors.push(json!(["missing instruction", caller, pair]));
            }
        }
    }
    errors
}

pub fn run(args: &[String]) -> Result<()> {
    const USAGE: &str = "Usage: mail-tools reader-abi --dexdump PATH INVENTORY";
    let mut argv = args.iter().map(String::as_str);
    let mut dexdump = None;
    let mut inventory = None;
    while let Some(arg) = argv.next() {
        match arg {
            "-h" | "--help" => { println!("{USAGE}"); return Ok(()); }
            "--dexdump" => dexdump = Some(argv.next().filter(|value| !value.starts_with('-')).ok_or(USAGE)?),
            _ if arg.starts_with("--dexdump=") => dexdump = Some(&arg["--dexdump=".len()..]),
            _ if !arg.starts_with('-') && inventory.is_none() => inventory = Some(arg),
            _ => return Err(USAGE.into()),
        }
    }
    let inventory: Value = serde_json::from_slice(&fs::read(inventory.ok_or(USAGE)?)?)?;
    let load = |role: &str| -> Result<(&str, &str, Tables)> {
        let data = &inventory["apks"][role];
        let path = data["path"].as_str().ok_or_else(|| format!("Missing {role} APK path"))?;
        let hash = data["sha256"].as_str().ok_or_else(|| format!("Missing {role} APK hash"))?;
        let apk = fs::read(path)?;
        if format!("{:x}", Sha256::digest(&apk)) != hash { return Err(format!("{role} hash mismatch").into()); }
        Ok((path, hash, scan(&apk)?))
    };
    let (_, target_hash, target) = load("target")?;
    let (runner_path, runner_hash, runner) = load("runner")?;
    let dump = fs::canonicalize(dexdump.ok_or(USAGE)?)?;
    let output = Command::new(dump).args(["-d", runner_path]).output()?;
    if !output.status.success() { return Err(format!("dexdump failed: {}", output.status).into()); }
    let text = String::from_utf8_lossy(&output.stdout);
    let sites = parse(&text)?;
    let issues = issues(&target, &runner, &sites);
    let qualified = issues.is_empty();
    println!("{}", serde_json::to_string(&json!({"target": target_hash, "runner": runner_hash, "issues": issues, "qualified": qualified}))?);
    if !qualified { return Err(crate::Exit { code: 1, message: String::new() }.into()); }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const PART: &str = "Lkotlin/LazyKt__LazyJVMKt;";
    fn owner(flags: u32, superclass: Option<&str>, interfaces: &[&str]) -> Owner {
        Owner { flags, superclass: superclass.map(str::to_owned), interfaces: interfaces.iter().map(|name| (*name).into()).collect() }
    }
    fn fixture() -> (Tables, Tables) {
        let mut target = Tables::default();
        let mut runner = Tables::default();
        for class in [TRACE, LAMBDA] {
            target.owners.insert(class.into(), owner(1, None, &[]));
        }
        for method in [BEGIN, END, ENABLE, CTOR] {
            target.defs.insert(key(method), (if method == CTOR { 1 } else { 9 }, 1));
        }
        for (class, entry) in [
            (FACADE, owner(1, Some(PART), &[])), (PART, owner(0, Some("Ljava/lang/Object;"), &[])),
            (FUNCTION, owner(0x201, None, &[])), (LAZY, owner(0x201, None, &[])),
        ] {
            target.owners.insert(class.into(), entry);
        }
        target.defs.insert(key((PART, CREATE.1, CREATE.2)), (9, 1));
        target.defs.insert(key(GET), (0x401, 0));
        target.defs.insert(key(CALL), (0x401, 0));
        for lazy in LAZIES {
            runner.owners.insert(lazy.into(), owner(1, Some(LAMBDA), &[FUNCTION]));
            runner.defs.insert(key((lazy, CALL.1, CALL.2)), (1, 1));
        }
        for (caller, _) in required_sites() {
            runner.defs.insert(key(caller), (1, 1));
        }
        (target, runner)
    }
    fn render() -> Vec<String> {
        let mut rows = Vec::new();
        for (caller @ (class, method, proto), mut instructions) in required_sites() {
            rows.extend([
                format!("  Class descriptor  : '{class}'"), format!("      name          : '{method}'"),
                format!("      type          : '{proto}'"),
            ]);
            instructions.sort_unstable();
            for (opcode, (class, name, desc)) in instructions {
                let code = match opcode {
                    "invoke-direct" => "7010", "invoke-static" => "7110", "invoke-interface" => "7210",
                    _ => unreachable!(),
                };
                let instruction = format!("000100: {code} 0000 0000 |0000: {opcode} {{v0}}, {class}.{name}:{desc} // method@0001");
                if caller == DIR_CTOR { rows.push(instruction.clone()); }
                rows.push(instruction);
            }
        }
        rows
    }
    fn check(target: &Tables, runner: &Tables, rows: Vec<String>) -> Vec<Value> {
        issues(target, runner, &parse(&rows.join("\n")).unwrap())
    }
    #[test]
    fn static_factory_must_be_on_actual_superclass_path() {
        let (target, runner) = fixture();
        for superclass in ["Lunrelated;", FACADE] {
            let mut bad = target.clone();
            bad.owners.insert(FACADE.into(), owner(1, Some(superclass), &[]));
            assert!(!check(&bad, &runner, render()).is_empty(), "{superclass}");
        }
        let mut bad = target.clone();
        bad.defs.insert(key(CREATE), (1, 1));
        assert!(!check(&bad, &runner, render()).is_empty());
    }
    #[test]
    fn lazy_delegate_callback_and_getter_are_live() {
        let (mut target, runner) = fixture();
        let mut bad = runner.clone();
        bad.defs.remove(&key((LAZIES[0], CALL.1, CALL.2)));
        assert!(!check(&target, &bad, render()).is_empty());
        target.defs.remove(&key(GET));
        assert!(!check(&target, &runner, render()).is_empty());
    }
    #[test]
    fn complete_startup_edges() {
        let (target, runner) = fixture();
        assert_eq!(check(&target, &runner, render()), Vec::<Value>::new());
    }
    #[test]
    fn each_instruction_is_required_even_when_method_ids_survive() {
        let (target, runner) = fixture();
        let rows = render();
        for (index, line) in rows.iter().enumerate() {
            if line.contains("|0000: invoke-") {
                let mut bad = rows.clone();
                bad.remove(index);
                assert!(!check(&target, &runner, bad).is_empty(), "{index}");
            }
        }
    }
    #[test]
    fn both_runner_lambdas_must_extend_target_lambda() {
        let (target, runner) = fixture();
        for lazy in LAZIES {
            let mut bad = runner.clone();
            bad.owners.insert(lazy.into(), owner(1, Some("Ljava/lang/Object;"), &[FUNCTION]));
            assert!(!check(&target, &bad, render()).is_empty(), "{lazy}");
        }
    }
    #[test]
    fn target_class_flags() {
        let (target, runner) = fixture();
        for (class, flags) in [(LAMBDA, 0), (LAMBDA, 17), (LAMBDA, 513), (TRACE, 0)] {
            let mut bad = target.clone();
            bad.owners.insert(class.into(), owner(flags, None, &[]));
            assert!(!check(&bad, &runner, render()).is_empty(), "{class}: {flags}");
        }
    }
    #[test]
    fn matching_reference_in_another_caller_is_insufficient() {
        let (target, runner) = fixture();
        let rows = render().into_iter().map(|row| row.replace("name          : 'sendStatus'", "name          : 'other'")).collect();
        assert!(!check(&target, &runner, rows).is_empty());
    }
    #[test]
    fn wrong_invocation_opcode() {
        let (target, runner) = fixture();
        let mut rows = render();
        let row = rows.iter_mut().find(|row| row.contains("invoke-static ")).unwrap();
        *row = row.replace("7110", "7010").replace("invoke-static", "invoke-direct");
        assert!(!check(&target, &runner, rows).is_empty());
    }
    #[test]
    fn rejects_opcode_bytes_different_from_disassembly() {
        let mut rows = render();
        let row = rows.iter_mut().find(|row| row.contains("invoke-static ")).unwrap();
        *row = row.replace("7110", "7010");
        let source = rows.join("\n");
        let error = parse(&source).expect_err("wrong opcode bytes");
        assert_eq!(error.to_string(), "opcode bytes differ from disassembly");
    }
}
