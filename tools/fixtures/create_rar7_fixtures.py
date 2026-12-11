#!/usr/bin/env python3
"""Original bounded RAR7 fixtures, verified with an explicitly supplied existing UNRAR."""
from pathlib import Path
import argparse
import hashlib
import json
import struct
import subprocess
import zlib

ROOT = Path(__file__).resolve().parents[2]


def vint(value):
    result = bytearray()
    while value >= 128:
        result.append((value & 127) | 128)
        value >>= 7
    result.append(value)
    return bytes(result)


def block(kind, body, data=b'', extra=b''):
    flags = (1 if extra else 0) | (2 if data else 0)
    fields = vint(kind) + vint(flags)
    if extra:
        fields += vint(len(extra))
    if data:
        fields += vint(len(data))
    fields += body + extra
    header = vint(len(fields)) + fields
    return struct.pack('<I', zlib.crc32(header)) + header + data


class Bits:
    def __init__(self):
        self.data = bytearray()
        self.pending = self.count = self.total = 0

    def put(self, value, count):
        assert count >= 0 and 0 <= value < (1 << count)
        for bit in range(count - 1, -1, -1):
            self.pending = (self.pending << 1) | ((value >> bit) & 1)
            self.count += 1
            self.total += 1
            if self.count == 8:
                self.data.append(self.pending)
                self.pending = self.count = 0

    def finish(self):
        return bytes(self.data) + (bytes([self.pending << (8 - self.count)]) if self.count else b'')


def codes(lengths):
    result = {}
    value = previous = 0
    for width, symbol in sorted((n, i) for i, n in enumerate(lengths) if n):
        value <<= width - previous
        result[symbol] = (value, width)
        value += 1
        previous = width
    return result


def symbol(bits, alphabet, value):
    bits.put(*alphabet[value])


def tables(version, aligned=False):
    main = [8] * 206 + [9] * 100
    distance = [6] * (64 if version == 0 else 48) + ([7] * 32 if version else [])
    align = [1, 4] + [5] * 14 if aligned else [4] * 16
    length = [5] * 20 + [6] * 24
    return [main, distance, align, length]


def table_bits(shape):
    writer = Bits()
    levels = [4] * 6 + [5] * 4 + [4] * 6 + [5] * 4
    for width in levels:
        writer.put(width, 4)
    alphabet = codes(levels)
    for group in shape:
        for width in group:
            symbol(writer, alphabet, width)
    return writer


