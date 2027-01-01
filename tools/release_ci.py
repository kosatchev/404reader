#!/usr/bin/env python3
"""Build provenance, isolated signing inputs and verified GitHub release artifacts."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent / 'lib'))
import argparse
import build_info as bi
import ast
import base64
import hashlib
import json
import os
import platform
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import urllib.parse
import zipfile
from build_workflow import verification_phases, jvm_options, collect_reports, export_qa

PROJECT = 'reader404'
CONTROL_ROOT = Path(__file__).resolve().parents[1]
ROOT = Path(os.environ.get('CI_SOURCE_DIRECTORY', str(CONTROL_ROOT)))
INIT_PATH = 'tools/ci/release-signing.init.gradle'
REPOSITORIES_PATH = 'tools/gradle/repositories.init.gradle'
LINT_PATH = 'tools/gradle/lint-policy.init.gradle'
TEST_PATH = 'tools/tests'
EXPECTED_CERT = '4bbe28ebccaeebf18869841ab4c1738254ac730b2aae3ec0f4f55ff323363158'
ABIS = {'arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'}


def run(args, **kwargs):
    return subprocess.run([str(a) for a in args], check=True, **kwargs)


def git(root, *args):
    return subprocess.check_output(['git', '-c', 'safe.directory=' + str(root), '-C', str(root), *args], text=True, stderr=subprocess.PIPE).strip()


def constants(path):
    values = {}
    for node in ast.parse(path.read_text()).body:
        if isinstance(node, ast.Assign) and isinstance(node.value, ast.Constant):
            for target in node.targets:
                if isinstance(target, ast.Name):
                    values[target.id] = ast.literal_eval(node.value)
    return values


def current_layout(root):
    # Historical tags retain their original source contract.
    return (root / 'tools/lib/release_config.py').is_file()


def identity(root=ROOT):
    public = bi.bootstrap(root)
    if public is not None:
        return bi.apply_identity(public, '404reader' if PROJECT == 'reader404' else 'Golos', EXPECTED_CERT)
    build = bi.build_file(root).read_text()
    version = re.search(r"versionName\s*(?:=\s*)?['\"]([^'\"]+)", build)[1]
    code = int(re.search(r'versionCode\s*(?:=\s*)?(\d+)', build)[1])
    package = 'app.reader404'
    config = root / ('tools/lib/release_config.py' if current_layout(root) else 'tools/release_config.py')
    if config.is_file():
        values = constants(config)
        if (version, code, package) != (values['VERSION'], values['VERSION_CODE'], values['APPLICATION_ID']):
            raise ValueError('Gradle and release_config.py versions disagree')
    return {'project': '404reader', 'version': version, 'code': code,
            'package': package, 'certificate': EXPECTED_CERT}



def validate_tag(tag, root=ROOT, allow_new=False):
    info = identity(root)
    if not re.fullmatch(r'v\d+\.\d+(?:\.\d+)?(?:-[0-9A-Za-z.-]+)?', tag or '') or tag != 'v' + info['version']:
        raise ValueError('Release tag must be v' + info['version'])
    commit = git(root, 'rev-parse', 'HEAD')
    new_tag = False
    try:
        target = git(root, 'rev-parse', '--verify', 'refs/tags/' + tag + '^{commit}')
    except subprocess.CalledProcessError:
        if not allow_new:
            raise ValueError('Release tag does not exist') from None
        new_tag = True
    else:
        if target != commit:
            raise ValueError('Checkout must match the existing release tag')
    return dict(info, tag=tag, source_commit=commit, new_tag=new_tag)


def secret_names():
    return ['READER_SIGNING_KEYSTORE_BASE64', 'READER_SIGNING_STOREPASSWORD',
            'READER_SIGNING_KEYALIAS', 'READER_SIGNING_KEYPASSWORD']


def preflight(env=None, root=ROOT):
    env = os.environ if env is None else env
    missing = [name for name in secret_names() if not env.get(name)]
    if missing:
        raise ValueError('Configure Actions secrets/variables: ' + ', '.join(missing))


def cleanup(directory, env=None):
    env = os.environ if env is None else env
    path = Path(directory).resolve()
    temporary = Path(env['RUNNER_TEMP']).resolve()
    if path.parent != temporary or not path.name.startswith(PROJECT + '-signing-'):
        raise ValueError('Refusing to remove an unowned signing directory')
    shutil.rmtree(path, ignore_errors=True)


def prepare_signing(env=None, root=ROOT):
    env = os.environ if env is None else env
    preflight(env, root)
    directory = Path(tempfile.mkdtemp(prefix=PROJECT + '-signing-', dir=env['RUNNER_TEMP']))
    directory.chmod(0o700)
    key = directory / 'release.p12'
    cert = directory / 'certificate.der'
    try:
        data = base64.b64decode(''.join(env[secret_names()[0]].split()), validate=True)
        if not data:
            raise ValueError('Empty release keystore')
        with key.open('xb') as output:
            key.chmod(0o600)
            output.write(data)
        result = subprocess.run([str(Path(env['JAVA_HOME']) / 'bin/keytool'), '-exportcert',
                                 '-storetype', 'PKCS12', '-keystore', str(key),
                                 '-storepass:env', secret_names()[1], '-alias', env[secret_names()[2]],
                                 '-file', str(cert)], env=dict(env), capture_output=True, check=False)
        if result.returncode or not cert.is_file():
            raise ValueError('Cannot export release certificate; check keystore/password/alias secrets')
        if hashlib.sha256(cert.read_bytes()).hexdigest() != identity(root)['certificate']:
            raise ValueError('Release keystore certificate mismatch')
        return directory, key
    except BaseException:
        cleanup(directory, env)
        raise


def checksum(path):
    with Path(path).open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def check_elf(stream):
    header = stream.read(64)
    if header[:4] != b'\x7fELF':
        raise ValueError('Invalid native library')
    if header[4] != 2:
        return
    if header[5] != 1:
        raise ValueError('Unexpected ELF byte order')
    offset = struct.unpack_from('<Q', header, 32)[0]
    size, count = struct.unpack_from('<HH', header, 54)
    stream.seek(offset)
    for _ in range(count):
        record = stream.read(size)
        if struct.unpack_from('<I', record)[0] == 1 and struct.unpack_from('<Q', record, 48)[0] < 16384:
            raise ValueError('64-bit native library does not support 16 KiB pages')


def verify_apk_revision(archive, commit):
    name = 'META-INF/version-control-info.textproto'
    if name not in archive.namelist():
        raise ValueError('Missing APK revision metadata')
    revisions = re.findall(rb'^\s*revision:\s*"([^"]+)"\s*$', archive.read(name), re.MULTILINE)
    if revisions != [commit.encode('ascii')]:
        raise ValueError('APK revision does not match source commit ' + commit)


def verify_apk(apk, root=ROOT, sdk=None):
    info = identity(root)
    sdk = Path(sdk or os.environ['ANDROID_HOME']) / 'build-tools/36.0.0'
    badging = subprocess.check_output([str(sdk / 'aapt2'), 'dump', 'badging', str(apk)], text=True)
    for expected in [f"name='{info['package']}'", f"versionName='{info['version']}'",
                     f"versionCode='{info['code']}'", "minSdkVersion:'26'"]:
        if expected not in badging:
            raise ValueError('APK identity mismatch: ' + expected)
    if 'application-debuggable' in badging:
        raise ValueError('Debug APK cannot be released')
    signature = subprocess.check_output([str(sdk / 'apksigner'), 'verify', '--verbose', '--print-certs', str(apk)], text=True)
    certificates = re.findall(r'Signer #\d+ certificate SHA-256 digest:\s*([0-9a-fA-F]+)', signature)
    if [value.lower() for value in certificates] != [info['certificate']]:
        raise ValueError('APK release certificate mismatch')
    run([sdk / 'zipalign', '-c', '-P', '16', '4', apk], capture_output=True)
    with zipfile.ZipFile(apk) as archive:
        libraries = [name for name in archive.namelist() if name.startswith('lib/') and name.endswith('.so')]
        if libraries and {name.split('/')[1] for name in libraries} != ABIS:
            raise ValueError('Release APK must contain all four ABIs')
        for name in libraries:
            with archive.open(name) as stream:
                check_elf(stream)
        verify_source_assets(archive, root)
        # CI builds a separate clone. Local linked worktrees lack the .git/HEAD that AGP reads.
        if bi.bootstrap(root) is not None and (root != CONTROL_ROOT or (root / '.git').is_dir()):
            verify_apk_revision(archive, git(root, 'rev-parse', 'HEAD'))
    return signature


def artifacts_root(root=ROOT):
    return Path(os.environ.get('READER_ARTIFACTS_DIR', str(root / 'artifacts'))).resolve()


def release_directory(root=ROOT):
    return artifacts_root(root) / bi.bundle_name(identity(root)['version'])


def collect(root=ROOT, chosen=None):
    info = identity(root)
    base = root / chosen['apkDirectory'] if chosen else root / 'app/build/outputs/apk/release'
    metadata = json.loads((base / 'output-metadata.json').read_text())
    if metadata['applicationId'] != info['package'] or len(metadata['elements']) != 1:
        raise ValueError('Unexpected APK outputs')
    entry = metadata['elements'][0]
    if (entry['versionName'], entry['versionCode']) != (info['version'], info['code']):
        raise ValueError('APK output metadata version mismatch')
    apk = (base / entry['outputFile']).resolve()
    if not apk.is_relative_to(base.resolve()):
        raise ValueError('APK path escapes build output')
    signature = verify_apk(apk, root=root)
    output = release_directory(root)
    output.mkdir(parents=True, exist_ok=True)
    stem = chosen['artifactStem'] if chosen else '404reader-' + info['version']
    destination = output / (stem + '.apk')
    if destination.exists():
        raise ValueError('Release artifact already exists: ' + destination.name)
    shutil.copy2(apk, destination)
    (output / (stem + '-signature.txt')).write_text(signature)
    with zipfile.ZipFile(apk) as archive:
        abis = sorted({name.split('/')[1] for name in archive.namelist()
                       if name.startswith('lib/') and name.endswith('.so')})
    receipt = dict(info, source_commit=git(root, 'rev-parse', 'HEAD'), controller_commit=git(CONTROL_ROOT, 'rev-parse', 'HEAD'),
                   variant=chosen['name'] if chosen else 'release', abis=abis, signature_verified=True,
                   apk=destination.name, sha256=checksum(destination))
    (output / (stem + '-build.json')).write_text(json.dumps(receipt, indent=2) + '\n')
    (output / 'SHA256SUMS').write_text(receipt['sha256'] + '  ' + destination.name + '\n')
    verifier = root / ('tools/checks/verify_apk.py' if current_layout(root) else 'tools/verify_apk.py')
    if verifier.is_file() and '--checks-dir' in verifier.read_text():
        run(['python3', verifier, '--apk', destination,
             '--checks-dir', artifacts_root(root) / 'reports' / bi.bundle_name(info['version'])], cwd=root)
    print('Verified release:', destination.name)


def build_tools(root=ROOT):
    result = historical_build_tools(root)
    if bi.bootstrap(root) is not None:
        data = bi.load(root)
        sdk = data['sdk']
        result['declared'].update(gradle=data['tools']['gradle'], agp=data['tools']['agp'],
            kotlin=data['tools']['kotlin'], compile_sdk=sdk['compile'], min_sdk=sdk['min'],
            target_sdk=sdk['target'], ndk=sdk['ndk'], cmake=sdk['cmake'], jvm_target=sdk['jvmTarget'])
    return result


def historical_build_tools(root=ROOT):
    """Distinguish the source's declared tools from the actual build environment."""
    build = bi.build_file(root).read_text()
    plugins = (root / ('build.gradle.kts' if (root / 'build.gradle.kts').is_file() else 'build.gradle')).read_text()
    wrapper = (root / 'gradle/wrapper/gradle-wrapper.properties').read_text()
    def declared(pattern, text):
        match = re.search(pattern, text)
        return match[1] if match else None
    java = subprocess.run([str(Path(os.environ['JAVA_HOME']) / 'bin/java'), '-version'],
                          capture_output=True, text=True, check=True)
    sdk = Path(os.environ['ANDROID_HOME'])
    def revision(path):
        return declared(r'(?m)^Pkg.Revision\s*=\s*(.+)$', path.read_text()) if path.is_file() else None
    return {
        'declared': {
            'gradle': declared(r'gradle-([0-9.]+)-', wrapper),
            'gradle_distribution_sha256': declared(r'(?m)^distributionSha256Sum=(.+)$', wrapper),
            'agp': declared(r"id ['\"]com.android.application['\"] version ['\"]([^'\"]+)", plugins),
            'kotlin': declared(r"id ['\"]org.jetbrains.kotlin.plugin.compose['\"] version ['\"]([^'\"]+)", plugins),
            'compile_sdk': profile(root)['sdk'],
            'min_sdk': declared(r'minSdk\s*(?:=\s*)?(\d+)', build),
            'target_sdk': declared(r'targetSdk\s*(?:=\s*)?(\d+)', build),
            'ndk': declared(r"ndkVersion\s*(?:=\s*)?['\"]([^'\"]+)", build),
            'cmake': '3.22.1' if profile(root)['native'] else None,
            'jvm_target': declared(r'targetCompatibility\s*(?:=\s*)?JavaVersion.VERSION_(\d+)', build),
        },
        'runtime': {
            'java': declared(r'(?m)^(?:openjdk|java) version "([0-9A-Za-z._+-]+)"', java.stderr + java.stdout),
            'python': platform.python_version(),
            'android_build_tools': revision(sdk / 'build-tools/36.0.0/source.properties'),
            'ndk': revision(sdk / 'ndk/28.2.13676358/source.properties'),
            'cmake': revision(sdk / 'cmake/3.22.1/source.properties'),
        },
    }


