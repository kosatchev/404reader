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
UNZSTD = PORT / 'unzstd'
XZ = PORT / 'xz-java'
NOTICE = ROOT / 'app/src/main/assets/NOTICE_ZIM.txt'
HEAP_MIB = 64

# Independent frames from zstd 1.5.5 -3 --check on the original blob table
# and payloads below. The first uses stdin, the second --stream-size=131160
# and the article in ZimZstdTest instead of the repeated x bytes.
ZSTD_32 = bytes.fromhex(
    '28b52ffd04589401007402180000002b0000002c000230000200340002003c703ed09fd180d0b8d0b2d0b5'
    'd1823c2f703e78020044ffe3b25b705e7d000048786c617374546573740100984008f3e4cc12')
ZSTD_64 = bytes.fromhex(
    '28b52ffda4580002009c0400e2871d2390ab0dba93e5c566bc98352cb72591596c2424428cc2d560f1298a'
    '430214c478a4e91d015e83e8aea546536b94a617551019ef3dca64732804367c9ad3d642a3d0e5373bf02f'
    '376cad4bfdea1a7a0e376c9971f78d7e3863889aba839a84bdfc6b2597caa44ccb8c5c26937f178a840228'
    '472114210a0046ff6f642cc331980c224066200bc8b742010402061e00169d000068746c61737454657374'
    '010000000100880221365d2a07')


# Original clusters compressed by XZ Utils 5.4.5. The CRC32 stream declares
# a 64 MiB dictionary. The SHA-256 stream has two blocks and a Delta filter.
XZ_32 = bytes.fromhex(
    'fd377a585a0000016922de36020021011c00000010cf58cce2003300855d000c00334415e2d1655c3eadcfc508'
    'b17fb96deecd247fcf183a38924e51e7d5709bb657353a4a476e3bd828e1208d0f9f034929b82c39881d8bcfca'
    '0019fa3767be333a11c406598031761aa099fc0c0cbd63f6eae2defc969db911aeff14db3b6d1054ac04e09747'
    '04d148cd38cff98e3a0600c8ead39f7123494f868c21aec60705b8000000000000682bc08d00019d01b4800800'
    'b5b031e43e300d8b020000000001595a')
XZ_64 = bytes.fromhex(
    'fd377a585a00000ae1fb0ca102010301002101002895101ae13fff007f5d001c31fc1a64b5a80342ad430d9323'
    '4ffe5a4259fd1bc976993b49122e9900dfd96769e09a0ce2a7818954a2cd7d24d5b4a16e5d33d3440734e2d176'
    'a28708c2eba226e828e21c0b770ce02b8051c947fcbd8e19a93ac948282207aa9c119efa9089cbf7be19471d4c'
    '82adde84a0356a3abbc408c7138f1cb053ab7c5f7500000000196c4c85b0c6ed31fa825d74d70612d38db74979'
    '9e0495d9ce37a2ba82b80c1202010301002101002895101ae0c05700575d003c0033ffdfff51d6af901c1b4caa'
    '3d7b28e47a74bce5a84a630953df64df76854221b77fc994b640d1059fd7dee3b87a1e5e245afe8c7818d5bb29'
    'b9d69ff685de4e22380994bea50d7195b46cb07f3534cbb40000000000007cc48b36d0ec0a816c830ad42d02aa'
    '2942523a2dced6bc907e38b37df3ce5bb50002b3018080058b01d88003d3ee7985133a83d703000000000a595a')


