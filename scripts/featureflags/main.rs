// Compile directly with rustc. No Cargo registry, Android SDK, JVM or codegen dependencies.
mod json;
use json::Json;
use std::{collections::BTreeMap, env, fmt::Write as _, fs, path::Path};

type Error = &'static str;
type Result<T> = std::result::Result<T, Error>;
type Object<'a> = BTreeMap<std::borrow::Cow<'a,str>, Json<'a>>;

struct Flag<'a> { key: &'a str, description: Option<&'a str>, default: bool }
struct Catalog<'a> { flags: Vec<Flag<'a>> }

fn only(o: &Object, keys: &[&str]) -> Result<()> {
    if o.keys().all(|k| keys.contains(&k.as_ref())) { Ok(()) } else { Err("unknown catalog property") }
}
fn valid_date(s: &str) -> bool {
    let b = s.as_bytes();
    if b.len()!=10 || b[4]!=b'-' || b[7]!=b'-' ||
        !b.iter().enumerate().all(|(i,x)| matches!(i,4|7) || x.is_ascii_digit()) { return false; }
    let num = |a: &[u8]| a.iter().fold(0u32, |v,&c| 10*v+u32::from(c-b'0'));
    let y=num(&b[..4]); let m=num(&b[5..7]); let d=num(&b[8..]);
    d>0 && d<=match m {
        2 => 28+u32::from(y%4==0 && (y%100!=0 || y%400==0)),
        4|6|9|11 => 30, 1|3|5|7|8|10|12 => 31, _ => 0
    }
}
fn catalog<'a>(doc: &'a Json) -> std::result::Result<Catalog<'a>,Box<dyn std::error::Error>> {
    let o = doc.obj()?; only(o, &["$schema","version","flags","overrides"])?;
    o.get("version").ok_or("missing version")?.string()?;
    if let Some(v) = o.get("$schema") { v.string()?; }
    let Some(Json::Array(entries)) = o.get("flags") else { return Err("expected flags array".into()); };
    let mut flags = Vec::with_capacity(entries.len());
    let mut defaults = BTreeMap::new();
    for f in entries {
        let f=f.obj()?; only(f,&["key","default","description","type","time_to_promote"])?;
        let key=f.get("key").ok_or("missing key")?.string()?;
        if key.len()<2 || !key.as_bytes()[0].is_ascii_lowercase() ||
            !key.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b==b'_') { return Err("bad flag key".into()); }
        let default=f.get("default").ok_or("missing default")?.boolean()?;
        let description=f.get("description").map(Json::string).transpose()?;
        if let Some(t)=f.get("type") { if t.string()? != "boolean" { return Err("unsupported flag type".into()); } }
        if let Some(d)=f.get("time_to_promote") { if !valid_date(d.string()?) { return Err("invalid promotion date".into()); } }
        let flag=Flag{key,description,default};
        if defaults.insert(flag.key,flag.default).is_some() { return Err(format!("repeated feature flag {key}").into()); }
        flags.push(flag);
    }
    for (app, variants) in o.get("overrides").ok_or("missing overrides")?.obj()? {
        let allowed:&[&str]=match app.as_ref() {
            "thunderbird"=>&["debug","delivery","daily","beta","release"], "k9"=>&["debug","release"],
            _=>return Err("unknown override application".into()),
        };
        let variants=variants.obj()?; only(variants,allowed)?;
        for (name,variant) in variants { for (key,value) in variant.obj()? {
            let default=defaults.get(key.as_ref()).ok_or_else(|| format!("undefined feature flag override {app}.{name}.{key}"))?;
            if *default==value.boolean()? { return Err(format!("feature flag override {app}.{name}.{key} duplicates default").into()); }
        }}
    }
    Ok(Catalog{flags})
}

fn quoted(out:&mut String,s:&str) {
    out.push('"');
    for c in s.chars() { match c {
        '"'|'\\'|'$' => {out.push('\\');out.push(c)}, '\n'=>out.push_str("\\n"),
        '\r'=>out.push_str("\\r"), '\t'=>out.push_str("\\t"),
        c if c.is_control()=>write!(out,"\\u{:04x}",c as u32).unwrap(), c=>out.push(c),
    }}
    out.push('"');
}
// Compatibility only. The native validator/neutral resource path never emits JVM source.
fn legacy_keys(c:&Catalog) -> String {
    let mut s=String::from("// Generated from the feature flag catalog.\npackage app.smallthings.email.core.featureflag.keys\n\nimport app.smallthings.email.core.featureflag.FeatureFlagKey\n\npublic enum class GeneratedFeatureFlagKey(\n    override val key: String,\n    override val description: String?,\n) : FeatureFlagKey {\n");
    for f in &c.flags {
        s.push_str("    "); s.push_str(&f.key.to_ascii_uppercase()); s.push('('); quoted(&mut s,f.key);
        s.push_str(", "); if let Some(desc)=f.description {quoted(&mut s,desc)} else {s.push_str("null")}
        s.push_str("),\n");
    }
    s.push_str("    ;\n}\n"); s
}
fn put(root:&Path, file:&str, bytes: &[u8]) -> std::io::Result<()> {
    let path=root.join(file); fs::create_dir_all(path.parent().unwrap())?; fs::write(path,bytes)
}
const KEYS: &str="kotlin/app/smallthings/email/core/featureflag/keys/GeneratedFeatureFlagKey.kt";
fn run() -> std::result::Result<(),Box<dyn std::error::Error>> {
    let a:Vec<_>=env::args_os().skip(1).collect();
    if a.len()!=4 || (a[0]!="--legacy-android" && a[0]!="--catalog-only") {
        return Err("expected --catalog-only|--legacy-android CATALOG SCHEMA OUTPUT".into());
    }
    // Not an authenticity check: refuse schema drift rather than silently applying stale rules.
    let schema=fs::read(&a[2])?;
    if schema.as_slice()!=include_bytes!("../../config/featureflag/email_mobile_featureflag.schema.json").as_slice() ||
        schema.iter().enumerate().filter_map(|(i,&b)|{
            if b==b'\r' && schema.get(i+1)==Some(&b'\n') {None} else {Some(b)}
        }).fold(0xcbf29ce484222325u64,|n,b|(n^u64::from(b)).wrapping_mul(0x100000001b3)) != 0x8cb5caeffd7059fe {
        return Err("unsupported feature flag schema revision".into());
    }
    let text=fs::read_to_string(&a[1])?; let doc=json::parse(&text)?; let c=catalog(&doc)?;
    let root=Path::new(&a[3]);
    if a[0]=="--legacy-android" {
        put(root,KEYS,legacy_keys(&c).as_bytes())?;
    } else if root.join(KEYS).try_exists()? { return Err("catalog-only requires an output directory without legacy keys".into()); }
    put(root,"res/raw/email_mobile_featureflag_catalog.json",text.as_bytes())?; Ok(())
}
fn main() {
    if let Err(e)=run() { eprintln!("feature flags: {e}"); std::process::exit(1); }
}
