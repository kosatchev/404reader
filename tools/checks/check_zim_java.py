#!/usr/bin/env python3
"""Run the standalone Java ZIM contract tests without Android or downloaded data."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
PORT = ROOT / 'third_party/zim-java'
NOTICE = ROOT / 'app/src/main/assets/NOTICE_ZIM.txt'
HEAP_MIB = 64

def fixture(modern):
    """Build original, deterministic single-cluster inputs with a complete trailer."""
    ns = 'C' if modern else 'A'
    entries = [
        (ns, 'alias', '', None, 1),
        (ns, 'home.html', 'Главная', 0, 0),
        (ns, 'long/' + 'a' * 1024, '', 1, 1),
        (ns, '\ue000', '', 1, 2),
        (ns, '\U00010000', '', 1, 3),
        ('M', 'Title', '', 1, 4),
    ]
    blobs = ['<p>Привет</p>'.encode(), b'x' * 131073, b'', b'last', b'Test']
    if modern:
        entries.extend([('W', 'mainPage', '', None, 0), ('X', 'listing/titleOrdered/v1', '', 2, 5)])
        blobs.append(struct.pack('<I', 1))

    content = bytearray(80)
    content += b'text/html\0text/plain\0application/octet-stream+zimlisting\0\0'
    cluster = len(content)
    content.append(0x11 if modern else 1)
    width = 8 if modern else 4
    offset = width * (len(blobs) + 1)
    for blob in blobs + [b'']:
        content += offset.to_bytes(width, 'little')
        offset += len(blob)
    content += b''.join(blobs)

    pointers = []
    for namespace, path, title, mime, target in entries:
        pointers.append(len(content))
        content += struct.pack('<HBBII', 0xffff if mime is None else mime, 0, ord(namespace), 0,
                               target if mime is None else 0)
        if mime is not None:
            content += struct.pack('<I', target)
        content += path.encode() + b'\0' + title.encode() + b'\0'
    paths = len(content)
    content += struct.pack('<' + 'Q' * len(entries), *pointers)
    titles = 0xffffffffffffffff
    if not modern:
        titles = len(content)
        order = sorted(range(len(entries)), key=lambda i: (entries[i][0], entries[i][2] or entries[i][1]))
        content += struct.pack('<' + 'I' * len(entries), *order)
    clusters = len(content)
    content += struct.pack('<Q', cluster)
    struct.pack_into('<IHH16sIIQQQQIIQ', content, 0, 0x044d495a, 6 if modern else 5, 3 if modern else 0,
                     bytes(range(16)), len(entries), 1, paths, titles, clusters, 80,
                     6 if modern else 1, 0xffffffff, len(content))
    return content + hashlib.md5(content, usedforsecurity=False).digest()


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def provenance(directory, upstream):
    manifest = json.loads((directory / 'upstream-manifest.json').read_text())
    if upstream:
        for name, expected in manifest['files'].items():
            if digest(upstream / name) != expected:
                raise ValueError('ZIM reference file differs: ' + name)
    license_file = directory / 'LICENSE'
    original = 'LICENSE-APACHE' if directory == PORT else license_file.name
    if digest(license_file) != manifest['files'][original]:
        raise ValueError('License differs from the pinned text for ' + directory.name)
    if manifest['commit'] not in NOTICE.read_text() or manifest['commit'] not in (PORT / 'UPSTREAM.txt').read_text():
        raise ValueError('Missing source attribution for ' + directory.name)
    if not NOTICE.read_bytes().endswith((PORT / 'LICENSE').read_bytes()):
        raise ValueError('ZIM notice does not match the pinned source and license')
    return manifest['commit']


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output-dir', type=Path, default=ROOT / 'local/validation/zim-java/kernel')
    parser.add_argument('--upstream-dir', type=Path, help='Also verify a local reference snapshot')
    args = parser.parse_args()
    if not os.environ.get('JAVA_HOME'):
        parser.error('Select the installed JDK with . tools/env.sh')
    jdk = Path(os.environ['JAVA_HOME']) / 'bin'
    output = args.output_dir.resolve()
    output.mkdir(parents=True, exist_ok=True)
    (output / 'result.json').unlink(missing_ok=True)
    commit = provenance(PORT, args.upstream_dir)
    sources = sorted((PORT / 'src').rglob('*.java')) + sorted((PORT / 'test').rglob('*.java'))
    inputs = sources + [Path(__file__).resolve(), NOTICE, PORT / 'LICENSE', PORT / 'UPSTREAM.txt',
                        PORT / 'upstream-manifest.json']
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        fixtures = {'v5.zim': fixture(False), 'v6.zim': fixture(True)}
        for name, data in fixtures.items():
            (work / name).write_bytes(data)
        subprocess.run([jdk / 'javac', '--release', '17', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                        '-classpath', work, '-d', work, *sources], check=True, timeout=90)
        run = subprocess.run([jdk / 'java', f'-Xmx{HEAP_MIB}m', '-ea', '-cp', work,
                              'app.reader404.formats.zim.ZimKernelTest', work],
                             capture_output=True, timeout=90)
    (output / 'stdout.txt').write_bytes(run.stdout)
    (output / 'stderr.txt').write_bytes(run.stderr)
    print(run.stdout.decode('utf-8'), end='')
    if run.returncode:
        raise SystemExit(run.stderr.decode('utf-8', errors='replace') or 'ZIM tests failed')
    passed = sum(line.startswith(b'PASS ') for line in run.stdout.splitlines())
    if not passed:
        raise SystemExit('No ZIM checks ran')
    report = {
        'upstreamCommit': commit, 'upstreamFilesVerified': bool(args.upstream_dir),
        'passed': passed, 'jvmHeapMiB': HEAP_MIB,
        'java': subprocess.check_output([jdk / 'javac', '-version'], text=True).strip(),
        'sourceSha256': {str(p.relative_to(ROOT)): digest(p) for p in inputs},
        'fixtureSha256': {name: hashlib.sha256(data).hexdigest() for name, data in fixtures.items()},
    }
    (output / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
    print('Report:', output / 'result.json')


if __name__ == '__main__':
    main()