def describe(root=ROOT):
    info = identity(root)
    result = dict(info, source_commit=git(root, 'rev-parse', 'HEAD'),
                  controller_commit=git(CONTROL_ROOT, 'rev-parse', 'HEAD'), **profile(root),
                  qa_directory=str(artifacts_root(root) / 'qa' / bi.bundle_name(info['version'])), bundle_name=bi.bundle_name(info['version']))
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
            for key in ('version', 'code', 'source_commit', 'controller_commit', 'sdk', 'native', 'qa_directory', 'bundle_name'):
                value = result[key]
                output.write(key + '=' + (str(value).lower() if isinstance(value, bool) else str(value)) + '\n')
    print('Selected', info['project'], info['version'], 'source', result['source_commit'])
    return result


def private_source_path(name):
    path = Path(name)
    if path.parts and path.parts[0] == 'local':
        return True
    return (any(part in {'.git', '.signing', 'signing', '.toolchains', '.agents', '.codex', '.claude', '.cursor', '.gemini', '.opencode', '.aws', '.cache', '.gradle', '.kotlin', '__pycache__'} for part in path.parts)
            or path.name in {'AGENTS.md', 'CLAUDE.md', 'CODEX.md', 'GEMINI.md', 'SKILL.md', 'local.properties', 'release.properties', 'signing.properties', 'keystore.properties'}
            or path.suffix in {'.p12', '.pfx', '.jks', '.keystore'}
            or path.name == '.env' or (path.name.startswith('.env.') and path.name != '.env.example'))


