#!/usr/bin/env python3
"""Check ZIM contents of a signed or unsigned app APK without authenticating it."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/lib'))
from android_environment import sdk_home
from dex_info import dex_types
from zim_package import verify_zim_package


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk', type=Path, required=True)
    parser.add_argument('--sdk', type=Path, help='Override the SDK path from local.properties')
    args = parser.parse_args()
    apk = args.apk
    aapt = sdk_home(ROOT, explicit=args.sdk) / 'build-tools/36.0.0/aapt2'
    manifest = subprocess.check_output(
        [aapt, 'dump', 'xmltree', apk, '--file', 'AndroidManifest.xml'], text=True)
    with zipfile.ZipFile(apk) as archive:
        defined, referenced = dex_types(archive)
        libraries = verify_zim_package(ROOT, archive, manifest, defined, referenced)
    with apk.open('rb') as stream:
        digest = hashlib.file_digest(stream, 'sha256').hexdigest()
    print(json.dumps({'apk': apk.name, 'sha256': digest, 'classes': len(defined),
                      'nativeLibraries': libraries, 'signatureChecked': False}, indent=2))


if __name__ == '__main__':
    main()
