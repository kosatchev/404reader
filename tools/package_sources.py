#!/usr/bin/env python3
"""Package the reviewable 0.1 sources without SDK, caches or private signing keys."""
from pathlib import Path
import os
import subprocess
from datetime import datetime, timezone
import argparse
import hashlib,zipfile,shutil
root=Path(__file__).resolve().parents[1]
patterns=['.gitignore', 'README.md', 'LICENSE', 'NOTICE', 'build.gradle', 'settings.gradle', 'gradle.properties', 'gradlew', 'gradlew.bat', 'gradle/wrapper/**/*', 'app/build.gradle', 'app/src/**/*', 'art/**/*', 'docs/**/*', 'testdata/**/*', 'tools/*.py']
patterns += ['.github/workflows/*.yml', 'tools/*.gradle', 'tools/tests/test_release_ci.py']
LOCAL_PARTS = {
    '.git', '.agents', '.codex', '.claude', '.cursor', '.gemini',
    '.opencode', '.cache', '.gradle', '.kotlin', '.signing', '__pycache__',
}
AGENT_FILES = {'AGENTS.md', 'CLAUDE.md', 'CODEX.md', 'GEMINI.md', 'SKILL.md'}


def include_source(path):
    parts = path.parts
    if parts and parts[0] == 'local':
        return False
    if LOCAL_PARTS.intersection(parts) or path.name in AGENT_FILES:
        return False
    if path.suffix in {'.pyc', '.pyo', '.log', '.jks', '.keystore', '.p12'}:
        return False
    if path.name == 'local.properties' or path.name == '.env' or path.name.startswith('.env.'):
        return False
    if path.as_posix() in {'art/pdf-host-preview.png', 'docs/MIGRATION_JOURNAL_RU.md'}:
        return False
    if parts[0] == 'third_party':
        if '.github' in parts or path.name == '.travis.yml':
            return False
        if path.is_relative_to('third_party/libtiff/doc/html-prebuilt'):
            return False
    return True



def archive_date(root):
    """Use source time; standalone exports can set SOURCE_DATE_EPOCH explicitly."""
    epoch = os.environ.get('SOURCE_DATE_EPOCH')
    if epoch is None:
        try:
            top = subprocess.check_output(
                ['git', '-C', str(root), 'rev-parse', '--show-toplevel'],
                stderr=subprocess.DEVNULL, text=True).strip()
            if Path(top).resolve() != root.resolve():
                raise ValueError('Not the source checkout')
            epoch = subprocess.check_output(
                ['git', '-C', str(root), 'log', '-1', '--format=%ct'], text=True).strip()
        except (OSError, ValueError, subprocess.CalledProcessError):
            epoch = '315532800'  # ZIP epoch for an export without Git metadata.
    return datetime.fromtimestamp(max(315532800, int(epoch)), timezone.utc).timetuple()[:6]

paths=set()
for pattern in patterns:
    paths.update(p for p in root.glob(pattern) if p.is_file() and '__pycache__' not in p.parts)
paths={p for p in paths if include_source(p.relative_to(root))}
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--output-dir', type=Path, default=root/'releases')
args=parser.parse_args()
out=args.output_dir.resolve();out.mkdir(parents=True,exist_ok=True)
archive=out/'404reader-0.1-sources.zip'
with zipfile.ZipFile(archive,'w',compression=zipfile.ZIP_DEFLATED,compresslevel=9) as z:
    for p in sorted(paths):
        relative=p.relative_to(root).as_posix()
        info=zipfile.ZipInfo('404reader-0.1/'+relative,date_time=archive_date(root))
        info.create_system=3
        info.external_attr=(0o100000 | (p.stat().st_mode & 0o777)) << 16
        info.compress_type=zipfile.ZIP_DEFLATED
        z.writestr(info,p.read_bytes())
with zipfile.ZipFile(archive) as z:
    assert z.testzip() is None
    required={'404reader-0.1/LICENSE','404reader-0.1/NOTICE','404reader-0.1/app/src/main/java/app/reader404/MainActivity.java','404reader-0.1/app/src/main/AndroidManifest.xml','404reader-0.1/gradle/wrapper/gradle-wrapper.jar','404reader-0.1/app/src/test/java/app/reader404/ActivityTest.java','404reader-0.1/testdata/site/index.html','404reader-0.1/art/icon.svg','404reader-0.1/art/icon-512.png','404reader-0.1/app/src/main/java/app/reader404/AppPalette.java','404reader-0.1/app/src/main/res/mipmap-anydpi/ic_launcher.xml'}
    assert required.issubset(set(z.namelist())), required-set(z.namelist())
    assert not any('/.signing/' in n or '/.cache/' in n or n.endswith('/local.properties') for n in z.namelist())
source_update=out/'404reader-0.1-r4-sources.zip'
shutil.copy2(archive,source_update)
items=[out/'404reader-0.1.apk',out/'404reader-0.1-r4.apk',archive,source_update]
items=[p for p in items if p.is_file()]
(out/'SHA256SUMS').write_text(''.join(hashlib.sha256(p.read_bytes()).hexdigest()+'  '+p.name+'\n' for p in items))
print(str(archive))
print('Files:',len(paths),'Bytes:',archive.stat().st_size)