def finish(root=ROOT, source_packager=None):
    output = release_directory(root)
    info = identity(root)
    expected = [row['artifactStem'] + '.apk' for row in requested_release_variants(root)] if bi.bootstrap(root) else ['404reader-' + info['version'] + '.apk']
    if sorted(p.name for p in output.glob('*.apk')) != sorted(expected):
        raise ValueError('Release is missing required APKs')
    dirty = bool(git(root, 'status', '--porcelain'))
    if dirty and source_packager is None:
        bi.archive_working_sources(root, output / ('404reader-' + info['version'] + '-sources.zip'), private_source_path)
    else:
        (source_packager or package_sources)(output, root)
    for source in output.glob('*-sources.zip'):
        with zipfile.ZipFile(source) as archive:
            if any(private_source_path(name) for name in archive.namelist()):
                raise ValueError('Private/local files in source archive')
    rows = [json.loads(p.read_text()) for p in sorted(output.glob('*-build.json'))]
    if len(rows) != len(expected) or any(r['source_commit'] != git(root, 'rev-parse', 'HEAD') for r in rows):
        raise ValueError('Release provenance does not match checkout')
    source_kind = 'working-tree' if source_packager is not None or dirty else 'commit'
    internal_receipts = set(output.glob('*-build.json'))
    files = [{'name': p.name, 'bytes': p.stat().st_size, 'sha256': checksum(p)}
             for p in sorted(output.iterdir()) if p.is_file() and p not in internal_receipts
             and p.name not in {'build.json', 'SHA256SUMS'}]
    (output / 'build.json').write_text(json.dumps(dict(info, schema=2, tag='v' + info['version'],
        source_commit=git(root, 'rev-parse', 'HEAD'), controller_commit=git(CONTROL_ROOT, 'rev-parse', 'HEAD'),
        source_kind=source_kind, tools=build_tools(root), artifacts=rows, files=files, variant_selection=bi.selection()), indent=2) + '\n')
    for internal in output.glob('*-build.json'):
        internal.unlink()
    files = sorted(p for p in output.iterdir() if p.is_file() and p.name != 'SHA256SUMS')
    (output / 'SHA256SUMS').write_text(''.join(checksum(p) + '  ' + p.name + '\n' for p in files))


