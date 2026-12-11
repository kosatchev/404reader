#!/usr/bin/env python3
"""Original large synthetic CBR inputs; requires an explicitly provided existing RAR encoder."""
import argparse
import hashlib
import json
from pathlib import Path
import random
import subprocess

from PIL import Image


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rar', type=Path, required=True, help='Existing external encoder; never downloaded or distributed.')
    parser.add_argument('--output-dir', type=Path, required=True, help='New local directory, outside runtime/source fixtures.')
    args = parser.parse_args()
    encoder = args.rar.resolve(strict=True)
    output = args.output_dir.resolve()
    output.mkdir(parents=True, exist_ok=False)
    randomizer = random.Random(404)
    members = {}
    for index in (1, 2, 3):
        file = output / f'{index}.png'
        # Six-bit noise in uncompressed PNG scanlines keeps files large while
        # making RAR use its Huffman/LZ method instead of automatically storing them.
        pixels = bytes(value & 63 for value in randomizer.randbytes(640 * 800 * 3))
        Image.frombytes('RGB', (640, 800), pixels).save(file, compress_level=0)
        members[file.name] = hashlib.sha256(file.read_bytes()).hexdigest()
    archives = {}
    for family in (4, 5):
        for solid in (False, True):
            file = output / f'large{family}{"solid" if solid else ""}.cbr'
            subprocess.run([str(encoder), 'a', '-idq', f'-ma{family}', '-m3', '-s' if solid else '-s-',
                file.name, '1.png', '2.png', '3.png'], cwd=output, check=True)
            archives[file.name] = hashlib.sha256(file.read_bytes()).hexdigest()
    manifest = {'license': 'Apache-2.0', 'purpose': 'Original seeded six-bit RGB noise in uncompressed PNGs; large compressed CBR stress benchmark only.',
        'encoderSha256': hashlib.sha256(encoder.read_bytes()).hexdigest(), 'members': members, 'archives': archives}
    (output / 'provenance.json').write_text(json.dumps(manifest, indent=2) + '\n')
    print(output)


if __name__ == '__main__':
    main()
