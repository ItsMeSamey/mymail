#!/usr/bin/env python3
"""Verify upstream Kotlin UI and reproduce Mail's consumer AAR from source."""
from argparse import ArgumentParser
import hashlib
import io
import json
import shutil
import zipfile
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]
SOURCE = json.loads((ROOT / 'third_party/native-ui/source.json').read_text(encoding='utf-8'))
URL = SOURCE['repository']
REVISION = SOURCE['base_commit']
APPLICATIONS = 'applications/'
ADAPTERS = SOURCE['artifact']['adapters']
EXCLUDED_CLASSES = tuple('smallthingz/ui/' + name + '/' for name in ADAPTERS['exclude'])
REVERB_ROOT = 'applications/reverb/src/main/kotlin/smallthingz/ui/reverb/'
REVERB_SOURCES = {REVERB_ROOT + name for name in ADAPTERS['reverb_files']}


def producer_input(name):
    if not name.startswith(APPLICATIONS):
        return True
    if '/src/main/res/' in name:
        return True
    return (name.startswith('applications/email/src/main/kotlin/') or name in REVERB_SOURCES or
            name == 'applications/reverb/scripts/generate_reverb_brand_plate.py')


def git(path, *args):
    return subprocess.check_output(['git', '-C', str(path), *args], text=True).strip()


def verify_checkout(path):
    if (path.is_symlink() or git(path, 'rev-parse', '--show-toplevel') != str(path.resolve())
            or git(path, 'remote', 'get-url', 'origin') != URL
            or git(path, 'rev-parse', 'HEAD') != REVISION
            or git(path, 'status', '--porcelain', '--untracked-files=all')):
        raise SystemExit(f'Expected a clean checkout of {URL} at {REVISION} in {path}.')


def verify_inputs(checkout):
    # The original upstream release script is executed during regeneration.
    tracked = set(git(checkout, 'ls-files', 'src', 'applications').splitlines())
    pinned = {name for name in SOURCE['files'] if name.startswith(('src/', APPLICATIONS))}
    if tracked != pinned:
        raise SystemExit('Native UI source pin does not cover the shared and application trees.')
    families = {name.split('/')[1] for name in tracked if name.startswith(APPLICATIONS)}
    if families != set(ADAPTERS['applications']) or not REVERB_SOURCES <= tracked:
        raise SystemExit('Review the upstream application families and selected Reverb sources.')
    for name, expected in SOURCE['files'].items():
        path = checkout / name
        if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != expected:
            raise SystemExit(f'Native UI source pin mismatch: {name}')
    if (checkout / 'LICENSE.txt').read_bytes() != (ROOT / 'third_party/native-ui/LICENSE.txt').read_bytes():
        raise SystemExit('The native UI source license differs from Email’s copy.')


def normalize_zip(raw, *, aar=False):
    """Stabilize ZIP entry ordering and metadata without changing deployed contents."""
    output = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(raw)) as original, zipfile.ZipFile(output, 'w') as archive:
        for name in sorted(item.filename for item in original.infolist() if not item.is_dir()):
            data = original.read(name)
            if aar and name == 'classes.jar':
                data = normalize_zip(data)
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    return output.getvalue()


def verify_mail_classes(data):
    required = {
        'smallthingz/ui/components/NativeMaterialButtonView.class',
        'smallthingz/ui/common/CredentialFieldGroup.class',
        'smallthingz/ui/email/EmailComposerFields.class',
        'smallthingz/ui/mail/MailKt.class',
        'smallthingz/ui/reverb/ReverbDesign.class',
        'smallthingz/ui/reverb/settings/ReverbSettingsToggle.class',
    }
    with zipfile.ZipFile(io.BytesIO(data)) as aar:
        for name in aar.namelist():
            if name == 'classes.jar' or (name.startswith('libs/') and name.endswith('.jar')):
                with zipfile.ZipFile(io.BytesIO(aar.read(name))) as jar:
                    for entry in jar.namelist():
                        if entry.endswith('.class') and entry.startswith(EXCLUDED_CLASSES):
                            raise SystemExit(f'Excluded Native UI adapter in {name}: {entry}')
                        required.discard(entry)
    if required:
        raise SystemExit('Missing Native UI controls: ' + ', '.join(sorted(required)))