def verify_published_release(tag, names, output, repo):
    encoded = urllib.parse.quote(tag, safe='')
    release = json.loads(subprocess.check_output(
        ['gh', 'api', 'repos/' + repo + '/releases/tags/' + encoded], text=True))
    if (release['draft'] or release['tag_name'] != tag or
            release['prerelease'] != ('-' in tag[1:])):
        raise ValueError('Published release identity/status mismatch')
    assets = {asset['name']: asset for asset in release['assets']}
    if set(assets) != names or len(assets) != len(release['assets']):
        raise ValueError('Published release asset set mismatch')
    for name, asset in assets.items():
        expected = checksum(output / name)
        if asset.get('digest'):
            if asset['digest'] != 'sha256:' + expected:
                raise ValueError('Published release checksum mismatch: ' + name)
        else:
            # Older GitHub assets may have no server-side digest.
            with tempfile.TemporaryDirectory(prefix='reader-release-verify-', dir=output.parent) as temporary:
                run(['gh', 'release', 'download', tag, '--repo', repo,
                     '--pattern', name, '--dir', temporary])
                if checksum(Path(temporary) / name) != expected:
                    raise ValueError('Downloaded published asset checksum mismatch: ' + name)
    return release['html_url']


def publish(tag, root=ROOT, allow_new=False):
    info = validate_tag(tag, root, allow_new=allow_new)
    output = release_directory(root)
    receipt = json.loads((output / 'build.json').read_text())
    if receipt.get('source_kind', 'commit') != 'commit':
        raise ValueError('Working-tree bundles cannot be published as tagged releases')
    if receipt.get('controller_commit') != git(CONTROL_ROOT, 'rev-parse', 'HEAD'):
        raise ValueError('Downloaded controller provenance mismatch')
    if any(receipt[key] != info[key] for key in ['project', 'version', 'code', 'package', 'certificate', 'source_commit']):
        raise ValueError('Downloaded release provenance mismatch')
    sums = (output / 'SHA256SUMS').read_text().splitlines()
    names = set()
    for line in sums:
        digest, name = line.split('  ', 1)
        if Path(name).name != name or name in names or checksum(output / name) != digest:
            raise ValueError('Downloaded release checksum mismatch')
        names.add(name)
    if names != {p.name for p in output.iterdir() if p.is_file() and p.name != 'SHA256SUMS'}:
        raise ValueError('Unexpected release assets')
    repo = os.environ['GH_REPO']
    endpoint = 'repos/' + repo + '/git/ref/tags/' + urllib.parse.quote(tag, safe='')
    response = subprocess.run(['gh', 'api', endpoint], capture_output=True, text=True)
    if response.returncode:
        if not allow_new or 'HTTP 404' not in response.stderr:
            raise ValueError('Remote release tag is unavailable')
        reference = json.loads(subprocess.check_output(
            ['gh', 'api', '--method', 'POST', 'repos/' + repo + '/git/refs',
             '-f', 'ref=refs/tags/' + tag, '-f', 'sha=' + info['source_commit']], text=True))['object']
    else:
        reference = json.loads(response.stdout)['object']
    for _ in range(5):
        if reference['type'] == 'commit':
            break
        if reference['type'] != 'tag':
            raise ValueError('Unexpected remote tag target')
        reference = json.loads(subprocess.check_output(['gh', 'api', 'repos/' + repo + '/git/tags/' + reference['sha']], text=True))['object']
    if reference.get('type') != 'commit' or reference.get('sha') != info['source_commit']:
        raise ValueError('Remote tag changed after build')
    marker = '<!-- ci-release-source:' + info['source_commit'] + ' -->'
    body = format_release_notes(release_notes(info['version'], root=root), info['version'], repo, 'docs/releases' if current_layout(root) else 'docs') + '\n\n' + marker
    if receipt.get('variant_selection', 'all') != 'all':
        body += '\n\nBuilt variant / Собранный вариант: `' + receipt['variant_selection'] + '`. '
    existing = subprocess.run(['gh', 'release', 'view', tag, '--json', 'isDraft,body'], capture_output=True, text=True)
    if existing.returncode == 0:
        release = json.loads(existing.stdout)
        if not release['isDraft'] or marker not in release['body']:
            raise ValueError('Refusing to replace a published or unrelated release')
    else:
        if 'not found' not in existing.stderr.lower() and 'HTTP 404' not in existing.stderr:
            raise ValueError('Cannot query existing GitHub release')
        command = ['gh', 'release', 'create', tag, '--verify-tag', '--draft', '--title', info['project'] + ' ' + info['version'],
                   '--notes-file', str(output / 'release-notes.md')]
        if '-' in info['version']:
            command.append('--prerelease')
        (output / 'release-notes.md').write_text(body + '\n')
        try:
            run(command)
        finally:
            (output / 'release-notes.md').unlink()
    run(['gh', 'release', 'upload', tag, *[str(p) for p in sorted(output.iterdir()) if p.is_file()], '--clobber'])
    run(['gh', 'release', 'edit', tag, '--draft=false'])
    url = verify_published_release(tag, names | {'SHA256SUMS'}, output, repo)
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a') as output_file:
            output_file.write('release_url=' + url + '\n')
    print('Published and verified:', url)
    return url


