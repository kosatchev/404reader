#!/usr/bin/env python3
"""Generate tiny original local clips for container checks; requires FFmpeg and ffprobe."""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lib'))
from release_config import CHECKS
from pathlib import Path
import hashlib, json, subprocess
root = Path(__file__).resolve().parents[2]
out = root / 'testdata/video'
out.mkdir(parents=True, exist_ok=True)
def run(*args):
    subprocess.run(['ffmpeg', '-hide_banner', '-loglevel', 'error', '-y', *map(str, args)], check=True)
base = out / '2.mp4'
run('-f', 'lavfi', '-i', 'testsrc2=size=90x160:rate=6:duration=1.5',
    '-f', 'lavfi', '-i', 'sine=frequency=440:sample_rate=44100:duration=1.5',
    '-c:v', 'libx264', '-threads', '1', '-preset', 'ultrafast', '-profile:v', 'baseline',
    '-pix_fmt', 'yuv420p', '-g', '3', '-c:a', 'aac', '-b:a', '24k',
    '-map_metadata', '-1', '-fflags', '+bitexact', '-flags:v', '+bitexact',
    '-movflags', '+faststart', '-shortest', base)
for name, fmt in [('3.m4v','mp4'), ('4.mov','mov'), ('6.mkv','matroska'), ('7.3gp','3gp')]:
    run('-i', base, '-map', '0', '-c', 'copy', '-f', fmt, out / name)
run('-i', base, '-c:v', 'libvpx-vp9', '-threads', '1', '-deadline', 'realtime',
    '-cpu-used', '8', '-b:v', '50k', '-c:a', 'libopus', '-b:a', '20k', out / '5.webm')
run('-i', base, '-c', 'copy', '-movflags', '+frag_keyframe+empty_moov+default_base_moof+global_sidx', out / '8-fragmented.mp4')
run('-i', base, '-c', 'copy', '-metadata:s:v:0', 'rotate=90', out / '9-rotated.mov')
(out / 'broken.mp4').write_bytes(base.read_bytes()[:40])
(out / 'README.txt').write_text('Original generated test pattern and 440 Hz tone; created by tools/fixtures/create_video_fixtures.py.\nNo third-party footage. Not included in the release APK.\n', encoding='utf-8')
checks=[]
for path in sorted(out.iterdir()):
    if path.suffix not in {'.mp4','.m4v','.mov','.webm','.mkv','.3gp'} or path.name == 'broken.mp4': continue
    result=subprocess.run(['ffprobe','-v','error','-show_streams','-show_format','-of','json',str(path)],check=True,capture_output=True,text=True)
    info=json.loads(result.stdout)
    checks.append({'file':path.name,'bytes':path.stat().st_size,'sha256':hashlib.sha256(path.read_bytes()).hexdigest(),
                   'duration':info['format'].get('duration'),
                   'streams':[{k:s[k] for k in ['codec_name','codec_type','width','height','sample_rate','side_data_list'] if k in s} for s in info['streams']]})
report=root/CHECKS/'video-fixtures-host.json'
report.parent.mkdir(parents=True, exist_ok=True)
report.write_text(json.dumps({'generator':'FFmpeg lavfi testsrc2 + sine; original fixtures', 'checks':checks},ensure_ascii=False,indent=2)+'\n')
print(f'Generated {len(checks)} local clips; {report}')
