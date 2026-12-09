"""Black-box contracts; pass a freshly built featureflags host binary."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile

root = Path(__file__).resolve().parents[2]
exe = Path(sys.argv[1]).resolve()
config = root / "config/featureflag"
catalog = config / "email_mobile_featureflag.catalog.json"
schema = config / "email_mobile_featureflag.schema.json"
keys = "kotlin/app/smallthings/email/core/featureflag/keys/GeneratedFeatureFlagKey.kt"
raw = "res/raw/email_mobile_featureflag_catalog.json"
def run(mode, src, spec, dest, good):
    p = subprocess.run([exe, mode, src, spec, dest], capture_output=True)
    assert (p.returncode == 0) is good, (p.returncode, p.stderr)

with tempfile.TemporaryDirectory() as tmp:
    temp = Path(tmp)
    legacy, neutral, bad = (temp / k for k in ("legacy", "neutral", "bad"))
    run("--legacy-android", catalog, schema, legacy, True)
    assert (legacy / raw).read_bytes() == catalog.read_bytes()
    # Original JavaExec output for this exact catalog.
    if hashlib.sha256(catalog.read_bytes().replace(b"\r\n", b"\n")).hexdigest() == "bcb90848a95e9fdf6a08f6bf38cd96ff40197b3fa0f0db6b1e1a37ce66fb2da4":
        assert hashlib.sha256((legacy / keys).read_bytes()).hexdigest() == "f1cba8cc0de02f36cbbc35bf769fc22fa2fa7a32ed33e05249de7126621cb10a"
    run("--catalog-only", catalog, schema, legacy, False)
    run("--catalog-only", catalog, schema, neutral, True)
    assert [p.relative_to(neutral).as_posix() for p in neutral.rglob("*") if p.is_file()] == [raw]
    fixture = temp / "catalog"
    base = {"version":"x", "flags":[{"key":"ab", "default":False}], "overrides":{}}
    for member, trials in {
        "version":[None, "", 3], "flags":[None, [], [base["flags"][0]]*2, [base["flags"][0], {"key":"ab","default":True}], [{"key":"x","default":True}],
        [{"key":"ab","default":"true"}], [{"key":"ab","default":False,"time_to_promote":"2100-02-29"}],
        [{"key":"ab","default":False,"type":"text"}], [{"key":"ab","default":True,"extra":{}}]],
        "overrides":[{"noapp":{}}, {"k9":{"beta":{}}}, {"k9":{"debug":{"ab":False}}},
                     {"k9":{"release":{"never_defined":False}}}],
    }.items():
        for trial in trials:
            obj = dict(base)
            if trial is None: del obj[member]
            else: obj[member] = trial
            fixture.write_text(json.dumps(obj))
            good = (member=="version" and trial=="") or (member=="flags" and trial==[])
            run("--catalog-only", fixture, schema, neutral if good else bad, good)
    flag = base["flags"][0]
    flag.update(description='quote" slash\\ dollar$ newline\n x\x80 💌', time_to_promote="2000-02-29")
    base["overrides"] = {"k9":{"release":{"ab":True}}}
    fixture.write_text(json.dumps(base))
    run("--legacy-android", fixture, schema, legacy, True)
    assert 'quote\\" slash\\\\ dollar\\$ newline\\n x\\u0080 💌' in (legacy/keys).read_text(encoding="utf-8")
    base["flags"].insert(0, {"key":"zz", "default":True})
    valid = json.dumps(base)
    fixture.write_text(valid)
    run("--legacy-android", fixture, schema, legacy, True)
    code = (legacy/keys).read_text(encoding="utf-8")
    assert code.index('ZZ("zz", null)') < code.index('AB("ab",')
    fixture.write_text(schema.read_text().replace('"version"', '"epoch"'))
    run("--catalog-only", catalog, fixture, bad, False)
    short = '{"version":"x","flags":[{"key":"ab","default":true}],"overrides":{}}'
    for malformed in [
        short + "x",
        short.replace('"version":"x"', '"version":"x","version":"y"'),
        short.replace('"default":true', r'"default":true,"description":"\ud800"'),
        short.replace('true}', 'true,}'),
    ]:
        fixture.write_text(malformed)
        run("--catalog-only", fixture, schema, bad, False)
    assert not bad.exists(), "invalid input produced files"