def write_summary(phase, root=ROOT, env=None):
    """Use only allowlisted public metadata; never dump the build environment."""
    env = os.environ if env is None else env
    if not env.get('GITHUB_STEP_SUMMARY'):
        return
    repo = env.get('GITHUB_REPOSITORY', '')
    server = env.get('GITHUB_SERVER_URL', 'https://github.com')
    def commit_link(sha):
        if re.fullmatch(r'[0-9a-f]{40}', sha or '') and re.fullmatch(r'[\w.-]+/[\w.-]+', repo):
            return '[' + sha + '](' + server + '/' + repo + '/commit/' + sha + ')'
        return 'not selected'
    version = env.get('RELEASE_VERSION', '')
    report = artifacts_root(root) / bi.bundle_name(version, env.get('ANDROID_BUILD_VARIANT', 'all')) / 'build.json' if re.fullmatch(r'\d+\.\d+(?:\.\d+)?(?:-[0-9A-Za-z.-]+)?', version) else None
    receipt = json.loads(report.read_text()) if report is not None and report.is_file() else {}
    lines = ['## ' + ('CI' if phase == 'ci' else 'Release ' + phase), '',
             '- Repository: `' + repo + '`',
             '- Tag: `' + env.get('RELEASE_TAG', '') + '`',
             '- Version: `' + env.get('RELEASE_VERSION', receipt.get('version', 'not selected')) + '`',
             '- versionCode: `' + str(env.get('RELEASE_CODE', receipt.get('code', 'not selected'))) + '`',
             '- Source: ' + commit_link(env.get('RELEASE_SOURCE_COMMIT', receipt.get('source_commit', ''))),
             '- Controller: ' + commit_link(env.get('RELEASE_CONTROLLER_COMMIT', receipt.get('controller_commit', ''))),
             '- Trigger: `' + env.get('GITHUB_EVENT_NAME', '') + '`; attempt `' + env.get('GITHUB_RUN_ATTEMPT', '') + '`',
             '- Job outcome before summary: `' + env.get('SUMMARY_JOB', 'unknown') + '`', '']
    if phase != 'ci':
        requested = env.get('RELEASE_PUBLISH', '')
        lines += ['- Publication requested: `' + (requested if requested in {'true', 'false'} else 'not specified') + '`', '']
    lines += ['- Variant selection: `' + bi.selection(env.get('ANDROID_BUILD_VARIANT', 'all')) + '`', '']
    statuses = [('Source selection', 'SUMMARY_SOURCE'), ('Signing configuration', 'SUMMARY_PREFLIGHT'),
                ('Unit tests / lint', 'SUMMARY_CHECKS'),
                ('Signing key verification', 'SUMMARY_SIGNING'), ('Build / APK verification', 'SUMMARY_BUILD'),
                ('Private key cleanup', 'SUMMARY_CLEANUP'),
                ('Source archive / SHA256SUMS', 'SUMMARY_PACKAGE'), ('Artifact upload', 'SUMMARY_UPLOAD')]
    if phase == 'publish':
        statuses = [('Release build job', 'SUMMARY_BUILD'), ('Publication / remote checksum verification', 'SUMMARY_PUBLISH')]
    elif phase == 'ci':
        statuses = [('Tool/app tests / lint / QA APK assembly', 'SUMMARY_CHECKS')]
    lines += ['| Stage | Outcome |', '| --- | --- |']
    lines += ['| ' + label + ' | ' + env.get(key, 'skipped') + ' |' for label, key in statuses]
    if phase != 'ci' and receipt.get('artifacts'):
        lines += ['', '### Verified APKs', '', '| APK | Variant | ABIs | SHA-256 |', '| --- | --- | --- | --- |']
        for artifact in receipt['artifacts']:
            lines += ['| `' + artifact['apk'] + '` | ' + str(artifact.get('variant') or 'release') + ' | ' +
                      ', '.join(artifact.get('abis', [])) + ' | `' + artifact['sha256'] + '` |']
        lines += ['', '- APK signatures: verified against certificate `' + receipt['certificate'] + '`.',
                  '- `SHA256SUMS`: included in the verified build artifact.']
    if phase == 'publish' and env.get('SUMMARY_PUBLISH') == 'success' and env.get('RELEASE_URL'):
        lines += ['', '[Published release](' + env['RELEASE_URL'] + ') — remote assets and checksums verified.']
    elif phase != 'ci':
        lines += ['', 'Publication has not been confirmed by this job.']
    if phase == 'ci':
        lines += ['', '- Debug variants follow the explicit selection; QA uses the separate application ID.',
                  'No release key is available to this workflow. Release assembly and publication use the separate Release workflow.']
    lines += ['', 'Device tests are not part of this workflow. APK inspection does not prove GPU operation or runtime on every ABI.', '']
    with open(env['GITHUB_STEP_SUMMARY'], 'a') as destination:
        destination.write('\n'.join(lines))


