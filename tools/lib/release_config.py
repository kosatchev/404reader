"""Release identity comes from public Gradle properties, without starting an SDK build."""
import os
from pathlib import Path
from build_info import bootstrap, bundle_name

_public = bootstrap(Path(__file__).resolve().parents[2])
if _public is None:
    raise ValueError('Current sources require app.buildInfoSchema=1 in gradle.properties')
VERSION = _public['versionName']
VERSION_CODE = int(_public['versionCode'])
APPLICATION_ID = _public['applicationId']
MIN_SDK = int(_public['minSdk'])
TARGET_SDK = int(_public['targetSdk'])
STEM = _public['slug'] + '-' + VERSION
CHECKS = str(Path(os.environ.get('READER_ARTIFACTS_DIR', 'artifacts')) / 'reports' / bundle_name(VERSION))
EXPECTED_SIGNER_SHA256 = '4bbe28ebccaeebf18869841ab4c1738254ac730b2aae3ec0f4f55ff323363158'
