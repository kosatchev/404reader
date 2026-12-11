#!/usr/bin/env python3
"""Compile and exercise the isolated Java RAR prototype with the installed JDK only."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import struct
import subprocess
import time
import zlib

ROOT = Path(__file__).resolve().parents[2]
PORT = ROOT / 'third_party/rars-java'


def vint(value):
    result = bytearray()
    while value >= 128:
        result.append((value & 127) | 128)
        value >>= 7
    result.append(value)
    return bytes(result)


def crc(data):
    return struct.pack('<I', zlib.crc32(data))


def block4(kind, flags, body=b''):
    header = struct.pack('<BHH', kind, flags, 7 + len(body)) + body
    return struct.pack('<H', zlib.crc32(header) & 65535) + header


def rar4(payload, name=b'payload.bin', unicode=False, volume=False):
    main = block4(0x73, int(volume), bytes(6))
    flags = 0x8000 | (0x200 if unicode else 0)
    body = struct.pack('<IIBIIBBHI', len(payload), len(payload), 3,
        zlib.crc32(payload), 0, 29, 0x30, len(name), 0o100644) + name
    return b'Rar!\x1a\x07\0' + main + block4(0x74, flags, body) + payload + block4(0x7b, 0)


def block5(kind, flags, body=b'', data_size=None):
    header = vint(kind) + vint(flags)
    if data_size is not None:
        header += vint(data_size)
    header += body
    header = vint(len(header)) + header
    return crc(header) + header


def rar5(payload, name=b'payload.bin', volume=False):
    main = block5(1, 0, vint(int(volume)))
    body = vint(4) + vint(len(payload)) + vint(0) + crc(payload) + vint(0) + vint(1) + vint(len(name)) + name
    return b'Rar!\x1a\x07\x01\0' + main + block5(2, 2, body, len(payload)) + payload + block5(5, 0, vint(0))


def fixtures(directory):
    # Header-only writers are test fixture builders, not part of the decoder API.
    payload = bytes(range(256)) * 1024
    (directory / 'payload.bin').write_bytes(payload)
    for family, writer in [(4, rar4), (5, rar5)]:
        original = writer(payload)
        (directory / f'stored{family}.rar').write_bytes(original)
        damaged = bytearray(original)
        damaged[10 if family == 4 else 14] ^= 1
        (directory / f'header-crc{family}.rar').write_bytes(damaged)
        damaged = bytearray(original)
        # A byte within the stored payload, away from all framing.
        damaged[len(original) - len(payload) // 2] ^= 1
        (directory / f'data-crc{family}.rar').write_bytes(damaged)
        (directory / f'volume{family}.rar').write_bytes(writer(payload, volume=True))
    name = 'страница.txt'
    units = name.encode('utf-16le')
    encoded = bytearray(b'u' * (len(units) // 2) + b'\0\0')
    for offset in range(0, len(units), 8):
        encoded.append(0xaa)
        encoded.extend(units[offset:offset + 8])
    (directory / 'unicode4.rar').write_bytes(rar4(payload, bytes(encoded), unicode=True))
    (directory / 'unicode5.rar').write_bytes(rar5(payload, name.encode()))
    (directory / 'path5.rar').write_bytes(rar5(payload, b'../outside.txt'))
    (directory / 'header-limit5.rar').write_bytes(b'Rar!\x1a\x07\x01\0' + bytes(4) + vint(1 << 30))
    damaged = bytearray((PORT / 'testdata/filter_delta.rar').read_bytes())
    offset = 8
    while offset < len(damaged):
        pos = offset + 4
        value = shift = 0
        while True:
            part = damaged[pos]
            pos += 1
            value |= (part & 127) << shift
            if part < 128:
                break
            shift += 7
        end = pos + value
        if damaged[pos] == 2:
            expected = bytes.fromhex('86e1bcb46b3c36d9f301571d02c4a90f81f2c3ebc5b407ec8966b74a7e5c0c57')
            at = damaged.find(expected, pos, end)
            assert at >= 0
            damaged[at] ^= 1
            damaged[offset:offset + 4] = crc(damaged[offset + 4:end])
            break
        offset = end
    else:
        raise AssertionError('Filter fixture hash record was not found')
    (directory / 'bad-hash5.rar').write_bytes(damaged)
    comment_payload = b'synthetic comment'
    comment = bytearray(block4(0x75, 0, struct.pack('<HBBH', len(comment_payload), 20, 0x30,
        zlib.crc32(comment_payload) & 65535) + comment_payload))
    comment[:2] = struct.pack('<H', zlib.crc32(comment[2:13]) & 65535)
    original = rar4(payload)
    main = bytearray(block4(0x73, 2, bytes(6) + comment))
    main[:2] = struct.pack('<H', zlib.crc32(main[2:13]) & 65535)
    commented = original[:7] + main + original[20:]
    (directory / 'nested-comment4.rar').write_bytes(commented)
    broken = bytearray(commented)
    broken[7 + 13 + 10] ^= 1
    (directory / 'nested-comment-crc4.rar').write_bytes(broken)
    # Both header-size and main flags use legal padded ten-byte vints.
    body = vint(1) + vint(0) + b'\x80' * 9 + b'\0'
    padded_size = bytes([len(body) | 128]) + b'\x80' * 8 + b'\0'
    padded_main = crc(padded_size + body) + padded_size + body
    original = rar5(payload)
    main_end = 8 + len(block5(1, 0, vint(0)))
    (directory / 'padded-vint5.rar').write_bytes(original[:8] + padded_main + original[main_end:])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output-dir', type=Path, default=ROOT / 'local/validation/rars-java/prototype')
    args = parser.parse_args()
    java_home = os.environ.get('JAVA_HOME')
    if not java_home:
        parser.error('Source tools/env.sh to select the installed JDK. No tool is downloaded.')
    java = Path(java_home) / 'bin/java'
    javac = Path(java_home) / 'bin/javac'
    if not java.is_file() or not javac.is_file():
        parser.error('The selected JDK is incomplete. No tool is installed automatically.')
    output = args.output_dir.resolve()
    output.mkdir(parents=True, exist_ok=False)
    classes = output / 'classes'
    classes.mkdir()
    data = output / 'fixtures'
    data.mkdir()
    fixtures(data)
    sources = sorted((PORT / 'src').rglob('*.java')) + sorted((PORT / 'test').rglob('*.java'))
    started = time.monotonic()
    compile_command = [str(javac), '--release', '17', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
        '-classpath', str(classes), '-d', str(classes), *map(str, sources)]
    subprocess.run(compile_command, check=True)
    run = subprocess.run([str(java), '-Xmx128m', '-ea', '-cp', str(classes),
        'app.reader404.formats.rar.RarKernelTest', str(ROOT), str(data)], text=True, capture_output=True, timeout=120)
    (output / 'stdout.txt').write_text(run.stdout)
    (output / 'stderr.txt').write_text(run.stderr)
    print(run.stdout, end='')
    if run.returncode:
        print(run.stderr, end='')
        raise SystemExit(run.returncode)
    inputs = {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest() for path in sources}
    for path in sorted((PORT / 'testdata').iterdir()):
        if path.is_file():
            inputs[str(path.relative_to(ROOT))] = hashlib.sha256(path.read_bytes()).hexdigest()
    for path in sorted((ROOT / 'testdata/comics').rglob('*')):
        if path.is_file():
            inputs[str(path.relative_to(ROOT))] = hashlib.sha256(path.read_bytes()).hexdigest()
    provenance = json.loads((PORT / 'testdata/rar7-provenance.json').read_text())
    for archive in provenance['archives']:
        for member in archive['members']:
            path = ROOT / member['expectedPath']
            inputs[str(path.relative_to(ROOT))] = hashlib.sha256(path.read_bytes()).hexdigest()
    inputs[str(Path(__file__).resolve().relative_to(ROOT))] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    project_base = None
    try:
        top = subprocess.check_output(['git', 'rev-parse', '--show-toplevel'], cwd=ROOT,
            stderr=subprocess.DEVNULL, text=True).strip()
        if Path(top).resolve() == ROOT:
            project_base = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    except (OSError, subprocess.CalledProcessError):
        pass  # Source exports do not require Git; source and input hashes still bind the receipt.
    report = {'upstreamCommit': '65eb9496f3ec7100f259b6fab12253fe59efd89b',
        'projectBase': project_base,
        'passed': sum(line.startswith('PASS ') for line in run.stdout.splitlines()),
        'elapsedSeconds': round(time.monotonic() - started, 3), 'jvmHeapMiB': 128,
        'java': subprocess.check_output([str(javac), '-version'], text=True).strip(),
        'androidDependencies': False, 'rustDependencies': False, 'junrarDependencies': False,
        'sourceAndFixtureSha256': inputs}
    (output / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
    print('Report:', output / 'result.json')


if __name__ == '__main__':
    main()