def profile(root=ROOT):
    """Read the build contract from the selected snapshot, never from its label."""
    public = bi.bootstrap(root)
    if public is not None:
        models = []
        if (root / 'app/build/reports/build-info.json').is_file():
            models = sorted({v['flavors']['speechModel'] for v in bi.load(root)['variants'] if 'speechModel' in v['flavors']})
        return dict(sdk=public['compileSdk'] + '.' + public['compileSdkMinor'], models=models, native=public['native'])
    build = (root / ('app/build.gradle' if PROJECT == 'reader404' else 'app/build.gradle.kts')).read_text()
    if PROJECT == 'reader404':
        api = re.search(r'compileSdk\s+(\d+)', build)
        if api is None:
            api = re.search(r'release\((\d+)\)', build)
        minor = re.search(r'minorApiLevel\s*=\s*(\d+)', build)
    else:
        api = re.search(r'compileSdk\s*=\s*(\d+)', build)
        minor = re.search(r'compileSdkMinor\s*=\s*(\d+)', build)
    if api is None:
        raise ValueError('Cannot determine compile SDK from source')
    sdk = api[1] + '.' + (minor[1] if minor else '0')
    models = ['gigaam', 'parakeet'] if PROJECT == 'golos' and 'val selectedSpeechModel' in build else []
    return {'sdk': sdk, 'models': models, 'native': bool(re.search(r'ndkVersion', build))}


def resolve_source(tag, controller=CONTROL_ROOT, allow_new=False):
    if not tag.startswith('v'):
        tag = 'v' + tag
    if not re.fullmatch(r'v\d+\.\d+(?:\.\d+)?(?:-[0-9A-Za-z.-]+)?', tag):
        raise ValueError('Invalid release tag')
    version = tag[1:]
    try:
        commit = git(controller, 'rev-parse', '--verify', 'refs/tags/' + tag + '^{commit}')
        new_tag = False
    except subprocess.CalledProcessError:
        if not allow_new:
            raise ValueError('Release tag does not exist') from None
        new_tag = True
        if identity(controller)['version'] == version:
            commit = git(controller, 'rev-parse', 'HEAD')
        else:
            raise ValueError('Release tag does not exist: ' + tag)
    return {'tag': tag, 'source_commit': commit, 'new_tag': new_tag,
            'controller_commit': git(controller, 'rev-parse', 'HEAD')}


def checkout_source(commit, destination=ROOT, controller=CONTROL_ROOT):
    if not re.fullmatch(r'[0-9a-f]{40}', commit or ''):
        raise ValueError('Expected full source commit')
    if destination.resolve() == controller.resolve() or destination.exists():
        raise ValueError('Source checkout must use a fresh separate directory')
    # AGP reads .git/HEAD directly when embedding the revision. A linked worktree has a .git file.
    run(['git', 'clone', '--local', '--no-hardlinks', '--no-checkout', '--',
         controller.resolve(), destination.resolve()], capture_output=True)
    run(['git', '-C', destination, 'checkout', '--detach', commit], capture_output=True)


