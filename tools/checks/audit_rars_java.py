#!/usr/bin/env python3
"""Bounded optional RAR corpus/oracle and deterministic mutation audit; installs nothing."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import random
import re
import resource
import shutil
import struct
import subprocess
import time
import zlib

ROOT = Path(__file__).resolve().parents[2]


def b64(value):
    return base64.b64encode(str(value).encode()).decode()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def bounds():
    resource.setrlimit(resource.RLIMIT_FSIZE, (16 << 20, 16 << 20))
    resource.setrlimit(resource.RLIMIT_AS, (512 << 20, 512 << 20))
    resource.setrlimit(resource.RLIMIT_CPU, (4, 4))


def oracle(path, output):
    listing = subprocess.run(['unrar', 'lt', '-p-', str(path)], capture_output=True, timeout=8)
    text = listing.stdout.decode('utf-8', errors='replace')
    if listing.returncode:
        return None, 'listing rejected: ' + str(listing.returncode)
    if not path.read_bytes().startswith((b'Rar!\x1a\x07\0', b'Rar!\x1a\x07\1\0')):
        return None, 'outside contract: SFX/old container'
    if 'volume' in text.split('Details:', 1)[-1].split('\n', 1)[0].lower():
        return None, 'outside contract: volumes'
    members = []
    for match in re.finditer(r'^\s*Name: ([^\r\n]+)\r?\n(.*?)(?=^\s*Name: |\Z)', text, re.M | re.S):
        name, info = match.groups()
        if not re.search(r'^\s*Type: File\s*$', info, re.M):
            continue
        size = re.search(r'^\s*Size: (\d+)', info, re.M)
        if not size:
            return None, 'unrecognized listing'
        size = int(size[1])
        if size > 4 << 20:
            return None, 'oracle resource bound: member >4 MiB'
        if re.search(r'RAR 5\.[1-9]|encrypted|split before|split after', info, re.I):
            return None, 'outside contract: version/encryption/volumes'
        if any(m[0] == name.replace('\\', '/') for m in members):
            return None, 'oracle ambiguity: duplicate names'
        with output.open('wb') as stream:
            result = subprocess.run(['unrar', 'p', '-inul', '-p-', '--', str(path), name],
                                    stdout=stream, stderr=subprocess.DEVNULL, timeout=8, preexec_fn=bounds)
        data = output.read_bytes()
        if result.returncode or len(data) != size:
            return None, 'oracle rejected member: ' + str(result.returncode)
        members.append((name.replace('\\', '/'), size, digest(data)))
    return members, None


def packed_ranges(data):
    """Locate payloads for body-only corruption that preserves the reference checksums."""
    result = []
    if data.startswith(b'Rar!\x1a\x07\0'):
        pos = 7
        while pos + 7 <= len(data):
            kind, flags, size = struct.unpack_from('<BHH', data, pos + 2)
            if size < 7 or pos + size > len(data):
                break
            packed = struct.unpack_from('<I', data, pos + 7)[0] if flags & 0x8000 else 0
            if kind == 0x74 and packed:
                result.append((pos + size, min(len(data), pos + size + packed)))
            pos += size + packed
    else:
        pos = 8
        def vint(at):
            value = shift = 0
            while at < len(data) and shift < 70:
                b = data[at]; at += 1; value |= (b & 127) << shift
                if b < 128:
                    return value, at
                shift += 7
            raise ValueError('vint')
        try:
            while pos + 5 <= len(data):
                size, at = vint(pos + 4); end = at + size
                kind, at = vint(at); flags, at = vint(at)
                if flags & 1:
                    _, at = vint(at)
                packed, at = vint(at) if flags & 2 else (0, at)
                if end > len(data) or end <= pos:
                    break
                if kind == 2 and packed:
                    result.append((end, min(len(data), end + packed)))
                pos = end + packed
        except (ValueError, IndexError):
            pass
    return [(a, b) for a, b in result if a < b]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--upstream-fixtures', required=True, type=Path)
    parser.add_argument('--classes', required=True, type=Path)
    parser.add_argument('--output-dir', required=True, type=Path)
    parser.add_argument('--mutations-per-seed', type=int, default=160)
    args = parser.parse_args()
    if not shutil.which('unrar'):
        parser.error('An existing unrar is required only as an independent test oracle.')
    java = Path(os.environ['JAVA_HOME']) / 'bin/java'
    out = args.output_dir.resolve(); out.mkdir(parents=True, exist_ok=False)
    corpus = []
    positive = []
    for path in sorted(args.upstream_fixtures.resolve().rglob('*.rar')):
        row = {'path': str(path.relative_to(args.upstream_fixtures.resolve())), 'sha256': digest(path.read_bytes())}
        try:
            members, reason = oracle(path, out / 'oracle.bin')
        except subprocess.TimeoutExpired:
            members, reason = None, 'oracle timeout'
        row.update(reason=reason, members=members); corpus.append(row)
        if members is not None:
            expected = ';'.join(f'{b64(name)},{size},{sha}' for name, size, sha in members)
            # Explicit existing scope: version-2 compression metadata (RAR7) is refused,
            # including stored members. Keep its refusal checked instead of hiding it.
            mode = 'E' if row['path'] == 'rar50/algorithm_version_2_stored.rar' else 'P'
            if mode == 'E':
                row['expectedRejection'] = 'UNSUPPORTED'
            positive.append(f'{mode}\t{row["path"]}\t{b64(path)}\t{expected}')
    (out / 'corpus.json').write_text(json.dumps(corpus, indent=2))
    (out / 'oracle.bin').unlink(missing_ok=True)
    mutations = out / 'mutations'; mutations.mkdir()
    randomizer = random.Random(4042026)
    seeds = sorted((ROOT / 'third_party/rars-java/testdata').glob('*.rar'))
    seed_expected = {}
    for line in (ROOT / 'third_party/rars-java/testdata/corpus.tsv').read_text().splitlines():
        archive, name, reference = line.split('\t')
        payload = (ROOT / 'third_party/rars-java/testdata' / reference).read_bytes()
        seed_expected.setdefault(archive, []).append(f'{name},{len(payload)},{digest(payload)}')
    rows = positive[:]
    hashes = {}
    for seed in seeds:
        original = seed.read_bytes(); ranges = packed_ranges(original)
        for i in range(args.mutations_per_seed):
            data = bytearray(original); mode = i % 4
            if mode == 0:
                data = data[:randomizer.randrange(len(data))]
            elif mode == 1 and ranges:
                a, b = randomizer.choice(ranges)
                data[randomizer.randrange(a, b)] ^= 1 << randomizer.randrange(8)
            elif mode == 2:
                for _ in range(1 + randomizer.randrange(4)):
                    data[randomizer.randrange(len(data))] ^= 1 << randomizer.randrange(8)
            else:
                # Change framing semantics and recompute its CRC, bypassing the CRC gate.
                if data.startswith(b'Rar!\x1a\x07\0') and len(data) >= 20:
                    end = 7 + struct.unpack_from('<H', data, 12)[0]
                    if 20 <= end <= len(data):
                        data[randomizer.randrange(9, end)] ^= 1 << randomizer.randrange(8)
                        struct.pack_into('<H', data, 7, zlib.crc32(data[9:end]) & 65535)
                elif len(data) > 15 and data[12] < 128:
                    end = 13 + data[12]
                    if 15 <= end <= len(data):
                        data[randomizer.randrange(13, end)] ^= 1 << randomizer.randrange(8)
                        struct.pack_into('<I', data, 8, zlib.crc32(data[12:end]))
            name = seed.stem + f'-{i:04d}'
            path = mutations / (name + '.rar'); path.write_bytes(data); hashes[name] = digest(data)
            expected = ';'.join(seed_expected.get(seed.name, [])) if mode == 1 else ''
            rows.append(f'M\t{name}\t{b64(path)}\t{expected}')
    (out / 'inputs.json').write_text(json.dumps({'seed': 4042026, 'sha256': hashes}, indent=2))
    totals = {'positiveArchives': len(positive), 'upstreamArchives': len(corpus), 'mutationCases': len(hashes),
              'ok': 0, 'rejected': 0, 'bugs': 0, 'timeouts': [], 'elapsedSeconds': 0}
    started = time.monotonic()
    for first in range(0, len(rows), 100):
        batch = out / f'batch-{first // 100:03d}.tsv'; batch.write_text('\n'.join(rows[first:first + 100]) + '\n')
        log = batch.with_suffix('.log')
        with log.open('w') as stream:
            try:
                subprocess.run([str(java), '-Xmx128m', '-ea', '-cp', str(args.classes.resolve()),
                                'app.reader404.formats.rar.RarAuditProbe', str(batch)],
                               stdout=stream, stderr=subprocess.STDOUT, timeout=60)
            except subprocess.TimeoutExpired:
                totals['timeouts'].append(str(batch.name))
        text = log.read_text()
        result = re.search(r'AUDIT_RESULT\t(\d+)\t(\d+)\t(\d+)', text)
        if result:
            for key, count in zip(('ok', 'rejected', 'bugs'), result.groups()):
                totals[key] += int(count)
        elif batch.name not in totals['timeouts']:
            totals['bugs'] += 1  # Worker VM failure; never count an uncompleted batch as passed.
        print(f'{batch.name}: {result.group(0) if result else "INCOMPLETE"}', flush=True)
    totals['elapsedSeconds'] = round(time.monotonic() - started, 3)
    (out / 'result.json').write_text(json.dumps(totals, indent=2))
    print(json.dumps(totals, indent=2))
    raise SystemExit(bool(totals['bugs'] or totals['timeouts']))


if __name__ == '__main__':
    main()