def chart_frame_patch():
    spec = SOURCE['artifact']['chart_frame_patch']
    patch = ROOT / 'third_party/native-ui' / spec['name']
    if hashlib.sha256(patch.read_bytes()).hexdigest() != spec['sha256']:
        raise SystemExit('Native UI Storage chart patch differs from the source pin.')
    return patch


def apply_chart_frame(module):
    spec = SOURCE['artifact']['chart_frame_patch']
    patch = chart_frame_patch()
    subprocess.run(['git', 'apply', '--', str(patch)], cwd=module, check=True)
    result = module / spec['source']
    if hashlib.sha256(result.read_bytes()).hexdigest() != spec['result_sha256']:
        raise SystemExit('Patched Native UI Storage chart differs from the source pin.')


def rebuild(checkout, output):
    producer = SOURCE['artifact']['producer']
    with TemporaryDirectory(prefix='native-ui-producer-') as temp:
        root = Path(temp)
        module = root / 'native-ui'
        for name in SOURCE['files']:
            if not producer_input(name):
                continue
            destination = module / name
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(checkout / name, destination)
        apply_chart_frame(module)
        (root / 'settings.gradle').write_text(
            "pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }\n"
            "dependencyResolutionManagement { repositories { google(); mavenCentral() } }\n"
            "rootProject.name = 'native-ui-producer'\ninclude ':native-ui'\n"
        )
        (root / 'build.gradle').write_text(
            "plugins {\n"
            f"    id 'com.android.library' version '{producer['android_gradle_plugin']}' apply false\n"
            f"    id 'org.jetbrains.kotlin.jvm' version '{producer['kotlin']}' apply false\n"
            "}\n"
        )
        # Project-level AndroidX and JVM defaults are read from the producer root.
        shutil.copyfile(checkout / 'gradle.properties', root / 'gradle.properties')
        subprocess.run([str(ROOT / 'gradlew'), '-p', str(root), '--max-workers=1',
                        ':native-ui:bundleReleaseAar'], check=True)
        data = normalize_zip((module / 'build/outputs/aar/native-ui-release.aar').read_bytes(), aar=True)
    verify_mail_classes(data)
    output.write_bytes(data)
    digest = hashlib.sha256(data).hexdigest()
    print(f'{digest}  {output}')
    if digest != SOURCE['artifact']['sha256']:
        raise SystemExit('The rebuilt archive differs from the pinned artifact.')


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    parser.add_argument('--rebuild', metavar='OUTPUT.aar', type=Path,
                        help='Rebuild the independent upstream AAR and verify its pinned SHA-256.')
    args = parser.parse_args()
    cache = args.cache
    cache.parent.mkdir(parents=True, exist_ok=True)
    if not cache.exists():
        with TemporaryDirectory(prefix='.native-ui-', dir=cache.parent) as staging:
            checkout = Path(staging) / 'checkout'
            checkout.mkdir()
            git(checkout, 'init', '--quiet')
            git(checkout, 'remote', 'add', 'origin', URL)
            git(checkout, 'fetch', '--quiet', '--no-tags', '--depth=1', 'origin', REVISION)
            if git(checkout, 'rev-parse', 'FETCH_HEAD') != REVISION:
                raise SystemExit(f'GitHub did not supply the pinned Kotlin UI revision {REVISION}.')
            git(checkout, 'checkout', '--quiet', '--detach', REVISION)
            verify_checkout(checkout)
            try:
                checkout.rename(cache)
            except OSError:
                if not cache.is_dir():
                    raise
    verify_checkout(cache)
    verify_inputs(cache)
    chart_frame_patch()
    if args.rebuild:
        rebuild(cache, args.rebuild)
    print(f'Native UI ready at {REVISION}.')


if __name__ == '__main__':
    main()