def fixture(modern, frame=None, codec=5, listing=1, fulltext=None, ranked=False):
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
        entries.extend([('W', 'mainPage', '', None, 0), ('X', f'listing/titleOrdered/v{listing}', '', 2, 5)])
        if listing == 1:
            blobs.append(struct.pack('<I', 1))
        else:
            entries.extend([('X', 'listing/titleOrdered/v1', '', 2, 6)])
            order = sorted(range(len(entries)), key=lambda i: (entries[i][0], entries[i][2] or entries[i][1]))
            blobs.extend([struct.pack('<' + 'I' * len(entries), *order), b''])

    if fulltext is not None:
        entries.append(('X', 'fulltext/xapian', '', 2, len(blobs)))
        if ranked:
            for i in range(80):
                title = {20: 'Star map', 30: 'sie', 31: 'Sie', 79: 'Orbit'}.get(i, f'Item {i}')
                entries.append(('C', f'sample{i}', title, 0, 0))
        entries.sort(key=lambda e: e[:2])
        if ranked:
            order = sorted((i for i, e in enumerate(entries) if e[1].startswith('sample')),
                           key=lambda i: entries[i][2])
            blobs[5] = struct.pack('<' + 'I' * len(order), *order)
        blobs.append(fulltext)

    content = bytearray(80)
    content += b'text/html\0text/plain\0application/octet-stream+zimlisting\0\0'
    cluster = len(content)
    if frame is not None:
        content.append(codec | (0x10 if modern else 0))
        content += frame
    else:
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
    license_file = directory / ('COPYING' if directory == XZ else 'LICENSE')
    original = 'LICENSE-APACHE' if directory == PORT else license_file.name
    if digest(license_file) != manifest['files'][original]:
        raise ValueError('License differs from the pinned text for ' + directory.name)
    if manifest['commit'] not in NOTICE.read_text() or manifest['commit'] not in (PORT / 'UPSTREAM.txt').read_text():
        raise ValueError('Missing source attribution for ' + directory.name)
    if not NOTICE.read_bytes().endswith((PORT / 'LICENSE').read_bytes()):
        raise ValueError('ZIM notice does not match the pinned source and license')
    if directory == XZ:
        if digest(XZ / '0BSD.txt') != manifest['files']['LICENSES/0BSD.txt'] or license_file.read_bytes() not in NOTICE.read_bytes():
            raise ValueError('Missing XZ for Java license or attribution')
    if directory == UNZSTD:
        notice = directory / 'NOTICE'
        if digest(notice) != manifest['files']['NOTICE'] or notice.read_bytes() not in NOTICE.read_bytes():
            raise ValueError('Missing unzstd and Aircompressor notice')
    if directory in (XZ, UNZSTD):
        package = 'org/tukaani/xz' if directory == XZ else 'com/qyntrax/unzstd'
        expected_sources = {PORT / name.replace('src/main/java/', 'src/'): sha
                            for name, sha in manifest['files'].items() if name.endswith('.java')}
        if set((PORT / 'src' / package).rglob('*.java')) != set(expected_sources):
            raise ValueError(directory.name + ' source inventory differs from manifest')
        for path, expected in expected_sources.items():
            if digest(path) != expected and 'Modified by 404reader' not in path.read_text():
                raise ValueError('Unmarked port change in ' + str(path.relative_to(PORT)))
    return manifest['commit']


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output-dir', type=Path, default=ROOT / 'local/validation/zim-java/kernel')
    parser.add_argument('--upstream-dir', type=Path, help='Also verify a local reference snapshot')
    parser.add_argument('--unzstd-dir', type=Path, help='Also verify the original unzstd files')
    parser.add_argument('--xz-dir', type=Path, help='Also verify the original XZ for Java files')
    args = parser.parse_args()
    if not os.environ.get('JAVA_HOME'):
        parser.error('Select the installed JDK with . tools/env.sh')
    jdk = Path(os.environ['JAVA_HOME']) / 'bin'
    output = args.output_dir.resolve()
    output.mkdir(parents=True, exist_ok=True)
    (output / 'result.json').unlink(missing_ok=True)
    commit = provenance(PORT, args.upstream_dir)
    decoder = provenance(UNZSTD, args.unzstd_dir)
    xz = provenance(XZ, args.xz_dir)
    sources = sorted((PORT / 'src').rglob('*.java')) + sorted((PORT / 'test').rglob('*.java'))
    sources.append(ROOT / 'app/src/sharedTest/java/app/reader404/fixtures/GlassFixture.java')
    inputs = sources + [Path(__file__).resolve(), NOTICE, PORT / 'LICENSE', PORT / 'UPSTREAM.txt',
                        PORT / 'upstream-manifest.json', UNZSTD / 'upstream-manifest.json',
                        UNZSTD / 'LICENSE', UNZSTD / 'NOTICE', XZ / 'upstream-manifest.json',
                        XZ / 'COPYING', XZ / '0BSD.txt']
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        subprocess.run([jdk / 'javac', '--release', '17', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                        '-classpath', work, '-d', work, *sources], check=True, timeout=90)
        generator = [jdk / 'java', '-cp', work, 'app.reader404.formats.zim.ZimFullTextTest']
        index = subprocess.check_output(generator, timeout=10)
        ranking = subprocess.check_output([*generator, 'ranking'], timeout=10)
        fixtures = {'search.zim': fixture(True, fulltext=index),
                    'ranking.zim': fixture(True, fulltext=ranking, ranked=True),
                    'v5.zim': fixture(False), 'v6.zim': fixture(True),
                    'titles-v0.zim': fixture(True, listing=0),
                    'zstd32.zim': fixture(False, ZSTD_32), 'zstd64.zim': fixture(True, ZSTD_64),
                    'xz32.zim': fixture(False, XZ_32, 4), 'xz64.zim': fixture(True, XZ_64, 4)}
        for name, data in fixtures.items():
            (work / name).write_bytes(data)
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
        'unzstdCommit': decoder, 'unzstdFilesVerified': bool(args.unzstd_dir),
        'xzCommit': xz, 'xzFilesVerified': bool(args.xz_dir),
        'passed': passed, 'jvmHeapMiB': HEAP_MIB,
        'java': subprocess.check_output([jdk / 'javac', '-version'], text=True).strip(),
        'sourceSha256': {str(p.relative_to(ROOT)): digest(p) for p in inputs},
        'fixtureSha256': {name: hashlib.sha256(data).hexdigest() for name, data in fixtures.items()},
    }
    (output / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
    print('Report:', output / 'result.json')


if __name__ == '__main__':
    main()