def packed_block(writer, has_tables, last):
    data = writer.finish()
    size = len(data)
    width = max(1, (size.bit_length() + 7) // 8)
    assert width <= 3 and writer.total > 0
    flags = ((writer.total - 1) & 7) | ((width - 1) << 3) | (128 if has_tables else 0) | (64 if last else 0)
    encoded_size = size.to_bytes(width, 'little')
    checksum = 0x5a ^ flags
    for value in encoded_size:
        checksum ^= value
    return bytes([flags, checksum]) + encoded_size + data


def length_slot(length):
    for slot in range(44):
        width = 0 if slot < 8 else (slot >> 2) - 1
        base = slot + 2 if slot < 8 else ((4 | (slot & 3)) << width) + 2
        if base <= length < base + (1 << width):
            return slot, length - base, width
    raise ValueError('Match length outside fixture range')


def distance_slot(distance):
    if distance <= 4:
        return distance - 1, 0, 0
    for slot in range(4, 80):
        width = (slot - 2) >> 1
        base = ((2 | (slot & 1)) << width) + 1
        if base <= distance < base + (1 << width):
            return slot, distance - base, width
    raise ValueError('Match distance outside RAR7 alphabet')


class Encoder:
    def __init__(self, shape):
        self.shape = shape
        self.alphabets = [codes(n) for n in shape]
        self.distances = [0] * 4
        self.last_length = 0

    def match(self, writer, distance, length):
        main, offsets, align, lengths = self.alphabets
        if distance == self.distances[0] and length == self.last_length:
            symbol(writer, main, 257)
            return
        if distance in self.distances:
            index = self.distances.index(distance)
            slot, extra, width = length_slot(length)
            symbol(writer, main, 258 + index)
            symbol(writer, lengths, slot)
            writer.put(extra, width)
            self.distances[1:index + 1] = self.distances[:index]
            self.distances[0] = distance
        else:
            bonus = sum(distance > n for n in (256, 8192, 262144))
            slot, extra, width = length_slot(length - bonus)
            symbol(writer, main, 262 + slot)
            writer.put(extra, width)
            slot, extra, width = distance_slot(distance)
            symbol(writer, offsets, slot)
            aligned = any(n not in (0, 4) for n in self.shape[2])
            if width >= 4 and aligned:
                writer.put(extra >> 4, width - 4)
                symbol(writer, align, extra & 15)
            else:
                writer.put(extra, width)
            self.distances = [distance] + self.distances[:3]
        self.last_length = length

    def data(self, writer, data, history):
        joined = history + data
        at = len(history)
        found = {joined[i:i + 4]: i for i in range(max(0, at - 135168), max(0, at - 3))}
        while at < len(joined):
            key = joined[at:at + 4]
            previous = found.get(key) if len(key) == 4 else None
            count = 0
            if previous is not None and 0 < at - previous <= 135168:
                while count < min(4096, len(joined) - at) and joined[previous + count] == joined[at + count]:
                    count += 1
            if count >= 4 and count - sum(at - previous > n for n in (256, 8192, 262144)) >= 2:
                self.match(writer, at - previous, count)
            else:
                symbol(writer, self.alphabets[0], joined[at])
                count = 1
            for index in range(at, at + count):
                if index + 4 <= len(joined):
                    found[joined[index:index + 4]] = index
            at += count


def number(writer, value):
    count = max(1, (value.bit_length() + 7) // 8)
    writer.put(count - 1, 2)
    for index in range(count):
        writer.put((value >> (index * 8)) & 255, 8)


def member(name, raw, packed, version, solid, fraction=0, compat=False, expected=None):
    name = name.encode('utf-8')
    compression = version | (64 if solid else 0) | (3 << 7) | (fraction << 15) | (0x100000 if compat else 0)
    body = vint(4 if expected is not None else 0) + vint(len(raw)) + vint(0)
    if expected is not None:
        body += struct.pack('<I', zlib.crc32(expected))
    body += vint(compression) + vint(1) + vint(len(name)) + name
    return block(2, body, packed)


def archive(members, solid=False):
    return b'Rar!\x1a\x07\x01\0' + block(1, vint(4 if solid else 0)) + b''.join(members) + block(5, vint(0))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--unrar', type=Path, required=True, help='Existing reference binary; never installed or redistributed.')
    parser.add_argument('--output-dir', type=Path, required=True, help='New output directory.')
    args = parser.parse_args()
    reference = args.unrar.resolve(strict=True)
    out = args.output_dir.resolve()
    out.mkdir(parents=True, exist_ok=False)
    pages = [('pages/' + n + '.png', (ROOT / 'testdata/comics/pages' / (n + '.png')).read_bytes()) for n in ('1', '2', '11')]
    manifest = {'license': 'Apache-2.0', 'generator': str(Path(__file__).relative_to(ROOT)),
                'generatorSha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                'referenceSha256': hashlib.sha256(reference.read_bytes()).hexdigest(),
                'referenceVersion': next(n.strip() for n in subprocess.run([str(reference)], capture_output=True, text=True).stdout.splitlines() if n.strip()),
                'archives': []}

    def verify(file, expected, origins=None):
        rows = []
        for name, payload in expected:
            result = subprocess.run([str(reference), 'p', '-inul', '-p-', str(file), name], capture_output=True, timeout=30)
            assert result.returncode == 0, (file.name, name, result.returncode, result.stderr)
            if payload is not None:
                assert result.stdout == payload, (file.name, name, 'independent output differs')
            expected_path = 'testdata/comics/' + name if file.suffix == '.cbr' else 'third_party/rars-java/testdata/' + file.with_suffix('.bin').name
            if origins is not None:
                expected_path = origins[name]
            rows.append({'name': name, 'bytes': len(result.stdout), 'sha256': hashlib.sha256(result.stdout).hexdigest(), 'expectedPath': expected_path})
        archive_path = ('testdata/comics/' if file.suffix == '.cbr' else 'third_party/rars-java/testdata/') + file.name
        manifest['archives'].append({'archive': file.name, 'path': archive_path, 'sha256': hashlib.sha256(file.read_bytes()).hexdigest(), 'members': rows})

    for title in ('reader7', 'solid7', 'mixed57', 'compat7', 'fractional7'):
        result, history, encoder = [], b'', None
        for index, (name, data) in enumerate(pages):
            solid = title != 'reader7' and index != 0
            version = (0 if index != 1 else 1) if title == 'mixed57' else 1
            compat = title == 'compat7'
            coding = 0 if compat else version
            has_tables = not (title == 'mixed57' and index == 2)
            if not solid:
                history = b''
                encoder = None
            if encoder is None:
                encoder = Encoder(tables(coding))
            elif has_tables:
                encoder.shape = tables(coding)
                encoder.alphabets = [codes(n) for n in encoder.shape]
            writer = table_bits(encoder.shape) if has_tables else Bits()
            encoder.data(writer, data, history)
            packed = packed_block(writer, has_tables, True)
            fraction = 1 if compat or title == 'fractional7' and index != 1 else 0
            result.append(member(name, data, packed, version, solid, fraction, compat, data))
            history = (history + data)[-135168:]
        file = out / (title + '.cbr')
        file.write_bytes(archive(result, title != 'reader7'))
        verify(file, pages)

    names = ('1.png', '2.jpg', '11.bmp', '12.webp', '14-rotated.jpg', '15.gif',
             '16-animated.webp', '17.apng', '20-deflate.tiff', '30.svg', '31.svgz')
    originals = [('images/' + name, (ROOT / 'testdata/images' / name).read_bytes()) for name in names]
    members, history = [], b''
    encoder = Encoder(tables(1))
    for index, (name, data) in enumerate(originals):
        has_tables = index == 0
        writer = table_bits(encoder.shape) if has_tables else Bits()
        encoder.data(writer, data, history)
        members.append(member(name, data, packed_block(writer, has_tables, True), 1,
                              index != 0, fraction=1, expected=data))
        history = (history + data)[-135168:]
    file = out / 'mixed-images7.cbr'
    file.write_bytes(archive(members, True))
    verify(file, originals, {name: 'testdata/' + name for name, _ in originals})

    for kind, title in enumerate(('delta', 'e8', 'e8e9', 'arm')):
        if kind == 0:
            target = bytes((i * 7 + i // 17) & 255 for i in range(4096))
            encoded = bytearray()
            for channel in range(3):
                previous = 0
                for value in target[channel::3]:
                    encoded.append((previous - value) & 255)
                    previous = value
            raw = bytes(encoded)
        elif kind in (1, 2):
            raw = (b'\xe8\x10\0\0\0\xe9\x20\0\0\0RAR7 branches\0' * 100)
        else:
            raw = b''.join(struct.pack('<I', 0xeb000020 + i) for i in range(100))
        shape = tables(1, aligned=True)
        encoder = Encoder(shape)
        writer = table_bits(shape)
        symbol(writer, encoder.alphabets[0], 256)
        number(writer, 0)
        number(writer, len(raw))
        writer.put(kind, 3)
        if kind == 0:
            writer.put(2, 5)
        encoder.data(writer, raw, b'')
        packed = packed_block(writer, True, True)
        file = out / ('filter7-' + title + '.rar')
        file.write_bytes(archive([member('payload.bin', raw, packed, 1, False)]))
        probe = subprocess.run([str(reference), 'p', '-inul', '-p-', str(file), 'payload.bin'], capture_output=True, timeout=30)
        assert probe.returncode == 0, (title, probe.returncode)
        expected = probe.stdout
        if kind == 0:
            assert expected == target
        file.write_bytes(archive([member('payload.bin', raw, packed, 1, False, expected=expected)]))
        file.with_suffix('.bin').write_bytes(expected)
        verify(file, [('payload.bin', expected)])

    # Three nonempty blocks: new tables, inherited tables, then changed alignment codes.
    first = bytes(((i * 73 + i // 9) ^ (i // 7)) & 255 for i in range(1024))
    shape = tables(1)
    encoder = Encoder(shape)
    writer = table_bits(shape)
    encoder.data(writer, first, b'')
    packed = packed_block(writer, True, False)
    writer = Bits()
    encoder.data(writer, first * 2, first)
    packed += packed_block(writer, False, False)
    encoder.shape = tables(1, aligned=True)
    encoder.alphabets = [codes(n) for n in encoder.shape]
    writer = table_bits(encoder.shape)
    encoder.match(writer, 3072, 512)
    packed += packed_block(writer, True, True)
    expected = first * 3 + first[:512]
    file = out / 'blocks7.rar'
    file.write_bytes(archive([member('payload.bin', expected, packed, 1, False, expected=expected)]))
    file.with_suffix('.bin').write_bytes(expected)
    verify(file, [('payload.bin', expected)])

    (out / 'provenance.json').write_text(json.dumps(manifest, indent=2) + '\n')
    print('Verified original RAR7 fixtures:', len(manifest['archives']))


if __name__ == '__main__':
    main()