def prepare_source(tag, root=ROOT, controller=CONTROL_ROOT, allow_new=False):
    info = resolve_source(tag, controller, allow_new)
    checkout_source(info['source_commit'], root, controller)
    actual = validate_tag(info['tag'], root, allow_new=allow_new)
    # Existing tags always determine the exact source snapshot.
    if actual['new_tag'] != info['new_tag']:
        raise ValueError('Release tag changed while resolving source')
    details = profile(root)
    result = dict(actual, controller_commit=info['controller_commit'], sdk=details['sdk'], native=details['native'], bundle_name=bi.bundle_name(actual['version']))
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
            for key, value in result.items():
                output.write(key + '=' + (str(value).lower() if isinstance(value, bool) else str(value)) + '\n')
    print('Selected', actual['project'], actual['version'], 'source', actual['source_commit'], 'SDK', details['sdk'])
    return result


def gradle(root, tasks, signed=False, model=None, extra=(), memory=1024):
    if bi.bootstrap(root) is None and bi.selection() != 'all':
        raise ValueError('Historical tags use --variant all; individual selection requires writeBuildInfo')
    env = dict(os.environ)
    env['CI_SIGNED_BUILD'] = 'true' if signed else 'false'
    args = [root / 'gradlew', '--no-daemon', '--max-workers=1', '--stacktrace',
            '-Dorg.gradle.jvmargs=' + jvm_options(memory, low_memory=True, tasks=tasks),
            '-Pkotlin.compiler.execution.strategy=in-process',
            '--init-script', CONTROL_ROOT / REPOSITORIES_PATH,
            '--init-script', CONTROL_ROOT / LINT_PATH,
            '--init-script', CONTROL_ROOT / INIT_PATH]
    if os.environ.get('READER_GRADLE_OFFLINE') == '1':
        args.append('--offline')
    if model:
        args.append('-PspeechModel=' + model)
    if current_layout(root):
        args.append('-PisolatedDeviceTest=true')
    args.extend(extra)
    run([*args, *tasks], cwd=root, env=env)


def refresh_build_info(root):
    if bi.bootstrap(root) is None:
        if bi.selection() != 'all':
            raise ValueError('Single-variant controller builds require the writeBuildInfo source contract; historical tags use all')
        return None
    gradle(root, [':app:writeBuildInfo'])
    return bi.load(root)


def requested_release_variants(root):
    return bi.variants(bi.load(root), 'release')


def build_from_info(root, mode):
    info = refresh_build_info(root)
    for chosen in bi.variants(info, mode):
        if mode == 'release':
            if chosen['compileTasks']:
                gradle(root, chosen['compileTasks'], signed=True, memory=768)
            gradle(root, [chosen['lintTask']], signed=True)
            if chosen['minifyTask']:
                gradle(root, [chosen['minifyTask']], signed=True)
        gradle(root, [chosen['assembleTask']], signed=mode == 'release', memory=768)
        if mode == 'release':
            collect(root=root, chosen=chosen)
        else:
            directory = root / chosen['apkDirectory']
            metadata = json.loads((directory / 'output-metadata.json').read_text())
            if metadata['applicationId'] != chosen['applicationId'] or len(metadata['elements']) != 1:
                raise ValueError('Debug identity differs from Gradle metadata')
            item = metadata['elements'][0]
            if (item['versionName'], item['versionCode']) != (chosen['versionName'], chosen['versionCode']):
                raise ValueError('Debug APK version differs from Gradle metadata')
            apk = (directory / item['outputFile']).resolve()
            if not apk.is_relative_to(directory.resolve()):
                raise ValueError('Debug APK path escapes build output')
            destination = (artifacts_root(root) if PROJECT == 'reader404' else ARTIFACTS_ROOT) / ('qa' if chosen['applicationId'].endswith('.qa') else 'debug') / bi.bundle_name(info['versionName'])
            destination.mkdir(parents=True, exist_ok=True)
            shutil.copy2(apk, destination / (chosen['artifactStem'] + '.apk'))
            print('Ready debug APK:', destination / (chosen['artifactStem'] + '.apk'))


def checks(root=ROOT):
    # Test the controller independently of the selected app's age.
    refresh_build_info(root)
    run(['python3', '-m', 'unittest', 'discover', '-s', CONTROL_ROOT / TEST_PATH,
         ], cwd=CONTROL_ROOT)
    if PROJECT == 'reader404':
        for memory, tasks in verification_phases(root, low_memory=True):
            gradle(root, tasks, memory=memory)
        collect_reports(root, identity(root)['version'], artifacts_root(root))
        export_qa(root, identity(root)['version'], artifacts_root(root))
    else:
        extra = ['--init-script', root / 'gradle/bounded-tests.gradle'] if (root / 'gradle/bounded-tests.gradle').is_file() else []
        gradle(root, [':app:testDebugConfigDebugUnitTest'], model='gigaam' if profile(root)['models'] else None, extra=extra)
        gradle(root, [':app:lintDebugConfigDebug'], model='gigaam' if profile(root)['models'] else None)
        verifier = root / 'scripts/verify-licenses.py'
        if verifier.is_file():
            run(['python3', verifier], cwd=root)
            inventory = root / 'gradle/license-inventory.gradle'
            if inventory.is_file():
                gradle(root, ['golosLicenseInventory'], extra=['--init-script', inventory])
                run(['python3', verifier, '--resolved', '.toolchains/license-inventory.json'], cwd=root)


def build(root=ROOT):
    if bi.bootstrap(root) is not None:
        return build_from_info(root, 'release')
    if PROJECT == 'reader404':
        gradle(root, [':app:assembleRelease'], signed=True, memory=768)
        collect(root=root)
    else:
        for model in profile(root)['models'] or [None]:
            gradle(root, [':app:compileReleaseConfigReleaseKotlin', ':app:compileReleaseConfigReleaseJavaWithJavac'], signed=True, model=model)
            gradle(root, [':app:lintReleaseConfigRelease'], signed=True, model=model)
            gradle(root, [':app:minifyReleaseConfigReleaseWithR8'], signed=True, model=model)
            gradle(root, [':app:assembleReleaseConfigRelease'], signed=True, model=model)
            collect(model, root=root)


def verify_source_assets(archive, root, model=None):
    sources = [root / 'app/src/main/assets']
    if model:
        sources.append(root / 'app/src' / model / 'assets')
    for source in sources:
        if not source.exists():
            continue
        for asset in source.rglob('*'):
            if asset.is_file():
                name = 'assets/' + asset.relative_to(source).as_posix()
                with archive.open(name) as packaged:
                    if hashlib.file_digest(packaged, 'sha256').hexdigest() != checksum(asset):
                        raise ValueError('Packaged source asset mismatch: ' + name)


def package_sources(output, root=ROOT):
    archive = output / (identity(root)['project'] + '-' + identity(root)['version'] + '-sources.zip')
    # ZIP directory entries otherwise use the builder's local time zone.
    run(['git', '-C', root, 'archive', '--format=zip', '--output', archive, 'HEAD'],
        env=dict(os.environ, TZ='UTC'))
    with zipfile.ZipFile(archive) as source:
        if any(private_source_path(name) for name in source.namelist()):
            archive.unlink()
            raise ValueError('Private/local files tracked in source snapshot')
    return archive


def release_notes(version, root=ROOT):
    name = ('docs/releases/' + version + '.md' if current_layout(root)
            else 'docs/RELEASE_' + version + '_RU.md')
    path = root / name
    if not path.is_file():
        raise ValueError('Release documentation missing: ' + name)
    return path.read_text().strip()



def format_release_notes(content, version, repository, directory='docs'):
    """Resolve document-relative links against the immutable source tag."""
    base = 'https://github.com/' + repository + '/blob/v' + version + '/' + directory.strip('/') + '/'
    def resolve(match):
        label, target = match.groups()
        parsed = urllib.parse.urlsplit(target)
        if parsed.scheme or parsed.netloc or target.startswith('#'):
            return match.group(0)
        return label + '(' + urllib.parse.urljoin(base, target) + ')'
    return re.sub(r'(?<!!)(\[[^\]\n]*\])\(([^)\s]+)\)', resolve, content)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=['prepare', 'checkout', 'checks', 'build', 'validate', 'preflight', 'prepare-signing', 'cleanup', 'collect', 'finish', 'publish', 'describe', 'summary', 'release', 'debug'])
    parser.add_argument('--phase', choices=['build', 'publish', 'ci'], default='build')
    parser.add_argument('--variant', default=os.environ.get('ANDROID_BUILD_VARIANT', 'all'), help='all, a flavor, or a full Gradle variant name')
    parser.add_argument('--tag')
    parser.add_argument('--commit')
    parser.add_argument('--directory')
    parser.add_argument('--allow-new-tag', action='store_true')
    args = parser.parse_args()
    os.environ['ANDROID_BUILD_VARIANT'] = bi.selection(args.variant)
    if args.command == 'prepare':
        prepare_source(args.tag, allow_new=args.allow_new_tag)
    elif args.command == 'checkout':
        checkout_source(args.commit)
    elif args.command == 'describe':
        describe()
    elif args.command == 'summary':
        write_summary(args.phase)
    elif args.command == 'checks':
        checks()
    elif args.command == 'debug':
        build_from_info(ROOT, 'debug')
    elif args.command == 'build':
        build()
    elif args.command == 'release':
        if release_directory().exists():
            raise ValueError('Release output already exists; preserve it before starting another build.')
        build()
        finish()
    elif args.command == 'validate':
        info = validate_tag(args.tag, allow_new=args.allow_new_tag)
        if os.environ.get('GITHUB_OUTPUT'):
            with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
                output.write('tag=' + info['tag'] + '\nversion=' + info['version'] + '\nsource_commit=' + info['source_commit'] + '\nnew_tag=' + str(info['new_tag']).lower() + '\n')
        print('Release:', info['project'], info['version'], info['source_commit'])
    elif args.command == 'preflight':
        preflight()
    elif args.command == 'prepare-signing':
        directory, key = prepare_signing()
        try:
            with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
                output.write('directory=' + str(directory) + '\nstore_file=' + str(key) + '\n')
        except BaseException:
            cleanup(directory)
            raise
    elif args.command == 'cleanup':
        if args.directory:
            cleanup(args.directory)
    elif args.command == 'collect':
        if bi.bootstrap(ROOT):
            refresh_build_info(ROOT)
            for row in requested_release_variants(ROOT):
                collect(root=ROOT, chosen=row)
        else:
            collect()
    elif args.command == 'finish':
        finish()
    elif args.command == 'publish':
        publish(args.tag, allow_new=args.allow_new_tag)


if __name__ == '__main__':
    main()
